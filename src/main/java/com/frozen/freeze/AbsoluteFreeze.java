package com.frozen.freeze;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.GameMode;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Frozen Sword right-click ability: Absolute Freeze.
 * Everything nearby (or the one you aim at) is frozen solid on the spot: cannot move, jump or (optionally) attack.
 * All values are in config.yml under "frozen-sword-absolute-*".
 */
public class AbsoluteFreeze implements Listener {

    private final JavaPlugin plugin;
    private NamespacedKey swordModel;
    private boolean enabled, aimMode, blockAttack, includePlayers, includeMobs;
    private double seconds, radius, range;
    private long cooldownMs;

    private static final class Held { long until; boolean hadAi; boolean mob; Location pos; }
    private final Map<UUID, Held> frozen = new HashMap<>();
    private final Map<UUID, Long> cooldown = new HashMap<>();

    public AbsoluteFreeze(JavaPlugin plugin) { this.plugin = plugin; reload(); }

    public void reload() {
        var c = plugin.getConfig();
        NamespacedKey k = NamespacedKey.fromString(c.getString("item-model", "minecraft:frozen_sword"));
        this.swordModel = k != null ? k : NamespacedKey.minecraft("frozen_sword");
        this.enabled = c.getBoolean("frozen-sword-absolute-enabled", true);
        this.seconds = Math.max(0.5, c.getDouble("frozen-sword-absolute-seconds", 2.0));
        this.cooldownMs = (long) (Math.max(0, c.getDouble("frozen-sword-absolute-cooldown-seconds", 15)) * 1000L);
        this.aimMode = c.getString("frozen-sword-absolute-mode", "radius").equalsIgnoreCase("aim");
        this.radius = Math.max(1, c.getDouble("frozen-sword-absolute-radius", 6));
        this.range = Math.max(2, c.getDouble("frozen-sword-absolute-aim-range", 20));
        this.blockAttack = c.getBoolean("frozen-sword-absolute-block-attacks", true);
        this.includePlayers = c.getBoolean("frozen-sword-absolute-affects-players", true);
        this.includeMobs = c.getBoolean("frozen-sword-absolute-affects-mobs", true);
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
    }

    public void shutdown() { for (UUID id : new ArrayList<>(frozen.keySet())) release(id); }

    private boolean isSword(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        return meta.hasItemModel() && swordModel.equals(meta.getItemModel());
    }

    // ---------------- cast ----------------
    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent e) {
        if (!enabled || e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        if (!isSword(p.getInventory().getItemInMainHand())) return;
        long now = System.currentTimeMillis();
        Long until = cooldown.get(p.getUniqueId());
        if (until != null && now < until) {
            p.sendActionBar(Component.text("Absolute Freeze recharging: " + ((until - now + 999) / 1000) + "s", NamedTextColor.GRAY));
            return;
        }
        java.util.List<LivingEntity> targets = new ArrayList<>();
        if (aimMode) {
            RayTraceResult r = p.getWorld().rayTraceEntities(p.getEyeLocation(), p.getEyeLocation().getDirection(), range, 0.4,
                    en -> en instanceof LivingEntity && !en.equals(p));
            if (r != null && r.getHitEntity() instanceof LivingEntity le) targets.add(le);
        } else {
            for (var en : p.getNearbyEntities(radius, radius, radius))
                if (en instanceof LivingEntity le && le.getLocation().distanceSquared(p.getLocation()) <= radius * radius) targets.add(le);
        }
        int n = 0;
        for (LivingEntity t : targets) {
            if (t instanceof Player tp) {
                if (!includePlayers || tp.getGameMode() == GameMode.SPECTATOR || tp.getGameMode() == GameMode.CREATIVE
                        || tp.hasPermission("frozenfreeze.freeze.bypass")) continue;
            } else if (!includeMobs || t instanceof org.bukkit.entity.ArmorStand) continue;
            freeze(t);
            n++;
        }
        cooldown.put(p.getUniqueId(), now + cooldownMs);
        Location l = p.getLocation().add(0, 1, 0);
        p.getWorld().spawnParticle(Particle.SNOWFLAKE, l, 60, radius * 0.4, 0.6, radius * 0.4, 0.05);
        p.getWorld().playSound(l, Sound.BLOCK_GLASS_BREAK, 1.0f, 0.5f);
        p.getWorld().playSound(l, Sound.ENTITY_PLAYER_HURT_FREEZE, 1.0f, 0.6f);
        p.sendActionBar(Component.text(n > 0 ? "Absolute Freeze: " + n + " frozen" : "Absolute Freeze: nothing in reach", NamedTextColor.AQUA));
    }

    private void freeze(LivingEntity t) {
        long until = System.currentTimeMillis() + (long) (seconds * 1000);
        Held h = frozen.get(t.getUniqueId());
        if (h == null) {
            h = new Held();
            h.mob = t instanceof Mob;
            if (h.mob) { h.hadAi = ((Mob) t).hasAI(); ((Mob) t).setAI(false); }
            frozen.put(t.getUniqueId(), h);
        }
        h.until = until; h.pos = t.getLocation().clone();
        int ticks = (int) Math.ceil(seconds * 20) + 4;
        t.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, ticks, 6, false, false, true));
        t.addPotionEffect(new PotionEffect(PotionEffectType.JUMP_BOOST, ticks, 128, false, false, false));
        t.setFreezeTicks(t.getMaxFreezeTicks() + ticks * 2);
        t.setVelocity(new org.bukkit.util.Vector(0, 0, 0));
        Location l = t.getLocation().add(0, t.getHeight() / 2, 0);
        t.getWorld().spawnParticle(Particle.BLOCK, l, 30, 0.35, t.getHeight() / 2, 0.35, 0.0, Material.ICE.createBlockData());
    }

    private void release(UUID id) {
        Held h = frozen.remove(id);
        if (h == null) return;
        var ent = Bukkit.getEntity(id);
        if (ent instanceof LivingEntity le) {
            if (h.mob && h.hadAi && le instanceof Mob m) m.setAI(true);
            le.removePotionEffect(PotionEffectType.SLOWNESS);
            le.removePotionEffect(PotionEffectType.JUMP_BOOST);
            le.setFreezeTicks(0);
            Location l = le.getLocation().add(0, le.getHeight() / 2, 0);
            le.getWorld().spawnParticle(Particle.SNOWFLAKE, l, 25, 0.4, le.getHeight() / 2, 0.4, 0.06);
            le.getWorld().playSound(l, Sound.BLOCK_GLASS_BREAK, 0.8f, 1.4f);
        }
    }

    private void tick() {
        if (frozen.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (UUID id : new ArrayList<>(frozen.keySet())) {
            Held h = frozen.get(id);
            var ent = Bukkit.getEntity(id);
            if (!(ent instanceof LivingEntity le) || le.isDead() || now >= h.until) { release(id); continue; }
            le.setFreezeTicks(le.getMaxFreezeTicks() + 10);
            if (h.mob) { le.setVelocity(new org.bukkit.util.Vector(0, Math.min(0, le.getVelocity().getY()), 0)); }
            if (le.getTicksLived() % 3 == 0)
                le.getWorld().spawnParticle(Particle.SNOWFLAKE, le.getLocation().add(0, le.getHeight() / 2, 0), 2, 0.3, le.getHeight() / 3, 0.3, 0.01);
        }
    }

    // ---------------- keep them on the spot ----------------
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onMove(PlayerMoveEvent e) {
        Held h = frozen.get(e.getPlayer().getUniqueId());
        if (h == null || e.getTo() == null) return;
        Location f = e.getFrom(), t = e.getTo();
        if (f.getX() != t.getX() || f.getY() != t.getY() || f.getZ() != t.getZ()) {
            Location back = f.clone();
            back.setYaw(t.getYaw()); back.setPitch(t.getPitch());   // they can still look around
            e.setTo(back);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onAttack(EntityDamageByEntityEvent e) {
        if (blockAttack && frozen.containsKey(e.getDamager().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler public void onQuit(PlayerQuitEvent e) { release(e.getPlayer().getUniqueId()); cooldown.remove(e.getPlayer().getUniqueId()); }
}

package com.frozen.freeze;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** Warden Crossbow: instead of an arrow it fires a warden sonic boom (armor-ignoring beam). */
public class WardenCrossbow implements Listener, CommandExecutor {

    private final JavaPlugin plugin;
    private NamespacedKey model;
    private double damage;
    private double range;
    private double knockback;
    private int darknessTicks;
    private boolean pierceBlocks;
    private int beams;
    private double spread;
    private long cooldownMs;
    private float explosionPower;
    private boolean explodeOnEntity;
    private boolean explosionKnockback;
    private final Map<UUID, Long> cooldownUntil = new HashMap<>();
    private final Map<UUID, Integer> selfShield = new HashMap<>();
    private int lastTick = -1;
    private UUID lastShooter = null;

    public WardenCrossbow(JavaPlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    /** re-read config.yml (called on /frozenfreeze reload and when the file changes) */
    public void reload() {
        var cfg = plugin.getConfig();
        NamespacedKey k = NamespacedKey.fromString(cfg.getString("warden-crossbow-item-model", "minecraft:warden_crossbow"));
        this.model = k != null ? k : NamespacedKey.minecraft("warden_crossbow");
        this.damage = cfg.getDouble("warden-crossbow-damage", 14.0);
        this.range = cfg.getDouble("warden-crossbow-range", 24.0);
        this.knockback = cfg.getDouble("warden-crossbow-knockback", 1.0);
        this.explosionKnockback = cfg.getBoolean("warden-crossbow-explosion-knockback", false);
        this.darknessTicks = Math.max(0, cfg.getInt("warden-crossbow-darkness-seconds", 4)) * 20;
        this.pierceBlocks = cfg.getBoolean("warden-crossbow-pierce-blocks", false);
        this.cooldownMs = Math.max(0, cfg.getInt("warden-crossbow-cooldown-seconds", 30)) * 1000L;
        this.explosionPower = (float) cfg.getDouble("warden-crossbow-explosion-power", 3.0);
        this.explodeOnEntity = cfg.getBoolean("warden-crossbow-explode-on-entity", true);
        this.beams = cfg.getInt("warden-crossbow-beams", 3);
        this.spread = cfg.getDouble("warden-crossbow-spread-degrees", 10.0);
        }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        if (plugin.getCommand("wardencrossbow") != null) plugin.getCommand("wardencrossbow").setExecutor(this);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tickAmbient, 20L, 6L);
    }

    public boolean isWardenCrossbow(ItemStack item) {
        if (item == null || item.getType() != Material.CROSSBOW || !item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        if (!meta.hasItemModel()) return false;
        NamespacedKey m = meta.getItemModel();
        if (model.equals(m)) return true;
        return m.getNamespace().equals(model.getNamespace()) && m.getKey().startsWith(model.getKey() + "_");
    }

    public ItemStack create() { return create(1); }

    /** design 1..5 = Deep Dark Sentinel, Sculk Bloom, Ancient City Guardian, Echo Resonator, Warden's Wrath */
    public ItemStack create(int design) {
        ItemStack item = new ItemStack(Material.CROSSBOW);
        ItemMeta meta = item.getItemMeta();
        design = Math.max(1, Math.min(5, design));
        meta.setItemModel(model);
        meta.displayName(Component.text("Warden Crossbow", TextColor.color(0x2EEBD2))
                .decoration(TextDecoration.ITALIC, false).decoration(TextDecoration.BOLD, true));
        List<Component> lore = new ArrayList<>();
        lore.add(Component.text("Its heart still beats.", NamedTextColor.DARK_AQUA).decoration(TextDecoration.ITALIC, true));
        lore.add(Component.empty());
        lore.add(Component.text("Fires 3 arrows (Multishot)", NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text("+ 3 Sonic Booms every 30s, exploding on impact", NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text("Ignores armor, pierces every target in line", NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text("Inflicts Darkness", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text("Never breaks", NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false));
        meta.lore(lore);
        meta.setUnbreakable(true);
        meta.addEnchant(Enchantment.QUICK_CHARGE, 3, true);
        meta.addEnchant(Enchantment.MULTISHOT, 1, true);
        meta.addEnchant(Enchantment.UNBREAKING, 3, true);
        meta.addEnchant(Enchantment.MENDING, 1, true);
        item.setItemMeta(meta);
        return item;
    }

    @EventHandler
    public void onShoot(EntityShootBowEvent e) {
        if (!(e.getEntity() instanceof Player shooter)) return;
        if (!isWardenCrossbow(e.getBow())) return;
        // the arrows (Multishot = 3) always fly normally; the sonic booms are added on top while off cooldown
        int now = Bukkit.getCurrentTick();
        if (now == lastTick && shooter.getUniqueId().equals(lastShooter)) return; // one blast per shot, not per arrow
        long t = System.currentTimeMillis();
        Long until = cooldownUntil.get(shooter.getUniqueId());
        if (until != null && t < until) return;
        lastTick = now;
        lastShooter = shooter.getUniqueId();
        cooldownUntil.put(shooter.getUniqueId(), t + cooldownMs);
        blast(shooter);
    }

    /** the shooter is not hurt by their own sonic explosions */
    @EventHandler
    public void onDamage(EntityDamageEvent e) {
        Integer until = selfShield.get(e.getEntity().getUniqueId());
        if (until == null) return;
        if (Bukkit.getCurrentTick() > until) { selfShield.remove(e.getEntity().getUniqueId()); return; }
        var c = e.getCause();
        if (c == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION || c == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION) e.setCancelled(true);
    }

    private void blast(Player shooter) {
        World w = shooter.getWorld();
        Location eye = shooter.getEyeLocation();
        Vector base = eye.getDirection().normalize();
        w.playSound(eye, Sound.ENTITY_WARDEN_SONIC_BOOM, SoundCategory.PLAYERS, 3.0f, 1.0f);
        selfShield.put(shooter.getUniqueId(), Bukkit.getCurrentTick() + 3);
        Set<UUID> hit = new HashSet<>(); // a target is hit by at most one of the beams
        double[] angles = beams <= 1 ? new double[] {0} : new double[] {0, spread, -spread};
        for (double deg : angles) beam(shooter, eye, base.clone().rotateAroundY(Math.toRadians(deg)), hit);
    }

    private void beam(Player shooter, Location eye, Vector dir, Set<UUID> hit) {
        World w = eye.getWorld();
        double len = range;
        Location impact = null;
        Location firstEntity = null;
        if (!pierceBlocks) {
            RayTraceResult rr = w.rayTraceBlocks(eye, dir, range, FluidCollisionMode.NEVER, true);
            if (rr != null) {
                len = Math.max(1.0, eye.toVector().distance(rr.getHitPosition()));
                impact = rr.getHitPosition().toLocation(w).subtract(dir.clone().multiply(0.4));
            }
        }
        for (double d = 1.0; d <= len; d += 0.5) {
            Location p = eye.clone().add(dir.clone().multiply(d));
            if (((int) (d * 2)) % 2 == 0) w.spawnParticle(Particle.SONIC_BOOM, p, 1, 0, 0, 0, 0);
            if (ThreadLocalRandom.current().nextInt(3) == 0) w.spawnParticle(Particle.SCULK_SOUL, p, 1, 0.15, 0.15, 0.15, 0.01);
            for (var ent : w.getNearbyEntities(p, 0.8, 0.8, 0.8)) {
                if (!(ent instanceof LivingEntity target) || target.equals(shooter) || !hit.add(target.getUniqueId())) continue;
                // a raised shield must not stop the beam: shields cannot block magic damage, so use that type for blockers
                boolean blocking = target instanceof Player tp && tp.isBlocking();
                DamageSource src = DamageSource.builder(blocking ? DamageType.MAGIC : DamageType.SONIC_BOOM)
                        .withCausingEntity(shooter).withDirectEntity(shooter).build();
                if (firstEntity == null) firstEntity = target.getLocation().add(0, target.getHeight() / 2, 0);
                target.damage(damage, src);
                Vector push = dir.clone().multiply(knockback);
                push.setY(0.0); // never launch upward
                target.setVelocity(target.getVelocity().add(push));
                if (darknessTicks > 0) target.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, darknessTicks, 0, false, true, true));
                w.spawnParticle(Particle.SCULK_CHARGE_POP, target.getLocation().add(0, target.getHeight() / 2, 0), 12, 0.3, 0.4, 0.3, 0.02);
                w.playSound(target.getLocation(), Sound.ENTITY_WARDEN_ATTACK_IMPACT, SoundCategory.PLAYERS, 1.2f, 1.0f);
            }
        }
        Location end = impact != null ? impact : (explodeOnEntity ? firstEntity : null);
        if (end == null) end = eye.clone().add(dir.clone().multiply(len));
        else if (explosionPower > 0) explodeNoLaunch(w, end, shooter);
        w.spawnParticle(Particle.SCULK_CHARGE_POP, end, 10, 0.25, 0.25, 0.25, 0.02);
    }

    /** explosion that damages but does not break blocks, set fires, or throw anyone around (unless enabled in config) */
    private void explodeNoLaunch(World w, Location at, Player shooter) {
        Map<UUID, Vector> before = new HashMap<>();
        if (!explosionKnockback) {
            double r = explosionPower * 2.0 + 2.0;
            for (var ent : w.getNearbyEntities(at, r, r, r)) before.put(ent.getUniqueId(), ent.getVelocity().clone());
        }
        w.createExplosion(at, explosionPower, false, false, shooter);
        if (!explosionKnockback) {
            for (var e : w.getNearbyEntities(at, explosionPower * 2.0 + 2.0, explosionPower * 2.0 + 2.0, explosionPower * 2.0 + 2.0)) {
                Vector v = before.get(e.getUniqueId());
                if (v != null) e.setVelocity(v); // undo the blast's push in the same tick
            }
        }
    }

    /** sculk motes around a held Warden Crossbow + cooldown readout on the action bar */
    private void tickAmbient() {
        long now = System.currentTimeMillis();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!isWardenCrossbow(p.getInventory().getItemInMainHand()) && !isWardenCrossbow(p.getInventory().getItemInOffHand())) continue;
            Long until = cooldownUntil.get(p.getUniqueId());
            if (until != null && now < until) {
                long left = (until - now + 999) / 1000;
                p.sendActionBar(Component.text("Sonic Boom recharging: " + left + "s", NamedTextColor.DARK_AQUA));
            } else {
                p.sendActionBar(Component.text("Sonic Boom READY", NamedTextColor.AQUA, TextDecoration.BOLD));
                if (ThreadLocalRandom.current().nextInt(4) == 0) {
                    Location h = p.getLocation().add(0, 1.2, 0).add(p.getLocation().getDirection().multiply(0.7));
                    p.getWorld().spawnParticle(Particle.SCULK_CHARGE_POP, h, 1, 0.2, 0.2, 0.2, 0.0);
                }
            }
            if (ThreadLocalRandom.current().nextInt(2) != 0) continue;
            Location l = p.getLocation().add(0, 1.0, 0).add(p.getLocation().getDirection().multiply(0.5));
            p.getWorld().spawnParticle(Particle.SCULK_SOUL, l, 1, 0.35, 0.35, 0.35, 0.01);
            if (p.isHandRaised()) p.getWorld().spawnParticle(Particle.SCULK_SOUL, l, 2, 0.15, 0.15, 0.15, 0.03);
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        int design = 1; String name = null;
        for (String a : args) {
            if (a.equalsIgnoreCase("give")) continue;
            if (a.matches("[1-5]")) design = Integer.parseInt(a); else name = a;
        }
        Player target = null;
        if (name != null) target = Bukkit.getPlayerExact(name);
        else if (sender instanceof Player p) target = p;
        if (target == null) { sender.sendMessage(Component.text("Usage: /wardencrossbow [give] [player]", NamedTextColor.RED)); return true; }
        final Player who = target;
        who.getInventory().addItem(create(design)).values().forEach(left -> who.getWorld().dropItemNaturally(who.getLocation(), left));
        sender.sendMessage(Component.text("Gave the Warden Crossbow to " + who.getName(), NamedTextColor.AQUA));
        return true;
    }
}

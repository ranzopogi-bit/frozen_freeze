package com.frozen.freeze;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.Statistic;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerStatisticIncrementEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Wither Sword.
 *  - Passive "Soul Relentless": after N consecutive hits on a grounded target, every following hit is a critical hit.
 *  - Active "Phantom Shroud" (right-click): invisible to other players (like /vanish), the next hit inflicts Wither + Slowness.
 */
public class WitherSword implements Listener, CommandExecutor {

    private final JavaPlugin plugin;
    private NamespacedKey model;
    private int comboHits;
    private long comboWindowMs;
    private double critMultiplier;
    private long shroudMs;
    private long cooldownMs;
    private boolean breakOnHit;
    private int witherTicks, witherAmp, slowTicks, slowAmp;
    private boolean trail;

    private static final class Combo { UUID target; int hits; long last; }
    private final Map<UUID, Combo> combos = new HashMap<>();
    private final Map<UUID, Long> shroudUntil = new HashMap<>();
    private final Map<UUID, Long> cooldownUntil = new HashMap<>();
    private int tickCounter = 0;

    public WitherSword(JavaPlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    /** re-read config.yml (called on /frozenfreeze reload and when the file changes) */
    public void reload() {
        var cfg = plugin.getConfig();
        NamespacedKey k = NamespacedKey.fromString(cfg.getString("wither-sword-item-model", "minecraft:wither_sword"));
        this.model = k != null ? k : NamespacedKey.minecraft("wither_sword");
        this.comboHits = Math.max(1, cfg.getInt("wither-sword-combo-hits", 3));
        this.comboWindowMs = (long) (Math.max(0.5, cfg.getDouble("wither-sword-combo-window-seconds", 3.0)) * 1000L);
        this.critMultiplier = Math.max(1.0, cfg.getDouble("wither-sword-crit-multiplier", 1.5));
        this.shroudMs = (long) (Math.max(1.0, cfg.getDouble("wither-sword-shroud-seconds", 6.0)) * 1000L);
        this.cooldownMs = Math.max(0, cfg.getInt("wither-sword-cooldown-seconds", 30)) * 1000L;
        this.breakOnHit = cfg.getBoolean("wither-sword-shroud-breaks-on-hit", true);
        this.witherTicks = Math.max(0, cfg.getInt("wither-sword-wither-seconds", 3)) * 20;
        this.witherAmp = Math.max(0, cfg.getInt("wither-sword-wither-level", 2) - 1);
        this.slowTicks = Math.max(0, cfg.getInt("wither-sword-slowness-seconds", 3)) * 20;
        this.slowAmp = Math.max(0, cfg.getInt("wither-sword-slowness-level", 2) - 1);
        this.trail = cfg.getBoolean("wither-sword-trail", true);
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        if (plugin.getCommand("withersword") != null) plugin.getCommand("withersword").setExecutor(this);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 20L, 2L);
    }

    public void shutdown() {
        for (UUID id : new ArrayList<>(shroudUntil.keySet())) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) reveal(p);
        }
        shroudUntil.clear();
    }

    public boolean isWitherSword(ItemStack item) {
        if (item == null || item.getType() != Material.NETHERITE_SWORD || !item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        if (!meta.hasItemModel()) return false;
        NamespacedKey m = meta.getItemModel();
        if (model.equals(m)) return true;
        return m.getNamespace().equals(model.getNamespace()) && m.getKey().startsWith(model.getKey() + "_");
    }

    public ItemStack create() { return create(1); }

    /** design 1..10 selects the look (item model wither_sword, wither_sword_2 ... wither_sword_10) */
    public ItemStack create(int design) {
        design = Math.max(1, Math.min(10, design));
        ItemStack item = new ItemStack(Material.NETHERITE_SWORD);
        ItemMeta meta = item.getItemMeta();
        meta.setItemModel(design == 1 ? model : new NamespacedKey(model.getNamespace(), model.getKey() + "_" + design));
        meta.displayName(Component.text("Wither Sword", TextColor.color(0x3B3B3B))
                .decoration(TextDecoration.ITALIC, false).decoration(TextDecoration.BOLD, true));
        TextColor soul = TextColor.color(0xB5543A);
        List<Component> lore = new ArrayList<>();
        lore.add(Component.text("Unearthed from a Soul Sand Valley fossil.", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, true));
        lore.add(Component.empty());
        lore.add(Component.text("Soul Relentless", soul).decoration(TextDecoration.ITALIC, false).decoration(TextDecoration.BOLD, true));
        lore.add(Component.text("After " + comboHits + " hits in a row, every hit is a critical.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
        lore.add(Component.empty());
        lore.add(Component.text("Phantom Shroud (right-click)", soul).decoration(TextDecoration.ITALIC, false).decoration(TextDecoration.BOLD, true));
        lore.add(Component.text("Vanish. Your next hit inflicts Wither & Slowness.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text("Cooldown: " + (cooldownMs / 1000) + "s", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false));
        meta.lore(lore);
        meta.addEnchant(Enchantment.SHARPNESS, 5, true);
        meta.addEnchant(Enchantment.UNBREAKING, 3, true);
        meta.addEnchant(Enchantment.MENDING, 1, true);
        meta.addEnchant(Enchantment.SWEEPING_EDGE, 3, true);
        meta.addEnchant(Enchantment.LOOTING, 3, true);
        meta.addEnchant(Enchantment.FIRE_ASPECT, 3, true);
        item.setItemMeta(meta);
        return item;
    }

    /** dark wither-style particles: black effect swirls, dark dust and smoke */
    private void witherFx(Location l, int n, double spread) {
        l.getWorld().spawnParticle(Particle.ENTITY_EFFECT, l, n, spread, spread, spread, 1.0, Color.fromRGB(18, 18, 22));
        l.getWorld().spawnParticle(Particle.DUST, l, n, spread, spread, spread, 0.0, new Particle.DustOptions(Color.fromRGB(14, 14, 16), 1.5f));
        l.getWorld().spawnParticle(Particle.SMOKE, l, Math.max(1, n / 2), spread, spread, spread, 0.01);
    }

    private boolean shrouded(Player p) {
        Long u = shroudUntil.get(p.getUniqueId());
        return u != null && System.currentTimeMillis() < u;
    }

    private void reveal(Player p) {
        if (shroudUntil.remove(p.getUniqueId()) == null) return;
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (!other.equals(p)) other.showPlayer(plugin, p);
        }
        Location l = p.getLocation().add(0, 1, 0);
        p.getWorld().spawnParticle(Particle.LARGE_SMOKE, l, 25, 0.35, 0.6, 0.35, 0.04);
        p.getWorld().playSound(l, Sound.PARTICLE_SOUL_ESCAPE, 1.0f, 0.8f);
    }

    // ---------------- Phantom Shroud ----------------
    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        if (!isWitherSword(p.getInventory().getItemInMainHand())) return;
        e.setUseInteractedBlock(Event.Result.DENY);
        long now = System.currentTimeMillis();
        Long until = cooldownUntil.get(p.getUniqueId());
        if (until != null && now < until) {
            long left = (until - now + 999) / 1000;
            p.sendActionBar(Component.text("Phantom Shroud recharging: " + left + "s", NamedTextColor.GRAY));
            return;
        }
        if (shrouded(p)) return;
        cooldownUntil.put(p.getUniqueId(), now + shroudMs + cooldownMs);
        shroudUntil.put(p.getUniqueId(), now + shroudMs);
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (!other.equals(p)) other.hidePlayer(plugin, p);
        }
        Location l = p.getLocation().add(0, 1, 0);
        witherFx(l, 30, 0.6);
        p.getWorld().spawnParticle(Particle.LARGE_SMOKE, l, 30, 0.4, 0.7, 0.4, 0.05);
        p.getWorld().playSound(l, Sound.ENTITY_WITHER_SHOOT, 0.7f, 1.6f);
        p.sendActionBar(Component.text("Phantom Shroud active", TextColor.color(0xB5543A)));
    }

    // ---------------- Soul Relentless (crit) ----------------
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        // the wielder being hit by another player breaks his combo
        if (e.getEntity() instanceof Player victim) {
            Player attacker = null;
            if (e.getDamager() instanceof Player a) attacker = a;
            else if (e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player a) attacker = a;
            if (attacker != null && !attacker.equals(victim)) combos.remove(victim.getUniqueId());
        }
        if (!(e.getDamager() instanceof Player p)) return;
        if (e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        if (!(e.getEntity() instanceof LivingEntity target)) return;
        if (!isWitherSword(p.getInventory().getItemInMainHand())) return;
        long now = System.currentTimeMillis();
        Combo c = combos.computeIfAbsent(p.getUniqueId(), k -> new Combo());
        boolean fresh = c.target == null || !c.target.equals(target.getUniqueId()) || now - c.last > comboWindowMs;
        if (fresh) { c.target = target.getUniqueId(); c.hits = 0; }
        c.last = now;
        boolean grounded = target.isOnGround();
        if (grounded) c.hits++;
        if (c.hits > comboHits && p.getFallDistance() <= 0.0f) {
            e.setDamage(e.getDamage() * critMultiplier);
            Location l = target.getLocation().add(0, target.getHeight() * 0.6, 0);
            target.getWorld().spawnParticle(Particle.CRIT, l, 18, 0.3, 0.3, 0.3, 0.3);
            target.getWorld().spawnParticle(Particle.LARGE_SMOKE, l, 8, 0.2, 0.3, 0.2, 0.03);
            target.getWorld().playSound(l, Sound.ENTITY_PLAYER_ATTACK_CRIT, 1.0f, 1.0f);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHitMonitor(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player p)) return;
        if (e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        if (!(e.getEntity() instanceof LivingEntity target)) return;
        if (!shrouded(p)) return;
        if (!isWitherSword(p.getInventory().getItemInMainHand())) return;
        if (e.getFinalDamage() <= 0.0) return;          // blocked by a shield -> no effects, shroud stays
        if (witherTicks > 0) target.addPotionEffect(new PotionEffect(PotionEffectType.WITHER, witherTicks, witherAmp));
        if (slowTicks > 0) target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, slowTicks, slowAmp));
        Location l = target.getLocation().add(0, target.getHeight() * 0.6, 0);
        witherFx(l, 22, 0.4);
        target.getWorld().playSound(l, Sound.ENTITY_WITHER_HURT, 0.8f, 1.3f);
        if (breakOnHit) reveal(p);
    }

    // jumping breaks the combo
    @EventHandler
    public void onStat(PlayerStatisticIncrementEvent e) {
        if (e.getStatistic() == Statistic.JUMP) combos.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        reveal(p);
        combos.remove(p.getUniqueId());
        cooldownUntil.remove(p.getUniqueId());
        // the leaving player must also see everyone who is shrouded again later: handled by hidePlayer on join below
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        reveal(e.getEntity());
        combos.remove(e.getEntity().getUniqueId());
    }

    @EventHandler
    public void onJoin(org.bukkit.event.player.PlayerJoinEvent e) {
        // players who join while someone is shrouded must not see him
        for (UUID id : shroudUntil.keySet()) {
            Player s = Bukkit.getPlayer(id);
            if (s != null && !s.equals(e.getPlayer())) e.getPlayer().hidePlayer(plugin, s);
        }
    }

    // ---------------- ticking: trails, action bar, shroud expiry ----------------
    private void tick() {
        tickCounter++;
        long now = System.currentTimeMillis();
        for (UUID id : new ArrayList<>(shroudUntil.keySet())) {
            Long u = shroudUntil.get(id);
            Player p = Bukkit.getPlayer(id);
            if (p == null) { shroudUntil.remove(id); continue; }
            if (u != null && now >= u) reveal(p);
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            boolean holding = isWitherSword(p.getInventory().getItemInMainHand());
            boolean sh = shrouded(p);
            if (!holding && !sh) continue;
            if (trail) {
                Location f = p.getLocation().add(0, 0.1, 0);
                boolean moving = p.getVelocity().lengthSquared() > 0.004;
                if (sh || moving) {
                    p.getWorld().spawnParticle(Particle.LARGE_SMOKE, f, sh ? 3 : 1, 0.25, 0.05, 0.25, 0.01);
                    p.getWorld().spawnParticle(Particle.ASH, f, 3, 0.2, 0.1, 0.2, 0.01);
                    p.getWorld().spawnParticle(Particle.FALLING_DUST, f, 2, 0.25, 0.05, 0.25, 0.0, Material.SOUL_SAND.createBlockData());
                }
            }
            if (holding && tickCounter % 2 == 0) {
                Location hand = p.getLocation().add(0, 1.0, 0);
                witherFx(hand, 2, 0.45);
                if (tickCounter % 10 == 0) p.getWorld().spawnParticle(Particle.LARGE_SMOKE, hand, 1, 0.4, 0.5, 0.4, 0.01);
            }
            if (sh && tickCounter % 2 == 0) witherFx(p.getLocation().add(0, 1.0, 0), 5, 0.5);
            if (tickCounter % 5 == 0 && holding) {
                Long cu = cooldownUntil.get(p.getUniqueId());
                if (sh) {
                    long left = Math.max(0, (shroudUntil.get(p.getUniqueId()) - now + 999) / 1000);
                    p.sendActionBar(Component.text("Phantom Shroud: " + left + "s", TextColor.color(0xB5543A)));
                } else if (cu != null && now < cu) {
                    long left = (cu - now + 999) / 1000;
                    p.sendActionBar(Component.text("Phantom Shroud recharging: " + left + "s", NamedTextColor.GRAY));
                } else {
                    p.sendActionBar(Component.text("Phantom Shroud READY", TextColor.color(0xB5543A)));
                }
            }
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        String name = null; int design = 1;
        for (String a : args) {
            if (a.equalsIgnoreCase("give")) continue;
            if (a.matches("([1-9]|10)")) design = Integer.parseInt(a); else name = a;
        }
        Player target = null;
        if (name != null) target = Bukkit.getPlayerExact(name);
        else if (sender instanceof Player p) target = p;
        if (target == null) { sender.sendMessage(Component.text("Usage: /withersword [give] [design 1-10] [player]", NamedTextColor.RED)); return true; }
        final Player who = target;
        who.getInventory().addItem(create(design)).values().forEach(left -> who.getWorld().dropItemNaturally(who.getLocation(), left));
        sender.sendMessage(Component.text("Gave Wither Sword design " + design + " to " + who.getName(), NamedTextColor.DARK_GRAY));
        return true;
    }
}

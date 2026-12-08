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
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerStatisticIncrementEvent;
import org.bukkit.Statistic;
import org.bukkit.entity.Projectile;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Wither Katana: a fully configurable netherite sword.
 * Every number lives in config.yml under "wither-katana-*" (edit the file, it reloads by itself).
 *  - Attributes (damage, attack speed, extra health, move speed) are written into the item when it is given.
 *  - Hold effects (speed, strength, regeneration, resistance ...) apply live while it is in the main hand.
 *  - On-hit effects: ignite, wither, slowness, lifesteal, bonus damage.
 *  - Soul Flame (right-click): a blue flame wave that burns everything in front of you.
 */
public class WitherKatana implements Listener, CommandExecutor {

    private final JavaPlugin plugin;
    private NamespacedKey model;
    private boolean enabled;
    // item attributes (applied when the katana is given)
    private double attackDamage, attackSpeed, extraHealth, moveSpeedPercent;
    // hold effects: -1 = off, 0 = level I, 1 = level II ...
    private int holdSpeed, holdStrength, holdRegen, holdResistance, holdJump;
    private boolean holdFireRes, holdNightVision;
    // on hit
    private int igniteTicks, witherTicks, witherAmp, slowTicks, slowAmp;
    private double lifesteal, bonusDamage;
    // soul flame
    private boolean flameEnabled;
    private double flameDamage, flameRange, flameWidth, flameKnockback;
    private int flameIgniteTicks;
    private long flameCooldownMs;
    private boolean trail;

    // Soul Relentless (combo crit) and Phantom Shroud (vanish)
    private boolean comboEnabled, shroudEnabled, shroudBreaksOnHit, shroudNeedsSneak;
    private int comboHits, shW, shWAmp, shS, shSAmp;
    private long comboWindowMs, shroudMs, shroudCdMs;
    private double critMultiplier;
    private static final class Combo { UUID target; int hits; long last; }
    private final Map<UUID, Combo> combos = new HashMap<>();
    private final Map<UUID, Long> shroudUntil = new HashMap<>();
    private final Map<UUID, Long> shroudCd = new HashMap<>();

    private final Map<UUID, Long> flameReady = new HashMap<>();
    private int tickCounter = 0;

    public WitherKatana(JavaPlugin plugin) { this.plugin = plugin; reload(); }

    /** re-read config.yml (called on /frozenfreeze reload and when the file changes) */
    public void reload() {
        var c = plugin.getConfig();
        NamespacedKey k = NamespacedKey.fromString(c.getString("wither-katana-item-model", "minecraft:wither_katana_1"));
        this.model = k != null ? k : NamespacedKey.minecraft("wither_katana_1");
        this.enabled = c.getBoolean("wither-katana-enabled", true);
        this.attackDamage = Math.max(1.0, c.getDouble("wither-katana-attack-damage", 9.0));
        this.attackSpeed = Math.max(0.1, c.getDouble("wither-katana-attack-speed", 1.8));
        this.extraHealth = c.getDouble("wither-katana-extra-health", 0.0);
        this.moveSpeedPercent = c.getDouble("wither-katana-move-speed-percent", 0.0);
        this.holdSpeed = Math.max(-1, c.getInt("wither-katana-hold-speed-level", -1));
        this.holdStrength = Math.max(-1, c.getInt("wither-katana-hold-strength-level", -1));
        this.holdRegen = Math.max(-1, c.getInt("wither-katana-hold-regeneration-level", -1));
        this.holdResistance = Math.max(-1, c.getInt("wither-katana-hold-resistance-level", -1));
        this.holdJump = Math.max(-1, c.getInt("wither-katana-hold-jump-level", -1));
        this.holdFireRes = c.getBoolean("wither-katana-hold-fire-resistance", false);
        this.holdNightVision = c.getBoolean("wither-katana-hold-night-vision", false);
        this.igniteTicks = Math.max(0, (int) (c.getDouble("wither-katana-hit-ignite-seconds", 0) * 20));
        this.witherTicks = Math.max(0, (int) (c.getDouble("wither-katana-hit-wither-seconds", 0) * 20));
        this.witherAmp = Math.max(0, c.getInt("wither-katana-hit-wither-level", 1) - 1);
        this.slowTicks = Math.max(0, (int) (c.getDouble("wither-katana-hit-slowness-seconds", 0) * 20));
        this.slowAmp = Math.max(0, c.getInt("wither-katana-hit-slowness-level", 1) - 1);
        this.lifesteal = Math.max(0, c.getDouble("wither-katana-hit-lifesteal-percent", 0)) / 100.0;
        this.bonusDamage = Math.max(0, c.getDouble("wither-katana-hit-bonus-damage", 0));
        this.flameEnabled = c.getBoolean("wither-katana-flame-enabled", true);
        this.flameDamage = Math.max(0, c.getDouble("wither-katana-flame-damage", 8));
        this.flameRange = Math.max(2, c.getDouble("wither-katana-flame-range", 10));
        this.flameWidth = Math.max(0.5, c.getDouble("wither-katana-flame-width", 1.6));
        this.flameKnockback = Math.max(0, c.getDouble("wither-katana-flame-knockback", 0.5));
        this.flameIgniteTicks = Math.max(0, (int) (c.getDouble("wither-katana-flame-ignite-seconds", 4) * 20));
        this.flameCooldownMs = (long) (Math.max(0, c.getDouble("wither-katana-flame-cooldown-seconds", 12)) * 1000L);
        this.trail = c.getBoolean("wither-katana-trail", true);
        this.comboEnabled = c.getBoolean("wither-katana-combo-enabled", true);
        this.comboHits = Math.max(1, c.getInt("wither-katana-combo-hits", 3));
        this.comboWindowMs = (long) (Math.max(0.5, c.getDouble("wither-katana-combo-window-seconds", 3.0)) * 1000L);
        this.critMultiplier = Math.max(1.0, c.getDouble("wither-katana-crit-multiplier", 1.5));
        this.shroudEnabled = c.getBoolean("wither-katana-shroud-enabled", true);
        this.shroudNeedsSneak = c.getBoolean("wither-katana-shroud-needs-sneak", true);
        this.shroudMs = (long) (Math.max(1.0, c.getDouble("wither-katana-shroud-seconds", 6.0)) * 1000L);
        this.shroudCdMs = (long) (Math.max(0.0, c.getDouble("wither-katana-shroud-cooldown-seconds", 30.0)) * 1000L);
        this.shroudBreaksOnHit = c.getBoolean("wither-katana-shroud-breaks-on-hit", true);
        this.shW = Math.max(0, c.getInt("wither-katana-shroud-wither-seconds", 3)) * 20;
        this.shWAmp = Math.max(0, c.getInt("wither-katana-shroud-wither-level", 2) - 1);
        this.shS = Math.max(0, c.getInt("wither-katana-shroud-slowness-seconds", 3)) * 20;
        this.shSAmp = Math.max(0, c.getInt("wither-katana-shroud-slowness-level", 2) - 1);
        registerRecipe();
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        if (plugin.getCommand("witherkatana") != null) plugin.getCommand("witherkatana").setExecutor(this);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 20L, 2L);
    }

    private NamespacedKey recipeKey() { return new NamespacedKey(plugin, "wither_katana"); }

    /** Crafting: R W R / B H B / R W R  (R wither rose, W wither skeleton skull, B beacon, H heavy core) */
    private void registerRecipe() {
        Bukkit.removeRecipe(recipeKey());
        if (!enabled || !plugin.getConfig().getBoolean("wither-katana-craftable", true)) return;
        ShapedRecipe r = new ShapedRecipe(recipeKey(), create());
        r.shape("RWR", "BHB", "RWR");
        r.setIngredient('R', Material.WITHER_ROSE);
        r.setIngredient('W', Material.WITHER_SKELETON_SKULL);
        r.setIngredient('B', Material.BEACON);
        r.setIngredient('H', Material.HEAVY_CORE);
        Bukkit.addRecipe(r);
    }

    public void showRecipe(CommandSender sender) {
        if (!enabled || !plugin.getConfig().getBoolean("wither-katana-craftable", true)) {
            sender.sendMessage(Component.text("The Wither Katana cannot be crafted on this server.", NamedTextColor.RED)); return;
        }
        sender.sendMessage(Component.text("=== Wither Katana Recipe (crafting table) ===", NamedTextColor.AQUA));
        String[][] g = {{"Wither Rose", "Wither Skeleton Skull", "Wither Rose"},
                        {"Beacon", "Heavy Core", "Beacon"},
                        {"Wither Rose", "Wither Skeleton Skull", "Wither Rose"}};
        for (int r = 0; r < 3; r++)
            sender.sendMessage(Component.text("Row " + (r + 1) + ": ", NamedTextColor.GRAY).append(Component.text(g[r][0] + " | " + g[r][1] + " | " + g[r][2], NamedTextColor.DARK_AQUA)));
        sender.sendMessage(Component.text("Place them in a 3x3 grid exactly like this.", NamedTextColor.GRAY));
    }

    public void shutdown() {
        for (UUID id : new ArrayList<>(shroudUntil.keySet())) { Player p = Bukkit.getPlayer(id); if (p != null) reveal(p); }
        shroudUntil.clear();
    }

    private boolean shrouded(Player p) { Long u = shroudUntil.get(p.getUniqueId()); return u != null && System.currentTimeMillis() < u; }

    private void reveal(Player p) {
        if (shroudUntil.remove(p.getUniqueId()) == null) return;
        for (Player o : Bukkit.getOnlinePlayers()) if (!o.equals(p)) o.showPlayer(plugin, p);
        Location l = p.getLocation().add(0, 1, 0);
        p.getWorld().spawnParticle(Particle.LARGE_SMOKE, l, 25, 0.35, 0.6, 0.35, 0.04);
        p.getWorld().playSound(l, Sound.PARTICLE_SOUL_ESCAPE, 1.0f, 0.8f);
    }

    private void witherFx(Location l, int n, double spread) {
        l.getWorld().spawnParticle(Particle.ENTITY_EFFECT, l, n, spread, spread, spread, 1.0, Color.fromRGB(18, 18, 22));
        l.getWorld().spawnParticle(Particle.DUST, l, n, spread, spread, spread, 0.0, new Particle.DustOptions(Color.fromRGB(14, 14, 16), 1.5f));
        l.getWorld().spawnParticle(Particle.SMOKE, l, Math.max(1, n / 2), spread, spread, spread, 0.01);
    }

    /** any model whose key starts with "wither_katana" (designs 1-5 and the final one) counts */
    public boolean isKatana(ItemStack item) {
        if (item == null || item.getType() != Material.NETHERITE_SWORD || !item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        if (!meta.hasItemModel()) return false;
        NamespacedKey m = meta.getItemModel();
        if (model.equals(m)) return true;
        return m.getNamespace().equals(model.getNamespace()) && m.getKey().startsWith("wither_katana");
    }

    public ItemStack create() {
        ItemStack item = new ItemStack(Material.NETHERITE_SWORD);
        ItemMeta meta = item.getItemMeta();
        meta.setItemModel(model);
        meta.displayName(Component.text("Wither Katana", TextColor.color(0x2F3A40))
                .decoration(TextDecoration.ITALIC, false).decoration(TextDecoration.BOLD, true));
        TextColor soul = TextColor.color(0x4FC3E8);
        List<Component> lore = new ArrayList<>();
        lore.add(Component.text("Forged from a Wither skull, lit by soul fire.", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, true));
        lore.add(Component.empty());
        lore.add(line("Damage: " + trim(attackDamage) + "   Speed: " + trim(attackSpeed), NamedTextColor.GRAY));
        if (extraHealth != 0) lore.add(line("+" + trim(extraHealth / 2.0) + " hearts while held", NamedTextColor.GRAY));
        if (moveSpeedPercent != 0) lore.add(line("+" + trim(moveSpeedPercent) + "% movement speed", NamedTextColor.GRAY));
        String hold = holdText();
        if (!hold.isEmpty()) lore.add(line("While held: " + hold, NamedTextColor.GRAY));
        String hit = hitText();
        if (!hit.isEmpty()) { lore.add(Component.empty()); lore.add(Component.text("Soul Edge", soul).decoration(TextDecoration.ITALIC, false).decoration(TextDecoration.BOLD, true)); lore.add(line(hit, NamedTextColor.GRAY)); }
        if (comboEnabled) {
            lore.add(Component.empty());
            lore.add(Component.text("Soul Relentless", soul).decoration(TextDecoration.ITALIC, false).decoration(TextDecoration.BOLD, true));
            lore.add(line("After " + comboHits + " hits in a row, every hit is a critical.", NamedTextColor.GRAY));
        }
        if (shroudEnabled) {
            lore.add(Component.empty());
            lore.add(Component.text("Phantom Shroud (" + (shroudNeedsSneak ? "sneak + " : "") + "right-click)", soul).decoration(TextDecoration.ITALIC, false).decoration(TextDecoration.BOLD, true));
            lore.add(line("Vanish. Your next hit inflicts Wither & Slowness.", NamedTextColor.GRAY));
            lore.add(line("Cooldown: " + trim(shroudCdMs / 1000.0) + "s", NamedTextColor.DARK_GRAY));
        }
        if (flameEnabled) {
            lore.add(Component.empty());
            lore.add(Component.text("Soul Flame (right-click)", soul).decoration(TextDecoration.ITALIC, false).decoration(TextDecoration.BOLD, true));
            lore.add(line("A blue flame wave burns everything ahead.", NamedTextColor.GRAY));
            lore.add(line("Cooldown: " + trim(flameCooldownMs / 1000.0) + "s", NamedTextColor.DARK_GRAY));
        }
        meta.lore(lore);
        meta.addEnchant(Enchantment.SHARPNESS, 5, true);
        meta.addEnchant(Enchantment.UNBREAKING, 3, true);
        meta.addEnchant(Enchantment.MENDING, 1, true);
        meta.addEnchant(Enchantment.SWEEPING_EDGE, 3, true);
        meta.addEnchant(Enchantment.LOOTING, 3, true);
        // giving explicit attribute modifiers replaces the sword defaults, so damage and speed are both set here
        meta.addAttributeModifier(Attribute.ATTACK_DAMAGE, new AttributeModifier(NamespacedKey.minecraft("base_attack_damage"), attackDamage - 1.0, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND));
        meta.addAttributeModifier(Attribute.ATTACK_SPEED, new AttributeModifier(NamespacedKey.minecraft("base_attack_speed"), attackSpeed - 4.0, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND));
        if (extraHealth != 0) meta.addAttributeModifier(Attribute.MAX_HEALTH, new AttributeModifier(new NamespacedKey(plugin, "katana_health"), extraHealth, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND));
        if (moveSpeedPercent != 0) meta.addAttributeModifier(Attribute.MOVEMENT_SPEED, new AttributeModifier(new NamespacedKey(plugin, "katana_move"), moveSpeedPercent / 100.0, AttributeModifier.Operation.ADD_SCALAR, EquipmentSlotGroup.MAINHAND));
        item.setItemMeta(meta);
        return item;
    }

    private static Component line(String s, NamedTextColor c) { return Component.text(s, c).decoration(TextDecoration.ITALIC, false); }
    private static String trim(double d) { return d == Math.floor(d) ? String.valueOf((long) d) : String.format(java.util.Locale.ROOT, "%.1f", d); }
    private static String roman(int lvl) { return switch (lvl) { case 0 -> "I"; case 1 -> "II"; case 2 -> "III"; case 3 -> "IV"; default -> String.valueOf(lvl + 1); }; }

    private String holdText() {
        List<String> l = new ArrayList<>();
        if (holdSpeed >= 0) l.add("Speed " + roman(holdSpeed));
        if (holdStrength >= 0) l.add("Strength " + roman(holdStrength));
        if (holdRegen >= 0) l.add("Regeneration " + roman(holdRegen));
        if (holdResistance >= 0) l.add("Resistance " + roman(holdResistance));
        if (holdJump >= 0) l.add("Jump Boost " + roman(holdJump));
        if (holdFireRes) l.add("Fire Resistance");
        if (holdNightVision) l.add("Night Vision");
        return String.join(", ", l);
    }

    private String hitText() {
        List<String> l = new ArrayList<>();
        if (igniteTicks > 0) l.add("sets targets on fire");
        if (witherTicks > 0) l.add("Wither " + roman(witherAmp));
        if (slowTicks > 0) l.add("Slowness " + roman(slowAmp));
        if (lifesteal > 0) l.add("heals you for " + trim(lifesteal * 100) + "% of damage");
        if (bonusDamage > 0) l.add("+" + trim(bonusDamage) + " bonus damage");
        return l.isEmpty() ? "" : "Hits: " + String.join(", ", l);
    }

    // ---------------- live effects ----------------
    private void tick() {
        long nowT = System.currentTimeMillis();
        for (UUID id : new ArrayList<>(shroudUntil.keySet())) {
            Player sp = Bukkit.getPlayer(id); Long u = shroudUntil.get(id);
            if (sp == null) { shroudUntil.remove(id); continue; }
            if (u != null && nowT >= u) reveal(sp);
        }
        if (!enabled) return;
        tickCounter++;
        if (tickCounter % 2 == 0) for (Player sp : Bukkit.getOnlinePlayers()) if (shrouded(sp)) witherFx(sp.getLocation().add(0, 1.0, 0), 5, 0.5);
        if (tickCounter % 5 == 0 && shroudEnabled) for (Player sp : Bukkit.getOnlinePlayers()) {
            if (!isKatana(sp.getInventory().getItemInMainHand())) continue;
            Long cu = shroudCd.get(sp.getUniqueId());
            if (shrouded(sp)) sp.sendActionBar(Component.text("Phantom Shroud: " + Math.max(0, (shroudUntil.get(sp.getUniqueId()) - nowT + 999) / 1000) + "s", TextColor.color(0x4FC3E8)));
            else if (cu != null && nowT < cu) sp.sendActionBar(Component.text("Phantom Shroud recharging: " + ((cu - nowT + 999) / 1000) + "s", NamedTextColor.GRAY));
        }
        boolean refresh = tickCounter % 10 == 0;   // every 20 ticks
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!isKatana(p.getInventory().getItemInMainHand())) continue;
            if (refresh) {
                give(p, PotionEffectType.SPEED, holdSpeed);
                give(p, PotionEffectType.STRENGTH, holdStrength);
                give(p, PotionEffectType.REGENERATION, holdRegen);
                give(p, PotionEffectType.RESISTANCE, holdResistance);
                give(p, PotionEffectType.JUMP_BOOST, holdJump);
                if (holdFireRes) p.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, 80, 0, true, false, true));
                if (holdNightVision) p.addPotionEffect(new PotionEffect(PotionEffectType.NIGHT_VISION, 260, 0, true, false, false));
            }
            if (trail && tickCounter % 2 == 0) {
                Location l = p.getLocation().add(p.getLocation().getDirection().multiply(0.8)).add(0, 1.0, 0);
                p.getWorld().spawnParticle(Particle.SOUL_FIRE_FLAME, l, 1, 0.25, 0.3, 0.25, 0.005);
            }
        }
    }

    private void give(Player p, PotionEffectType t, int level) {
        if (level >= 0) p.addPotionEffect(new PotionEffect(t, 80, level, true, false, true));
    }

    // ---------------- on hit ----------------
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        if (e.getEntity() instanceof Player victim) {   // being hit by a player breaks the wielder's combo
            Player at = null;
            if (e.getDamager() instanceof Player a) at = a;
            else if (e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player a) at = a;
            if (at != null && !at.equals(victim)) combos.remove(victim.getUniqueId());
        }
        if (!enabled || !(e.getDamager() instanceof Player p)) return;
        if (e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        if (!(e.getEntity() instanceof LivingEntity target)) return;
        if (!isKatana(p.getInventory().getItemInMainHand())) return;
        if (comboEnabled) {
            long now = System.currentTimeMillis();
            Combo cb = combos.computeIfAbsent(p.getUniqueId(), k -> new Combo());
            boolean fresh = cb.target == null || !cb.target.equals(target.getUniqueId()) || now - cb.last > comboWindowMs;
            if (fresh) { cb.target = target.getUniqueId(); cb.hits = 0; }
            cb.last = now;
            if (target.isOnGround()) cb.hits++;
            if (cb.hits > comboHits && p.getFallDistance() <= 0.0f) {
                e.setDamage(e.getDamage() * critMultiplier);
                Location cl = target.getLocation().add(0, target.getHeight() * 0.6, 0);
                target.getWorld().spawnParticle(Particle.CRIT, cl, 18, 0.3, 0.3, 0.3, 0.3);
                target.getWorld().spawnParticle(Particle.SOUL_FIRE_FLAME, cl, 8, 0.2, 0.3, 0.2, 0.03);
                target.getWorld().playSound(cl, Sound.ENTITY_PLAYER_ATTACK_CRIT, 1.0f, 1.0f);
            }
        }
        if (bonusDamage > 0) e.setDamage(e.getDamage() + bonusDamage);
        if (igniteTicks > 0) target.setFireTicks(Math.max(target.getFireTicks(), igniteTicks));
        if (witherTicks > 0) target.addPotionEffect(new PotionEffect(PotionEffectType.WITHER, witherTicks, witherAmp, false, true, true));
        if (slowTicks > 0) target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, slowTicks, slowAmp, false, true, true));
        if (lifesteal > 0) {
            double max = p.getAttribute(Attribute.MAX_HEALTH) != null ? p.getAttribute(Attribute.MAX_HEALTH).getValue() : 20.0;
            p.setHealth(Math.min(max, p.getHealth() + e.getFinalDamage() * lifesteal));
        }
        Location l = target.getLocation().add(0, target.getHeight() / 2, 0);
        target.getWorld().spawnParticle(Particle.SOUL_FIRE_FLAME, l, 12, 0.3, 0.4, 0.3, 0.03);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHitMonitor(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player p) || e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        if (!(e.getEntity() instanceof LivingEntity target) || !shrouded(p)) return;
        if (!isKatana(p.getInventory().getItemInMainHand()) || e.getFinalDamage() <= 0.0) return;
        if (shW > 0) target.addPotionEffect(new PotionEffect(PotionEffectType.WITHER, shW, shWAmp));
        if (shS > 0) target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, shS, shSAmp));
        Location l = target.getLocation().add(0, target.getHeight() * 0.6, 0);
        witherFx(l, 22, 0.4);
        target.getWorld().playSound(l, Sound.ENTITY_WITHER_HURT, 0.8f, 1.3f);
        if (shroudBreaksOnHit) reveal(p);
    }

    @EventHandler public void onStat(PlayerStatisticIncrementEvent e) { if (e.getStatistic() == Statistic.JUMP) combos.remove(e.getPlayer().getUniqueId()); }
    @EventHandler public void onQuit(PlayerQuitEvent e) { reveal(e.getPlayer()); combos.remove(e.getPlayer().getUniqueId()); shroudCd.remove(e.getPlayer().getUniqueId()); }
    @EventHandler public void onDeath(PlayerDeathEvent e) { reveal(e.getEntity()); combos.remove(e.getEntity().getUniqueId()); }
    @EventHandler public void onJoin(PlayerJoinEvent e) {
        for (UUID id : shroudUntil.keySet()) { Player sh = Bukkit.getPlayer(id); if (sh != null && !sh.equals(e.getPlayer())) e.getPlayer().hidePlayer(plugin, sh); }
    }

    // ---------------- Soul Flame ----------------
    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent e) {
        if (!enabled || e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        if (!isKatana(p.getInventory().getItemInMainHand())) return;
        boolean wantShroud = shroudEnabled && (!flameEnabled || !shroudNeedsSneak || p.isSneaking());
        if (!wantShroud && !flameEnabled) return;
        e.setUseInteractedBlock(Event.Result.DENY);
        long now = System.currentTimeMillis();
        if (wantShroud) {
            Long cu = shroudCd.get(p.getUniqueId());
            if (cu != null && now < cu) { p.sendActionBar(Component.text("Phantom Shroud recharging: " + ((cu - now + 999) / 1000) + "s", NamedTextColor.GRAY)); return; }
            if (shrouded(p)) return;
            shroudCd.put(p.getUniqueId(), now + shroudMs + shroudCdMs);
            shroudUntil.put(p.getUniqueId(), now + shroudMs);
            for (Player o : Bukkit.getOnlinePlayers()) if (!o.equals(p)) o.hidePlayer(plugin, p);
            Location sl = p.getLocation().add(0, 1, 0);
            witherFx(sl, 30, 0.6);
            p.getWorld().spawnParticle(Particle.LARGE_SMOKE, sl, 30, 0.4, 0.7, 0.4, 0.05);
            p.getWorld().playSound(sl, Sound.ENTITY_WITHER_SHOOT, 0.7f, 1.6f);
            p.sendActionBar(Component.text("Phantom Shroud active", TextColor.color(0x4FC3E8)));
            return;
        }
        Long until = flameReady.get(p.getUniqueId());
        if (until != null && now < until) {
            p.sendActionBar(Component.text("Soul Flame recharging: " + ((until - now + 999) / 1000) + "s", NamedTextColor.GRAY));
            return;
        }
        flameReady.put(p.getUniqueId(), now + flameCooldownMs);
        Location eye = p.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        p.getWorld().playSound(eye, Sound.ITEM_FIRECHARGE_USE, 1.0f, 0.6f);
        p.getWorld().playSound(eye, Sound.ENTITY_BLAZE_SHOOT, 0.6f, 0.5f);
        // wave of blue flame, drawn in steps so it visibly travels
        final int steps = (int) Math.ceil(flameRange * 2);
        final java.util.Set<UUID> hit = new java.util.HashSet<>();
        for (int i = 1; i <= steps; i++) {
            final int step = i;
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                Location c = eye.clone().add(dir.clone().multiply(step * 0.5));
                double w = Math.min(flameWidth, 0.4 + step * 0.06);
                c.getWorld().spawnParticle(Particle.SOUL_FIRE_FLAME, c, 10, w * 0.4, w * 0.4, w * 0.4, 0.02);
                c.getWorld().spawnParticle(Particle.DUST, c, 5, w * 0.4, w * 0.4, w * 0.4, 0.0, new Particle.DustOptions(Color.fromRGB(80, 190, 240), 1.6f));
                for (LivingEntity t : c.getWorld().getNearbyLivingEntities(c, w, w, w)) {
                    if (t.equals(p) || !hit.add(t.getUniqueId())) continue;
                    t.damage(flameDamage, p);
                    if (flameIgniteTicks > 0) t.setFireTicks(Math.max(t.getFireTicks(), flameIgniteTicks));
                    if (flameKnockback > 0) t.setVelocity(t.getVelocity().add(dir.clone().multiply(flameKnockback).setY(0.2)));
                }
            }, step / 2);
        }
    }

    // ---------------- /witherkatana [give] [player] ----------------
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("recipe")) { showRecipe(sender); return true; }
        if (!sender.hasPermission("frozenfreeze.witherkatana")) { sender.sendMessage(Component.text("No permission.", NamedTextColor.RED)); return true; }
        int i = (args.length > 0 && args[0].equalsIgnoreCase("give")) ? 1 : 0;
        Player target = null;
        if (args.length > i) target = Bukkit.getPlayerExact(args[i]);
        else if (sender instanceof Player sp) target = sp;
        if (target == null) { sender.sendMessage(Component.text("Usage: /witherkatana [give] [player] | /witherkatana recipe", NamedTextColor.RED)); return true; }
        target.getInventory().addItem(create());
        sender.sendMessage(Component.text("Gave a Wither Katana to " + target.getName() + ".", NamedTextColor.AQUA));
        return true;
    }
}

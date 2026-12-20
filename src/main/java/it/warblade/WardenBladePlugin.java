package it.warblade;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class WardenBladePlugin extends JavaPlugin implements Listener {

    private NamespacedKey swordKey;
    private final Map<UUID, Combo> combos = new HashMap<>();
    /** Evita che il danno critico (che e' a sua volta un evento di danno) riattivi la combo. */
    private boolean applyingCritical = false;

    private static final class Combo {
        int count;
        long lastHit;
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        swordKey = new NamespacedKey(this, "warden_blade");
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("WardenBlade attivo!");
    }

    // ------------------------------------------------------------------
    // Item
    // ------------------------------------------------------------------

    private ItemStack createSword() {
        ItemStack item = new ItemStack(Material.NETHERITE_SWORD);
        ItemMeta meta = item.getItemMeta();

        meta.displayName(Component.text("Spada del Warden", NamedTextColor.DARK_AQUA, TextDecoration.BOLD)
                .decoration(TextDecoration.ITALIC, false));

        meta.lore(List.of(
                Component.empty(),
                Component.text("Attacco Speciale", NamedTextColor.AQUA)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("Combo di 5 colpi: Attacco Critico con", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("Shockwave del Warden (-4 cuori, ignora armatura)", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false)
        ));

        meta.addEnchant(Enchantment.BREACH, 2, true);
        meta.addEnchant(Enchantment.SHARPNESS, 4, true);
        meta.addEnchant(Enchantment.UNBREAKING, 3, true);
        meta.addEnchant(Enchantment.MENDING, 1, true);

        meta.getPersistentDataContainer().set(swordKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private boolean isSword(ItemStack item) {
        if (item == null || item.getType() == Material.AIR || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer().has(swordKey, PersistentDataType.BYTE);
    }

    // ------------------------------------------------------------------
    // Comando
    // ------------------------------------------------------------------

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        Player target;
        if (args.length >= 1) {
            target = Bukkit.getPlayerExact(args[0]);
            if (target == null) {
                sender.sendMessage(Component.text("Giocatore non trovato.", NamedTextColor.RED));
                return true;
            }
        } else if (sender instanceof Player p) {
            target = p;
        } else {
            sender.sendMessage(Component.text("Uso: /wardenblade <giocatore>", NamedTextColor.RED));
            return true;
        }

        target.getInventory().addItem(createSword()).values()
                .forEach(left -> target.getWorld().dropItemNaturally(target.getLocation(), left));
        sender.sendMessage(Component.text("Spada del Warden data a " + target.getName() + ".", NamedTextColor.GREEN));
        return true;
    }

    // ------------------------------------------------------------------
    // Combo
    // ------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        if (applyingCritical) return;
        if (e.getCause() != DamageCause.ENTITY_ATTACK) return;
        if (!(e.getDamager() instanceof Player attacker)) return;
        if (!(e.getEntity() instanceof LivingEntity victim)) return;
        if (victim instanceof ArmorStand) return;
        if (!isSword(attacker.getInventory().getItemInMainHand())) return;

        int needed = getConfig().getInt("combo-hits", 5);
        long timeoutMs = (long) (getConfig().getDouble("combo-timeout-seconds", 3.0) * 1000);
        long now = System.currentTimeMillis();

        Combo combo = combos.computeIfAbsent(attacker.getUniqueId(), k -> new Combo());
        if (now - combo.lastHit > timeoutMs) combo.count = 0;
        combo.lastHit = now;
        combo.count++;

        if (combo.count < needed) {
            attacker.sendActionBar(Component.text("Combo: " + combo.count + "/" + needed, NamedTextColor.AQUA));
            return;
        }

        // 5° colpo: sostituiamo il colpo normale con l'attacco critico
        combo.count = 0;
        e.setCancelled(true);
        criticalStrike(attacker, victim);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        combos.remove(e.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------------------
    // Attacco critico + Shockwave
    // ------------------------------------------------------------------

    private void criticalStrike(Player attacker, LivingEntity victim) {
        double damage = getConfig().getDouble("critical-damage", 8.0);

        // MAGIC ignora l'armatura; la causa e' l'attaccante, cosi' il kill gli viene accreditato
        DamageSource source = DamageSource.builder(DamageType.MAGIC)
                .withCausingEntity(attacker)
                .withDirectEntity(attacker)
                .build();

        applyingCritical = true;
        try {
            victim.setNoDamageTicks(0); // bypassa i frame di invulnerabilita'
            victim.damage(damage, source);
        } finally {
            applyingCritical = false;
        }

        shockwave(attacker, victim);
        attacker.sendActionBar(Component.text("SHOCKWAVE!", NamedTextColor.DARK_AQUA, TextDecoration.BOLD));
    }

    private void shockwave(Player attacker, LivingEntity victim) {
        double radius = getConfig().getDouble("shockwave-radius", 7.0);
        double strength = getConfig().getDouble("shockwave-strength", 1.8);
        double lift = getConfig().getDouble("shockwave-lift", 0.6);

        World world = victim.getWorld();
        Location center = victim.getLocation().add(0, victim.getHeight() / 2.0, 0);

        // Effetti
        world.spawnParticle(Particle.SONIC_BOOM, center, 1, 0, 0, 0, 0);
        world.playSound(center, Sound.ENTITY_WARDEN_SONIC_BOOM, SoundCategory.PLAYERS, 1.5f, 1.0f);
        spawnRing(center, radius);

        // Knockback
        for (Entity ent : world.getNearbyEntities(center, radius, radius, radius)) {
            if (ent.equals(attacker) || ent.equals(victim)) continue; // attaccante e vittima esclusi
            if (!(ent instanceof LivingEntity living) || living instanceof ArmorStand) continue;
            if (living instanceof Player p && p.getGameMode() == GameMode.SPECTATOR) continue;

            double dist = living.getLocation().distance(center);
            if (dist > radius) continue;

            Vector dir = living.getLocation().toVector().subtract(center.toVector());
            dir.setY(0);
            if (dir.lengthSquared() < 0.0001) {
                double a = Math.random() * Math.PI * 2;
                dir = new Vector(Math.cos(a), 0, Math.sin(a));
            }
            dir.normalize();

            double falloff = 1.0 - (dist / radius) * 0.5; // piu' vicino = piu' spinta
            Vector velocity = dir.multiply(strength * falloff).setY(lift);
            living.setVelocity(velocity);
        }
    }

    /** Anello di particelle che si espande fino al raggio dello shockwave. */
    private void spawnRing(Location center, double radius) {
        Location base = center.clone();
        base.setY(base.getY() - 0.8);
        new BukkitRunnable() {
            double r = 1.0;

            @Override
            public void run() {
                if (r > radius) {
                    cancel();
                    return;
                }
                int points = (int) Math.max(16, r * 12);
                for (int i = 0; i < points; i++) {
                    double angle = 2 * Math.PI * i / points;
                    Location loc = base.clone().add(Math.cos(angle) * r, 0, Math.sin(angle) * r);
                    base.getWorld().spawnParticle(Particle.SCULK_SOUL, loc, 1, 0, 0, 0, 0);
                }
                r += 1.0;
            }
        }.runTaskTimer(this, 0L, 1L);
    }
}

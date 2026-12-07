package com.violet.discord;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.potion.PotionEffectType;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Per-player PvP toggle. Damage between two players only happens if BOTH have PvP on
 * (or the world is listed in pvp.always-on-worlds). Toggles and kills are written to pvp.log.
 */
public final class PvpManager implements Listener, CommandExecutor, TabCompleter {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<PotionEffectType> HARMFUL = Set.of(
            PotionEffectType.POISON, PotionEffectType.INSTANT_DAMAGE, PotionEffectType.WITHER, PotionEffectType.SLOWNESS,
            PotionEffectType.WEAKNESS, PotionEffectType.BLINDNESS, PotionEffectType.NAUSEA, PotionEffectType.HUNGER,
            PotionEffectType.MINING_FATIGUE, PotionEffectType.LEVITATION);

    private final VioletDiscord plugin;
    private final File stateFile, logFile;
    private final YamlConfiguration yml;
    private final Map<UUID, Long> lastCombat = new HashMap<>();

    public PvpManager(VioletDiscord plugin) {
        this.plugin = plugin;
        plugin.getDataFolder().mkdirs();
        this.stateFile = new File(plugin.getDataFolder(), "pvp.yml");
        this.logFile = new File(plugin.getDataFolder(), "pvp.log");
        this.yml = YamlConfiguration.loadConfiguration(stateFile);
    }

    // ---------- state ----------
    public boolean enabled(UUID u) {
        return yml.getBoolean("state." + u, plugin.getConfig().getBoolean("pvp.default-enabled", false));
    }

    private void set(UUID u, boolean on) {
        yml.set("state." + u, on);
        try { yml.save(stateFile); } catch (IOException e) { plugin.getLogger().severe("Could not save pvp.yml: " + e.getMessage()); }
    }

    private boolean alwaysOn(Entity e) {
        return plugin.getConfig().getStringList("pvp.always-on-worlds").contains(e.getWorld().getName());
    }

    private boolean canFight(Player a, Player v) {
        return alwaysOn(v) || (enabled(a.getUniqueId()) && enabled(v.getUniqueId()));
    }

    private long combatLeft(UUID u) {
        long lock = plugin.getConfig().getLong("pvp.combat-lock-seconds", 15) * 1000L;
        long left = lastCombat.getOrDefault(u, 0L) + lock - System.currentTimeMillis();
        return left > 0 ? left / 1000 + 1 : 0;
    }

    private void tell(CommandSender s, String m) { s.sendMessage(plugin.legacy("&d&lPvP &8» &7" + m)); }

    private synchronized void log(String line) {
        try {
            Files.writeString(logFile.toPath(), "[" + LocalDateTime.now().format(TS) + "] " + line + "\n",
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) { plugin.getLogger().warning("Could not write pvp.log: " + e.getMessage()); }
        plugin.sendText("pvp", "🗡️ " + line);
    }

    private static String st(boolean b) { return b ? "ON" : "OFF"; }

    // ---------- damage rules ----------
    private static Player attacker(Entity d) {
        if (d instanceof Player p) return p;
        if (d instanceof Projectile pr && pr.getShooter() instanceof Player p) return p;
        if (d instanceof AreaEffectCloud c && c.getSource() instanceof Player p) return p;
        if (d instanceof TNTPrimed t && t.getSource() instanceof Player p) return p;
        return null;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) return;
        Player att = attacker(e.getDamager());
        if (att == null || att.equals(victim)) return;
        if (!canFight(att, victim)) {
            e.setCancelled(true);
            att.sendActionBar(plugin.legacy(enabled(att.getUniqueId())
                    ? "&c" + victim.getName() + " has PvP off"
                    : "&cYour PvP is off - use /pvp on"));
            return;
        }
        long now = System.currentTimeMillis();
        lastCombat.put(att.getUniqueId(), now);
        lastCombat.put(victim.getUniqueId(), now);
        if (plugin.getConfig().getBoolean("pvp.log-hits", false))
            log("HIT " + att.getName() + " -> " + victim.getName() + " dmg=" + String.format("%.1f", e.getFinalDamage()));
    }

    @EventHandler(ignoreCancelled = true)
    public void onPotion(PotionSplashEvent e) {
        if (!(e.getEntity().getShooter() instanceof Player att)) return;
        if (e.getPotion().getEffects().stream().noneMatch(ef -> HARMFUL.contains(ef.getType()))) return;
        for (LivingEntity le : e.getAffectedEntities())
            if (le instanceof Player v && !v.equals(att) && !canFight(att, v)) e.setIntensity(le, 0);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent e) {
        Player v = e.getEntity(), k = v.getKiller();
        lastCombat.remove(v.getUniqueId());
        if (k == null || k.equals(v)) return;
        lastCombat.remove(k.getUniqueId());
        var l = v.getLocation();
        log("KILL " + k.getName() + " (PvP " + st(enabled(k.getUniqueId())) + ") killed " + v.getName() + " (PvP "
                + st(enabled(v.getUniqueId())) + ")" + (alwaysOn(v) ? " [always-on world]" : "") + " at "
                + l.getWorld().getName() + " " + l.getBlockX() + "," + l.getBlockY() + "," + l.getBlockZ());
    }

    // ---------- /pvp ----------
    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        String sub = a.length == 0 ? "status" : a[0].toLowerCase(Locale.ROOT);

        if (sub.equals("log")) {
            if (!s.hasPermission("violetdiscord.pvp.admin")) { tell(s, "&cYou are not allowed to do that."); return true; }
            if (a.length < 2) { tell(s, "Usage: /pvp log <player> [lines]"); return true; }
            int n = 10;
            if (a.length > 2) try { n = Math.min(30, Math.max(1, Integer.parseInt(a[2]))); } catch (NumberFormatException ignored) {}
            List<String> hits = new ArrayList<>();
            try {
                for (String line : Files.readAllLines(logFile.toPath(), StandardCharsets.UTF_8))
                    if (line.toLowerCase(Locale.ROOT).contains(a[1].toLowerCase(Locale.ROOT))) hits.add(line);
            } catch (IOException e) { tell(s, "No PvP log yet."); return true; }
            if (hits.isEmpty()) { tell(s, "No log lines for " + a[1] + "."); return true; }
            for (String line : hits.subList(Math.max(0, hits.size() - n), hits.size())) s.sendMessage(line);
            return true;
        }

        if (sub.equals("status") && a.length > 1) {
            OfflinePlayer t = Bukkit.getOfflinePlayerIfCached(a[1]);
            if (t == null) { tell(s, "&cUnknown player."); return true; }
            tell(s, "&f" + t.getName() + "&7 PvP is " + (enabled(t.getUniqueId()) ? "&aON" : "&cOFF"));
            return true;
        }

        if (!(s instanceof Player p)) { s.sendMessage(plugin.legacy(plugin.msg("players-only"))); return true; }
        UUID u = p.getUniqueId();
        switch (sub) {
            case "on", "off" -> {
                boolean on = sub.equals("on");
                if (enabled(u) == on) { tell(p, "Your PvP is already " + st(on) + "."); return true; }
                if (!on && combatLeft(u) > 0) {
                    tell(p, "&cYou are in combat! You can turn PvP off in &f" + combatLeft(u) + "s&c.");
                    return true;
                }
                set(u, on);
                log("TOGGLE " + p.getName() + " PvP " + st(on));
                tell(p, "Your PvP is now " + (on ? "&aON&7 - you can fight and be attacked by players who also have PvP on." : "&cOFF&7 - nobody can hurt you and you cannot hurt players."));
            }
            default -> tell(p, "Your PvP is " + (enabled(u) ? "&aON" : "&cOFF") + "&7.  /pvp on | off | status [player]");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        if (a.length != 1) return List.of();
        List<String> subs = new ArrayList<>(List.of("on", "off", "status"));
        if (s.hasPermission("violetdiscord.pvp.admin")) subs.add("log");
        subs.removeIf(x -> !x.startsWith(a[0].toLowerCase(Locale.ROOT)));
        return subs;
    }
}

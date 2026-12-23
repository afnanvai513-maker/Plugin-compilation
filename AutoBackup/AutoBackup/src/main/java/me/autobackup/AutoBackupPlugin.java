package me.autobackup;

import org.bukkit.command.*;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import java.nio.file.*;
import java.util.*;

public final class AutoBackupPlugin extends JavaPlugin implements Listener {
    private BackupManager backups;
    private RestoreManager restores;
    private AreaRestore areas;

    @Override public void onLoad() {
        // runs before worlds are loaded, so region files are not open yet
        saveDefaultConfig();
        restores = new RestoreManager(this);
        restores.applyPending();
    }

    @Override public void onEnable() {
        backups = new BackupManager(this);
        if (getServer().getPluginManager().getPlugin("WorldEdit") != null) areas = new AreaRestore(this);
        getServer().getPluginManager().registerEvents(this, this);
        long ticks = Math.max(1, getConfig().getLong("interval-minutes", 60)) * 60 * 20;
        getServer().getScheduler().runTaskTimer(this, () -> backups.start(false), ticks, ticks);
    }

    @Override public void onDisable() {
        if (backups != null) backups.shutdown();
    }

    @EventHandler public void onJoin(PlayerJoinEvent e) { backups.markActivity(); }

    public Path backupDir() {
        return Path.of(getConfig().getString("backup-folder", "backups")).toAbsolutePath().normalize();
    }

    @Override public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (a.length == 0) return false;
        try {
            switch (a[0].toLowerCase()) {
                case "now" -> s.sendMessage(backups.start(true) ? "Backup started." : "Backup not started (already running or error, see console).");
                case "list" -> backups.list().forEach(p -> s.sendMessage(p.getFileName().toString()));
                case "pos1", "pos2", "area", "undo" -> {
                    if (areas == null) s.sendMessage("WorldEdit is not installed.");
                    else if (!(s instanceof org.bukkit.entity.Player p)) s.sendMessage("Players only.");
                    else if (a[0].equalsIgnoreCase("pos1")) areas.select(p, 0);
                    else if (a[0].equalsIgnoreCase("pos2")) areas.select(p, 1);
                    else if (a[0].equalsIgnoreCase("undo")) { areas.undo(); s.sendMessage("Undone."); }
                    else if (a.length == 2) areas.restore(p, a[1]);
                    else return false;
                }
                case "cancel" -> { restores.cancel(); s.sendMessage("Pending restore cancelled."); }
                case "restore" -> {
                    if (a.length != 4 || !a[3].equals("confirm")) return false;
                    restores.schedule(a[1], a[2], null, null);
                    s.sendMessage("Restore scheduled. Run /stop, then start the server.");
                }
                case "region" -> {
                    if (a.length != 6 || !a[5].equals("confirm")) return false;
                    restores.schedule(a[1], a[2], Integer.parseInt(a[3]), Integer.parseInt(a[4]));
                    s.sendMessage("Region restore scheduled (512x512 blocks). Run /stop, then start the server.");
                }
                default -> { return false; }
            }
        } catch (Exception ex) {
            s.sendMessage("Error: " + ex.getMessage());
        }
        return true;
    }
}

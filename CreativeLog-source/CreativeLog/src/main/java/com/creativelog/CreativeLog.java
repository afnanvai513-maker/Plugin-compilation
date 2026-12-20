package com.creativelog;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Path;
import java.util.List;

public class CreativeLog extends JavaPlugin {

    private LogManager lm;
    private long lastNotify = 0;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        lm = new LogManager(this);

        Bukkit.getPluginManager().registerEvents(new Listeners(this, lm), this);
        ClogCommand cmd = new ClogCommand(this, lm);
        getCommand("clog").setExecutor(cmd);
        getCommand("clog").setTabCompleter(cmd);

        Bukkit.getScheduler().runTaskTimerAsynchronously(this, lm::flushFiles, 20L, 20L);
        Bukkit.getScheduler().runTaskTimerAsynchronously(this, lm::flushDiscord, 40L, 40L);
        // 1 minute por prothom check, tarpor proti ghontay
        Bukkit.getScheduler().runTaskTimerAsynchronously(this, this::checkOld, 1200L, 72000L);
    }

    @Override
    public void onDisable() {
        Bukkit.getScheduler().cancelTasks(this);
        lm.shutdown();
    }

    /** Purano log ache kina dekhe, thakle admin ke jani (delete kore na). */
    private void checkOld() {
        int days = getConfig().getInt("retention-days", 30);
        List<Path> old = lm.oldFiles(days);
        lm.oldCount = old.size();
        if (old.isEmpty()) return;
        long now = System.currentTimeMillis();
        if (now - lastNotify < 24L * 3600_000L) return;
        lastNotify = now;
        String text = old.size() + " ta log file " + days + " diner cheye purano. Delete korte chaile: /clog purge " + days
                + " (tarpor /clog confirm diye onumoti dite hobe)";
        getLogger().warning(text);
        lm.discordNotice(text);
        Bukkit.getScheduler().runTask(this, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.hasPermission("creativelog.admin")) {
                    p.sendMessage(Component.text("[CreativeLog] " + text, NamedTextColor.YELLOW));
                }
            }
        });
    }
}

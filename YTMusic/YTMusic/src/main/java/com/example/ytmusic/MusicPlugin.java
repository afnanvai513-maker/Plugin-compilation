package com.example.ytmusic;

import org.bukkit.command.PluginCommand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class MusicPlugin extends JavaPlugin implements Listener {
    private YouTubeClient youtube;
    private SessionManager sessions;
    private WebServer web;
    private MusicCommand command;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        youtube = new YouTubeClient(
                getConfig().getString("youtube-api-key", ""),
                getConfig().getBoolean("search.music-category-only", true),
                getConfig().getLong("search.cache-minutes", 15) * 60_000L);
        if (!youtube.hasKey()) {
            getLogger().warning("youtube-api-key set kora nai (config.yml). /music search kaj korbe na.");
        }

        sessions = new SessionManager(this);
        web = new WebServer(this, sessions);
        sessions.setWeb(web);

        try {
            web.start();
        } catch (Exception e) {
            getLogger().severe("Web server start hoy nai (port busy?): " + e.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        command = new MusicCommand(this);
        PluginCommand pc = getCommand("music");
        if (pc != null) {
            pc.setExecutor(command);
            pc.setTabCompleter(command);
        }
        getServer().getMessenger().registerOutgoingPluginChannel(this, MusicCommand.CHANNEL);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(command.gui(), this);
    }

    @Override
    public void onDisable() {
        if (web != null) web.stop();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        if (!getConfig().getBoolean("join-hint", true) || command == null) return;
        var p = e.getPlayer();
        getServer().getScheduler().runTaskLater(this, () -> {
            if (p.isOnline()) command.joinHint(p);
        }, 60L);
    }

    /** Client mod channel register korle sathe sathe URL pathai. */
    @EventHandler
    public void onRegister(PlayerRegisterChannelEvent e) {
        if (!MusicCommand.CHANNEL.equals(e.getChannel()) || command == null) return;
        var p = e.getPlayer();
        getServer().getScheduler().runTaskLater(this, () -> {
            if (p.isOnline()) command.sendToMod(p);
        }, 20L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        sessions.onQuit(e.getPlayer().getUniqueId());
        if (command != null) command.forget(e.getPlayer().getUniqueId());
    }

    public YouTubeClient youtube() {
        return youtube;
    }

    public SessionManager sessions() {
        return sessions;
    }

    public WebServer web() {
        return web;
    }
}

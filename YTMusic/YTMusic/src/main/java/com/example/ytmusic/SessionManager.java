package com.example.ytmusic;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Shob session, listener, ar web token ekhane thake.
 * Public method gulo synchronized: main thread ar web thread dutoi use kore.
 */
public final class SessionManager {
    private final MusicPlugin plugin;
    private WebServer web;

    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Map<UUID, UUID> listeningTo = new HashMap<>(); // listener -> host
    private final Map<String, UUID> tokenToPlayer = new HashMap<>();
    private final Map<UUID, String> playerToToken = new HashMap<>();
    private final SecureRandom random = new SecureRandom();

    private final File tokenFile;

    public SessionManager(MusicPlugin plugin) {
        this.plugin = plugin;
        this.tokenFile = new File(plugin.getDataFolder(), "tokens.yml");
        loadTokens();
    }

    private void loadTokens() {
        if (!tokenFile.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(tokenFile);
        for (String k : y.getKeys(false)) {
            try {
                UUID id = UUID.fromString(k);
                String t = y.getString(k);
                if (t != null && !t.isBlank()) {
                    playerToToken.put(id, t);
                    tokenToPlayer.put(t, id);
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private void saveTokens() {
        YamlConfiguration y = new YamlConfiguration();
        playerToToken.forEach((id, t) -> y.set(id.toString(), t));
        try {
            plugin.getDataFolder().mkdirs();
            y.save(tokenFile);
        } catch (IOException e) {
            plugin.getLogger().warning("tokens.yml save hoy nai: " + e.getMessage());
        }
    }

    void setWeb(WebServer web) {
        this.web = web;
    }

    // ---------- tokens ----------

    public synchronized String token(UUID id) {
        String existing = playerToToken.get(id);
        if (existing != null) return existing;
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        String t = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        playerToToken.put(id, t);
        tokenToPlayer.put(t, id);
        saveTokens();
        return t;
    }

    public synchronized String regenerateToken(UUID id) {
        String old = playerToToken.remove(id);
        if (old != null) tokenToPlayer.remove(old);
        saveTokens();
        web.disconnect(id);
        return token(id);
    }

    public synchronized UUID playerForToken(String token) {
        return token == null ? null : tokenToPlayer.get(token);
    }

    // ---------- lookups ----------

    public synchronized Session ownSession(Player p) {
        return sessions.computeIfAbsent(p.getUniqueId(), k -> new Session(k, p.getName()));
    }

    public synchronized Session sessionOf(UUID owner) {
        return sessions.get(owner);
    }

    public synchronized UUID hostOf(UUID listener) {
        return listeningTo.get(listener);
    }

    public synchronized Session activeSession(UUID player) {
        UUID host = listeningTo.get(player);
        return sessions.get(host != null ? host : player);
    }

    public synchronized Collection<Session> allSessions() {
        return new ArrayList<>(sessions.values());
    }

    // ---------- playback ----------

    /** @return -1 queue full, 0 sathe sathe bajche, n = queue te n number position */
    public synchronized int enqueue(Session s, Track t, int maxSize) {
        if (s.queue.size() >= maxSize) return -1;
        s.queue.add(t);
        if (s.current == null) {
            playNext(s);
            return 0;
        }
        return s.queue.size();
    }

    public synchronized void playNext(Session s) {
        cancelTimer(s);
        boolean wasIdle = s.current == null;
        Track next = s.queue.poll();
        if (next == null) {
            boolean wasPlaying = s.current != null;
            s.clearCurrent();
            broadcast(s);
            if (wasPlaying) tellAll(s, Component.text("Queue finished.", NamedTextColor.GRAY));
            return;
        }
        s.start(next);
        scheduleEnd(s);
        broadcast(s);
        tellAll(s, Component.text("♪ Now playing: ", NamedTextColor.GREEN)
                .append(Component.text(next.title(), NamedTextColor.WHITE)));
        if (wasIdle) announce(s, next);
    }

    /** "SilentPixel is listening to X - HeatWaved, join him!" shobai ke dekhay (jodi owner er share.view permission thake). */
    private void announce(Session s, Track t) {
        if (!plugin.getConfig().getBoolean("share.announce", true)) return;
        Player owner = Bukkit.getPlayer(s.owner);
        if (owner == null || !owner.hasPermission("ytmusic.share.view")) return;
        boolean joinable = owner.hasPermission("ytmusic.share.listen");

        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.equals(owner) || !p.hasPermission("ytmusic.use")) continue;
            Component line = Component.text("♪ ", NamedTextColor.LIGHT_PURPLE)
                    .append(Component.text(s.ownerName, NamedTextColor.AQUA))
                    .append(Component.text(" is listening to ", NamedTextColor.GRAY))
                    .append(Component.text(t.title(), NamedTextColor.WHITE));
            if (joinable) {
                line = line
                        .append(Component.text(" - " + p.getName() + ", join him! ", NamedTextColor.GRAY))
                        .append(Component.text("[Join]", NamedTextColor.GREEN)
                                .clickEvent(ClickEvent.runCommand("/music join " + s.ownerName))
                                .hoverEvent(HoverEvent.showText(Component.text("Listen together"))));
            }
            p.sendMessage(line);
        }
    }

    /** Sathe sathe ei gaan ta bajao (current ta skip hoy, queue thik thake). */
    public synchronized void playNow(Session s, Track t) {
        s.queue.addFirst(t);
        playNext(s);
    }

    public synchronized boolean pause(Session s) {
        if (s.current == null || s.isPaused()) return false;
        s.pause();
        cancelTimer(s);
        broadcast(s);
        return true;
    }

    public synchronized boolean resume(Session s) {
        if (s.current == null || !s.isPaused()) return false;
        s.resume();
        scheduleEnd(s);
        broadcast(s);
        return true;
    }

    public synchronized boolean skip(Session s) {
        if (s.current == null) return false;
        playNext(s);
        return true;
    }

    public synchronized void stop(Session s) {
        s.queue.clear();
        cancelTimer(s);
        s.clearCurrent();
        broadcast(s);
    }

    private void scheduleEnd(Session s) {
        cancelTimer(s);
        long ticks = Math.max(20L, s.remainingMs() / 50L + 40L); // +2s buffer
        s.timer = Bukkit.getScheduler().runTaskLater(plugin, () -> playNext(s), ticks);
    }

    private void cancelTimer(Session s) {
        if (s.timer != null) {
            s.timer.cancel();
            s.timer = null;
        }
    }

    // ---------- sharing ----------

    public synchronized void join(Player listener, Session host) {
        leave(listener.getUniqueId());
        listeningTo.put(listener.getUniqueId(), host.owner);
        host.listeners.add(listener.getUniqueId());
        web.push(listener.getUniqueId(), stateJson(host));
    }

    public synchronized boolean leave(UUID listener) {
        UUID host = listeningTo.remove(listener);
        if (host == null) return false;
        Session hs = sessions.get(host);
        if (hs != null) hs.listeners.remove(listener);
        Session own = sessions.get(listener);
        web.push(listener, own != null ? stateJson(own) : idleJson());
        return true;
    }

    public synchronized void onQuit(UUID id) {
        leave(id);
        Session s = sessions.remove(id);
        if (s != null) {
            cancelTimer(s);
            for (UUID l : new ArrayList<>(s.listeners)) {
                listeningTo.remove(l);
                Session own = sessions.get(l);
                web.push(l, own != null ? stateJson(own) : idleJson());
                Player lp = Bukkit.getPlayer(l);
                if (lp != null) {
                    lp.sendMessage(Component.text(s.ownerName + " left, session ended.", NamedTextColor.YELLOW));
                }
            }
        }
        web.disconnect(id);
    }

    // ---------- state -> browser ----------

    public JsonObject idleJson() {
        JsonObject o = new JsonObject();
        o.add("videoId", JsonNull.INSTANCE);
        o.addProperty("playing", false);
        return o;
    }

    public synchronized JsonObject stateJson(Session s) {
        JsonObject o = idleJson();
        o.addProperty("host", s.ownerName);
        if (s.current != null) {
            o.addProperty("videoId", s.current.id());
            o.addProperty("title", s.current.title());
            o.addProperty("channel", s.current.channel());
            o.addProperty("positionMs", s.positionMs());
            o.addProperty("playing", !s.isPaused());
        }
        return o;
    }

    public synchronized JsonObject stateFor(UUID player) {
        Session s = activeSession(player);
        return s == null ? idleJson() : stateJson(s);
    }

    private void broadcast(Session s) {
        JsonObject json = stateJson(s);
        web.push(s.owner, json);
        for (UUID l : s.listeners) web.push(l, json);
    }

    private void tellAll(Session s, Component c) {
        Player owner = Bukkit.getPlayer(s.owner);
        if (owner != null) owner.sendMessage(c);
        for (UUID l : s.listeners) {
            Player lp = Bukkit.getPlayer(l);
            if (lp != null) lp.sendMessage(c);
        }
    }
}

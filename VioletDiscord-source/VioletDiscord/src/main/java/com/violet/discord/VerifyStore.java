package com.violet.discord;

import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** verified.yml storage + pending 4-digit codes. */
public final class VerifyStore {

    private static final class Pending {
        final UUID uuid; final String name; final String code; final long expires; int attempts;
        Pending(UUID u, String n, String c, long e) { uuid = u; name = n; code = c; expires = e; }
    }

    public record Result(boolean ok, String message, UUID uuid, String name) {}

    private final VioletDiscord plugin;
    private final File file;
    private final YamlConfiguration yml;
    private static final class Fail { int count; long lockUntil; }
    private final Map<String, Fail> fails = new ConcurrentHashMap<>();
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();
    private final SecureRandom rnd = new SecureRandom();

    public VerifyStore(VioletDiscord plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "verified.yml");
        plugin.getDataFolder().mkdirs();
        this.yml = YamlConfiguration.loadConfiguration(file);
    }

    private void save() {
        try { yml.save(file); } catch (IOException e) { plugin.getLogger().severe("Could not save verified.yml: " + e.getMessage()); }
    }

    public synchronized String discordId(UUID u) { return yml.getString("links." + u + ".discord"); }
    public synchronized boolean isLinked(UUID u) { return discordId(u) != null; }
    public synchronized boolean hasPassword(UUID u) { return yml.getString("links." + u + ".password") != null; }

    public synchronized void unlink(UUID u) { yml.set("links." + u, null); yml.set("sessions." + u, null); save(); }

    public synchronized List<UUID> unlinkDiscord(String discordId) {
        List<UUID> out = new ArrayList<>();
        ConfigurationSection links = yml.getConfigurationSection("links");
        if (links == null) return out;
        for (String key : links.getKeys(false)) {
            if (discordId.equals(links.getString(key + ".discord"))) {
                try { out.add(UUID.fromString(key)); } catch (IllegalArgumentException ignored) {}
                yml.set("links." + key, null);
                yml.set("sessions." + key, null);
            }
        }
        if (!out.isEmpty()) save();
        return out;
    }

    // ---------- remembered logins (hashed IP) + temporary locks ----------
    private String salt() {
        String v = yml.getString("sessionSalt");
        if (v == null) {
            byte[] b = new byte[16];
            rnd.nextBytes(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x));
            v = sb.toString();
            yml.set("sessionSalt", v);
            save();
        }
        return v;
    }

    public synchronized boolean hasSession(UUID u, String ip) {
        long until = yml.getLong("sessions." + u + ".until", 0);
        String h = yml.getString("sessions." + u + ".ip", "");
        return until > System.currentTimeMillis() && !ip.isEmpty()
                && MessageDigest.isEqual(sha256(salt() + ip).getBytes(StandardCharsets.UTF_8), h.getBytes(StandardCharsets.UTF_8));
    }

    public synchronized void saveSession(UUID u, String ip, long hours) {
        if (ip.isEmpty()) return;
        yml.set("sessions." + u + ".ip", sha256(salt() + ip));
        yml.set("sessions." + u + ".until", System.currentTimeMillis() + hours * 3_600_000L);
        save();
    }

    public synchronized long lockedUntil(UUID u) { return yml.getLong("locks." + u, 0); }

    public synchronized void lock(UUID u, long minutes) {
        yml.set("locks." + u, System.currentTimeMillis() + minutes * 60_000L);
        yml.set("sessions." + u, null);
        save();
    }

    /** UUID of the account with this Minecraft name that is linked to this Discord user (or null). */
    public synchronized UUID uuidOf(String discordId, String username) {
        ConfigurationSection links = yml.getConfigurationSection("links");
        if (links == null) return null;
        for (String k : links.getKeys(false)) {
            if (discordId.equals(links.getString(k + ".discord")) && username.equalsIgnoreCase(links.getString(k + ".name", ""))) {
                try { return UUID.fromString(k); } catch (IllegalArgumentException ignored) { }
            }
        }
        return null;
    }

    // ---------- saved real location while a player is held in limbo ----------
    public synchronized void saveReturn(UUID u, Location l) { yml.set("return." + u, l); save(); }
    public synchronized Location getReturn(UUID u) { return yml.getLocation("return." + u); }
    public synchronized Location popReturn(UUID u) {
        Location l = getReturn(u);
        if (l != null) { yml.set("return." + u, null); save(); }
        return l;
    }

    // ---------- codes ----------
    public synchronized String createCode(UUID uuid, String name) {
        long now = System.currentTimeMillis();
        pending.values().removeIf(p -> p.expires < now);
        Pending old = pending.get(uuid);
        if (old != null) {
            pending.put(uuid, new Pending(uuid, name, old.code, old.expires));
            return old.code;
        }
        String code = String.valueOf(1000 + rnd.nextInt(9000));
        long ttl = plugin.getConfig().getLong("require-link.code-expire-minutes", 10) * 60_000L;
        pending.put(uuid, new Pending(uuid, name, code, now + ttl));
        return code;
    }

    public synchronized Result verify(String username, String code, String password, String discordId) {
        long now = System.currentTimeMillis();
        var cfg = plugin.getConfig();
        int maxTries = cfg.getInt("require-link.max-code-attempts", 3);
        long lockMs = cfg.getLong("require-link.lockout-minutes", 10) * 60_000L;
        Fail f = fails.computeIfAbsent(discordId, k -> new Fail());
        if (f.lockUntil > now)
            return new Result(false, "🔒 Too many wrong attempts. Try again in " + ((f.lockUntil - now) / 60_000 + 1) + " minute(s).", null, null);
        pending.values().removeIf(p -> p.expires < now);
        Pending p = null;
        for (Pending x : pending.values()) if (x.name.equalsIgnoreCase(username)) { p = x; break; }   // case-insensitive
        String bad = "❌ Invalid or expired username/code. Try joining the Minecraft server again to get a new code.";
        if (p == null || !p.code.equals(code)) {
            if (p != null && ++p.attempts >= maxTries) {
                pending.remove(p.uuid);   // too many wrong guesses: this code is dead
                bad = "❌ Wrong code. This code is now cancelled - join the Minecraft server again to get a new one.";
            }
            if (++f.count >= maxTries) { f.lockUntil = now + lockMs; f.count = 0; }   // per Discord user
            return new Result(false, bad, null, null);
        }
        f.count = 0;
        int min = plugin.getConfig().getInt("login.min-password-length", 4);
        if (password != null && password.length() < min)
            return new Result(false, "❌ Password must be at least " + min + " characters.", null, null);

        int max = plugin.getConfig().getInt("require-link.max-accounts-per-discord", 1);
        if (max > 0) {
            int count = 0;
            ConfigurationSection links = yml.getConfigurationSection("links");
            if (links != null) for (String k : links.getKeys(false))
                if (discordId.equals(links.getString(k + ".discord")) && !k.equals(p.uuid.toString())) count++;
            if (count >= max)
                return new Result(false, "❌ Your Discord account is already linked to the maximum number of Minecraft accounts.", null, null);
        }
        String base = "links." + p.uuid;
        yml.set(base + ".discord", discordId);
        yml.set(base + ".name", p.name);
        yml.set(base + ".password", password == null ? null : hashNew(password));
        save();
        pending.remove(p.uuid);
        String extra = password == null ? "" : " Your password is set - use `/login` in-game.";
        return new Result(true, "✅ Linked to **" + p.name + "**. You can join the server now!" + extra, p.uuid, p.name);
    }

    // ---------- passwords (salted SHA-256) ----------
    private static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private String hashNew(String pw) {
        byte[] salt = new byte[8];
        rnd.nextBytes(salt);
        StringBuilder sb = new StringBuilder();
        for (byte b : salt) sb.append(String.format("%02x", b));
        return sb + ":" + sha256(sb + pw);
    }

    public synchronized boolean checkPassword(UUID u, String pw) {
        String s = yml.getString("links." + u + ".password");
        if (s == null) return true;
        String[] a = s.split(":", 2);
        if (a.length != 2) return false;
        return MessageDigest.isEqual(sha256(a[0] + pw).getBytes(StandardCharsets.UTF_8), a[1].getBytes(StandardCharsets.UTF_8));
    }

    /** pw == null removes the password. */
    public synchronized void setPassword(UUID u, String pw) {
        yml.set("links." + u + ".password", pw == null ? null : hashNew(pw));
        save();
    }
}

package com.example.ytmusic;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MusicCommand implements CommandExecutor, TabCompleter {
    static final String CHANNEL = "ytmusic:link";
    private static final Component PREFIX = Component.text("[♪] ", NamedTextColor.LIGHT_PURPLE);
    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");
    private static final Pattern URL_ID = Pattern.compile("(?:v=|youtu\\.be/|shorts/|embed/)([A-Za-z0-9_-]{11})");
    private static final List<String> SUBS = List.of(
            "link", "relink", "search", "add", "pause", "resume", "skip", "stop",
            "queue", "who", "view", "join", "leave");

    private final MusicPlugin plugin;
    private final SessionManager sm;
    private final YouTubeClient yt;
    private final WebServer web;
    private final Map<UUID, Map<String, Track>> lastResults = new ConcurrentHashMap<>();
    private final Map<UUID, Long> cooldown = new ConcurrentHashMap<>();
    private final SearchGui gui = new SearchGui(this);

    public MusicCommand(MusicPlugin plugin) {
        this.plugin = plugin;
        this.sm = plugin.sessions();
        this.yt = plugin.youtube();
        this.web = plugin.web();
    }

    /** Join korle ek line: browser connected na thakle clickable link. */
    void joinHint(Player p) {
        if (!p.hasPermission("ytmusic.use")) return;
        if (p.getListeningPluginChannels().contains(CHANNEL)) {
            sendToMod(p); // client mod ache: browser/link lagbe na
            return;
        }
        if (web.isConnected(p.getUniqueId())) return;
        msg(p, Component.text("Music player ready. Click here to open it (bookmark it, link ta change hoy na).", NamedTextColor.AQUA)
                .clickEvent(ClickEvent.openUrl(linkUrl(p)))
                .hoverEvent(HoverEvent.showText(Component.text("Open your personal player"))));
    }

    /** Client mod ke personal URL pathay (plugin message: varint length + UTF-8). */
    void sendToMod(Player p) {
        if (!p.hasPermission("ytmusic.use")) return;
        byte[] url = linkUrl(p).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int v = url.length;
        while ((v & ~0x7F) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v);
        out.writeBytes(url);
        p.sendPluginMessage(plugin, CHANNEL, out.toByteArray());
    }

    SearchGui gui() {
        return gui;
    }

    void forget(UUID id) {
        lastResults.remove(id);
        cooldown.remove(id);
    }

    private FileConfiguration cfg() {
        return plugin.getConfig();
    }

    // ---------- message helpers ----------

    private static Component ok(String s) {
        return Component.text(s, NamedTextColor.GREEN);
    }

    private static Component err(String s) {
        return Component.text(s, NamedTextColor.RED);
    }

    private static Component info(String s) {
        return Component.text(s, NamedTextColor.GRAY);
    }

    private static void msg(Player p, Component c) {
        p.sendMessage(PREFIX.append(c));
    }

    private String linkUrl(Player p) {
        String base = cfg().getString("web.public-url", "http://localhost:8765");
        if (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        return base + "/?t=" + sm.token(p.getUniqueId());
    }

    // ---------- dispatch ----------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Players only.");
            return true;
        }
        if (!p.hasPermission("ytmusic.use")) {
            msg(p, err("You don't have permission."));
            return true;
        }
        if (args.length == 0) {
            help(p);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        String rest = String.join(" ", Arrays.copyOfRange(args, 1, args.length)).trim();

        switch (sub) {
            case "link" -> link(p);
            case "relink" -> {
                sm.regenerateToken(p.getUniqueId());
                msg(p, ok("Old link disabled. Here is your new link:"));
                link(p);
                if (p.getListeningPluginChannels().contains(CHANNEL)) sendToMod(p);
            }
            case "search", "s" -> search(p, rest);
            case "add" -> {
                if (rest.isEmpty()) msg(p, err("Usage: /music add <video id or youtube link>"));
                else add(p, rest);
            }
            case "pause" -> control(p, s -> sm.pause(s) ? "Paused." : null, "Nothing is playing (or already paused).");
            case "resume" -> control(p, s -> sm.resume(s) ? "Resumed." : null, "Nothing is paused.");
            case "skip" -> control(p, s -> sm.skip(s) ? "Skipped." : null, "Nothing is playing.");
            case "stop" -> control(p, s -> {
                sm.stop(s);
                return "Stopped and queue cleared.";
            }, "Nothing to stop.");
            case "queue", "q", "now" -> showQueue(p, sm.activeSession(p.getUniqueId()));
            case "who" -> who(p);
            case "view" -> view(p, rest);
            case "join" -> join(p, rest);
            case "leave" -> leave(p);
            default -> help(p);
        }
        return true;
    }

    private void help(Player p) {
        p.sendMessage(PREFIX.append(Component.text("YouTube Music", NamedTextColor.WHITE)));
        String[][] lines = {
                {"/music link", "Open your personal browser player"},
                {"/music search <name>", "Search a song"},
                {"/music add <id|link>", "Add a song to your queue"},
                {"/music pause | resume | skip | stop", "Controls"},
                {"/music queue", "Show what's playing"},
                {"/music who", "See who is sharing music"},
                {"/music join <player>", "Listen together with someone"},
                {"/music leave", "Go back to your own music"},
        };
        for (String[] l : lines) {
            p.sendMessage(Component.text(l[0], NamedTextColor.YELLOW).append(info("  " + l[1])));
        }
    }

    // ---------- link ----------

    private void link(Player p) {
        String url = linkUrl(p);
        msg(p, ok("Your personal music player:"));
        p.sendMessage(Component.text("» Click here to open in browser", NamedTextColor.AQUA, TextDecoration.UNDERLINED)
                .clickEvent(ClickEvent.openUrl(url))
                .hoverEvent(HoverEvent.showText(Component.text("Opens your private player"))));
        p.sendMessage(info("Don't share this link. Keep the tab open and press Start once."));
    }

    private void connectHint(Player p) {
        if (web.isConnected(p.getUniqueId())) return;
        if (p.getListeningPluginChannels().contains(CHANNEL)) {
            msg(p, info("Your music client is still starting. Wait a few seconds."));
            return;
        }
        msg(p, Component.text("Browser not connected! Click here, then press Start.", NamedTextColor.GOLD)
                .clickEvent(ClickEvent.openUrl(linkUrl(p)))
                .hoverEvent(HoverEvent.showText(Component.text("Open your player"))));
    }

    // ---------- search / add ----------

    private void search(Player p, String q) {
        if (q.isEmpty()) {
            msg(p, err("Usage: /music search <song name>"));
            return;
        }
        if (!yt.hasKey()) {
            msg(p, err("YouTube API key is not configured. Tell an admin."));
            return;
        }
        long now = System.currentTimeMillis();
        long cd = cfg().getLong("search.cooldown-seconds", 3) * 1000L;
        Long last = cooldown.get(p.getUniqueId());
        if (last != null && now - last < cd) {
            msg(p, err("Wait a moment before searching again."));
            return;
        }
        cooldown.put(p.getUniqueId(), now);
        msg(p, info("Searching for \"" + q + "\"..."));

        boolean useGui = cfg().getBoolean("search.gui", true);
        int max = useGui ? 50 : Math.max(1, Math.min(10, cfg().getInt("search.results", 5)));
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                List<Track> res = yt.search(q, max);
                Bukkit.getScheduler().runTask(plugin, () -> showResults(p, q, res));
            } catch (Exception e) {
                plugin.getLogger().warning("Search failed: " + e.getMessage());
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (p.isOnline()) msg(p, err("Search failed. Try again later."));
                });
            }
        });
    }

    private void showResults(Player p, String q, List<Track> res) {
        if (!p.isOnline()) return;
        if (res.isEmpty()) {
            msg(p, err("No results."));
            return;
        }
        Map<String, Track> map = new LinkedHashMap<>();
        for (Track t : res) map.put(t.id(), t);
        lastResults.put(p.getUniqueId(), map);

        if (cfg().getBoolean("search.gui", true)) {
            gui.open(p, q, res);
            return;
        }

        p.sendMessage(info("--- Results (click to add to queue) ---"));
        for (Track t : res) {
            p.sendMessage(Component.text("[+] ", NamedTextColor.GREEN)
                    .append(Component.text(t.title(), NamedTextColor.WHITE))
                    .append(Component.text(" - " + t.channel() + " (" + t.durationText() + ")", NamedTextColor.GRAY))
                    .clickEvent(ClickEvent.runCommand("/music add " + t.id()))
                    .hoverEvent(HoverEvent.showText(Component.text("Click to add to queue"))));
        }
    }

    private static String parseId(String s) {
        if (ID.matcher(s).matches()) return s;
        Matcher m = URL_ID.matcher(s);
        return m.find() ? m.group(1) : null;
    }

    /** Kon session e gaan add hobe? null hole error already pathano hoyeche. */
    Session targetSession(Player p) {
        UUID host = sm.hostOf(p.getUniqueId());
        if (host == null) return sm.ownSession(p);
        if (!cfg().getBoolean("share.listeners-can-add", false)) {
            msg(p, err("You're listening to someone else's session. Use /music leave first."));
            return null;
        }
        Session hs = sm.sessionOf(host);
        if (hs == null) {
            msg(p, err("That session no longer exists."));
            return null;
        }
        return hs;
    }

    private void add(Player p, String arg) {
        String id = parseId(arg);
        if (id == null) {
            msg(p, err("Invalid video id/link. Use /music search first."));
            return;
        }
        Session target = targetSession(p);
        if (target == null) return;

        Track cached = lastResults.getOrDefault(p.getUniqueId(), Map.of()).get(id);
        if (cached != null) {
            queueTrack(p, target, cached, false);
            return;
        }
        if (!yt.hasKey()) {
            msg(p, err("YouTube API key is not configured. Tell an admin."));
            return;
        }
        msg(p, info("Loading track..."));
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                Track t = yt.detail(id);
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!p.isOnline()) return;
                    if (t == null) msg(p, err("Video not found or can't be embedded."));
                    else queueTrack(p, target, t, false);
                });
            } catch (Exception e) {
                plugin.getLogger().warning("Track lookup failed: " + e.getMessage());
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (p.isOnline()) msg(p, err("Couldn't load that video."));
                });
            }
        });
    }

    void queueTrack(Player p, Session target, Track t, boolean now) {
        if (sm.sessionOf(target.owner) != target) {
            msg(p, err("That session no longer exists."));
            return;
        }
        long maxMin = cfg().getLong("queue.max-track-minutes", 20);
        if (t.durationSec() > maxMin * 60L) {
            msg(p, err("Too long. Max " + maxMin + " minutes per song."));
            return;
        }
        if (now) {
            sm.playNow(target, t);
            connectHint(p);
            return;
        }
        int pos = sm.enqueue(target, t, cfg().getInt("queue.max-size", 50));
        if (pos < 0) {
            msg(p, err("Queue is full."));
        } else if (pos > 0) {
            msg(p, ok("Added to queue (#" + pos + "): ").append(Component.text(t.title(), NamedTextColor.WHITE)));
        }
        connectHint(p);
    }

    // ---------- controls / queue ----------

    private void control(Player p, java.util.function.Function<Session, String> action, String failMsg) {
        UUID host = sm.hostOf(p.getUniqueId());
        if (host != null) {
            msg(p, err("You're listening to someone else's session. Only the host can control it. (/music leave)"));
            return;
        }
        Session s = sm.sessionOf(p.getUniqueId());
        String result = s == null ? null : action.apply(s);
        if (result == null) msg(p, err(failMsg));
        else msg(p, ok(result));
    }

    private void showQueue(Player p, Session s) {
        if (s == null || s.current == null) {
            msg(p, info("Nothing is playing."));
            return;
        }
        String state = s.isPaused() ? " [paused]" : "";
        msg(p, Component.text(s.ownerName + "'s session" + state, NamedTextColor.AQUA));
        p.sendMessage(Component.text("♪ ", NamedTextColor.GREEN)
                .append(Component.text(s.current.title(), NamedTextColor.WHITE))
                .append(info(" (" + Track.format(s.positionMs() / 1000) + " / " + s.current.durationText() + ")")));
        List<Track> list = new ArrayList<>(s.queue);
        int shown = Math.min(10, list.size());
        for (int i = 0; i < shown; i++) {
            p.sendMessage(info((i + 1) + ". ").append(Component.text(list.get(i).title(), NamedTextColor.WHITE)));
        }
        if (list.size() > shown) p.sendMessage(info("... and " + (list.size() - shown) + " more"));
    }

    // ---------- sharing (premium permissions) ----------

    private void who(Player p) {
        boolean any = false;
        for (Session s : sm.allSessions()) {
            Player owner = Bukkit.getPlayer(s.owner);
            if (owner == null || s.current == null || !owner.hasPermission("ytmusic.share.view")) continue;
            any = true;
            Component line = Component.text(s.ownerName, NamedTextColor.AQUA)
                    .append(info(" ♪ "))
                    .append(Component.text(s.current.title(), NamedTextColor.WHITE));
            if (owner.hasPermission("ytmusic.share.listen")) {
                line = line.append(Component.text("  [Join]", NamedTextColor.GREEN)
                        .clickEvent(ClickEvent.runCommand("/music join " + s.ownerName))
                        .hoverEvent(HoverEvent.showText(Component.text("Listen together"))));
            }
            p.sendMessage(line);
        }
        if (!any) msg(p, info("Nobody is sharing music right now."));
    }

    private void view(Player p, String name) {
        Player t = name.isEmpty() ? null : Bukkit.getPlayerExact(name);
        if (t == null) {
            msg(p, err("Usage: /music view <online player>"));
            return;
        }
        if (!t.equals(p) && !t.hasPermission("ytmusic.share.view")) {
            msg(p, err(t.getName() + "'s music is private."));
            return;
        }
        showQueue(p, sm.sessionOf(t.getUniqueId()));
    }

    private void join(Player p, String name) {
        Player t = name.isEmpty() ? null : Bukkit.getPlayerExact(name);
        if (t == null) {
            msg(p, err("Usage: /music join <online player>"));
            return;
        }
        if (t.equals(p)) {
            msg(p, err("That's you."));
            return;
        }
        if (!t.hasPermission("ytmusic.share.listen")) {
            msg(p, err(t.getName() + " doesn't allow others to listen along."));
            return;
        }
        Session own = sm.sessionOf(p.getUniqueId());
        if (own != null && own.current != null) {
            msg(p, err("Stop your own music first (/music stop)."));
            return;
        }
        Session host = sm.ownSession(t);
        if (host.listeners.size() >= cfg().getInt("share.max-listeners", 10) && !host.listeners.contains(p.getUniqueId())) {
            msg(p, err("That session is full."));
            return;
        }
        sm.join(p, host);
        msg(p, ok("Joined " + t.getName() + "'s session. You'll hear what they hear."));
        t.sendMessage(PREFIX.append(info(p.getName() + " is listening along.")));
        connectHint(p);
    }

    private void leave(Player p) {
        if (sm.leave(p.getUniqueId())) msg(p, ok("You left the session."));
        else msg(p, err("You're not listening to anyone."));
    }

    // ---------- tab complete ----------

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return filter(SUBS, args[0]);
        if (args.length == 2 && (args[0].equalsIgnoreCase("join") || args[0].equalsIgnoreCase("view"))) {
            List<String> names = new ArrayList<>();
            for (Player pl : Bukkit.getOnlinePlayers()) names.add(pl.getName());
            return filter(names, args[1]);
        }
        return List.of();
    }

    private static List<String> filter(List<String> options, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String o : options) if (o.toLowerCase(Locale.ROOT).startsWith(p)) out.add(o);
        return out;
    }
}

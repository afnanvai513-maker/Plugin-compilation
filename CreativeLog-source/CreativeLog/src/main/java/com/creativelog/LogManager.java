package com.creativelog;

import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.Stream;

public class LogManager {

    private record Entry(String folder, String date, String line) {}

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final int DISCORD_MAX_QUEUE = 5000;

    private final CreativeLog plugin;
    final Path logsDir;
    private ZoneId zone;

    private final ConcurrentLinkedQueue<Entry> fileQueue = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedDeque<String> discordQueue = new ConcurrentLinkedDeque<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private volatile long discordPausedUntil = 0;
    private boolean warnedDiscord = false;
    private boolean warnedOverflow = false;

    private boolean discordEnabled;
    private String webhook;
    private boolean discordCommands;
    private boolean discordCreative;
    private Set<String> hidden = new HashSet<>();

    volatile int oldCount = 0;

    LogManager(CreativeLog plugin) {
        this.plugin = plugin;
        this.logsDir = plugin.getDataFolder().toPath().resolve("logs");
        try {
            Files.createDirectories(logsDir);
        } catch (IOException e) {
            plugin.getLogger().severe("logs folder banano jachhe na: " + e.getMessage());
        }
        reload();
    }

    void reload() {
        plugin.reloadConfig();
        var c = plugin.getConfig();
        try {
            zone = ZoneId.of(c.getString("timezone", "Asia/Dhaka"));
        } catch (Exception e) {
            zone = ZoneId.systemDefault();
        }
        discordEnabled = c.getBoolean("discord.enabled", true);
        webhook = c.getString("discord.webhook-url", "").trim();
        discordCommands = c.getBoolean("discord.log-commands", true);
        discordCreative = c.getBoolean("discord.log-creative", true);
        hidden = new HashSet<>();
        for (String s : c.getStringList("hidden-commands")) hidden.add(s.toLowerCase(Locale.ROOT));
    }

    // ---------------------------------------------------------------- logging

    static String safe(String name) {
        return name.replaceAll("[^A-Za-z0-9_.\\-]", "_");
    }

    static String fmt(Location l) {
        if (l == null || l.getWorld() == null) return "?";
        return l.getWorld().getName() + " " + l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ();
    }

    /** loc null hole player er nijer location use hobe. */
    public void log(Player p, String action, String detail, Location loc, boolean isCommand) {
        ZonedDateTime now = ZonedDateTime.now(zone);
        String line = TIME.format(now) + " | " + p.getGameMode().name() + " | " + action + " | " + detail
                + " | " + fmt(loc != null ? loc : p.getLocation());
        fileQueue.add(new Entry(safe(p.getName()), DAY.format(now), line));

        if (discordEnabled && !webhook.isEmpty() && (isCommand ? discordCommands : discordCreative)) {
            if (discordQueue.size() >= DISCORD_MAX_QUEUE) {
                if (!warnedOverflow) {
                    warnedOverflow = true;
                    plugin.getLogger().warning("Discord queue bhore gese, kichu line Discord e jabe na (file e thakbe).");
                }
                return;
            }
            String d = p.getName() + " | " + line;
            discordQueue.add(d.length() > 300 ? d.substring(0, 300) + "..." : d);
        }
    }

    /** Password er moto command er argument lukay dey. */
    String maskCommand(String message) {
        String m = message.trim();
        int sp = m.indexOf(' ');
        String first = sp == -1 ? m : m.substring(0, sp);
        String base = first.startsWith("/") ? first.substring(1) : first;
        int colon = base.lastIndexOf(':');
        if (colon != -1) base = base.substring(colon + 1);
        if (hidden.contains(base.toLowerCase(Locale.ROOT))) return first + " ***";
        return m;
    }

    // ---------------------------------------------------------------- file writer

    synchronized void flushFiles() {
        Map<String, StringBuilder> map = new LinkedHashMap<>();
        Entry e;
        while ((e = fileQueue.poll()) != null) {
            map.computeIfAbsent(e.folder() + "\n" + e.date(), k -> new StringBuilder()).append(e.line()).append('\n');
        }
        for (var en : map.entrySet()) {
            String[] k = en.getKey().split("\n");
            try {
                Path dir = logsDir.resolve(k[0]);
                Files.createDirectories(dir);
                Files.writeString(dir.resolve(k[1] + ".log"), en.getValue(), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException ex) {
                plugin.getLogger().severe("Log likhte problem (" + k[0] + "): " + ex.getMessage());
            }
        }
    }

    // ---------------------------------------------------------------- discord

    void discordNotice(String text) {
        if (discordEnabled && !webhook.isEmpty()) discordQueue.add("[CreativeLog] " + text);
    }

    void flushDiscord() {
        if (!discordEnabled || webhook.isEmpty()) {
            discordQueue.clear();
            return;
        }
        // ek bare max 3 ta message pathay (rate limit er jonno)
        for (int i = 0; i < 3; i++) {
            if (System.currentTimeMillis() < discordPausedUntil) return;
            List<String> lines = new ArrayList<>();
            int total = 0;
            String l;
            while ((l = discordQueue.peekFirst()) != null && total + l.length() + 1 < 1850) {
                discordQueue.pollFirst();
                lines.add(l);
                total += l.length() + 1;
            }
            if (lines.isEmpty()) return;
            sendDiscord(lines);
        }
    }

    private void sendDiscord(List<String> lines) {
        String content = "```\n" + String.join("\n", lines).replace("```", "'''") + "\n```";
        String body = "{\"content\":" + json(content) + ",\"allowed_mentions\":{\"parse\":[]}}";
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(webhook))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
            int c = r.statusCode();
            if (c == 429) {
                double secs = 2;
                try {
                    secs = Double.parseDouble(r.headers().firstValue("Retry-After").orElse("2"));
                } catch (NumberFormatException ignored) {
                }
                discordPausedUntil = System.currentTimeMillis() + (long) (secs * 1000) + 200;
                requeue(lines);
            } else if (c >= 400) {
                if (!warnedDiscord) {
                    warnedDiscord = true;
                    plugin.getLogger().warning("Discord webhook error " + c + " - webhook-url thik ache kina dekho.");
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            requeue(lines);
            discordPausedUntil = System.currentTimeMillis() + 5000;
            if (!warnedDiscord) {
                warnedDiscord = true;
                plugin.getLogger().warning("Discord e pathano jachhe na: " + ex.getMessage());
            }
        }
    }

    private void requeue(List<String> lines) {
        for (int i = lines.size() - 1; i >= 0; i--) discordQueue.addFirst(lines.get(i));
    }

    private static String json(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (ch < 0x20) sb.append(String.format("\\u%04x", (int) ch));
                    else sb.append(ch);
                }
            }
        }
        return sb.append('"').toString();
    }

    void shutdown() {
        flushFiles();
        if (discordEnabled && !webhook.isEmpty()) flushDiscord();
    }

    // ---------------------------------------------------------------- file helpers

    List<String> playerFolders() {
        try (Stream<Path> s = Files.list(logsDir)) {
            return s.filter(Files::isDirectory).map(p -> p.getFileName().toString()).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** Case-insensitive player folder khuje. */
    String findFolder(String name) {
        String n = safe(name);
        for (String f : playerFolders()) if (f.equalsIgnoreCase(n)) return f;
        return null;
    }

    /** Ekta player er sob log date (purano -> notun). */
    List<String> dates(String folder) {
        try (Stream<Path> s = Files.list(logsDir.resolve(folder))) {
            return s.map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".log"))
                    .map(n -> n.substring(0, n.length() - 4))
                    .sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    LocalDate today() {
        return LocalDate.now(zone);
    }

    /** days er cheye purano log file gulo (kichu delete kore na). */
    List<Path> oldFiles(int days) {
        LocalDate cutoff = today().minusDays(days);
        List<Path> out = new ArrayList<>();
        for (String folder : playerFolders()) {
            for (String d : dates(folder)) {
                try {
                    if (LocalDate.parse(d).isBefore(cutoff)) out.add(logsDir.resolve(folder).resolve(d + ".log"));
                } catch (Exception ignored) {
                }
            }
        }
        return out;
    }

    int deleteFiles(List<Path> files) {
        int n = 0;
        Set<Path> dirs = new HashSet<>();
        for (Path f : files) {
            try {
                if (Files.deleteIfExists(f)) n++;
                dirs.add(f.getParent());
            } catch (IOException ignored) {
            }
        }
        for (Path d : dirs) {
            try (Stream<Path> s = Files.list(d)) {
                if (s.findAny().isEmpty()) Files.deleteIfExists(d);
            } catch (IOException ignored) {
            }
        }
        oldCount = 0;
        return n;
    }
}

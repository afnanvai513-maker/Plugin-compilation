package me.autobackup;

import org.bukkit.Bukkit;
import org.bukkit.World;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.IsoFields;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Stream;
import java.util.zip.*;

final class BackupManager {
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    private final AutoBackupPlugin plugin;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<World, Boolean> autoSave = new HashMap<>();
    private final Path idleFlag;
    private volatile boolean running;
    private boolean activity;

    BackupManager(AutoBackupPlugin plugin) {
        this.plugin = plugin;
        idleFlag = plugin.getDataFolder().toPath().resolve("idle.flag");
        activity = !Files.exists(idleFlag);
    }

    void markActivity() {
        activity = true;
        try { Files.deleteIfExists(idleFlag); } catch (IOException ignored) {}
    }

    List<Path> list() throws IOException {
        Path dir = plugin.backupDir();
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> p.getFileName().toString().matches("backup-[\\d_-]{19}\\.zip"))
                    .sorted(Comparator.reverseOrder()).toList();
        }
    }

    boolean start(boolean manual) {
        if (running) return false;
        if (!manual && plugin.getConfig().getBoolean("smart-skip", true)
                && !activity && Bukkit.getOnlinePlayers().isEmpty()) return false;
        Path dir = plugin.backupDir();
        try {
            Files.createDirectories(dir);
            List<Path> old = list();
            long need = (long) (plugin.getConfig().getDouble("min-free-gb", 5) * (1L << 30));
            if (!old.isEmpty()) need = Math.max(need, (long) (Files.size(old.get(0)) * 1.2));
            if (Files.getFileStore(dir).getUsableSpace() < need) {
                report("⚠ Backup cancelled: low disk space.");
                return false;
            }
        } catch (IOException e) {
            report("❌ Backup failed: " + e.getMessage());
            return false;
        }

        running = true;
        List<Path> sources = new ArrayList<>();
        for (String name : plugin.getConfig().getStringList("worlds")) sources.add(Path.of(name));
        if (plugin.getConfig().getBoolean("include-plugins")) sources.add(Path.of("plugins"));

        for (World w : Bukkit.getWorlds()) {
            autoSave.put(w, w.isAutoSave());
            w.setAutoSave(false);
        }
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "save-all flush");
        activity = !Bukkit.getOnlinePlayers().isEmpty();

        String name = "backup-" + LocalDateTime.now().format(FMT) + ".zip";
        worker.submit(() -> {
            Path part = dir.resolve(name + ".part");
            boolean ok = false;
            try {
                zip(part, sources);
                Files.move(part, dir.resolve(name));
                ok = true;
                report("✅ Backup done: " + name + " (" + Files.size(dir.resolve(name)) / (1 << 20) + " MB)");
                prune();
            } catch (Exception e) {
                report("❌ Backup failed: " + e);
                try { Files.deleteIfExists(part); } catch (IOException ignored) {}
            } finally {
                boolean success = ok;
                if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> finish(success));
            }
        });
        return true;
    }

    private void finish(boolean ok) {
        autoSave.forEach(World::setAutoSave);
        autoSave.clear();
        running = false;
        if (!ok) activity = true;
        if (!activity && Bukkit.getOnlinePlayers().isEmpty()) {
            try { Files.createFile(idleFlag); } catch (IOException ignored) {}
        }
    }

    private void zip(Path target, List<Path> sources) throws IOException {
        Path root = Path.of("").toAbsolutePath();
        Path backupDir = plugin.backupDir();
        try (ZipOutputStream out = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(target)))) {
            out.setLevel(Deflater.BEST_SPEED);
            for (Path source : sources) {
                Path start = root.resolve(source);
                if (!Files.isDirectory(start)) continue;
                Files.walkFileTree(start, new SimpleFileVisitor<>() {
                    @Override public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes at) {
                        return d.normalize().equals(backupDir) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult visitFile(Path f, BasicFileAttributes at) throws IOException {
                        if (f.getFileName().toString().equals("session.lock")) return FileVisitResult.CONTINUE;
                        out.putNextEntry(new ZipEntry(root.relativize(f).toString().replace('\\', '/')));
                        Files.copy(f, out);
                        out.closeEntry();
                        return FileVisitResult.CONTINUE;
                    }
                });
            }
        }
    }

    // all of today, newest per day for N days, then newest per week for M weeks
    private void prune() throws IOException {
        LocalDate today = LocalDate.now();
        int days = plugin.getConfig().getInt("keep-daily-days", 7);
        int weeks = plugin.getConfig().getInt("keep-weekly-weeks", 8);
        Set<String> seen = new HashSet<>();
        List<Path> all = list();
        for (int i = 0; i < all.size(); i++) {
            Path p = all.get(i);
            LocalDate d = LocalDateTime.parse(p.getFileName().toString().substring(7, 26), FMT).toLocalDate();
            boolean keep;
            if (d.equals(today)) keep = true;
            else if (d.isAfter(today.minusDays(days + 1))) keep = seen.add("d" + d);
            else if (d.isAfter(today.minusDays(days).minusWeeks(weeks)))
                keep = seen.add("w" + d.get(IsoFields.WEEK_BASED_YEAR) + "-" + d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
            else keep = false;
            if (!keep && i > 0) Files.delete(p);
        }
    }

    private void report(String msg) {
        plugin.getLogger().info(msg);
        String url = plugin.getConfig().getString("discord-webhook", "");
        if (url.isBlank()) return;
        try {
            String safe = msg.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"content\":\"" + safe + "\",\"allowed_mentions\":{\"parse\":[]}}"))
                    .build();
            HttpClient.newHttpClient().sendAsync(req, HttpResponse.BodyHandlers.discarding());
        } catch (IllegalArgumentException e) {
            plugin.getLogger().warning("Bad Discord webhook URL");
        }
    }

    void shutdown() {
        worker.shutdown();
        try {
            if (!worker.awaitTermination(10, TimeUnit.MINUTES)) plugin.getLogger().warning("Backup still running");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        autoSave.forEach(World::setAutoSave);
    }
}

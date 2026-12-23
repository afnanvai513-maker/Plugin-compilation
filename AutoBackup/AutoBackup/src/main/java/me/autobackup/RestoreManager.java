package me.autobackup;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;
import java.util.zip.*;

final class RestoreManager {
    private final AutoBackupPlugin plugin;
    private final Path pending;

    RestoreManager(AutoBackupPlugin plugin) {
        this.plugin = plugin;
        pending = plugin.getDataFolder().toPath().resolve("pending.properties");
    }

    void schedule(String file, String world, Integer x, Integer z) throws IOException {
        if (!file.matches("backup-[\\d_-]{19}\\.zip") || !Files.exists(plugin.backupDir().resolve(file)))
            throw new IOException("Backup not found");
        List<String> worlds = plugin.getConfig().getStringList("worlds");
        if (!worlds.contains(world) && !(world.equals("all") && x == null))
            throw new IOException("Unknown world");
        Properties p = new Properties();
        p.setProperty("file", file);
        p.setProperty("world", world);
        // one region file covers 512x512 blocks
        if (x != null) p.setProperty("region", "r." + (x >> 9) + "." + (z >> 9) + ".mca");
        Files.createDirectories(pending.getParent());
        try (Writer w = Files.newBufferedWriter(pending)) { p.store(w, null); }
    }

    void cancel() throws IOException { Files.deleteIfExists(pending); }

    void applyPending() {
        if (!Files.exists(pending)) return;
        Path root = Path.of("").toAbsolutePath();
        Path safety = plugin.backupDir().resolve("pre-restore-" + System.currentTimeMillis());
        Path staging = safety.resolve("staging");
        List<Path> moved = new ArrayList<>(), added = new ArrayList<>();
        try {
            Properties p = new Properties();
            try (Reader r = Files.newBufferedReader(pending)) { p.load(r); }
            Files.delete(pending); // never retry in a loop
            String world = p.getProperty("world"), region = p.getProperty("region");
            List<String> worlds = world.equals("all") ? plugin.getConfig().getStringList("worlds") : List.of(world);

            // 1. extract everything first, so a broken zip changes nothing
            List<Path> files = new ArrayList<>();
            try (ZipFile zip = new ZipFile(plugin.backupDir().resolve(p.getProperty("file")).toFile())) {
                for (ZipEntry e : Collections.list(zip.entries())) {
                    Path rel = Path.of(e.getName()).normalize();
                    if (e.isDirectory() || rel.isAbsolute() || rel.startsWith("..")) continue;
                    if (!worlds.contains(rel.getName(0).toString())) continue;
                    String n = rel.getFileName().toString();
                    // level.dat is already in memory at this point, so it is not restored
                    if (n.startsWith("level.dat") || (region != null && !n.equals(region))) continue;
                    Path out = staging.resolve(rel);
                    Files.createDirectories(out.getParent());
                    try (InputStream in = zip.getInputStream(e)) { Files.copy(in, out); }
                    files.add(rel);
                }
            }
            if (files.isEmpty()) throw new IOException("Nothing to restore in this backup");

            // 2. move current files to the safety folder
            Set<Path> targets = new LinkedHashSet<>(files);
            for (String w : worlds) {
                Path dir = root.resolve(w);
                if (!Files.isDirectory(dir)) continue;
                try (Stream<Path> s = Files.walk(dir)) {
                    s.filter(Files::isRegularFile)
                     .filter(f -> f.toString().endsWith(".mca") || f.toString().endsWith(".mcc"))
                     .filter(f -> region == null || f.getFileName().toString().equals(region))
                     .forEach(f -> targets.add(root.relativize(f)));
                }
            }
            for (Path rel : targets) {
                Path current = root.resolve(rel);
                if (!Files.exists(current)) continue;
                Path keep = safety.resolve("old").resolve(rel);
                Files.createDirectories(keep.getParent());
                Files.move(current, keep);
                moved.add(rel);
            }

            // 3. put backup files in place
            for (Path rel : files) {
                Path dest = root.resolve(rel);
                Files.createDirectories(dest.getParent());
                Files.move(staging.resolve(rel), dest);
                added.add(rel);
            }
            plugin.getLogger().info("Restore complete. Old files are in " + safety);
        } catch (Exception e) {
            plugin.getLogger().severe("Restore failed, rolling back: " + e);
            try {
                for (Path rel : added) Files.deleteIfExists(root.resolve(rel));
                for (Path rel : moved) Files.move(safety.resolve("old").resolve(rel), root.resolve(rel));
            } catch (IOException io) {
                plugin.getLogger().severe("ROLLBACK FAILED. Stop the server and copy files from " + safety + ": " + io);
            }
        }
    }
}

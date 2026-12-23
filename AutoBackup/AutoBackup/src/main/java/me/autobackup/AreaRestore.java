package me.autobackup;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.extent.clipboard.BlockArrayClipboard;
import com.sk89q.worldedit.function.operation.ForwardExtentCopy;
import com.sk89q.worldedit.function.operation.Operations;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.session.ClipboardHolder;
import org.bukkit.*;
import org.bukkit.entity.Player;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;
import java.util.zip.*;

final class AreaRestore {
    private static final long MAX_BLOCKS = 500_000;
    private final AutoBackupPlugin plugin;
    private final Map<UUID, Location[]> selections = new HashMap<>();
    private EditSession last;
    private World lastWorld;
    private boolean busy;

    AreaRestore(AutoBackupPlugin plugin) { this.plugin = plugin; }

    void select(Player p, int index) {
        selections.computeIfAbsent(p.getUniqueId(), k -> new Location[2])[index] = p.getLocation();
        p.sendMessage("pos" + (index + 1) + " set.");
    }

    void restore(Player p, String file) throws IOException {
        Location[] s = selections.get(p.getUniqueId());
        if (s == null || s[0] == null || s[1] == null || !s[0].getWorld().equals(s[1].getWorld()))
            throw new IOException("Set pos1 and pos2 in the same world first");
        if (busy) throw new IOException("Another restore is running");
        Path zip = plugin.backupDir().resolve(file);
        if (!file.matches("backup-[\\d_-]{19}\\.zip") || !Files.exists(zip)) throw new IOException("Backup not found");

        World target = s[0].getWorld();
        BlockVector3 a = BlockVector3.at(s[0].getBlockX(), s[0].getBlockY(), s[0].getBlockZ());
        BlockVector3 b = BlockVector3.at(s[1].getBlockX(), s[1].getBlockY(), s[1].getBlockZ());
        BlockVector3 min = a.getMinimum(b), max = a.getMaximum(b);
        long volume = (long) (max.x() - min.x() + 1) * (max.y() - min.y() + 1) * (max.z() - min.z() + 1);
        if (volume > MAX_BLOCKS) throw new IOException("Area too big (max " + MAX_BLOCKS + " blocks)");

        Set<String> regions = new HashSet<>();
        for (int x = min.x() >> 9; x <= max.x() >> 9; x++)
            for (int z = min.z() >> 9; z <= max.z() >> 9; z++) regions.add("r." + x + "." + z + ".mca");

        String worldName = target.getName();
        String tempName = "abrestore_" + System.currentTimeMillis();
        Path temp = Bukkit.getWorldContainer().toPath().resolve(tempName);
        busy = true;
        p.sendMessage("Reading backup...");
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                extract(zip, worldName, regions, temp);
                Bukkit.getScheduler().runTask(plugin, () -> paste(p, target, temp, min, max));
            } catch (IOException e) {
                delete(temp);
                Bukkit.getScheduler().runTask(plugin, () -> { busy = false; p.sendMessage("Error: " + e.getMessage()); });
            }
        });
    }

    private void extract(Path zipPath, String world, Set<String> regions, Path temp) throws IOException {
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            for (ZipEntry e : Collections.list(zip.entries())) {
                Path rel = Path.of(e.getName()).normalize();
                if (e.isDirectory() || rel.getNameCount() < 2 || !rel.getName(0).toString().equals(world)) continue;
                String n = rel.getFileName().toString();
                // uid.dat is skipped on purpose: two worlds cannot share an id
                if (!n.equals("level.dat") && !regions.contains(n) && !n.endsWith(".mcc")) continue;
                Path out = temp.resolve(rel.subpath(1, rel.getNameCount()));
                Files.createDirectories(out.getParent());
                try (InputStream in = zip.getInputStream(e)) { Files.copy(in, out); }
            }
        }
        if (!Files.exists(temp)) throw new IOException("This world is not in the backup");
    }

    private void paste(Player p, World target, Path temp, BlockVector3 min, BlockVector3 max) {
        World source = null;
        try {
            source = new WorldCreator(temp.getFileName().toString()).environment(target.getEnvironment()).createWorld();
            if (source == null) throw new IOException("Could not load backup world");
            source.setAutoSave(false);
            for (int cx = min.x() >> 4; cx <= max.x() >> 4; cx++)
                for (int cz = min.z() >> 4; cz <= max.z() >> 4; cz++)
                    if (!source.isChunkGenerated(cx, cz)) throw new IOException("Part of this area did not exist in that backup");

            CuboidRegion region = new CuboidRegion(BukkitAdapter.adapt(source), min, max);
            BlockArrayClipboard clip = new BlockArrayClipboard(region);
            try (EditSession read = WorldEdit.getInstance().newEditSession(BukkitAdapter.adapt(source))) {
                ForwardExtentCopy copy = new ForwardExtentCopy(read, region, clip, min);
                copy.setCopyingEntities(false);
                Operations.complete(copy);
            }
            try (EditSession write = WorldEdit.getInstance().newEditSession(BukkitAdapter.adapt(target))) {
                last = write;
                lastWorld = target;
                Operations.complete(new ClipboardHolder(clip).createPaste(write).to(min).ignoreAirBlocks(false).build());
            }
            p.sendMessage("Area restored. Use /backup undo if needed.");
        } catch (Exception e) {
            p.sendMessage("Error: " + e.getMessage());
        } finally {
            if (source == null || Bukkit.unloadWorld(source, false)) delete(temp);
            busy = false;
        }
    }

    void undo() throws IOException {
        if (last == null) throw new IOException("Nothing to undo");
        try (EditSession session = WorldEdit.getInstance().newEditSession(BukkitAdapter.adapt(lastWorld))) {
            last.undo(session);
        }
        last = null;
    }

    private void delete(Path dir) {
        if (!Files.exists(dir)) return;
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
        } catch (IOException e) {
            plugin.getLogger().warning("Could not delete " + dir);
        }
    }
}

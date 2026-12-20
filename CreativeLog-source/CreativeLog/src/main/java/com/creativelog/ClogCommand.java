package com.creativelog;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

public class ClogCommand implements CommandExecutor, TabCompleter {

    private interface Job {
        List<Component> run() throws Exception;
    }

    private record Pending(int days, List<Path> files, long expires) {}

    private static final int PER_PAGE = 15;
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final List<String> SUBS = List.of("view", "search", "list", "purge", "confirm", "cancel", "reload");

    private final CreativeLog plugin;
    private final LogManager lm;
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();

    ClogCommand(CreativeLog plugin, LogManager lm) {
        this.plugin = plugin;
        this.lm = lm;
    }

    private static Component c(NamedTextColor col, String t) {
        return Component.text(t, col);
    }

    private static List<Component> one(NamedTextColor col, String t) {
        return List.of(c(col, t));
    }

    private void async(CommandSender s, Job job) {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            List<Component> out;
            try {
                out = job.run();
            } catch (Exception e) {
                out = one(NamedTextColor.RED, "Error: " + e.getMessage());
            }
            List<Component> fo = out;
            Bukkit.getScheduler().runTask(plugin, () -> { for (Component x : fo) s.sendMessage(x); });
        });
    }

    private static String key(CommandSender s) {
        return s instanceof Player p ? p.getUniqueId().toString() : "CONSOLE";
    }

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (!s.hasPermission("creativelog.admin")) {
            s.sendMessage(c(NamedTextColor.RED, "Tomar permission nai."));
            return true;
        }
        if (a.length == 0) {
            help(s);
            return true;
        }
        switch (a[0].toLowerCase(Locale.ROOT)) {
            case "view" -> view(s, a);
            case "search" -> search(s, a);
            case "list" -> list(s, a);
            case "purge" -> purge(s, a);
            case "confirm" -> confirm(s);
            case "cancel" -> {
                s.sendMessage(pending.remove(key(s)) != null
                        ? c(NamedTextColor.GREEN, "Purge cancel kora hoise.")
                        : c(NamedTextColor.GRAY, "Cancel korar moto kichu nai."));
            }
            case "reload" -> {
                lm.reload();
                s.sendMessage(c(NamedTextColor.GREEN, "Config reload hoise."));
            }
            default -> help(s);
        }
        return true;
    }

    private void help(CommandSender s) {
        s.sendMessage(c(NamedTextColor.GOLD, "CreativeLog commands:"));
        for (String l : List.of(
                "/clog view <player> [today|yyyy-MM-dd] [page]  - ek din er log (page 1 = shobcheye notun)",
                "/clog search <player> <keyword>  - player er log e khoj (notun 20 ta match)",
                "/clog list [player]  - log thaka player / date er list",
                "/clog purge <days>  - <days> er cheye purano log delete (confirm lagbe)",
                "/clog confirm | cancel  - purge confirm / cancel",
                "/clog reload  - config reload")) {
            s.sendMessage(c(NamedTextColor.GRAY, l));
        }
    }

    // ------------------------------------------------------------ view

    private void view(CommandSender s, String[] a) {
        if (a.length < 2) {
            s.sendMessage(c(NamedTextColor.RED, "Use: /clog view <player> [today|yyyy-MM-dd] [page]"));
            return;
        }
        String name = a[1];
        String date = lm.today().toString();
        int page = 1;
        if (a.length >= 3) {
            if (DATE.matcher(a[2]).matches()) date = a[2];
            else if (!a[2].equalsIgnoreCase("today")) page = parseInt(a[2], 1);
        }
        if (a.length >= 4) page = parseInt(a[3], 1);
        final String d = date;
        final int pg = Math.max(1, page);

        async(s, () -> {
            lm.flushFiles();
            String folder = lm.findFolder(name);
            if (folder == null) return one(NamedTextColor.RED, name + " er kono log paoa jay nai.");
            Path f = lm.logsDir.resolve(folder).resolve(d + ".log");
            if (!Files.exists(f)) return one(NamedTextColor.RED, folder + " er " + d + " din e kono log nai. (/clog list " + folder + ")");
            List<String> lines = Files.readAllLines(f);
            int pages = (lines.size() + PER_PAGE - 1) / PER_PAGE;
            int p = Math.min(pg, pages);
            int end = lines.size() - (p - 1) * PER_PAGE;
            int start = Math.max(0, end - PER_PAGE);
            List<Component> out = new ArrayList<>();
            out.add(c(NamedTextColor.GOLD, "== " + folder + " | " + d + " | page " + p + "/" + pages
                    + " (" + lines.size() + " lines) =="));
            for (String l : lines.subList(start, end)) out.add(c(NamedTextColor.GRAY, l));
            if (p < pages) out.add(c(NamedTextColor.DARK_GRAY, "purano dekhte: /clog view " + folder + " " + d + " " + (p + 1)));
            return out;
        });
    }

    // ------------------------------------------------------------ search

    private void search(CommandSender s, String[] a) {
        if (a.length < 3) {
            s.sendMessage(c(NamedTextColor.RED, "Use: /clog search <player> <keyword>"));
            return;
        }
        String name = a[1];
        String kw = String.join(" ", Arrays.copyOfRange(a, 2, a.length)).toLowerCase(Locale.ROOT);
        async(s, () -> {
            lm.flushFiles();
            String folder = lm.findFolder(name);
            if (folder == null) return one(NamedTextColor.RED, name + " er kono log paoa jay nai.");
            List<String> dates = new ArrayList<>(lm.dates(folder));
            Collections.reverse(dates);
            List<String> hits = new ArrayList<>();
            outer:
            for (String d : dates) {
                List<String> lines = Files.readAllLines(lm.logsDir.resolve(folder).resolve(d + ".log"));
                for (int i = lines.size() - 1; i >= 0; i--) {
                    if (lines.get(i).toLowerCase(Locale.ROOT).contains(kw)) {
                        hits.add(lines.get(i));
                        if (hits.size() >= 20) break outer;
                    }
                }
            }
            if (hits.isEmpty()) return one(NamedTextColor.RED, "\"" + kw + "\" paoa jay nai (" + folder + ").");
            Collections.reverse(hits);
            List<Component> out = new ArrayList<>();
            out.add(c(NamedTextColor.GOLD, "== " + folder + " | \"" + kw + "\" | notun " + hits.size() + " ta match =="));
            for (String l : hits) out.add(c(NamedTextColor.GRAY, l));
            return out;
        });
    }

    // ------------------------------------------------------------ list

    private void list(CommandSender s, String[] a) {
        async(s, () -> {
            lm.flushFiles();
            List<Component> out = new ArrayList<>();
            if (a.length >= 2) {
                String folder = lm.findFolder(a[1]);
                if (folder == null) return one(NamedTextColor.RED, a[1] + " er kono log paoa jay nai.");
                List<String> d = lm.dates(folder);
                out.add(c(NamedTextColor.GOLD, "== " + folder + " | " + d.size() + " din er log =="));
                out.add(c(NamedTextColor.GRAY, String.join(", ", d.subList(Math.max(0, d.size() - 30), d.size()))));
                return out;
            }
            List<String> folders = lm.playerFolders();
            out.add(c(NamedTextColor.GOLD, "== Log thaka player: " + folders.size() + " =="));
            out.add(c(NamedTextColor.GRAY, folders.isEmpty() ? "(kono log nai)" : String.join(", ", folders)));
            return out;
        });
    }

    // ------------------------------------------------------------ purge (onumoti shoho)

    private void purge(CommandSender s, String[] a) {
        if (a.length < 2) {
            s.sendMessage(c(NamedTextColor.RED, "Use: /clog purge <days>   (jemon /clog purge 30)"));
            return;
        }
        int days = Math.max(1, parseInt(a[1], 30));
        async(s, () -> {
            lm.flushFiles();
            List<Path> old = lm.oldFiles(days);
            if (old.isEmpty()) return one(NamedTextColor.GREEN, days + " diner cheye purano kono log nai.");
            long size = 0;
            Set<String> players = new TreeSet<>();
            for (Path p : old) {
                try {
                    size += Files.size(p);
                } catch (IOException ignored) {
                }
                players.add(p.getParent().getFileName().toString());
            }
            pending.put(key(s), new Pending(days, old, System.currentTimeMillis() + 60_000));
            return List.of(
                    c(NamedTextColor.YELLOW, "Delete hobe: " + old.size() + " ta file (" + (size / 1024) + " KB), "
                            + players.size() + " jon player er, " + days + " diner cheye purano."),
                    c(NamedTextColor.YELLOW, "Player: " + String.join(", ", players)),
                    c(NamedTextColor.RED, "Delete korle ar ferot ashbe na. Onumoti dite 60 sec er moddhe: /clog confirm  (bad dite: /clog cancel)"));
        });
    }

    private void confirm(CommandSender s) {
        Pending p = pending.remove(key(s));
        if (p == null || System.currentTimeMillis() > p.expires()) {
            s.sendMessage(c(NamedTextColor.RED, "Confirm korar moto kono purge nai (ba 60 sec shesh). Abar /clog purge <days> dao."));
            return;
        }
        String who = s.getName();
        async(s, () -> {
            int n = lm.deleteFiles(p.files());
            String text = who + " purge korse: " + n + " ta log file delete (" + p.days() + " diner cheye purano)";
            plugin.getLogger().info(text);
            lm.discordNotice(text);
            return one(NamedTextColor.GREEN, n + " ta log file delete hoise.");
        });
    }

    // ------------------------------------------------------------ misc

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String alias, String[] a) {
        if (!s.hasPermission("creativelog.admin")) return List.of();
        List<String> opts = new ArrayList<>();
        if (a.length == 1) {
            opts.addAll(SUBS);
        } else if (a.length == 2 && List.of("view", "search", "list").contains(a[0].toLowerCase(Locale.ROOT))) {
            opts.addAll(lm.playerFolders());
        } else if (a.length == 3 && a[0].equalsIgnoreCase("view")) {
            opts.add("today");
            String f = lm.findFolder(a[1]);
            if (f != null) opts.addAll(lm.dates(f));
        }
        String last = a[a.length - 1].toLowerCase(Locale.ROOT);
        return opts.stream().filter(o -> o.toLowerCase(Locale.ROOT).startsWith(last)).toList();
    }
}

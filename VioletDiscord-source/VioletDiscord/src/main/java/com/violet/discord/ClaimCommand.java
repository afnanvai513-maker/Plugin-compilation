package com.violet.discord;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class ClaimCommand implements CommandExecutor, TabCompleter {

    private final VioletDiscord plugin;
    private final ClaimManager m;

    public ClaimCommand(VioletDiscord plugin, ClaimManager m) { this.plugin = plugin; this.m = m; }

    private static Integer id(String s) {
        try { return Integer.parseInt(s.replace("#", "")); } catch (NumberFormatException e) { return null; }
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        String sub = a.length == 0 ? "mode" : a[0].toLowerCase(Locale.ROOT);
        boolean admin = s.hasPermission(ClaimManager.ADMIN);

        // staff commands (console allowed except view)
        if (sub.equals("give") || sub.equals("requests") || sub.equals("approve") || sub.equals("deny") || sub.equals("view")) {
            if (!admin) { m.tell(s, "&cYou are not allowed to do that."); return true; }
            switch (sub) {
                case "give" -> {
                    if (a.length < 3) { m.tell(s, "Usage: /claim give <player> <blocks>  (negative removes)"); return true; }
                    try { m.give(s, a[1], Long.parseLong(a[2])); } catch (NumberFormatException e) { m.tell(s, "&cBlocks must be a number."); }
                }
                case "requests" -> m.requestsList(s);
                case "approve", "deny", "view" -> {
                    Integer id = a.length > 1 ? id(a[1]) : (sub.equals("view") ? null : m.singleRequest());
                    if (id == null) { m.tell(s, "Usage: /claim " + sub + " <request id>"); return true; }
                    if (sub.equals("approve")) m.approve(s, id);
                    else if (sub.equals("deny")) m.deny(s, id, a.length > 2 ? String.join(" ", Arrays.copyOfRange(a, 2, a.length)) : "");
                    else if (s instanceof Player p) m.view(p, id);
                    else m.tell(s, "Players only.");
                }
            }
            return true;
        }

        if (!(s instanceof Player p)) { s.sendMessage(plugin.legacy(plugin.msg("players-only"))); return true; }
        switch (sub) {
            case "mode" -> m.claimMode(p);
            case "confirm", "create", "request" -> m.confirm(p);
            case "cancel" -> m.cancelMode(p);
            case "pos1" -> m.setPos(p, 1);
            case "pos2" -> m.setPos(p, 2);
            case "list" -> m.list(p);
            case "info" -> m.info(p);
            case "show" -> m.tell(p, "Hold a &fstick&7 to see the claimed areas around you.");
            case "delete" -> m.delete(p);
            case "blocks" -> m.blocks(p);
            case "trust", "untrust" -> {
                if (a.length < 2) m.tell(p, "Usage: /claim " + sub + " <player>");
                else m.trust(p, a[1], sub.equals("trust"));
            }
            default -> m.tell(p, "/claim (then click corners) | confirm | cancel | list | info | delete | trust <p> | untrust <p> | blocks");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        if (a.length != 1) return List.of();
        List<String> subs = new ArrayList<>(List.of("confirm", "cancel", "pos1", "pos2", "list", "info", "delete", "trust", "untrust", "blocks"));
        if (s.hasPermission(ClaimManager.ADMIN)) subs.addAll(List.of("give", "requests", "view", "approve", "deny"));
        subs.removeIf(x -> !x.startsWith(a[0].toLowerCase(Locale.ROOT)));
        return subs;
    }
}

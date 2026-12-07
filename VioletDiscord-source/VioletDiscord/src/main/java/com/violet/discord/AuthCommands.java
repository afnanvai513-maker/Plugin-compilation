package com.violet.discord;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** /register, /login, /changepass */
public final class AuthCommands implements CommandExecutor {

    private final VioletDiscord plugin;
    private final Map<UUID, Integer> attempts = new ConcurrentHashMap<>();

    public AuthCommands(VioletDiscord plugin) { this.plugin = plugin; }

    private void send(Player p, String key) { p.sendMessage(plugin.legacy(plugin.msg("prefix") + plugin.msg(key))); }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (!(s instanceof Player p)) {
            s.sendMessage(plugin.legacy(plugin.msg("players-only")));
            return true;
        }
        UUID u = p.getUniqueId();
        VerifyStore st = plugin.store();
        int min = plugin.getConfig().getInt("login.min-password-length", 4);

        switch (c.getName().toLowerCase()) {
            case "register" -> {
                if (!st.isLinked(u)) { send(p, "not-verified"); return true; }
                if (st.hasPassword(u)) { send(p, "already-registered"); return true; }
                if (a.length < 2) { send(p, "register-usage"); return true; }
                if (!a[0].equals(a[1])) { send(p, "pass-mismatch"); return true; }
                if (a[0].length() < min) {
                    p.sendMessage(plugin.legacy(plugin.msg("prefix") + plugin.msg("pass-short").replace("{min}", String.valueOf(min))));
                    return true;
                }
                st.setPassword(u, a[0]);
                plugin.rememberSession(p);
                plugin.release(p);   // un-freeze + restore location if they were held
                send(p, "register-success");
            }
            case "login" -> {
                if (!plugin.frozen().contains(u)) { send(p, "already-logged-in"); return true; }
                if (!st.hasPassword(u)) { send(p, "register-required"); return true; }
                if (a.length < 1) { send(p, "login-usage"); return true; }
                if (st.checkPassword(u, a[0])) {
                    attempts.remove(u);
                    plugin.rememberSession(p);
                    plugin.release(p);
                    send(p, "login-success");
                } else {
                    int max = plugin.getConfig().getInt("login.max-attempts", 5);
                    int n = attempts.merge(u, 1, Integer::sum);
                    if (max > 0 && n >= max) {
                        attempts.remove(u);
                        p.kick(plugin.legacy(plugin.msg("kick-login-attempts")));
                    } else {
                        p.sendMessage(plugin.legacy(plugin.msg("prefix")
                                + plugin.msg("login-wrong").replace("{left}", String.valueOf(Math.max(0, max - n)))));
                    }
                }
            }
            default -> { // changepass
                if (plugin.frozen().contains(u)) { send(p, "must-login"); return true; }
                if (!st.isLinked(u)) { send(p, "not-verified"); return true; }
                if (a.length < 1) { send(p, "changepass-usage"); return true; }
                if (a[0].equalsIgnoreCase("off")) {
                    if (plugin.getConfig().getBoolean("login.require-password", false)) { send(p, "pass-required-server"); return true; }
                    st.setPassword(u, null);
                    send(p, "pass-disabled");
                    return true;
                }
                if (a[0].length() < min) {
                    p.sendMessage(plugin.legacy(plugin.msg("prefix") + plugin.msg("pass-short").replace("{min}", String.valueOf(min))));
                    return true;
                }
                st.setPassword(u, a[0]);
                send(p, "pass-changed");
            }
        }
        return true;
    }
}

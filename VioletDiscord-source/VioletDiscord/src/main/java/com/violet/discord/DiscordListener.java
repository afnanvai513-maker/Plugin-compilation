package com.violet.discord;

import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.events.guild.member.GuildMemberRemoveEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class DiscordListener extends ListenerAdapter {

    private final VioletDiscord plugin;

    public DiscordListener(VioletDiscord plugin) { this.plugin = plugin; }

    // ---------- chat + console ----------
    @Override
    public void onMessageReceived(MessageReceivedEvent e) {
        if (!e.isFromGuild() || e.getAuthor().isBot() || e.isWebhookMessage()) return;
        String cid = e.getChannel().getId();
        var cfg = plugin.getConfig();
        if (cid.equals(cfg.getString("channels.chat")) && cfg.getBoolean("chat.enabled", true)) {
            relayChat(e);
        } else if (cid.equals(cfg.getString("channels.console"))
                && cfg.getBoolean("console.enabled", true) && cfg.getBoolean("console.accept-commands", true)) {
            runConsole(e);
        } else if (cid.equals(cfg.getString("channels.verify")) && cfg.getBoolean("require-link.delete-verify-chat", true)) {
            cleanVerify(e);
        }
    }

    /** Normal messages in #verify are deleted at once (someone may have typed a code/password in chat). */
    private void cleanVerify(MessageReceivedEvent e) {
        Member m = e.getMember();
        if (m != null && m.hasPermission(Permission.MESSAGE_MANAGE)) return;   // staff may post
        e.getMessage().delete().queue(null, t -> {});
        e.getChannel().sendMessage(e.getAuthor().getAsMention() + " ⚠️ Use the **/verify** command here. Never type your code or password in normal chat - "
                        + "if you did, change your password in game with /changepass.")
                .queue(msg -> msg.delete().queueAfter(10, TimeUnit.SECONDS, null, t -> {}), t -> {});
    }

    private void relayChat(MessageReceivedEvent e) {
        Member m = e.getMember();
        String name = (m != null ? m.getEffectiveName() : e.getAuthor().getName()).replace("&", "").replace("§", "");
        String text = e.getMessage().getContentDisplay().trim();
        if (!e.getMessage().getAttachments().isEmpty()) text = (text + " [attachment]").trim();
        if (text.isEmpty()) return;

        String nameStr = name;
        if (plugin.getConfig().getBoolean("chat.role-colors", true) && m != null && m.getColor() != null)
            nameStr = "&#" + String.format("%06X", m.getColor().getRGB() & 0xFFFFFF) + name;

        String fmt = plugin.getConfig().getString("chat.from-discord-format", "&9[Discord] &f{name} &7» &f{message}");
        String[] parts = fmt.split("\\{message}", 2);
        Component out = plugin.legacy(parts[0].replace("{name}", nameStr))
                .append(Component.text(text, NamedTextColor.WHITE));
        if (parts.length > 1) out = out.append(plugin.legacy(parts[1].replace("{name}", nameStr)));
        final Component fin = out;
        Bukkit.getScheduler().runTask(plugin, () -> Bukkit.broadcast(fin));
    }

    private void runConsole(MessageReceivedEvent e) {
        String raw = e.getMessage().getContentRaw().trim();
        if (raw.startsWith("/")) raw = raw.substring(1).trim();
        if (raw.isEmpty()) return;
        String first = raw.split("\\s+")[0].toLowerCase(Locale.ROOT);
        if (first.contains(":")) first = first.substring(first.indexOf(':') + 1);
        List<String> blocked = plugin.getConfig().getStringList("console.blocked-commands");
        for (String b : blocked) {
            if (b.replace("/", "").trim().equalsIgnoreCase(first)) {
                e.getMessage().reply("⛔ That command is blocked from Discord.").mentionRepliedUser(false).queue();
                return;
            }
        }
        final String cmd = raw;
        Bukkit.getScheduler().runTask(plugin, () -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd));
    }

    // ---------- /verify ----------
    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent e) {
        if (e.getName().equals("password")) { handlePassword(e); return; }
        if (!e.getName().equals("verify")) return;
        String vc = plugin.getConfig().getString("channels.verify", "");
        if (!e.isFromGuild() || !e.getChannel().getId().equals(vc)) {
            e.reply("❌ You can only use `/verify` in the verify channel" + (vc.matches("\\d+") ? " (<#" + vc + ">)." : "."))
                    .setEphemeral(true).queue();
            return;
        }
        String username = e.getOption("username", OptionMapping::getAsString);
        String code = e.getOption("code", OptionMapping::getAsString);
        String password = e.getOption("password", OptionMapping::getAsString);
        if (username == null || code == null || !code.trim().matches("\\d{4}")) {
            e.reply("❌ The code must be exactly 4 digits.").setEphemeral(true).queue();
            return;
        }
        if (password != null && password.isBlank()) password = null;

        VerifyStore.Result r = plugin.store().verify(username.trim(), code.trim(), password, e.getUser().getId());
        e.reply(r.message()).setEphemeral(true).queue();

        if (r.ok()) {
            String rid = plugin.getConfig().getString("require-link.verified-role-id", "");
            if (rid.matches("\\d+") && !rid.matches("0+")) {
                Guild g = e.getGuild();
                Role role = g.getRoleById(rid);
                if (role != null) {
                    g.addRoleToMember(e.getUser(), role).queue(null,
                            t -> plugin.getLogger().warning("Could not assign verified role: " + t.getMessage()));
                } else {
                    plugin.getLogger().warning("verified-role-id not found in guild.");
                }
            }
        }
    }

    // ---------- /password (set or change the in-game password from Discord) ----------
    private void handlePassword(SlashCommandInteractionEvent e) {
        String vc = plugin.getConfig().getString("channels.verify", "");
        if (!e.isFromGuild() || !e.getChannel().getId().equals(vc)) {
            e.reply("❌ Use `/password` in the verify channel" + (vc.matches("\\d+") ? " (<#" + vc + ">)." : ".")).setEphemeral(true).queue();
            return;
        }
        String username = e.getOption("username", OptionMapping::getAsString);
        String pw = e.getOption("password", OptionMapping::getAsString);
        int min = plugin.getConfig().getInt("login.min-password-length", 4);
        if (username == null || pw == null || pw.length() < min) {
            e.reply("❌ Password must be at least " + min + " characters.").setEphemeral(true).queue();
            return;
        }
        UUID u = plugin.store().uuidOf(e.getUser().getId(), username.trim());
        if (u == null) { e.reply("❌ No Minecraft account with that name is linked to your Discord.").setEphemeral(true).queue(); return; }
        plugin.store().setPassword(u, pw);
        e.reply("✅ Password updated for **" + username.trim() + "**. Use `/login <password>` in game if you ever need it.").setEphemeral(true).queue();
    }

    // ---------- login approval buttons (sent as a DM) ----------
    private void handleLogin(ButtonInteractionEvent e, String[] id) {
        UUID uuid = plugin.loginTokens().get(id[2]);
        if (uuid == null) { e.reply("⌛ This login request has expired.").setEphemeral(true).queue(); return; }
        if (!e.getUser().getId().equals(plugin.store().discordId(uuid))) {
            e.reply("❌ This is not your account.").setEphemeral(true).queue();
            return;
        }
        plugin.loginTokens().remove(id[2]);
        final boolean allow = id[1].equals("allow");
        final String content = e.getMessage().getContentRaw();
        final long lockMin = plugin.getConfig().getLong("login.deny-lock-minutes", 10);
        e.deferEdit().queue();
        Bukkit.getScheduler().runTask(plugin, () -> {
            Player p = Bukkit.getPlayer(uuid);
            String status;
            boolean handled = true;
            if (p == null || !plugin.frozen().contains(uuid)) {
                status = "⌛ Expired - that login attempt is over.";
            } else if (allow) {
                plugin.rememberSession(p);
                plugin.release(p);
                p.sendMessage(plugin.legacy(plugin.msg("prefix") + plugin.msg("login-success")));
                status = "✅ Allowed - you are logged in.";
            } else {
                plugin.store().lock(uuid, lockMin);
                p.kick(plugin.legacy(plugin.msg("kick-login-denied")));
                status = "❌ Denied - this account is locked for " + lockMin + " minutes.";
            }
            e.getHook().editOriginal(content + "\n" + status).setComponents().queue();
        });
    }

    // ---------- claim request buttons (channels.claims) ----------
    @Override
    public void onButtonInteraction(ButtonInteractionEvent e) {
        String[] id = e.getComponentId().split(":");
        if (id.length == 3 && id[0].equals("login")) { handleLogin(e, id); return; }
        if (id.length != 3 || !id[0].equals("claim")) return;
        var cfg = plugin.getConfig();
        if (!e.isFromGuild() || !e.getChannel().getId().equals(cfg.getString("channels.claims", ""))) {
            e.reply("❌ Not allowed here.").setEphemeral(true).queue();
            return;
        }
        Member m = e.getMember();
        List<String> staffRoles = cfg.getStringList("claims.discord-staff-role-ids");
        boolean staff = m != null && (m.hasPermission(Permission.MANAGE_SERVER)
                || m.getRoles().stream().anyMatch(r -> staffRoles.contains(r.getId())));
        if (!staff) { e.reply("❌ Only staff can do that.").setEphemeral(true).queue(); return; }
        final int rid;
        try { rid = Integer.parseInt(id[2]); } catch (NumberFormatException ex) { return; }
        final boolean approve = id[1].equals("approve");
        final String by = e.getUser().getName();
        final String content = e.getMessage().getContentRaw();
        e.deferEdit().queue();
        Bukkit.getScheduler().runTask(plugin, () -> {
            boolean exists = plugin.claims().hasRequest(rid), done = false;
            if (exists) {
                done = approve ? plugin.claims().approve(Bukkit.getConsoleSender(), rid)
                               : plugin.claims().deny(Bukkit.getConsoleSender(), rid, "");
            }
            String status = !exists ? "⚠️ Already handled."
                    : !done ? "⚠️ Could not approve (area overlaps another claim) - deny it instead."
                    : (approve ? "✅ Approved by " : "❌ Denied by ") + by;
            var action = e.getHook().editOriginal(content + "\n" + status);
            if (!exists || done) action = action.setComponents();
            action.queue();
        });
    }

    // ---------- leave -> unlink + kick ----------
    @Override
    public void onGuildMemberRemove(GuildMemberRemoveEvent e) {
        Guild g = plugin.guild();
        if (g == null || !g.getId().equals(e.getGuild().getId())) return;
        List<UUID> removed = plugin.store().unlinkDiscord(e.getUser().getId());
        if (removed.isEmpty()) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            for (UUID u : removed) {
                plugin.frozen().remove(u);
                Player p = Bukkit.getPlayer(u);
                if (p != null) p.kick(plugin.legacy(plugin.msg("kick-left-discord")));
            }
        });
    }
}

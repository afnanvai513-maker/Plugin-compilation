package com.violet.discord;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

import java.awt.Color;
import java.security.SecureRandom;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;

public final class VioletDiscord extends JavaPlugin {

    private static final LegacyComponentSerializer LEGACY =
            LegacyComponentSerializer.builder().character('&').hexColors().build();

    private volatile JDA jda;
    private VerifyStore store;
    private ClaimManager claims;
    private ConsoleStream console;
    /** Players that have a password and have not run /login yet. */
    private final Set<UUID> frozen = ConcurrentHashMap.newKeySet();
    private final Map<String, UUID> loginTokens = new ConcurrentHashMap<>();
    private static final SecureRandom RNG = new SecureRandom();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        store = new VerifyStore(this);
        claims = new ClaimManager(this);
        Bukkit.getPluginManager().registerEvents(claims, this);
        PvpManager pvp = new PvpManager(this);
        Bukkit.getPluginManager().registerEvents(pvp, this);
        getCommand("pvp").setExecutor(pvp);
        getCommand("pvp").setTabCompleter(pvp);
        Bukkit.getPluginManager().registerEvents(new GameListener(this), this);
        AuthCommands auth = new AuthCommands(this);
        getCommand("login").setExecutor(auth);
        getCommand("changepass").setExecutor(auth);
        getCommand("register").setExecutor(auth);
        ClaimCommand cc = new ClaimCommand(this, claims);
        getCommand("claim").setExecutor(cc);
        getCommand("claim").setTabCompleter(cc);
        getCommand("discord").setExecutor(this);
        Bukkit.getScheduler().runTaskAsynchronously(this, this::startBot);
    }

    @Override
    public void onDisable() {
        if (claims != null) claims.shutdown();
        if (console != null) console.stop();
        JDA j = jda;
        if (j != null) {
            if (getConfig().getBoolean("events.server-stop", true)) {
                TextChannel ch = channel("events");
                if (ch != null) {
                    try {
                        ch.sendMessageEmbeds(new EmbedBuilder()
                                .setColor(parseColor(getConfig().getString("events.server-stop-color", "#ED4245")))
                                .setAuthor(getConfig().getString("events.server-stop-text", "Server stopped / restarting"))
                                .build()).submit().get(5, TimeUnit.SECONDS);
                    } catch (Exception ignored) {}
                }
            }
            j.shutdown();
        }
    }

    private static Color parseColor(String hex) {
        try { return Color.decode(hex); } catch (Exception e) { return Color.GREEN; }
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String l, String[] a) {
        if (a.length > 0 && a[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            s.sendMessage(legacy(msg("prefix") + msg("reloaded")));
        } else {
            s.sendMessage("/discord reload");
        }
        return true;
    }

    private void startBot() {
        String token = getConfig().getString("bot-token", "");
        if (token.isBlank() || token.contains("PUT_YOUR")) {
            getLogger().warning("No bot token set in config.yml - Discord features are disabled.");
            return;
        }
        try {
            JDA j = JDABuilder.createLight(token,
                            EnumSet.of(GatewayIntent.GUILD_MESSAGES, GatewayIntent.MESSAGE_CONTENT, GatewayIntent.GUILD_MEMBERS))
                    .addEventListeners(new DiscordListener(this))
                    .build();
            j.awaitReady();
            this.jda = j;
            Guild g = guild();
            if (g == null) {
                getLogger().warning("Bot is not in the configured guild-id - /verify not registered.");
            } else {
                g.upsertCommand(Commands.slash("verify", "Link your Minecraft account to Discord")
                        .setDefaultPermissions(DefaultMemberPermissions.ENABLED)
                        .addOption(OptionType.STRING, "username", "Your Minecraft username", true)
                        .addOption(OptionType.STRING, "code", "4-digit code shown when you tried to join", true)
                        .addOption(OptionType.STRING, "password", "Optional in-game login password", false)
                ).queue(null, t -> getLogger().warning("Could not register /verify: " + t.getMessage()));
                g.upsertCommand(Commands.slash("password", "Set or change your in-game login password")
                        .setDefaultPermissions(DefaultMemberPermissions.ENABLED)
                        .addOption(OptionType.STRING, "username", "Your Minecraft username", true)
                        .addOption(OptionType.STRING, "password", "New password", true)
                ).queue(null, t -> getLogger().warning("Could not register /password: " + t.getMessage()));
            }
            if (getConfig().getBoolean("console.enabled", true)) {
                console = new ConsoleStream(this);
                console.start();
            }
            getLogger().info("Discord bot connected.");
            if (msg("discord-invite").contains("yourinvite"))
                getLogger().warning("messages.discord-invite in config.yml is still the placeholder - set your real invite link!");
            if (getConfig().getBoolean("events.server-start", true))
                sendEmbed("events", getConfig().getString("events.server-start-text", "Server started"),
                        getConfig().getString("events.server-start-color", "#57F287"), "");
        } catch (Exception e) {
            getLogger().severe("Failed to start Discord bot: " + e.getMessage());
        }
    }

    // ---------- helpers ----------
    public VerifyStore store() { return store; }
    public ClaimManager claims() { return claims; }
    public Map<String, UUID> loginTokens() { return loginTokens; }

    public static String ipOf(Player p) {
        return p.getAddress() != null && p.getAddress().getAddress() != null ? p.getAddress().getAddress().getHostAddress() : "";
    }

    private static String maskIp(String ip) {
        String[] a = ip.split("\\.");
        return a.length == 4 ? a[0] + "." + a[1] + ".x.x" : "hidden";
    }

    /** Ops and players with violetdiscord.login.always-confirm never get a remembered login. */
    public boolean isPrivileged(Player p) { return p.isOp() || p.hasPermission("violetdiscord.login.always-confirm"); }

    public void rememberSession(Player p) {
        int h = getConfig().getInt("login.session-hours", 12);
        if (h > 0 && !isPrivileged(p)) store.saveSession(p.getUniqueId(), ipOf(p), h);
    }

    /** DM the linked Discord user an Allow / Not me button for this login. */
    public void requestLoginApproval(Player p) {
        JDA j = jda;
        String did = store.discordId(p.getUniqueId());
        if (j == null || did == null) { dmFailed(p); return; }
        String token = String.format("%016x", RNG.nextLong());
        loginTokens.put(token, p.getUniqueId());
        String text = "🔐 **Login request** for Minecraft account **" + p.getName() + "**\nIP: `" + maskIp(ipOf(p))
                + "`\nIf this is you press **Allow**. If not, press **Not me**.";
        j.retrieveUserById(did).queue(
                user -> user.openPrivateChannel().queue(
                        ch -> ch.sendMessage(text)
                                .addActionRow(Button.success("login:allow:" + token, "✅ Allow"), Button.danger("login:deny:" + token, "❌ Not me"))
                                .queue(null, t -> dmFailed(p)),
                        t -> dmFailed(p)),
                t -> dmFailed(p));
    }

    private void dmFailed(Player p) {
        Bukkit.getScheduler().runTask(this, () -> {
            if (!p.isOnline() || !frozen.contains(p.getUniqueId())) return;
            if (store.hasPassword(p.getUniqueId())) p.sendMessage(legacy(msg("prefix") + msg("dm-failed-password")));
            else p.kick(legacy(msg("kick-dm-failed")));
        });
    }

    /** Hide the real position: remember it, move the player to the limbo spawn, blind them. */
    public void hideLocation(Player p) {
        if (store.getReturn(p.getUniqueId()) == null) store.saveReturn(p.getUniqueId(), p.getLocation());
        String wn = getConfig().getString("login.limbo-world", "");
        World w = wn.isBlank() ? null : Bukkit.getWorld(wn);
        if (w == null) w = Bukkit.getWorlds().get(0);
        p.teleport(w.getSpawnLocation());
        p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, PotionEffect.INFINITE_DURATION, 0, false, false, false));
    }

    /** Un-freeze, remove blindness and send the player back to where they really were. */
    public void release(Player p) {
        frozen.remove(p.getUniqueId());
        p.removePotionEffect(PotionEffectType.BLINDNESS);
        Location r = store.popReturn(p.getUniqueId());
        if (r != null) p.teleport(r);
    }
    public Set<UUID> frozen() { return frozen; }
    public JDA jda() { return jda; }

    public Component legacy(String s) { return LEGACY.deserialize(s == null ? "" : s); }

    public String msg(String key) { return getConfig().getString("messages." + key, ""); }

    public Guild guild() {
        JDA j = jda;
        if (j == null) return null;
        String id = getConfig().getString("guild-id", "");
        if (id.matches("\\d+") && !id.matches("0+")) return j.getGuildById(id);
        return j.getGuilds().isEmpty() ? null : j.getGuilds().get(0);
    }

    public TextChannel channel(String key) {
        JDA j = jda;
        String id = getConfig().getString("channels." + key, "");
        if (j == null || !id.matches("\\d+")) return null;
        return j.getTextChannelById(id);
    }

    public void sendText(String channelKey, String text) {
        TextChannel ch = channel(channelKey);
        if (ch == null || text.isBlank()) return;
        ch.sendMessage(text).setAllowedMentions(EnumSet.noneOf(Message.MentionType.class)).queue(null, t -> {});
    }

    /** Claim request in channels.claims with Approve / Deny buttons. */
    public void sendClaimRequest(String text, int id) {
        TextChannel ch = channel("claims");
        if (ch == null) return;
        ch.sendMessage(text).setAllowedMentions(EnumSet.noneOf(Message.MentionType.class))
                .addActionRow(Button.success("claim:approve:" + id, "Approve"), Button.danger("claim:deny:" + id, "Deny"))
                .queue(null, t -> {});
    }

    public void sendEmbed(String channelKey, String text, String hexColor, String name) {
        TextChannel ch = channel(channelKey);
        if (ch == null) return;
        Color color = parseColor(hexColor);
        String head = getConfig().getString("events.head-url", "").replace("{name}", name);
        EmbedBuilder eb = new EmbedBuilder().setColor(color);
        if (head.isBlank() || name.isEmpty()) eb.setAuthor(text); else eb.setAuthor(text, null, head);
        ch.sendMessageEmbeds(eb.build()).queue(null, t -> {});
    }
}

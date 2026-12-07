package com.violet.discord;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.requests.ErrorResponse;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.*;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

public final class GameListener implements Listener {

    private final VioletDiscord plugin;

    public GameListener(VioletDiscord plugin) { this.plugin = plugin; }

    private boolean frozen(Player p) { return plugin.frozen().contains(p.getUniqueId()); }

    // ================= Pre-login verification =================
    @EventHandler
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        var cfg = plugin.getConfig();
        if (!cfg.getBoolean("require-link.enabled", true)) return;
        UUID uuid = e.getUniqueId();
        if (cfg.getStringList("require-link.bypass-uuids").contains(uuid.toString())) return;

        long lockedMs = plugin.store().lockedUntil(uuid) - System.currentTimeMillis();
        if (lockedMs > 0) {
            e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER,
                    plugin.legacy(plugin.msg("kick-locked").replace("{minutes}", String.valueOf(lockedMs / 60_000 + 1))));
            return;
        }

        Guild g = plugin.guild();
        if (g == null) {
            e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, plugin.legacy(plugin.msg("kick-error")));
            return;
        }
        String did = plugin.store().discordId(uuid);
        if (did != null) {
            try {
                g.retrieveMemberById(did).complete();   // async thread: blocking is fine
                return;                                  // linked and still in the server
            } catch (ErrorResponseException ex) {
                ErrorResponse er = ex.getErrorResponse();
                if (er == ErrorResponse.UNKNOWN_MEMBER || er == ErrorResponse.UNKNOWN_USER) {
                    plugin.store().unlink(uuid);         // left Discord -> fall through to new code
                } else {
                    e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, plugin.legacy(plugin.msg("kick-error")));
                    return;
                }
            } catch (Exception ex) {
                e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, plugin.legacy(plugin.msg("kick-error")));
                return;
            }
        }
        String code = plugin.store().createCode(uuid, e.getName());
        List<String> lines = cfg.getStringList("messages.kick-unverified");
        String text = String.join("\n", lines)
                .replace("{player}", e.getName())
                .replace("{code}", code)
                .replace("{minutes}", String.valueOf(cfg.getLong("require-link.code-expire-minutes", 10)))
                .replace("{invite}", plugin.msg("discord-invite"));
        e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, plugin.legacy(text));
    }

    // ================= Join / quit / advancements =================
    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        UUID u = p.getUniqueId();
        var cfg = plugin.getConfig();
        boolean linked = plugin.store().isLinked(u);
        boolean hasPw = plugin.store().hasPassword(u);
        boolean dm = cfg.getBoolean("login.dm-approval", true);
        boolean session = linked && !plugin.isPrivileged(p) && cfg.getInt("login.session-hours", 12) > 0
                && plugin.store().hasSession(u, VioletDiscord.ipOf(p));
        boolean needs = linked && !session && (dm || hasPw || cfg.getBoolean("login.require-password", false));

        if (needs) {
            plugin.frozen().add(u);
            if (cfg.getBoolean("login.hide-location", true)) plugin.hideLocation(p);
            String pre = plugin.msg("prefix");
            if (dm) {
                plugin.requestLoginApproval(p);
                p.sendMessage(plugin.legacy(pre + plugin.msg("login-dm")));
                if (hasPw) p.sendMessage(plugin.legacy(pre + plugin.msg("login-or-password")));
            } else {
                p.sendMessage(plugin.legacy(pre + plugin.msg(hasPw ? "login-required" : "register-required")));
            }
            int t = cfg.getInt("login.timeout-seconds", 120);
            if (t > 0) {
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (p.isOnline() && plugin.frozen().contains(u))
                        p.kick(plugin.legacy(plugin.msg("kick-login-timeout")));
                }, t * 20L);
            }
        } else {
            plugin.release(p);   // also restores position if the server crashed while they were held
            if (session) p.sendMessage(plugin.legacy(plugin.msg("prefix") + plugin.msg("login-session")));
        }
        plugin.claims().deliverNotices(p);
        if (cfg.getBoolean("events.join", true))
            plugin.sendEmbed("events", cfg.getString("events.join-text", "{name} joined the server").replace("{name}", p.getName()),
                    cfg.getString("events.join-color", "#57F287"), p.getName());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        plugin.release(p);   // put them back at their real location before it is saved
        var cfg = plugin.getConfig();
        if (cfg.getBoolean("events.leave", true))
            plugin.sendEmbed("events", cfg.getString("events.leave-text", "{name} left the server").replace("{name}", p.getName()),
                    cfg.getString("events.leave-color", "#ED4245"), p.getName());
    }

    @EventHandler
    public void onAdvancement(PlayerAdvancementDoneEvent e) {
        var cfg = plugin.getConfig();
        if (!cfg.getBoolean("events.advancements", true)) return;
        Component m = e.message();
        if (m == null) return;
        String text = PlainTextComponentSerializer.plainText().serialize(m);
        if (text.isBlank()) return;
        plugin.sendEmbed("events", text, cfg.getString("events.advancement-color", "#FEE75C"), e.getPlayer().getName());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent e) {
        var cfg = plugin.getConfig();
        if (!cfg.getBoolean("events.death", true)) return;
        Component m = e.deathMessage();
        if (m == null) return;
        String text = PlainTextComponentSerializer.plainText().serialize(m);
        if (text.isBlank()) return;
        plugin.sendEmbed("events", text, cfg.getString("events.death-color", "#99AAB5"), e.getPlayer().getName());
    }

    // ================= Chat (Minecraft -> Discord) =================
    @EventHandler(priority = EventPriority.LOWEST)
    public void onChatFreeze(AsyncChatEvent e) {
        if (frozen(e.getPlayer())) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(plugin.legacy(plugin.msg("prefix") + plugin.msg("must-login")));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChat(AsyncChatEvent e) {
        if (!plugin.getConfig().getBoolean("chat.enabled", true) || frozen(e.getPlayer())) return;
        String msg = PlainTextComponentSerializer.plainText().serialize(e.message());
        String fmt = plugin.getConfig().getString("chat.to-discord-format", "**{name}** » {message}");
        plugin.sendText("chat", fmt.replace("{name}", e.getPlayer().getName()).replace("{message}", msg));
    }

    // ================= Freeze until /login =================
    @EventHandler
    public void onMove(PlayerMoveEvent e) {
        if (!frozen(e.getPlayer())) return;
        Location f = e.getFrom(), t = e.getTo();
        if (t != null && (f.getX() != t.getX() || f.getY() != t.getY() || f.getZ() != t.getZ())) e.setTo(f);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        if (!frozen(e.getPlayer())) return;
        String first = e.getMessage().substring(1).trim().split("\\s+")[0].toLowerCase(Locale.ROOT);
        if (first.contains(":")) first = first.substring(first.indexOf(':') + 1);
        if (!first.equals("login") && !first.equals("register")) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(plugin.legacy(plugin.msg("prefix") + plugin.msg("must-login")));
        }
    }

    @EventHandler public void onInteract(PlayerInteractEvent e) { if (frozen(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onInteractEntity(PlayerInteractEntityEvent e) { if (frozen(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onDrop(PlayerDropItemEvent e) { if (frozen(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onSwap(PlayerSwapHandItemsEvent e) { if (frozen(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onBreak(BlockBreakEvent e) { if (frozen(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onPlace(BlockPlaceEvent e) { if (frozen(e.getPlayer())) e.setCancelled(true); }

    @EventHandler
    public void onPickup(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p && frozen(p)) e.setCancelled(true);
    }

    @EventHandler
    public void onInvClick(InventoryClickEvent e) {
        if (e.getWhoClicked() instanceof Player p && frozen(p)) e.setCancelled(true);
    }

    @EventHandler
    public void onInvDrag(InventoryDragEvent e) {
        if (e.getWhoClicked() instanceof Player p && frozen(p)) e.setCancelled(true);
    }

    @EventHandler
    public void onInvOpen(InventoryOpenEvent e) {
        if (e.getPlayer() instanceof Player p && frozen(p)) e.setCancelled(true);
    }

    @EventHandler
    public void onDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p && frozen(p)) { e.setCancelled(true); return; }
        if (e instanceof EntityDamageByEntityEvent d && d.getDamager() instanceof Player p && frozen(p)) e.setCancelled(true);
    }
}

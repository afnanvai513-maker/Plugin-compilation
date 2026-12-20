package com.creativelog;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCreativeEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.*;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

public class Listeners implements Listener {

    private final CreativeLog plugin;
    private final LogManager lm;

    Listeners(CreativeLog plugin, LogManager lm) {
        this.plugin = plugin;
        this.lm = lm;
    }

    private static boolean cr(Player p) {
        return p.getGameMode() == GameMode.CREATIVE;
    }

    private static String item(ItemStack i) {
        if (i == null || i.getType().isAir()) return null;
        return i.getType().name() + " x" + i.getAmount();
    }

    // ------------------------------------------------------------ commands (shob player, shob mode)

    @EventHandler(priority = EventPriority.MONITOR)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        lm.log(e.getPlayer(), "COMMAND", lm.maskCommand(e.getMessage()) + (e.isCancelled() ? " (cancelled)" : ""), null, true);
    }

    // ------------------------------------------------------------ gamemode / join / quit

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGamemode(PlayerGameModeChangeEvent e) {
        Player p = e.getPlayer();
        GameMode old = p.getGameMode();
        GameMode nw = e.getNewGameMode();
        if (old != GameMode.CREATIVE && nw != GameMode.CREATIVE) return;
        lm.log(p, "GAMEMODE", old.name() + " -> " + nw.name(), null, false);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (cr(p)) lm.log(p, "JOIN", "joined while in creative", null, false);
        if (lm.oldCount > 0 && p.hasPermission("creativelog.admin")) {
            p.sendMessage(Component.text("[CreativeLog] " + lm.oldCount
                    + " ta purano log file ache. /clog purge <din> diye delete korte paro.", NamedTextColor.YELLOW));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        if (cr(e.getPlayer())) lm.log(e.getPlayer(), "QUIT", "left while in creative", null, false);
    }

    // ------------------------------------------------------------ blocks

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Player p = e.getPlayer();
        if (!cr(p)) return;
        lm.log(p, "PLACE_BLOCK", e.getBlockPlaced().getType().name(), e.getBlockPlaced().getLocation(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (!cr(p)) return;
        lm.log(p, "BREAK_BLOCK", e.getBlock().getType().name(), e.getBlock().getLocation(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent e) {
        Player p = e.getPlayer();
        if (!cr(p)) return;
        lm.log(p, "BUCKET_EMPTY", e.getBucket().name(), e.getBlock().getLocation(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent e) {
        Player p = e.getPlayer();
        if (!cr(p)) return;
        lm.log(p, "BUCKET_FILL", e.getBlock().getType().name(), e.getBlock().getLocation(), false);
    }

    // ------------------------------------------------------------ items / inventory

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent e) {
        Player p = e.getPlayer();
        if (!cr(p)) return;
        String it = item(e.getItemDrop().getItemStack());
        if (it != null) lm.log(p, "DROP_ITEM", it, null, false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCreativeInv(InventoryCreativeEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        String it = item(e.getCursor());
        if (it != null) lm.log(p, "GET_ITEM", it, null, false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onContainerClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p) || !cr(p)) return;
        Inventory top = e.getView().getTopInventory();
        InventoryType t = top.getType();
        if (t == InventoryType.CRAFTING || t == InventoryType.CREATIVE) return;
        boolean topClick = e.getClickedInventory() == top;
        if (!topClick && e.getAction() != InventoryAction.MOVE_TO_OTHER_INVENTORY) return;
        String it = item(e.getCurrentItem());
        if (it == null) it = item(e.getCursor());
        if (it == null) return;
        lm.log(p, "CONTAINER", t.name() + " " + e.getAction().name() + " " + it, top.getLocation(), false);
    }

    // ------------------------------------------------------------ special items / entities

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND) return;
        if (e.useItemInHand() == Event.Result.DENY) return;
        ItemStack i = e.getItem();
        Player p = e.getPlayer();
        if (i == null || !cr(p) || e.getClickedBlock() == null) return;
        Material m = i.getType();
        String n = m.name();
        if (n.endsWith("_SPAWN_EGG") || m == Material.FLINT_AND_STEEL || m == Material.FIRE_CHARGE
                || m == Material.END_CRYSTAL || m == Material.TNT_MINECART) {
            lm.log(p, "USE_ITEM", n, e.getClickedBlock().getLocation(), false);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityPlace(EntityPlaceEvent e) {
        Player p = e.getPlayer();
        if (p == null || !cr(p)) return;
        lm.log(p, "PLACE_ENTITY", e.getEntity().getType().name(), e.getEntity().getLocation(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHangingPlace(HangingPlaceEvent e) {
        Player p = e.getPlayer();
        if (p == null || !cr(p)) return;
        lm.log(p, "PLACE_HANGING", e.getEntity().getType().name(), e.getEntity().getLocation(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onKill(EntityDeathEvent e) {
        Player k = e.getEntity().getKiller();
        if (k == null || !cr(k)) return;
        Entity v = e.getEntity();
        String d = v.getType().name() + (v instanceof Player pl ? " (" + pl.getName() + ")" : "");
        lm.log(k, "KILL", d, v.getLocation(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAttackPlayer(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player a) || !(e.getEntity() instanceof Player v) || !cr(a)) return;
        lm.log(a, "ATTACK_PLAYER", v.getName() + " dmg=" + String.format("%.1f", e.getFinalDamage()), v.getLocation(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        Player p = e.getPlayer();
        if (!cr(p)) return;
        Location from = e.getFrom();
        lm.log(p, "TELEPORT", e.getCause().name() + " " + LogManager.fmt(from) + " -> " + LogManager.fmt(e.getTo()), from, false);
    }
}

package com.example.ytmusic;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.List;
import java.util.UUID;

/** Search result chest GUI: 45 gaan per page, left click = play now, right click = add to queue. */
public final class SearchGui implements Listener {
    private static final int PER_PAGE = 45;
    private static final int PREV = 45, INFO = 47, CLOSE = 49, NEXT = 53;

    static final class Holder implements InventoryHolder {
        final UUID player;
        final List<Track> tracks;
        int page = 0;
        Inventory inv;

        Holder(UUID player, List<Track> tracks) {
            this.player = player;
            this.tracks = tracks;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }

        int pages() {
            return Math.max(1, (tracks.size() + PER_PAGE - 1) / PER_PAGE);
        }
    }

    private final MusicCommand cmd;

    public SearchGui(MusicCommand cmd) {
        this.cmd = cmd;
    }

    public void open(Player p, String query, List<Track> tracks) {
        Holder h = new Holder(p.getUniqueId(), tracks);
        String q = query.length() > 28 ? query.substring(0, 28) + "..." : query;
        h.inv = Bukkit.createInventory(h, 54, Component.text("YouTube: " + q));
        fill(h);
        p.openInventory(h.inv);
    }

    private void fill(Holder h) {
        h.inv.clear();
        int start = h.page * PER_PAGE;
        for (int i = 0; i < PER_PAGE && start + i < h.tracks.size(); i++) {
            h.inv.setItem(i, trackItem(h.tracks.get(start + i)));
        }
        if (h.page > 0) h.inv.setItem(PREV, button(Material.ARROW, "Previous page", NamedTextColor.YELLOW));
        if (h.page < h.pages() - 1) h.inv.setItem(NEXT, button(Material.ARROW, "Next page", NamedTextColor.YELLOW));
        h.inv.setItem(CLOSE, button(Material.BARRIER, "Close", NamedTextColor.RED));

        ItemStack info = button(Material.PAPER, "Page " + (h.page + 1) + "/" + h.pages(), NamedTextColor.AQUA);
        ItemMeta m = info.getItemMeta();
        m.lore(List.of(
                plain(h.tracks.size() + " results", NamedTextColor.GRAY),
                plain("Left click: play now", NamedTextColor.GREEN),
                plain("Right click: add to queue", NamedTextColor.YELLOW)));
        info.setItemMeta(m);
        h.inv.setItem(INFO, info);
    }

    private static ItemStack trackItem(Track t) {
        ItemStack it = new ItemStack(Material.NOTE_BLOCK);
        ItemMeta m = it.getItemMeta();
        m.displayName(plain(t.title(), NamedTextColor.WHITE));
        m.lore(List.of(
                plain(t.channel(), NamedTextColor.GRAY),
                plain("Length: " + t.durationText(), NamedTextColor.GRAY),
                Component.empty(),
                plain("Left click: play now", NamedTextColor.GREEN),
                plain("Right click: add to queue", NamedTextColor.YELLOW)));
        it.setItemMeta(m);
        return it;
    }

    private static ItemStack button(Material mat, String name, TextColor color) {
        ItemStack it = new ItemStack(mat);
        ItemMeta m = it.getItemMeta();
        m.displayName(plain(name, color));
        it.setItemMeta(m);
        return it;
    }

    private static Component plain(String s, TextColor color) {
        return Component.text(s, color).decoration(TextDecoration.ITALIC, false);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Holder h)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (e.getClickedInventory() == null || e.getClickedInventory() != e.getView().getTopInventory()) return;

        int slot = e.getSlot();
        if (slot < PER_PAGE) {
            int idx = h.page * PER_PAGE + slot;
            if (idx >= h.tracks.size()) return;
            Session target = cmd.targetSession(p);
            if (target == null) {
                p.closeInventory();
                return;
            }
            boolean now = e.getClick().isLeftClick();
            cmd.queueTrack(p, target, h.tracks.get(idx), now);
            if (now) p.closeInventory();
            return;
        }
        if (slot == PREV && h.page > 0) {
            h.page--;
            fill(h);
        } else if (slot == NEXT && h.page < h.pages() - 1) {
            h.page++;
            fill(h);
        } else if (slot == CLOSE) {
            p.closeInventory();
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Holder) e.setCancelled(true);
    }
}

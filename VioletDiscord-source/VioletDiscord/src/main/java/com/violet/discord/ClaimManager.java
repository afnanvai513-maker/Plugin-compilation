package com.violet.discord;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerEditBookEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Land claims (full height, X/Z rectangles).
 * Flow: /claim -> left/right click two corners with an empty hand -> [CONFIRM] -> book form (name + reason)
 *   -> enough blocks: claimed at once (+ Discord notice); otherwise a request goes to staff (in-game buttons + Discord buttons).
 * Borders are shown with client-side blocks (nothing changes in the real world): hold a stick to see claimed areas.
 */
public final class ClaimManager implements Listener {

    public static final String ADMIN = "violetdiscord.claim.admin";
    public static final String BYPASS = "violetdiscord.claim.bypass";
    private static final int RADIUS = 30;

    public static final class Claim {
        public final int id; public final UUID owner; public final String ownerName, world, name, reason;
        public final int minX, minZ, maxX, maxZ;
        public final Set<UUID> trusted = new HashSet<>();
        Claim(int id, UUID owner, String ownerName, String world, int[] r, String name, String reason) {
            this.id = id; this.owner = owner; this.ownerName = ownerName; this.world = world;
            this.minX = r[0]; this.minZ = r[1]; this.maxX = r[2]; this.maxZ = r[3];
            this.name = name; this.reason = reason;
        }
        public long area() { return (long) (maxX - minX + 1) * (maxZ - minZ + 1); }
        boolean contains(String w, int x, int z) { return world.equals(w) && x >= minX && x <= maxX && z >= minZ && z <= maxZ; }
        boolean overlaps(String w, int a, int b, int c, int d) { return world.equals(w) && a <= maxX && c >= minX && b <= maxZ && d >= minZ; }
        int[] rect() { return new int[]{minX, minZ, maxX, maxZ}; }
    }

    public static final class Request {
        public final int id; public final UUID player; public final String name, world, claimName, reason;
        public final int minX, minZ, maxX, maxZ; public final long playMin, time;
        Request(int id, UUID player, String name, String world, int[] r, String claimName, String reason, long playMin, long time) {
            this.id = id; this.player = player; this.name = name; this.world = world;
            this.minX = r[0]; this.minZ = r[1]; this.maxX = r[2]; this.maxZ = r[3];
            this.claimName = claimName; this.reason = reason; this.playMin = playMin; this.time = time;
        }
        long area() { return (long) (maxX - minX + 1) * (maxZ - minZ + 1); }
        int[] rect() { return new int[]{minX, minZ, maxX, maxZ}; }
    }

    private record Pos(int x, int y, int z) {}
    private static final class Form { final int[] rect; final String world; Form(int[] r, String w) { rect = r; world = w; } }
    private static final class View { final World world; final Map<Pos, Material> blocks; View(World w, Map<Pos, Material> b) { world = w; blocks = b; } }

    private final VioletDiscord plugin;
    private final File file;
    private final YamlConfiguration yml;
    private final NamespacedKey formKey;
    private final List<Claim> claims = new ArrayList<>();
    private final Map<Integer, Request> requests = new LinkedHashMap<>();
    private final Map<UUID, Location> pos1 = new HashMap<>(), pos2 = new HashMap<>();
    private final Set<UUID> mode = new HashSet<>();
    private final Map<UUID, Form> forms = new HashMap<>();
    private final Map<UUID, View> shown = new HashMap<>();
    private int nextClaim = 1, nextRequest = 1;

    public ClaimManager(VioletDiscord plugin) {
        this.plugin = plugin;
        this.formKey = new NamespacedKey(plugin, "claimform");
        plugin.getDataFolder().mkdirs();
        this.file = new File(plugin.getDataFolder(), "claims.yml");
        this.yml = YamlConfiguration.loadConfiguration(file);
        nextClaim = yml.getInt("nextClaim", 1);
        nextRequest = yml.getInt("nextRequest", 1);
        ConfigurationSection cs = yml.getConfigurationSection("claims");
        if (cs != null) for (String k : cs.getKeys(false)) {
            ConfigurationSection c = cs.getConfigurationSection(k);
            Claim cl = new Claim(Integer.parseInt(k), UUID.fromString(c.getString("owner")), c.getString("ownerName", "?"), c.getString("world"),
                    new int[]{c.getInt("minX"), c.getInt("minZ"), c.getInt("maxX"), c.getInt("maxZ")},
                    c.getString("name", "Claim #" + k), c.getString("reason", ""));
            for (String t : c.getStringList("trusted")) cl.trusted.add(UUID.fromString(t));
            claims.add(cl);
        }
        ConfigurationSection rs = yml.getConfigurationSection("requests");
        if (rs != null) for (String k : rs.getKeys(false)) {
            ConfigurationSection q = rs.getConfigurationSection(k);
            int id = Integer.parseInt(k);
            requests.put(id, new Request(id, UUID.fromString(q.getString("player")), q.getString("name", "?"), q.getString("world"),
                    new int[]{q.getInt("minX"), q.getInt("minZ"), q.getInt("maxX"), q.getInt("maxZ")},
                    q.getString("claimName", "Claim"), q.getString("reason", ""), q.getLong("playMin"), q.getLong("time")));
        }
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 40L, 20L);
    }

    private void save() {
        yml.set("claims", null);
        for (Claim c : claims) {
            String b = "claims." + c.id;
            yml.set(b + ".owner", c.owner.toString()); yml.set(b + ".ownerName", c.ownerName); yml.set(b + ".world", c.world);
            yml.set(b + ".minX", c.minX); yml.set(b + ".minZ", c.minZ); yml.set(b + ".maxX", c.maxX); yml.set(b + ".maxZ", c.maxZ);
            yml.set(b + ".name", c.name); yml.set(b + ".reason", c.reason);
            List<String> t = new ArrayList<>();
            for (UUID u : c.trusted) t.add(u.toString());
            yml.set(b + ".trusted", t);
        }
        yml.set("requests", null);
        for (Request q : requests.values()) {
            String b = "requests." + q.id;
            yml.set(b + ".player", q.player.toString()); yml.set(b + ".name", q.name); yml.set(b + ".world", q.world);
            yml.set(b + ".minX", q.minX); yml.set(b + ".minZ", q.minZ); yml.set(b + ".maxX", q.maxX); yml.set(b + ".maxZ", q.maxZ);
            yml.set(b + ".claimName", q.claimName); yml.set(b + ".reason", q.reason);
            yml.set(b + ".playMin", q.playMin); yml.set(b + ".time", q.time);
        }
        yml.set("nextClaim", nextClaim);
        yml.set("nextRequest", nextRequest);
        try { yml.save(file); } catch (IOException e) { plugin.getLogger().severe("Could not save claims.yml: " + e.getMessage()); }
    }

    public void tell(CommandSender s, String m) { s.sendMessage(plugin.legacy("&d&lClaim &8» &7" + m)); }

    private static String clean(String s, int max) {
        String t = s.replace("§", "").replace("&", "").trim();
        return t.length() > max ? t.substring(0, max) : t;
    }

    private static long playMinutes(Player p) {
        try { return p.getStatistic(Statistic.PLAY_ONE_MINUTE) / 20 / 60; } catch (Throwable t) { return 0; }
    }

    public void shutdown() {
        for (Player p : Bukkit.getOnlinePlayers()) { removeForm(p); clearView(p); }
    }

    // ---------- quota ----------
    public long total(UUID u) { return yml.getLong("quota." + u, 0); }
    public long used(UUID u) { long n = 0; for (Claim c : claims) if (c.owner.equals(u)) n += c.area(); return n; }
    public long remaining(UUID u) { return total(u) - used(u); }

    /** First join: grant the starter claim blocks. */
    private void ensureStarter(Player p) {
        UUID u = p.getUniqueId();
        if (yml.contains("quota." + u)) return;
        long starter = plugin.getConfig().getLong("claims.starter-blocks", 500);
        yml.set("quota." + u, starter);
        save();
        if (starter > 0) tell(p, "&aWelcome! You got &f" + starter + "&a starter claim blocks. Type &f/claim&a to claim land, hold a &fstick&a to see claimed areas.");
    }

    public void give(CommandSender s, String name, long amount) {
        OfflinePlayer t = Bukkit.getOfflinePlayerIfCached(name);
        if (t == null) { tell(s, "&cUnknown player (they must have joined before)."); return; }
        yml.set("quota." + t.getUniqueId(), Math.max(0, total(t.getUniqueId()) + amount));
        save();
        tell(s, "&aNow &f" + t.getName() + "&a has &f" + total(t.getUniqueId()) + "&a claim blocks in total.");
        notice(t.getUniqueId(), (amount >= 0 ? "&aStaff gave you &f" : "&cStaff removed &f") + Math.abs(amount) + "&7 claim blocks. Left: &f" + remaining(t.getUniqueId()));
    }

    public void blocks(Player p) {
        UUID u = p.getUniqueId();
        tell(p, "Claim blocks: total &f" + total(u) + "&7, used &f" + used(u) + "&7, left &f" + remaining(u));
    }

    // ---------- selection ----------
    public void setPos(Player p, int n) { setPos(p, n, p.getLocation()); }

    public void setPos(Player p, int n, Location at) {
        if (forms.containsKey(p.getUniqueId())) { tell(p, "&cFinish your claim form first (or /claim cancel)."); return; }
        Location l = at.getBlock().getLocation();
        (n == 1 ? pos1 : pos2).put(p.getUniqueId(), l);
        tell(p, "Corner " + n + " set at &f" + l.getBlockX() + ", " + l.getBlockZ() + "&7 (" + l.getWorld().getName() + ").");
        int[] r = rectQuiet(p.getUniqueId());
        if (r != null) {
            tell(p, "Size &f" + (r[2] - r[0] + 1) + "x" + (r[3] - r[1] + 1) + " = " + areaOf(r) + " blocks&7. Left: &f" + remaining(p.getUniqueId()));
            p.sendMessage(confirmButtons());
        }
    }

    private int[] rectQuiet(UUID id) {
        Location a = pos1.get(id), b = pos2.get(id);
        if (a == null || b == null || !a.getWorld().equals(b.getWorld())) return null;
        return new int[]{Math.min(a.getBlockX(), b.getBlockX()), Math.min(a.getBlockZ(), b.getBlockZ()),
                Math.max(a.getBlockX(), b.getBlockX()), Math.max(a.getBlockZ(), b.getBlockZ())};
    }

    private int[] rect(Player p) {
        int[] r = rectQuiet(p.getUniqueId());
        if (r == null) tell(p, "&cSelect both corners first: type &f/claim&c, then LEFT click one corner and RIGHT click the other (empty hand).");
        return r;
    }

    private static long areaOf(int[] r) { return (long) (r[2] - r[0] + 1) * (r[3] - r[1] + 1); }

    private Claim overlap(String w, int[] r) {
        for (Claim c : claims) if (c.overlaps(w, r[0], r[1], r[2], r[3])) return c;
        return null;
    }

    public Claim at(Location l) {
        String w = l.getWorld().getName();
        for (Claim c : claims) if (c.contains(w, l.getBlockX(), l.getBlockZ())) return c;
        return null;
    }

    private Claim addClaim(UUID owner, String ownerName, String w, int[] r, String name, String reason) {
        Claim c = new Claim(nextClaim++, owner, ownerName, w, r, name, reason);
        claims.add(c);
        return c;
    }

    // ---------- claim mode ----------
    public void claimMode(Player p) {
        UUID id = p.getUniqueId();
        if (forms.containsKey(id)) { tell(p, "&cYou already have a claim form in your hotbar - fill it in, or /claim cancel."); return; }
        if (mode.contains(id)) { confirm(p); return; }   // /claim again = confirm
        mode.add(id);
        pos1.remove(id); pos2.remove(id);
        p.showTitle(Title.title(plugin.legacy("&6&lCLAIM MODE"),
                plugin.legacy("&fLEFT click = corner 1   |   RIGHT click = corner 2"),
                Title.Times.times(Duration.ofMillis(300), Duration.ofSeconds(4), Duration.ofMillis(600))));
        tell(p, "&6Claim mode ON.&7 With an &fempty hand&7: &fLEFT click&7 a block = corner 1, &fRIGHT click&7 = corner 2. &6Gold&7 border = already claimed.");
    }

    public void cancelMode(Player p) {
        UUID id = p.getUniqueId();
        if (!mode.contains(id) && !forms.containsKey(id)) { tell(p, "Nothing to cancel."); return; }
        endMode(p);
        removeForm(p);
        tell(p, "Cancelled.");
    }

    private void endMode(Player p) {
        mode.remove(p.getUniqueId());
        clearView(p);
    }

    private Component confirmButtons() {
        return Component.text("  ")
                .append(btn("[CONFIRM CLAIM]", NamedTextColor.GREEN, "/claim confirm", "Open the claim form (name + reason)"))
                .append(Component.text("  "))
                .append(btn("[CANCEL]", NamedTextColor.RED, "/claim cancel", "Cancel claim mode"));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onSelect(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || e.getClickedBlock() == null) return;
        Player p = e.getPlayer();
        if (!mode.contains(p.getUniqueId())) return;
        if (!p.getInventory().getItemInMainHand().getType().isAir()) return;
        Action a = e.getAction();
        if (a != Action.LEFT_CLICK_BLOCK && a != Action.RIGHT_CLICK_BLOCK) return;
        e.setCancelled(true);
        setPos(p, a == Action.LEFT_CLICK_BLOCK ? 1 : 2, e.getClickedBlock().getLocation());
    }

    // ---------- confirm -> book form -> claim or request ----------
    public void confirm(Player p) {
        UUID id = p.getUniqueId();
        if (forms.containsKey(id)) { tell(p, "&cYour claim form is already in your hotbar - fill it in, or /claim cancel."); return; }
        int[] r = rect(p); if (r == null) return;
        String w = pos1.get(id).getWorld().getName();
        Claim ov = overlap(w, r);
        if (ov != null) { tell(p, "&cThat area overlaps claim '" + ov.name + "' (" + ov.ownerName + ")."); return; }
        int slot = -1;
        for (int i = 0; i < 9 && slot < 0; i++) {
            ItemStack it = p.getInventory().getItem(i);
            if (it == null || it.getType().isAir()) slot = i;
        }
        if (slot < 0) { tell(p, "&cFree one hotbar slot first, then confirm again."); return; }

        ItemStack book = new ItemStack(Material.WRITABLE_BOOK);
        BookMeta meta = (BookMeta) book.getItemMeta();
        meta.displayName(plugin.legacy("&6&lClaim form"));
        meta.setPages("Name: \n\nReason: ");
        meta.getPersistentDataContainer().set(formKey, PersistentDataType.BYTE, (byte) 1);
        book.setItemMeta(meta);
        p.getInventory().setItem(slot, book);
        p.getInventory().setHeldItemSlot(slot);
        forms.put(id, new Form(r, w));
        endMode(p);
        tell(p, "&aRight click the &6Claim form&a book in your hand. Write the claim &fNAME&a after &fName:&a and the &fREASON&a after &fReason:&a, then press &fDone&a.");
    }

    private boolean isForm(ItemStack it) {
        return it != null && it.getType() == Material.WRITABLE_BOOK && it.hasItemMeta()
                && it.getItemMeta().getPersistentDataContainer().has(formKey, PersistentDataType.BYTE);
    }

    private void removeForm(Player p) {
        if (forms.remove(p.getUniqueId()) == null) return;
        ItemStack[] c = p.getInventory().getContents();
        for (int i = 0; i < c.length; i++) if (isForm(c[i])) p.getInventory().setItem(i, null);
    }

    @EventHandler
    public void onDrop(PlayerDropItemEvent e) {
        if (isForm(e.getItemDrop().getItemStack())) e.setCancelled(true);
    }

    @EventHandler
    public void onBook(PlayerEditBookEvent e) {
        Player p = e.getPlayer();
        Form f = forms.get(p.getUniqueId());
        if (f == null) return;
        ItemStack it = e.getSlot() >= 0 ? p.getInventory().getItem(e.getSlot()) : p.getInventory().getItemInOffHand();
        if (!isForm(it)) return;
        e.setCancelled(true);

        String all = String.join("\n", e.getNewBookMeta().getPages()).replace("§", "");
        String name = "";
        StringBuilder reason = new StringBuilder();
        boolean inReason = false;
        for (String raw : all.split("\n")) {
            String line = raw.trim(), low = line.toLowerCase(Locale.ROOT);
            if (!inReason && low.startsWith("name:")) { name = line.substring(5).trim(); continue; }
            if (low.startsWith("reason:")) {
                inReason = true;
                String rest = line.substring(7).trim();
                if (!rest.isEmpty()) reason.append(rest).append(' ');
                continue;
            }
            if (line.isEmpty()) continue;
            if (inReason) reason.append(line).append(' ');
            else if (name.isEmpty()) name = line;
            else { inReason = true; reason.append(line).append(' '); }
        }
        name = clean(name, 32);
        String why = clean(reason.toString(), 200);
        if (name.isEmpty() || why.length() < 3) {
            tell(p, "&cWrite a claim name after &fName:&c and a reason after &fReason:&c, then press Done again.");
            return;
        }
        removeForm(p);
        finish(p, f, name, why);
    }

    private void finish(Player p, Form f, String name, String reason) {
        UUID u = p.getUniqueId();
        Claim ov = overlap(f.world, f.rect);
        if (ov != null) { tell(p, "&cThat area now overlaps claim '" + ov.name + "'. Pick another spot."); return; }
        long area = areaOf(f.rect), rem = remaining(u);
        if (area <= rem) {
            Claim c = addClaim(u, p.getName(), f.world, f.rect, name, reason);
            save();
            tell(p, "&aClaimed &f" + name + "&a: " + area + " blocks (claim #" + c.id + "). Blocks left: &f" + (rem - area));
            plugin.sendText("claims", "✅ **" + p.getName() + "** claimed **" + name + "** — " + area + " blocks at `" + f.world + " "
                    + f.rect[0] + "," + f.rect[1] + "` (" + (rem - area) + " blocks left)\nReason: " + reason);
            return;
        }
        requestFlow(p, f, name, reason, area, rem);
    }

    private void requestFlow(Player p, Form f, String name, String reason, long area, long rem) {
        UUID u = p.getUniqueId();
        if (requests.values().stream().filter(q -> q.player.equals(u)).count() >= 3) {
            tell(p, "&cYou already have 3 pending requests. Wait for staff to answer."); return;
        }
        long mins = playMinutes(p);
        Request q = new Request(nextRequest++, u, p.getName(), f.world, f.rect, name, reason, mins, System.currentTimeMillis());
        requests.put(q.id, q);
        save();

        var cfg = plugin.getConfig();
        if (cfg.getBoolean("claims.auto-approve.enabled", false)
                && mins / 60 >= cfg.getLong("claims.auto-approve.min-playtime-hours", 10)
                && (area - rem) <= cfg.getLong("claims.auto-approve.max-extra-blocks", 2000)) {
            approve(Bukkit.getConsoleSender(), q.id);
            plugin.sendText("claims", "🤖 Auto-approved **" + name + "** for **" + p.getName() + "** (" + area + " blocks).\nReason: " + reason);
            return;
        }

        tell(p, "&eNot enough blocks (&f" + area + "&e needed, &f" + rem + "&e left), so a request #" + q.id + " for &f" + name
                + "&e was sent to staff. You'll get a message when it is approved or denied.");
        String note = "&e" + p.getName() + " requested claim '" + name + "' (#" + q.id + ", " + area + " blocks, needs " + (area - rem) + " more). Reason: &f" + reason;
        Component btns = buttons(q.id);
        for (Player o : Bukkit.getOnlinePlayers()) if (o.hasPermission(ADMIN)) { tell(o, note); o.sendMessage(btns); }
        plugin.sendClaimRequest("📝 **" + p.getName() + "** requested claim `#" + q.id + "` **" + name + "**: " + area + " blocks (needs "
                + (area - rem) + " more), playtime " + (mins / 60) + "h.\nReason: " + reason, q.id);
    }

    private Component buttons(int id) {
        return Component.text("  ")
                .append(btn("[View]", NamedTextColor.AQUA, "/claim view " + id, "Teleport to the area"))
                .append(Component.text(" "))
                .append(btn("[Approve]", NamedTextColor.GREEN, "/claim approve " + id, "Approve (grants any missing blocks)"))
                .append(Component.text(" "))
                .append(btn("[Deny]", NamedTextColor.RED, "/claim deny " + id, "Deny this request"));
    }

    private static Component btn(String text, NamedTextColor color, String cmd, String hover) {
        return Component.text(text, color).clickEvent(ClickEvent.runCommand(cmd)).hoverEvent(HoverEvent.showText(Component.text(hover)));
    }

    // ---------- player info ----------
    public void list(Player p) {
        int n = 0;
        for (Claim c : claims) if (c.owner.equals(p.getUniqueId())) {
            tell(p, "#" + c.id + " &f" + c.name + "&7 - " + c.world + " " + c.minX + "," + c.minZ + " → " + c.maxX + "," + c.maxZ + " (" + c.area() + " blocks)");
            n++;
        }
        if (n == 0) tell(p, "You have no claims.");
        blocks(p);
    }

    public void info(Player p) {
        Claim c = at(p.getLocation());
        if (c == null) { tell(p, "This land is not claimed."); return; }
        List<String> names = new ArrayList<>();
        for (UUID u : c.trusted) names.add(String.valueOf(Bukkit.getOfflinePlayer(u).getName()));
        tell(p, "Claim '&f" + c.name + "&7' (#" + c.id + ") owned by &f" + c.ownerName + "&7, " + (c.maxX - c.minX + 1) + "x" + (c.maxZ - c.minZ + 1)
                + " = " + c.area() + " blocks. Trusted: &f" + (names.isEmpty() ? "none" : String.join(", ", names)));
    }

    public void delete(Player p) {
        Claim c = at(p.getLocation());
        if (c == null) { tell(p, "&cStand inside the claim you want to delete."); return; }
        if (!c.owner.equals(p.getUniqueId()) && !p.hasPermission(ADMIN)) { tell(p, "&cThis is not your claim."); return; }
        claims.remove(c);
        save();
        tell(p, "&aClaim '" + c.name + "' deleted. Its " + c.area() + " blocks are free again.");
    }

    public void trust(Player p, String name, boolean add) {
        Claim c = at(p.getLocation());
        if (c == null) { tell(p, "&cStand inside your claim first."); return; }
        if (!c.owner.equals(p.getUniqueId()) && !p.hasPermission(ADMIN)) { tell(p, "&cThis is not your claim."); return; }
        OfflinePlayer t = Bukkit.getOfflinePlayerIfCached(name);
        if (t == null) { tell(p, "&cUnknown player (they must have joined before)."); return; }
        if (add) c.trusted.add(t.getUniqueId()); else c.trusted.remove(t.getUniqueId());
        save();
        tell(p, "&a" + t.getName() + (add ? " can now build in" : " can no longer build in") + " '" + c.name + "'.");
    }

    // ---------- staff ----------
    public void requestsList(CommandSender s) {
        if (requests.isEmpty()) { tell(s, "No pending requests."); return; }
        for (Request q : requests.values()) {
            long need = q.area() - remaining(q.player);
            tell(s, "#" + q.id + " &f" + q.name + "&7 '" + q.claimName + "' " + q.area() + " blocks (needs " + Math.max(0, need) + " more) - &f" + trunc(q.reason, 60));
            if (s instanceof Player) s.sendMessage(buttons(q.id));
        }
    }

    public void view(Player p, int id) {
        Request q = requests.get(id);
        if (q == null) { tell(p, "&cNo request #" + id); return; }
        World w = Bukkit.getWorld(q.world);
        if (w == null) { tell(p, "&cWorld not loaded."); return; }
        int cx = (q.minX + q.maxX) / 2, cz = (q.minZ + q.maxZ) / 2;
        p.teleport(new Location(w, cx + 0.5, w.getHighestBlockYAt(cx, cz) + 1, cz + 0.5));
        long owned = claims.stream().filter(c -> c.owner.equals(q.player)).count();
        tell(p, "Request #" + id + " by &f" + q.name + "&7: '" + q.claimName + "' " + q.area() + " blocks (" + q.minX + "," + q.minZ + " → " + q.maxX + "," + q.maxZ + ")");
        tell(p, "Playtime &f" + (q.playMin / 60) + "h&7, existing claims &f" + owned + "&7, blocks left &f" + remaining(q.player));
        tell(p, "Reason: &f" + q.reason);
        p.sendMessage(buttons(id));
    }

    public boolean hasRequest(int id) { return requests.containsKey(id); }

    public Integer singleRequest() { return requests.size() == 1 ? requests.keySet().iterator().next() : null; }

    public boolean approve(CommandSender s, int id) {
        Request q = requests.get(id);
        if (q == null) { tell(s, "&cNo request #" + id); return false; }
        Claim ov = overlap(q.world, q.rect());
        if (ov != null) { tell(s, "&cCannot approve: overlaps claim '" + ov.name + "'. Deny it instead."); return false; }
        long missing = q.area() - remaining(q.player);
        if (missing > 0) yml.set("quota." + q.player, total(q.player) + missing);
        Claim c = addClaim(q.player, q.name, q.world, q.rect(), q.claimName, q.reason);
        requests.remove(id);
        save();
        tell(s, "&aApproved #" + id + " -> claim #" + c.id + " (granted " + Math.max(0, missing) + " extra blocks).");
        notice(q.player, "&aYour claim request #" + id + " ('" + c.name + "') was approved! (" + c.area() + " blocks).");
        if (s instanceof Player sp) plugin.sendText("claims", "✅ Request `#" + id + "` (" + c.name + ") approved by **" + sp.getName() + "**.");
        return true;
    }

    public boolean deny(CommandSender s, int id, String reason) {
        Request q = requests.remove(id);
        if (q == null) { tell(s, "&cNo request #" + id); return false; }
        save();
        tell(s, "&cDenied request #" + id + ".");
        notice(q.player, "&cYour claim request #" + id + " ('" + q.claimName + "') was denied." + (reason.isBlank() ? "" : " Reason: &f" + reason));
        if (s instanceof Player sp) plugin.sendText("claims", "❌ Request `#" + id + "` (" + q.claimName + ") denied by **" + sp.getName() + "**.");
        return true;
    }

    // ---------- notices ----------
    private void notice(UUID u, String m) {
        Player p = Bukkit.getPlayer(u);
        if (p != null) { tell(p, m); return; }
        List<String> l = new ArrayList<>(yml.getStringList("notices." + u));
        l.add(m);
        yml.set("notices." + u, l);
        save();
    }

    public void deliverNotices(Player p) {
        ensureStarter(p);
        List<String> l = yml.getStringList("notices." + p.getUniqueId());
        if (l.isEmpty()) return;
        for (String m : l) tell(p, m);
        yml.set("notices." + p.getUniqueId(), null);
        save();
    }

    private static String trunc(String s, int n) { return s.length() > n ? s.substring(0, n) + "..." : s; }

    // ---------- client-side border view (claim mode, or holding a stick) ----------
    private void tick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID id = p.getUniqueId();
            boolean inMode = mode.contains(id);
            boolean stick = p.getInventory().getItemInMainHand().getType() == Material.STICK;
            if (!inMode && !stick) { if (shown.containsKey(id)) clearView(p); continue; }
            Map<Pos, Material> want = new HashMap<>();
            addClaims(p, want);
            if (inMode) { addSelection(p, want); p.sendActionBar(modeInfo(p)); }
            render(p, want);
        }
    }

    private Component modeInfo(Player p) {
        UUID id = p.getUniqueId();
        Location a = pos1.get(id), b = pos2.get(id);
        if (a == null && b == null) return plugin.legacy("&6Claim mode &7- &fLEFT click&7 = corner 1, &fRIGHT click&7 = corner 2");
        int[] r = rectQuiet(id);
        if (r == null) return plugin.legacy("&6Claim mode &7- corner " + (a != null ? "1 set, now RIGHT click corner 2" : "2 set, now LEFT click corner 1"));
        long area = areaOf(r), rem = remaining(id);
        return plugin.legacy("&a" + (r[2] - r[0] + 1) + "x" + (r[3] - r[1] + 1) + " = " + area + " blocks &7| left &f" + rem
                + (area > rem ? " &c(needs staff approval)" : "") + " &7| &f/claim&7 to confirm");
    }

    private void addClaims(Player p, Map<Pos, Material> want) {
        Location pl = p.getLocation();
        String w = pl.getWorld().getName();
        int px = pl.getBlockX(), pz = pl.getBlockZ();
        for (Claim c : claims) {
            if (!c.world.equals(w)) continue;
            if (px < c.minX - RADIUS || px > c.maxX + RADIUS || pz < c.minZ - RADIUS || pz > c.maxZ + RADIUS) continue;
            addRect(p, want, c.rect(), Material.GOLD_BLOCK);
        }
    }

    private void addSelection(Player p, Map<Pos, Material> want) {
        UUID id = p.getUniqueId();
        Location a = pos1.get(id), b = pos2.get(id);
        World w = p.getWorld();
        int[] r = rectQuiet(id);
        if (r != null && a.getWorld().equals(w)) {
            addRect(p, want, r, overlap(w.getName(), r) != null ? Material.RED_CONCRETE : Material.LIME_CONCRETE);
        }
        for (Location l : new Location[]{a, b})
            if (l != null && l.getWorld().equals(w)) pillar(p, want, l.getBlockX(), l.getBlockZ());
    }

    private void addRect(Player p, Map<Pos, Material> want, int[] r, Material mat) {
        Location pl = p.getLocation();
        int px = pl.getBlockX(), pz = pl.getBlockZ(), py = pl.getBlockY();
        World w = p.getWorld();
        int x0 = Math.max(r[0], px - RADIUS), x1 = Math.min(r[2], px + RADIUS);
        int z0 = Math.max(r[1], pz - RADIUS), z1 = Math.min(r[3], pz + RADIUS);
        if (x0 > x1 || z0 > z1) return;
        for (int x = x0; x <= x1; x++) {
            if (Math.abs(r[1] - pz) <= RADIUS) col(w, want, x, r[1], py, mat);
            if (r[3] != r[1] && Math.abs(r[3] - pz) <= RADIUS) col(w, want, x, r[3], py, mat);
        }
        for (int z = z0; z <= z1; z++) {
            if (Math.abs(r[0] - px) <= RADIUS) col(w, want, r[0], z, py, mat);
            if (r[2] != r[0] && Math.abs(r[2] - px) <= RADIUS) col(w, want, r[2], z, py, mat);
        }
    }

    private void pillar(Player p, Map<Pos, Material> want, int x, int z) {
        Location pl = p.getLocation();
        if (Math.abs(x - pl.getBlockX()) > RADIUS || Math.abs(z - pl.getBlockZ()) > RADIUS) return;
        int y = groundY(p.getWorld(), x, z, pl.getBlockY());
        if (y == Integer.MIN_VALUE) return;
        for (int k = 0; k <= 3; k++) want.put(new Pos(x, y + k, z), Material.SEA_LANTERN);
    }

    private void col(World w, Map<Pos, Material> want, int x, int z, int py, Material mat) {
        if (want.size() > 1500) return;
        int y = groundY(w, x, z, py);
        if (y != Integer.MIN_VALUE) want.put(new Pos(x, y, z), mat);
    }

    /** Solid block with free space above, nearest to the player's height (works in caves and the nether). */
    private int groundY(World w, int x, int z, int py) {
        if (!w.isChunkLoaded(x >> 4, z >> 4)) return Integer.MIN_VALUE;
        for (int d = 0; d <= 10; d++) {
            for (int s = 1; s >= -1; s -= 2) {
                if (d == 0 && s == -1) continue;
                int y = py + s * d;
                if (y < w.getMinHeight() || y >= w.getMaxHeight() - 1) continue;
                if (w.getBlockAt(x, y, z).getType().isSolid() && !w.getBlockAt(x, y + 1, z).getType().isSolid()) return y;
            }
        }
        return Integer.MIN_VALUE;
    }

    private void revert(Player p, World w, Pos pos) {
        if (!w.isChunkLoaded(pos.x() >> 4, pos.z() >> 4)) return;
        p.sendBlockChange(new Location(w, pos.x(), pos.y(), pos.z()), w.getBlockAt(pos.x(), pos.y(), pos.z()).getBlockData());
    }

    private void render(Player p, Map<Pos, Material> want) {
        UUID id = p.getUniqueId();
        World w = p.getWorld();
        View old = shown.get(id);
        if (old != null && old.world.equals(w))
            for (Pos pos : old.blocks.keySet()) if (!want.containsKey(pos)) revert(p, w, pos);
        for (Map.Entry<Pos, Material> en : want.entrySet()) {
            Pos pos = en.getKey();
            p.sendBlockChange(new Location(w, pos.x(), pos.y(), pos.z()), en.getValue().createBlockData());
        }
        shown.put(id, new View(w, want));
    }

    private void clearView(Player p) {
        View v = shown.remove(p.getUniqueId());
        if (v == null || !v.world.equals(p.getWorld())) return;
        for (Pos pos : v.blocks.keySet()) revert(p, v.world, pos);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        mode.remove(p.getUniqueId());
        removeForm(p);
        shown.remove(p.getUniqueId());
        pos1.remove(p.getUniqueId());
        pos2.remove(p.getUniqueId());
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        Location f = e.getFrom(), t = e.getTo();
        if (t == null || (f.getBlockX() == t.getBlockX() && f.getBlockZ() == t.getBlockZ())) return;
        if (!plugin.getConfig().getBoolean("claims.enter-messages", true)) return;
        Claim a = at(f), b = at(t);
        if (a == b) return;
        if (b != null) e.getPlayer().sendActionBar(plugin.legacy("&aEntering &f" + b.name + " &7(" + b.ownerName + ")"));
        else e.getPlayer().sendActionBar(plugin.legacy("&7Leaving &f" + a.name));
    }

    // ---------- protection ----------
    private boolean denied(Player p, Location l) {
        Claim c = at(l);
        if (c == null) return false;
        UUID u = p.getUniqueId();
        if (c.owner.equals(u) || c.trusted.contains(u) || p.hasPermission(BYPASS)) return false;
        p.sendActionBar(plugin.legacy("&cThis land is claimed by " + c.ownerName));
        return true;
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) { if (denied(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true); }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) { if (denied(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true); }

    @EventHandler(ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent e) { if (denied(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true); }

    @EventHandler(ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent e) { if (denied(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true); }

    @EventHandler(ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getClickedBlock() == null) return;
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK && e.getAction() != Action.PHYSICAL) return;
        if (denied(e.getPlayer(), e.getClickedBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent e) {
        if (denied(e.getPlayer(), e.getRightClicked().getLocation())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player p) || e.getEntity() instanceof Player) return;
        if (denied(p, e.getEntity().getLocation())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent e) { e.blockList().removeIf(b -> at(b.getLocation()) != null); }

    @EventHandler(ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) { e.blockList().removeIf(b -> at(b.getLocation()) != null); }
}

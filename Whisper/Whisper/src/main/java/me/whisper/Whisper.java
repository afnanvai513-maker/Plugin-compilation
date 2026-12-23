package me.whisper;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.model.user.User;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.*;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class Whisper extends JavaPlugin implements Listener {
    private static final LegacyComponentSerializer COLORS =
            LegacyComponentSerializer.builder().character('&').hexColors().build();

    // chat target: "p:<uuid>" or "g:<name>"
    private final Map<UUID, String> active = new ConcurrentHashMap<>();
    private final Set<UUID> focused = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Deque<Component>> missed = new HashMap<>();
    private final Map<UUID, String> invites = new HashMap<>();
    private static final Set<String> HOSTS = Set.of("i.imgur.com", "i.ibb.co", "cdn.discordapp.com", "media.discordapp.net");
    private static final int MAX_BYTES = 5 * 1024 * 1024;
    private final Map<UUID, Long> imageCooldown = new HashMap<>();
    private static final String CHANNEL = "whisper:shot";
    private static final int MAX_CHUNKS = 30;
    private final Map<UUID, ByteArrayOutputStream> uploads = new HashMap<>();
    private final Map<UUID, Integer> nextChunk = new HashMap<>();
    private final Map<UUID, Long> shotCooldown = new HashMap<>();
    private File file;
    private YamlConfiguration data;
    private boolean dirty;

    static final class Menu implements InventoryHolder {
        final Map<Integer, Runnable> actions = new HashMap<>();
        Inventory inv;
        @Override public Inventory getInventory() { return inv; }
    }

    @Override public void onEnable() {
        getDataFolder().mkdirs();
        file = new File(getDataFolder(), "data.yml");
        data = new YamlConfiguration();
        if (file.exists()) {
            try { data.load(file); }
            catch (Exception e) {
                getLogger().severe("data.yml is broken, plugin disabled so it is not overwritten: " + e);
                file = null;
                getServer().getPluginManager().disablePlugin(this);
                return;
            }
        }
        getServer().getPluginManager().registerEvents(this, this);
        loadImages();
        getServer().getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
        getServer().getMessenger().registerIncomingPluginChannel(this, CHANNEL, (ch, player, bytes) -> upload(player, bytes));
        Bukkit.getScheduler().runTaskTimer(this, this::actionBars, 40, 40);
        Bukkit.getScheduler().runTaskTimer(this, this::save, 1200, 1200);
    }

    @Override public void onDisable() { save(); }

    private void save() {
        if (file == null || !dirty) return;
        try { data.save(file); dirty = false; }
        catch (IOException e) { getLogger().severe("Save failed: " + e); }
    }

    private static void info(Player p, String msg) {
        p.sendMessage(Component.text("✦ " + msg, NamedTextColor.GRAY));
    }

    private static void ping(Player p) {
        p.playSound(Sound.sound(org.bukkit.Sound.ENTITY_EXPERIENCE_ORB_PICKUP.key(), Sound.Source.MASTER, 0.7f, 1.4f));
    }

    private String prefix(UUID id, String fallback) {
        User u = LuckPermsProvider.get().getUserManager().getUser(id);
        if (u == null) return fallback;
        String s = u.getCachedData().getMetaData().getPrefix();
        return s == null ? "" : s;
    }

    private Component line(Map<?, ?> m) {
        UUID id = UUID.fromString((String) m.get("from"));
        String head = prefix(id, (String) m.get("prefix")).replace('§', '&') + m.get("name");
        Component result = COLORS.deserialize(head)
                .append(Component.text(" › ", NamedTextColor.DARK_GRAY))
                .append(Component.text((String) m.get("msg"), NamedTextColor.WHITE));
        if (m.get("img") == null) return result;
        return result.append(Component.text(" [View]", NamedTextColor.GREEN)
                .clickEvent(ClickEvent.runCommand(((String) m.get("img")).startsWith("s-")
                        ? "/chat shot " + m.get("img") : "/chat view " + m.get("img"))));
    }

    private static String key(UUID a, UUID b) {
        return a.compareTo(b) < 0 ? a + "_" + b : b + "_" + a;
    }

    private String historyPath(UUID viewer, String target) {
        return target.startsWith("g:") ? "groups." + target.substring(2) + ".history"
                : "private." + key(viewer, UUID.fromString(target.substring(2)));
    }

    private List<String> members(String group) { return data.getStringList("groups." + group + ".members"); }

    private String title(String target) {
        if (target.startsWith("g:")) return "Group " + target.substring(2);
        return Bukkit.getOfflinePlayer(UUID.fromString(target.substring(2))).getName();
    }

    private boolean muted(UUID who, String target) {
        return data.getStringList("muted." + who).contains(target);
    }

    private void open(Player p, String target) {
        if (target.startsWith("g:") && !members(target.substring(2)).contains(p.getUniqueId().toString())) {
            info(p, "You are not in that group.");
            return;
        }
        active.put(p.getUniqueId(), target);
        data.set("unread." + p.getUniqueId() + "." + target.replace(':', '~'), null);
        dirty = true;
        if (!data.getBoolean("nofocus." + p.getUniqueId())) {
            focused.add(p.getUniqueId());
            for (int i = 0; i < 100; i++) p.sendMessage(Component.empty());
        }
        p.sendMessage(Component.text("━━━━ " + title(target) + " ━━━━", NamedTextColor.LIGHT_PURPLE));
        List<Map<?, ?>> h = data.getMapList(historyPath(p.getUniqueId(), target));
        h.subList(Math.max(0, h.size() - 20), h.size()).forEach(m -> p.sendMessage(line(m)));
        info(p, "Type to chat. Type cancel to leave.");
    }

    private void leave(Player p) {
        if (active.remove(p.getUniqueId()) == null) return;
        focused.remove(p.getUniqueId());
        info(p, "Back to public chat.");
        Deque<Component> m = missed.remove(p.getUniqueId());
        if (m != null) {
            info(p, "Latest public messages you missed:");
            m.forEach(p::sendMessage);
        }
    }

    private void send(Player from, String target, String msg) { send(from, target, msg, null); }

    private void send(Player from, String target, String msg, String img) {
        if (msg.length() > 256) { info(from, "Message too long."); return; }
        UUID me = from.getUniqueId();
        List<UUID> receivers = new ArrayList<>();
        if (target.startsWith("g:")) {
            List<String> ids = members(target.substring(2));
            if (!ids.contains(me.toString())) { info(from, "You are not in that group."); leave(from); return; }
            ids.forEach(s -> receivers.add(UUID.fromString(s)));
        } else {
            receivers.add(me);
            receivers.add(UUID.fromString(target.substring(2)));
        }
        Map<String, Object> m = new HashMap<>();
        m.put("from", me.toString());
        m.put("name", from.getName());
        m.put("prefix", prefix(me, ""));
        m.put("msg", msg);
        if (img != null) m.put("img", img);
        String path = historyPath(me, target);
        if (img != null) data.set("images." + img + ".chat", path);
        List<Map<?, ?>> h = data.getMapList(path);
        h.add(m);
        while (h.size() > 50) h.remove(0);
        data.set(path, h);
        dirty = true;

        for (UUID id : receivers) {
            // the same conversation as the receiver sees it
            String theirs = target.startsWith("g:") || id.equals(me) && !target.equals("p:" + me) ? target : "p:" + me;
            Player p = Bukkit.getPlayer(id);
            if (p != null && theirs.equals(active.get(id))) p.sendMessage(line(m));
            else if (!id.equals(me)) {
                String unread = "unread." + id + "." + theirs.replace(':', '~');
                data.set(unread, data.getInt(unread) + 1);
                if (p != null && !muted(id, theirs)) {
                    info(p, "New message: " + title(theirs) + " (/chat)");
                    ping(p);
                }
            }
            if (p != null && !id.equals(me) && !muted(id, theirs)
                    && msg.toLowerCase().contains("@" + p.getName().toLowerCase())) {
                info(p, from.getName() + " mentioned you.");
                ping(p);
            }
        }
    }

    private void shareImage(Player p, String link) {
        String target = active.get(p.getUniqueId());
        if (target == null) { info(p, "Open a chat first."); return; }
        URI uri;
        try { uri = URI.create(link); }
        catch (IllegalArgumentException e) { info(p, "Bad link."); return; }
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || !HOSTS.contains(uri.getHost()) || uri.getPort() != -1) {
            info(p, "Use a direct https image link from: " + String.join(", ", HOSTS));
            return;
        }
        long now = System.currentTimeMillis();
        if (now - imageCooldown.getOrDefault(p.getUniqueId(), 0L) < 60_000) { info(p, "Wait a minute between images."); return; }
        imageCooldown.put(p.getUniqueId(), now);
        info(p, "Loading image...");
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            try {
                BufferedImage image = download(uri);
                Bukkit.getScheduler().runTask(this, () -> {
                    if (!p.isOnline()) return;
                    try {
                        String id = UUID.randomUUID().toString().substring(0, 8);
                        File out = new File(getDataFolder(), "images/" + id + ".png");
                        out.getParentFile().mkdirs();
                        ImageIO.write(image, "png", out);
                        MapView view = Bukkit.createMap(Bukkit.getWorlds().get(0));
                        attach(view, image);
                        data.set("images." + id + ".map", view.getId());
                        send(p, target, "📷 Image", id);
                    } catch (IOException e) {
                        info(p, "Could not save the image.");
                    }
                });
            } catch (Exception e) {
                Bukkit.getScheduler().runTask(this, () -> info(p, "Could not load that image."));
            }
        });
    }

    // redirects are not followed, so a link cannot jump to another host
    private BufferedImage download(URI uri) throws Exception {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15)).build();
        HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        byte[] bytes;
        try (InputStream in = response.body()) {
            if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode());
            bytes = in.readNBytes(MAX_BYTES + 1);
        }
        if (bytes.length > MAX_BYTES) throw new IOException("Too big");
        try (var stream = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new IOException("Not an image");
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream);
                if (reader.getWidth(0) > 4096 || reader.getHeight(0) > 4096) throw new IOException("Too large");
                return fit(reader.read(0));
            } finally {
                reader.dispose();
            }
        }
    }

    private static BufferedImage fit(BufferedImage source) {
        BufferedImage out = new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB);
        double scale = Math.min(128.0 / source.getWidth(), 128.0 / source.getHeight());
        int w = Math.max(1, (int) (source.getWidth() * scale)), h = Math.max(1, (int) (source.getHeight() * scale));
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(source, (128 - w) / 2, (128 - h) / 2, w, h, null);
        g.dispose();
        return out;
    }

    private void attach(MapView view, BufferedImage image) {
        view.getRenderers().forEach(view::removeRenderer);
        view.setTrackingPosition(false);
        view.addRenderer(new MapRenderer() {
            @Override public void render(MapView map, MapCanvas canvas, Player player) {
                canvas.drawImage(0, 0, image);
            }
        });
    }

    @SuppressWarnings("deprecation")
    private void loadImages() {
        var section = data.getConfigurationSection("images");
        if (section == null) return;
        for (String id : section.getKeys(false)) {
            MapView view = Bukkit.getMap(section.getInt(id + ".map"));
            File png = new File(getDataFolder(), "images/" + id + ".png");
            if (view == null || !png.exists()) continue;
            try { attach(view, ImageIO.read(png)); }
            catch (IOException e) { getLogger().warning("Could not load image " + id); }
        }
    }

    @SuppressWarnings("deprecation")
    private void viewImage(Player p, String id) {
        if (!id.matches("[0-9a-f]{8}")) return;
        String chat = data.getString("images." + id + ".chat", "");
        String me = p.getUniqueId().toString();
        String[] parts = chat.split("\\.");
        boolean allowed = parts.length == 3 && (parts[0].equals("groups") ? members(parts[1]).contains(me) : parts[1].contains(me));
        MapView view = allowed ? Bukkit.getMap(data.getInt("images." + id + ".map")) : null;
        if (view == null) { info(p, "Image not available."); return; }
        if (p.getInventory().firstEmpty() == -1) { info(p, "Free one inventory slot first."); return; }
        ItemStack item = new ItemStack(Material.FILLED_MAP);
        item.editMeta(MapMeta.class, meta -> meta.setMapView(view));
        p.getInventory().addItem(item);
        info(p, "The image map is in your inventory. Hold it to see it.");
    }

    private boolean canShot(Player p) {
        return data.getStringList("access").contains(p.getUniqueId().toString())
                && p.getListeningPluginChannels().contains(CHANNEL);
    }

    private void upload(Player p, byte[] bytes) {
        UUID me = p.getUniqueId();
        if (bytes.length < 8) return;
        ByteBuffer packet = ByteBuffer.wrap(bytes);
        int index = packet.getInt(), total = packet.getInt();
        if (index == 0) {
            uploads.remove(me);
            String target = active.get(me);
            long now = System.currentTimeMillis();
            if (!canShot(p)) { info(p, "You do not have screenshot access."); return; }
            if (target == null) { info(p, "Open a chat first."); return; }
            if (now - shotCooldown.getOrDefault(me, 0L) < 30_000) { info(p, "Wait 30 seconds between screenshots."); return; }
            shotCooldown.put(me, now);
            uploads.put(me, new ByteArrayOutputStream());
            nextChunk.put(me, 0);
        }
        ByteArrayOutputStream out = uploads.get(me);
        if (out == null) return;
        if (total < 1 || total > MAX_CHUNKS || index != nextChunk.get(me) || bytes.length > 30_008) { uploads.remove(me); return; }
        out.write(bytes, 8, bytes.length - 8);
        nextChunk.put(me, index + 1);
        if (index + 1 < total) return;
        uploads.remove(me);
        byte[] jpg = out.toByteArray();
        String target = active.get(me);
        if (target == null || jpg.length < 3 || jpg[0] != (byte) 0xFF || jpg[1] != (byte) 0xD8) return;
        String id = "s-" + UUID.randomUUID().toString().substring(0, 8);
        try {
            File shot = new File(getDataFolder(), "shots/" + id + ".jpg");
            Files.createDirectories(shot.getParentFile().toPath());
            Files.write(shot.toPath(), jpg);
            prune(shot.getParentFile());
        } catch (IOException e) {
            info(p, "Could not save the screenshot.");
            return;
        }
        send(p, target, "📷 Screenshot", id);
    }

    // keeps the newest 100 screenshots
    private void prune(File dir) {
        File[] files = dir.listFiles();
        if (files == null || files.length <= 100) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        for (int i = 0; i < files.length - 100; i++) files[i].delete();
    }

    private void viewShot(Player p, String id) {
        if (!id.matches("s-[0-9a-f]{8}")) return;
        String[] parts = data.getString("images." + id + ".chat", "").split("\\.");
        String me = p.getUniqueId().toString();
        boolean member = parts.length == 3 && (parts[0].equals("groups") ? members(parts[1]).contains(me) : parts[1].contains(me));
        if (!member || !canShot(p)) { info(p, "You need the WhisperShot mod and screenshot access."); return; }
        try {
            byte[] jpg = Files.readAllBytes(new File(getDataFolder(), "shots/" + id + ".jpg").toPath());
            int total = (jpg.length + 29_999) / 30_000;
            for (int i = 0; i < total; i++) {
                int len = Math.min(30_000, jpg.length - i * 30_000);
                p.sendPluginMessage(this, CHANNEL, ByteBuffer.allocate(8 + len).putInt(i).putInt(total).put(jpg, i * 30_000, len).array());
            }
        } catch (IOException e) {
            info(p, "Screenshot not available.");
        }
    }

    private void access(CommandSender s, String[] a) {
        if (!s.hasPermission("whisper.admin")) { s.sendMessage("No permission."); return; }
        OfflinePlayer to = a.length == 3 ? Bukkit.getOfflinePlayerIfCached(a[2]) : null;
        if (to == null || !(a[1].equals("give") || a[1].equals("remove"))) { s.sendMessage("/chat access give|remove <player>"); return; }
        List<String> list = data.getStringList("access");
        list.remove(to.getUniqueId().toString());
        if (a[1].equals("give")) list.add(to.getUniqueId().toString());
        data.set("access", list);
        dirty = true;
        s.sendMessage("Screenshot access updated for " + to.getName());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChat(AsyncChatEvent e) {
        Player p = e.getPlayer();
        String target = active.get(p.getUniqueId());
        String text = PlainTextComponentSerializer.plainText().serialize(e.message());
        if (target != null) {
            e.setCancelled(true);
            Bukkit.getScheduler().runTask(this, () -> {
                if (text.equalsIgnoreCase("cancel")) leave(p);
                else send(p, target, text);
            });
            return;
        }
        List<UUID> hidden = new ArrayList<>();
        for (Iterator<Audience> it = e.viewers().iterator(); it.hasNext(); ) {
            if (it.next() instanceof Player v && focused.contains(v.getUniqueId())) {
                hidden.add(v.getUniqueId());
                it.remove();
            }
        }
        if (hidden.isEmpty()) return;
        Bukkit.getScheduler().runTask(this, () -> {
            Component copy = COLORS.deserialize(prefix(p.getUniqueId(), "").replace('§', '&') + p.getName())
                    .append(Component.text(" › " + text, NamedTextColor.GRAY));
            for (UUID id : hidden) {
                Player v = Bukkit.getPlayer(id);
                if (v == null) continue;
                Deque<Component> q = missed.computeIfAbsent(id, k -> new ArrayDeque<>());
                q.add(copy);
                if (q.size() > 5) q.removeFirst();
                if (text.toLowerCase().contains(v.getName().toLowerCase())) {
                    info(v, p.getName() + " mentioned you in public chat.");
                    ping(v);
                }
            }
        });
    }

    private void actionBars() {
        active.forEach((id, target) -> {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.sendActionBar(Component.text("Chatting: " + title(target) + " • type cancel to leave", NamedTextColor.LIGHT_PURPLE));
        });
    }

    private void button(Menu menu, int slot, Material mat, String name, UUID head, Runnable action) {
        ItemStack item = new ItemStack(mat);
        item.editMeta(meta -> {
            meta.displayName(Component.text(name, NamedTextColor.LIGHT_PURPLE));
            if (meta instanceof SkullMeta s && head != null) s.setOwningPlayer(Bukkit.getOfflinePlayer(head));
        });
        menu.inv.setItem(slot, item);
        menu.actions.put(slot, action);
    }

    private String badge(UUID me, String target) {
        int n = data.getInt("unread." + me + "." + target.replace(':', '~'));
        return n > 0 ? " (" + n + " new)" : "";
    }

    private void menu(Player p) {
        Menu menu = new Menu();
        menu.inv = Bukkit.createInventory(menu, 54, Component.text("✦ Whisper"));
        UUID me = p.getUniqueId();
        int slot = 0;
        var groups = data.getConfigurationSection("groups");
        if (groups != null) for (String g : groups.getKeys(false)) {
            if (slot < 45 && members(g).contains(me.toString()))
                button(menu, slot++, Material.CHEST, g + badge(me, "g:" + g), null, () -> open(p, "g:" + g));
        }
        // unread senders first (also offline ones), then online players
        Set<UUID> people = new LinkedHashSet<>();
        var unread = data.getConfigurationSection("unread." + me);
        if (unread != null) for (String k : unread.getKeys(false))
            if (k.startsWith("p~")) people.add(UUID.fromString(k.substring(2)));
        Bukkit.getOnlinePlayers().forEach(o -> people.add(o.getUniqueId()));
        people.remove(me);
        for (UUID id : people) {
            if (slot >= 45) break;
            String t = "p:" + id;
            button(menu, slot++, Material.PLAYER_HEAD, title(t) + badge(me, t), id, () -> open(p, t));
        }
        boolean off = data.getBoolean("nofocus." + me);
        button(menu, 49, off ? Material.GRAY_DYE : Material.PURPLE_DYE, "Focus Mode: " + (off ? "OFF" : "ON"), null, () -> {
            toggleFocus(p);
            menu(p);
        });
        p.openInventory(menu.inv);
    }

    private void toggleFocus(Player p) {
        boolean off = !data.getBoolean("nofocus." + p.getUniqueId());
        data.set("nofocus." + p.getUniqueId(), off);
        dirty = true;
        if (off) focused.remove(p.getUniqueId());
        else if (active.containsKey(p.getUniqueId())) focused.add(p.getUniqueId());
        info(p, "Focus Mode " + (off ? "off." : "on."));
    }

    @EventHandler public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        e.setCancelled(true);
        Runnable r = menu.actions.get(e.getRawSlot());
        if (r != null) Bukkit.getScheduler().runTask(this, () -> { e.getWhoClicked().closeInventory(); r.run(); });
    }

    @EventHandler public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }

    @EventHandler public void onJoin(PlayerJoinEvent e) {
        var s = data.getConfigurationSection("unread." + e.getPlayer().getUniqueId());
        if (s != null && !s.getKeys(false).isEmpty()) info(e.getPlayer(), "You have unread messages. Open /chat");
    }

    @EventHandler public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        active.remove(id);
        focused.remove(id);
        missed.remove(id);
        invites.remove(id);
        uploads.remove(id);
    }

    @Override public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (c.getName().equals("chat") && a.length > 0 && a[0].equalsIgnoreCase("access")) { access(s, a); return true; }
        if (!(s instanceof Player p)) return true;
        UUID me = p.getUniqueId();
        if (c.getName().equals("msg")) {
            if (a.length < 2) return false;
            OfflinePlayer to = Bukkit.getOfflinePlayerIfCached(a[0]);
            if (to == null || to.getUniqueId().equals(me)) { info(p, "Player not found."); return true; }
            String t = "p:" + to.getUniqueId();
            String text = String.join(" ", Arrays.copyOfRange(a, 1, a.length));
            send(p, t, text);
            if (!t.equals(active.get(me))) info(p, "Sent to " + to.getName() + ": " + text);
            return true;
        }
        if (a.length == 0) { menu(p); return true; }
        String sub = a[0].toLowerCase(), arg = a.length > 1 ? a[1] : "";
        String current = active.get(me);
        switch (sub) {
            case "leave" -> leave(p);
            case "image" -> shareImage(p, arg);
            case "view" -> viewImage(p, arg);
            case "shot" -> viewShot(p, arg);
            case "focus" -> toggleFocus(p);
            case "msg" -> {
                OfflinePlayer to = Bukkit.getOfflinePlayerIfCached(arg);
                if (to == null || to.getUniqueId().equals(me)) info(p, "Player not found.");
                else open(p, "p:" + to.getUniqueId());
            }
            case "group" -> open(p, "g:" + arg.toLowerCase());
            case "create" -> {
                String g = arg.toLowerCase();
                if (!g.matches("[a-z0-9_]{2,16}")) info(p, "Name: 2-16 letters, numbers or _");
                else if (data.contains("groups." + g)) info(p, "That name is taken.");
                else {
                    data.set("groups." + g + ".owner", me.toString());
                    data.set("groups." + g + ".members", List.of(me.toString()));
                    dirty = true;
                    open(p, "g:" + g);
                }
            }
            case "invite" -> {
                Player to = Bukkit.getPlayerExact(arg);
                if (current == null || !current.startsWith("g:")) info(p, "Open your group first.");
                else if (!me.toString().equals(data.getString("groups." + current.substring(2) + ".owner"))) info(p, "Only the owner can invite.");
                else if (to == null) info(p, "Player is not online.");
                else {
                    invites.put(to.getUniqueId(), current.substring(2));
                    info(to, p.getName() + " invited you. Type /chat join " + current.substring(2));
                    info(p, "Invite sent.");
                }
            }
            case "join" -> {
                String g = arg.toLowerCase();
                if (!g.equals(invites.get(me)) || !data.contains("groups." + g)) info(p, "No invite for that group.");
                else {
                    List<String> ids = members(g);
                    if (!ids.contains(me.toString())) ids.add(me.toString());
                    data.set("groups." + g + ".members", ids);
                    invites.remove(me);
                    dirty = true;
                    open(p, "g:" + g);
                }
            }
            case "quit" -> {
                String g = arg.toLowerCase();
                List<String> ids = members(g);
                if (!ids.remove(me.toString())) info(p, "You are not in that group.");
                else {
                    // if the owner leaves, the next member becomes owner
                    if (ids.isEmpty()) data.set("groups." + g, null);
                    else {
                        data.set("groups." + g + ".members", ids);
                        if (me.toString().equals(data.getString("groups." + g + ".owner"))) data.set("groups." + g + ".owner", ids.get(0));
                    }
                    dirty = true;
                    if (("g:" + g).equals(current)) leave(p);
                    info(p, "You left " + g);
                }
            }
            case "mute" -> {
                if (current == null) { info(p, "Open a chat first."); return true; }
                List<String> list = data.getStringList("muted." + me);
                boolean now = !list.remove(current);
                if (now) list.add(current);
                data.set("muted." + me, list);
                dirty = true;
                info(p, now ? "Muted." : "Unmuted.");
            }
            default -> { return false; }
        }
        return true;
    }
}

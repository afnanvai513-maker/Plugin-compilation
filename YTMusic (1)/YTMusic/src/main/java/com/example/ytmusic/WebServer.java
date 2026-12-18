package com.example.ytmusic;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Chhoto built-in HTTP server (extra library lage na).
 *  GET /          -> player page (index.html)
 *  GET /events?t= -> Server-Sent Events: server theke browser e live state push
 */
public final class WebServer {
    private record Client(HttpExchange exchange, OutputStream out) {}

    private final MusicPlugin plugin;
    private final SessionManager sessions;
    private final Map<UUID, Set<Client>> clients = new ConcurrentHashMap<>();
    private final ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor();
    private ExecutorService httpPool;
    private HttpServer server;
    private byte[] indexHtml;

    public WebServer(MusicPlugin plugin, SessionManager sessions) {
        this.plugin = plugin;
        this.sessions = sessions;
    }

    public void start() throws IOException {
        try (InputStream in = plugin.getResource("web/index.html")) {
            if (in == null) throw new IOException("web/index.html jar e nai");
            indexHtml = in.readAllBytes();
        }
        // Prothom bar plugins/YTMusic/web/index.html toiri hoy; pore oi file edit korle jar bodlate hoy na
        if (!new File(plugin.getDataFolder(), "web/index.html").exists()) {
            plugin.saveResource("web/index.html", false);
        }
        String bind = plugin.getConfig().getString("web.bind-address", "0.0.0.0");
        int port = plugin.getConfig().getInt("web.port", 8765);

        server = HttpServer.create(new InetSocketAddress(bind, port), 0);
        server.createContext("/", this::handleIndex);
        server.createContext("/events", this::handleEvents);
        httpPool = Executors.newCachedThreadPool();
        server.setExecutor(httpPool);
        server.start();
        io.scheduleAtFixedRate(this::pingAll, 15, 15, TimeUnit.SECONDS);
        plugin.getLogger().info("Web player listening on " + bind + ":" + port);
    }

    public void stop() {
        if (server != null) server.stop(0);
        if (httpPool != null) httpPool.shutdownNow();
        io.shutdownNow();
        clients.clear();
    }

    // ---------- handlers ----------

    /** Data folder e web/index.html thakle oita (live), na hole jar er bhitorer ta. */
    private byte[] page() {
        File f = new File(plugin.getDataFolder(), "web/index.html");
        if (f.isFile()) {
            try {
                return Files.readAllBytes(f.toPath());
            } catch (IOException ignored) {
            }
        }
        return indexHtml;
    }

    private void handleIndex(HttpExchange ex) throws IOException {
        byte[] body = page();
        if (!ex.getRequestURI().getPath().equals("/")) {
            ex.sendResponseHeaders(404, -1);
            ex.close();
            return;
        }
        var h = ex.getResponseHeaders();
        h.set("Content-Type", "text/html; charset=utf-8");
        h.set("Cache-Control", "no-store");
        h.set("Referrer-Policy", plugin.getConfig().getString("web.referrer-policy", "strict-origin-when-cross-origin"));
        ex.sendResponseHeaders(200, body.length);
        try (OutputStream o = ex.getResponseBody()) {
            o.write(body);
        }
    }

    private void handleEvents(HttpExchange ex) throws IOException {
        UUID player = sessions.playerForToken(queryParam(ex.getRequestURI().getRawQuery(), "t"));
        if (player == null) {
            ex.sendResponseHeaders(403, -1);
            ex.close();
            return;
        }
        var h = ex.getResponseHeaders();
        h.set("Content-Type", "text/event-stream; charset=utf-8");
        h.set("Cache-Control", "no-cache");
        h.set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0); // chunked, open thakbe

        Client c = new Client(ex, ex.getResponseBody());
        clients.computeIfAbsent(player, k -> ConcurrentHashMap.newKeySet()).add(c);

        io.execute(() -> write(player, c, "retry: 3000\ndata: " + sessions.stateFor(player) + "\n\n"));

        Bukkit.getScheduler().runTask(plugin, () -> {
            Player p = Bukkit.getPlayer(player);
            if (p != null) {
                p.sendMessage(Component.text("[♪] ", NamedTextColor.LIGHT_PURPLE)
                        .append(Component.text("Browser connected. Music will play in your browser tab.", NamedTextColor.GREEN)));
            }
        });
    }

    // ---------- push ----------

    public void push(UUID player, JsonObject json) {
        Set<Client> set = clients.get(player);
        if (set == null || set.isEmpty()) return;
        String frame = "data: " + json + "\n\n";
        io.execute(() -> {
            for (Client c : set) write(player, c, frame);
        });
    }

    private void write(UUID player, Client c, String data) {
        try {
            c.out().write(data.getBytes(StandardCharsets.UTF_8));
            c.out().flush();
        } catch (IOException e) {
            drop(player, c);
        }
    }

    private void pingAll() {
        for (var entry : clients.entrySet()) {
            for (Client c : entry.getValue()) write(entry.getKey(), c, ": ping\n\n");
        }
    }

    private void drop(UUID player, Client c) {
        Set<Client> set = clients.get(player);
        if (set != null) set.remove(c);
        try {
            c.exchange().close();
        } catch (Exception ignored) {
        }
    }

    public boolean isConnected(UUID player) {
        Set<Client> set = clients.get(player);
        return set != null && !set.isEmpty();
    }

    public void disconnect(UUID player) {
        Set<Client> set = clients.remove(player);
        if (set == null) return;
        for (Client c : set) {
            try {
                c.exchange().close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String queryParam(String rawQuery, String name) {
        if (rawQuery == null) return null;
        for (String part : rawQuery.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equals(name)) {
                return URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8);
            }
        }
        return null;
    }
}

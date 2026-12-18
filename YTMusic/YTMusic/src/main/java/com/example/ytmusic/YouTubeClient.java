package com.example.ytmusic;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** YouTube Data API v3 wrapper (search + video details). Blocking: async thread theke call koro. */
public final class YouTubeClient {
    private static final String API = "https://www.googleapis.com/youtube/v3";

    private record Cached(long at, List<Track> tracks) {}

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    private final String key;
    private final boolean musicOnly;
    private final long cacheMs;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public YouTubeClient(String key, boolean musicOnly, long cacheMs) {
        this.key = key == null ? "" : key.trim();
        this.musicOnly = musicOnly;
        this.cacheMs = cacheMs;
    }

    public boolean hasKey() {
        return !key.isBlank() && !key.startsWith("PASTE");
    }

    public List<Track> search(String query, int max) throws IOException, InterruptedException {
        String ck = query.toLowerCase(Locale.ROOT).trim() + "|" + max;
        long now = System.currentTimeMillis();
        Cached c = cache.get(ck);
        if (c != null && now - c.at() < cacheMs) return c.tracks();

        StringBuilder url = new StringBuilder(API)
                .append("/search?part=id&type=video&videoEmbeddable=true&maxResults=").append(max)
                .append("&q=").append(URLEncoder.encode(query, StandardCharsets.UTF_8))
                .append("&key=").append(key);
        if (musicOnly) url.append("&videoCategoryId=10");

        JsonObject root = get(url.toString());
        List<String> ids = new ArrayList<>();
        for (JsonElement el : root.getAsJsonArray("items")) {
            ids.add(el.getAsJsonObject().getAsJsonObject("id").get("videoId").getAsString());
        }
        List<Track> tracks = details(ids);
        cache.put(ck, new Cached(now, tracks));
        if (cache.size() > 500) cache.clear(); // simple memory guard
        return tracks;
    }

    /** Ekta video er details. Na pele ba embed korar onumoti na thakle null. */
    public Track detail(String id) throws IOException, InterruptedException {
        List<Track> list = details(List.of(id));
        return list.isEmpty() ? null : list.get(0);
    }

    private List<Track> details(List<String> ids) throws IOException, InterruptedException {
        if (ids.isEmpty()) return List.of();
        String url = API + "/videos?part=snippet,contentDetails,status&id=" + String.join(",", ids) + "&key=" + key;
        JsonObject root = get(url);

        Map<String, Track> byId = new HashMap<>();
        for (JsonElement el : root.getAsJsonArray("items")) {
            JsonObject o = el.getAsJsonObject();
            JsonObject status = o.getAsJsonObject("status");
            if (status != null && status.has("embeddable") && !status.get("embeddable").getAsBoolean()) continue;
            long dur = Duration.parse(o.getAsJsonObject("contentDetails").get("duration").getAsString()).getSeconds();
            if (dur <= 0) continue; // live stream skip
            String id = o.get("id").getAsString();
            JsonObject sn = o.getAsJsonObject("snippet");
            byId.put(id, new Track(id, sn.get("title").getAsString(), sn.get("channelTitle").getAsString(), dur));
        }
        List<Track> ordered = new ArrayList<>();
        for (String id : ids) {
            Track t = byId.get(id);
            if (t != null) ordered.add(t);
        }
        return ordered;
    }

    private JsonObject get(String url) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10)).GET().build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            String body = res.body();
            if (body.length() > 200) body = body.substring(0, 200);
            throw new IOException("YouTube API HTTP " + res.statusCode() + ": " + body);
        }
        return JsonParser.parseString(res.body()).getAsJsonObject();
    }
}

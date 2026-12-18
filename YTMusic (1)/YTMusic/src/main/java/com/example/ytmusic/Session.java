package com.example.ytmusic;

import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/** Ekjon player er music session: queue, current track, ar jara sathe shunche tara. */
public final class Session {
    public final UUID owner;
    public final String ownerName;
    public final Deque<Track> queue = new ArrayDeque<>();
    public final Set<UUID> listeners = new LinkedHashSet<>();
    public Track current;
    BukkitTask timer;

    private long startedAt;   // wall-clock ms jokhon position == 0 chilo
    private boolean paused;
    private long pausedPos;

    public Session(UUID owner, String ownerName) {
        this.owner = owner;
        this.ownerName = ownerName;
    }

    public long positionMs() {
        if (current == null) return 0;
        return paused ? pausedPos : System.currentTimeMillis() - startedAt;
    }

    public long remainingMs() {
        return current == null ? 0 : Math.max(0, current.durationSec() * 1000L - positionMs());
    }

    public boolean isPaused() {
        return paused;
    }

    void start(Track t) {
        current = t;
        paused = false;
        startedAt = System.currentTimeMillis();
    }

    void pause() {
        if (current != null && !paused) {
            pausedPos = positionMs();
            paused = true;
        }
    }

    void resume() {
        if (current != null && paused) {
            startedAt = System.currentTimeMillis() - pausedPos;
            paused = false;
        }
    }

    void clearCurrent() {
        current = null;
        paused = false;
    }
}

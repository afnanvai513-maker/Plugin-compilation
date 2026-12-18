package com.example.ytmusic;

public record Track(String id, String title, String channel, long durationSec) {

    public String durationText() {
        return format(durationSec);
    }

    public static String format(long sec) {
        if (sec < 0) sec = 0;
        return String.format("%d:%02d", sec / 60, sec % 60);
    }
}

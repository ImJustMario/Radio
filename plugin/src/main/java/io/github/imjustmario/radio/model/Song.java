package io.github.imjustmario.radio.model;

/** A song as the backend lists it. */
public record Song(String id, String title, String station, int chunks, long bytes) {

    public Song(String id, String title, String station, int chunks) {
        this(id, title, station, chunks, 0L);
    }

    public String key(int chunk) {
        return "radio:" + id + "." + chunk;
    }

    public int durationSeconds(int chunkSeconds) {
        return Math.max(0, chunks * Math.max(1, chunkSeconds));
    }

    public static String formatTime(int totalSeconds) {
        int clamped = Math.max(0, totalSeconds);
        int minutes = clamped / 60;
        int seconds = clamped % 60;
        return minutes + ":" + (seconds < 10 ? "0" : "") + seconds;
    }
}

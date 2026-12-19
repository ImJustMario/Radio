package io.github.imjustmario.radio.model;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Parsed Spotify playlist, album, or single track returned by the backend's /spotify endpoint. */
public record SpotifyPlaylist(String name, String type, List<SpotifyTrack> tracks) {

    public record SpotifyTrack(String id, String title, String artist, long durationMs) {

        public String displayTitle() {
            return artist == null || artist.isBlank() ? title : artist + " - " + title;
        }

        public String searchQuery() {
            return displayTitle();
        }

        public int durationSeconds() {
            return (int) Math.max(0L, durationMs / 1000L);
        }

        /** Matches backend's {@code duration < 900} filter. */
        public boolean isTooLong() {
            return durationMs > 899_000L;
        }

        /** Estimated Ogg Vorbis q=1 size (~10.5 KB/s). */
        public long estimatedBytes() {
            return Math.max(150_000L, durationSeconds() * 10_500L);
        }
    }

    public static SpotifyPlaylist parse(String tsv) {
        if (tsv == null || tsv.isBlank()) {
            return new SpotifyPlaylist("Spotify", "playlist", List.of());
        }
        List<String> lines = tsv.lines().toList();
        String[] header = lines.get(0).split("\t", 2);
        String name = header[0].trim().isEmpty() ? "Spotify" : header[0].trim();
        String type = header.length > 1 && !header[1].trim().isEmpty() ? header[1].trim() : "playlist";

        List<SpotifyTrack> tracks = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            String[] p = lines.get(i).split("\t", 4);
            if (p.length < 4) continue;
            long dur = 0L;
            try {
                dur = Long.parseLong(p[1].trim());
            } catch (NumberFormatException ignored) {
                // leave 0
            }
            String title = p[3].trim();
            if (title.isEmpty()) continue;
            tracks.add(new SpotifyTrack(p[0].trim(), title, p[2].trim(), dur));
        }
        return new SpotifyPlaylist(name, type, tracks);
    }

    public static boolean isSpotifyUrl(String text) {
        if (text == null) return false;
        String lower = text.trim().toLowerCase(Locale.ROOT);
        return lower.contains("open.spotify.com/")
                || lower.startsWith("https://spotify.link/")
                || lower.startsWith("http://spotify.link/")
                || lower.startsWith("spotify:playlist:")
                || lower.startsWith("spotify:album:")
                || lower.startsWith("spotify:track:");
    }

    /** Converts any playlist title into a valid backend station slug ({@code [a-z0-9_-]{1,16}}). */
    public static String toStationSlug(String rawName) {
        if (rawName == null || rawName.isBlank()) return "spotify";
        String normalized = Normalizer.normalize(rawName, Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        if (normalized.isEmpty()) return "spotify";
        if (normalized.length() > 16) {
            normalized = normalized.substring(0, 16).replaceAll("-+$", "");
        }
        return normalized.isEmpty() ? "spotify" : normalized;
    }
}

package io.github.imjustmario.radio.model;

import java.util.ArrayList;
import java.util.List;

/**
 * A station as the backend last described it. The backend decides what plays, so every server
 * plays the same; this only times the chunks.
 */
public final class Station {

    public final String name;
    public final List<Song> songs = new ArrayList<>();
    public final List<String> queue = new ArrayList<>();
    public boolean playing;
    public boolean shuffle;
    public boolean loop;
    public String songId = "-";
    /** System.nanoTime() at which chunk 0 of the song plays. */
    public long songStart;
    /** The next chunk to play. */
    public int nextChunk;

    public Station(String name) {
        this.name = name;
    }

    /** The playing song, or null if this server does not have it listed yet. */
    public Song song() {
        int i = index();
        return i < 0 ? null : songs.get(i);
    }

    public int index() {
        for (int i = 0; i < songs.size(); i++) {
            if (songs.get(i).id().equals(songId)) return i;
        }
        return -1;
    }

    /** Resolves queued song IDs against this station's song list, preserving order. */
    public List<Song> queuedSongs() {
        List<Song> result = new ArrayList<>();
        for (String id : queue) {
            for (Song s : songs) {
                if (s.id().equals(id)) {
                    result.add(s);
                    break;
                }
            }
        }
        return result;
    }

    public int queuePosition(String id) {
        return queue.indexOf(id);
    }

    /** True when the backend announced a song start slightly ahead of {@code now}. */
    public boolean isWaiting(long now) {
        return playing && song() != null && now < songStart;
    }

    public int secondsUntilStart(long now) {
        if (!isWaiting(now)) return 0;
        return Math.max(0, (int) Math.ceil((songStart - now) / 1_000_000_000.0));
    }

    /** Elapsed playback seconds in the current song, clamped to [0, duration]. */
    public int elapsedSeconds(long now, long chunkNanos) {
        Song song = song();
        if (song == null || chunkNanos <= 0) return 0;
        long chunkSeconds = Math.max(1L, chunkNanos / 1_000_000_000L);
        int totalSec = song.durationSeconds((int) chunkSeconds);
        if (!playing) {
            return (int) Math.min(totalSec, Math.max(0L, nextChunk * chunkSeconds));
        }
        long elapsedNanos = Math.max(0L, now - songStart);
        int elapsedSec = (int) (elapsedNanos / 1_000_000_000L);
        return Math.min(totalSec, Math.max(0, elapsedSec));
    }

    /** Takes the backend's word: {@code position} is how far into the song it was at {@code at}, both in nanos. */
    public void sync(boolean playing, String songId, long position, long at, long chunkNanos) {
        long start = at - position;
        boolean moved = !songId.equals(this.songId) || playing != this.playing || Math.abs(start - songStart) > chunkNanos / 2;
        this.playing = playing;
        this.songId = songId;
        // Same timeline: keep ours, so a message arriving around a chunk boundary cannot skip a chunk.
        if (!moved) return;
        songStart = start;
        nextChunk = position <= 0 ? 0 : (int) ((position - 1) / chunkNanos + 1);
    }

    /** The chunk to play at {@code now}, or -1. Each plays once; ones missed during a freeze are skipped. */
    public int due(long now, long chunkNanos) {
        Song song = song();
        if (!playing || song == null || now < songStart) return -1;
        long c = (now - songStart) / chunkNanos;
        if (c < nextChunk || c >= song.chunks()) return -1;
        nextChunk = (int) c + 1;
        return (int) c;
    }
}

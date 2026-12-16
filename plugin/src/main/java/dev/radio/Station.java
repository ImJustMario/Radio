package dev.radio;

import java.util.ArrayList;
import java.util.List;

/**
 * A station as the backend last described it. The backend decides what plays, so every server
 * plays the same; this only times the chunks.
 */
final class Station {

    final String name;
    final List<Song> songs = new ArrayList<>();
    boolean playing;
    boolean shuffle;
    boolean loop;
    String songId = "-";
    /** System.nanoTime() at which chunk 0 of the song plays. */
    long songStart;
    /** The next chunk to play. */
    int nextChunk;

    Station(String name) {
        this.name = name;
    }

    /** The playing song, or null if this server does not have it listed yet. */
    Song song() {
        int i = index();
        return i < 0 ? null : songs.get(i);
    }

    int index() {
        for (int i = 0; i < songs.size(); i++) {
            if (songs.get(i).id().equals(songId)) return i;
        }
        return -1;
    }

    /** Takes the backend's word: {@code position} is how far into the song it was at {@code at}, both in nanos. */
    void sync(boolean playing, String songId, long position, long at, long chunkNanos) {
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
    int due(long now, long chunkNanos) {
        Song song = song();
        if (!playing || song == null || now < songStart) return -1;
        long c = (now - songStart) / chunkNanos;
        if (c < nextChunk || c >= song.chunks()) return -1;
        nextChunk = (int) c + 1;
        return (int) c;
    }
}

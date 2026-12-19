package io.github.imjustmario.radio.backend;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * One playlist and where it is playing, on a timeline every Minecraft server follows. Times are
 * milliseconds of a monotonic clock. Every station plays at once; each listener hears one.
 */
final class Station {

    /** A song is changed this early, so servers have the next one before the last chunk ends. */
    static final long LEAD_MS = 1000;

    static final int MAX_QUEUE_SIZE = 20;

    final String name;
    final long chunkMs;
    final List<Song> songs = new ArrayList<>();
    final List<String> queue = new ArrayList<>();
    int current;
    /** While paused: the chunk playback resumes at. */
    int chunk;
    boolean playing = true;
    boolean shuffle;
    boolean loop;
    /** When chunk 0 of the current song plays or played; ahead of now just before a song starts. */
    long startedAt;

    Station(String name, long chunkMs, long now) {
        this.name = name;
        this.chunkMs = chunkMs;
        this.startedAt = now;
    }

    Song song() {
        return current < songs.size() ? songs.get(current) : null;
    }

    /** How far into the current song it is; negative before it starts. */
    long position(long now) {
        return playing ? now - startedAt : chunk * chunkMs;
    }

    /** Replaces the playlist, staying on the same song if it is still there. */
    void setSongs(List<Song> listed, long now) {
        String playingId = song() == null ? null : song().id();
        songs.clear();
        songs.addAll(listed);
        current = 0;
        for (int i = 0; i < songs.size(); i++) {
            if (songs.get(i).id().equals(playingId)) current = i;
        }
        if (song() != null && !song().id().equals(playingId)) {
            chunk = 0;
            startedAt = now;
        }
        queue.removeIf(id -> songs.stream().noneMatch(s -> s.id().equals(id)));
    }

    boolean enqueue(String songId) {
        if (queue.size() >= MAX_QUEUE_SIZE) {
            throw new IllegalArgumentException("queue is full (max " + MAX_QUEUE_SIZE + ")");
        }
        if (songs.stream().noneMatch(s -> s.id().equals(songId))) {
            throw new IllegalArgumentException("no song " + songId + " on " + name);
        }
        if (queue.contains(songId)) {
            return false;
        }
        queue.add(songId);
        return true;
    }

    boolean unqueue(String songId) {
        return queue.remove(songId);
    }

    String unqueue(int index) {
        if (index < 0 || index >= queue.size()) {
            throw new IllegalArgumentException("invalid queue index " + index);
        }
        return queue.remove(index);
    }

    void clearQueue() {
        queue.clear();
    }

    void play(long now) {
        if (playing) return;
        playing = true;
        startedAt = now - chunk * chunkMs;
    }

    /** The chunk sounding now still finishes (1.8 cannot stop a sound), so it resumes at the one after. */
    void pause(long now) {
        if (!playing) return;
        chunk = (int) Math.max(0, Math.floorDiv(now - startedAt, chunkMs) + 1);
        playing = false;
    }

    void stop() {
        playing = false;
        chunk = 0;
    }

    void playSong(long now, int index) {
        current = index;
        restart(now);
    }

    /** Moves by {@code step} songs, or to a random other song in shuffle mode. */
    void skip(long now, int step) {
        pick(step);
        restart(now);
    }

    /** Moves on when the song is about to end; true if it did. */
    boolean update(long now) {
        Song song = song();
        if (!playing || song == null) return false;
        long end = startedAt + song.chunks() * chunkMs;
        if (now + LEAD_MS < end) return false;
        if (!loop) pick(1);
        chunk = 0;
        // After a long stall (the machine slept) start fresh instead of racing through songs.
        startedAt = end < now - chunkMs ? now : end;
        return true;
    }

    /** The new song starts when the chunk sounding now ends. */
    private void restart(long now) {
        chunk = 0;
        startedAt = playing ? startedAt + Math.max(0, Math.floorDiv(now - startedAt, chunkMs) + 1) * chunkMs : now;
        playing = true;
    }

    private void pick(int step) {
        if (songs.isEmpty()) return;
        if (step > 0) {
            while (!queue.isEmpty()) {
                String nextId = queue.removeFirst();
                for (int i = 0; i < songs.size(); i++) {
                    if (songs.get(i).id().equals(nextId)) {
                        current = i;
                        return;
                    }
                }
            }
        }
        if (shuffle && songs.size() > 1) {
            int next = ThreadLocalRandom.current().nextInt(songs.size() - 1);
            current = next >= current ? next + 1 : next;
        } else {
            current = Math.floorMod(current + step, songs.size());
        }
    }
}

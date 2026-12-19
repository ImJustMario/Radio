package io.github.imjustmario.radio.model;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Per-player on-demand playback state so a listener can play any song or personal playlist
 * without disturbing the live FM station.
 */
public final class PersonalPlayer {

    private static final AtomicLong STREAM_IDS = new AtomicLong(1);

    public final long streamId = STREAM_IDS.getAndIncrement();
    public final String label;
    public final List<Song> tracks;
    public int currentIndex;
    public boolean playing;
    public boolean shuffle;
    public boolean loop;
    public long songStart;
    public int nextChunk;
    public boolean finished;

    public PersonalPlayer(String label, List<Song> tracks, int startIndex, long startAt) {
        this.label = label;
        this.tracks = new ArrayList<>(tracks);
        this.currentIndex = tracks.isEmpty() ? 0 : Math.max(0, Math.min(startIndex, tracks.size() - 1));
        this.playing = !tracks.isEmpty();
        this.songStart = startAt;
        this.nextChunk = 0;
        this.finished = tracks.isEmpty();
    }

    public Song currentSong() {
        if (tracks.isEmpty() || currentIndex < 0 || currentIndex >= tracks.size()) return null;
        return tracks.get(currentIndex);
    }

    /**
     * Returns the chunk index to play at {@code now}, or -1. When the current song ends,
     * advances automatically respecting {@link #loop} and {@link #shuffle}.
     */
    public int due(long now, long chunkNanos) {
        Song song = currentSong();
        if (!playing || finished || song == null || now < songStart || chunkNanos <= 0) return -1;
        long c = (now - songStart) / chunkNanos;
        if (c < nextChunk) return -1;
        if (c >= song.chunks()) {
            if (!advance(now)) {
                playing = false;
                finished = true;
                return -1;
            }
            nextChunk = 1;
            return 0;
        }
        nextChunk = (int) c + 1;
        return (int) c;
    }

    private boolean advance(long now) {
        if (tracks.isEmpty()) return false;
        if (loop) {
            songStart = now;
            nextChunk = 0;
            return true;
        }
        if (tracks.size() == 1) {
            return false;
        }
        pickNext(1);
        songStart = now;
        nextChunk = 0;
        return true;
    }

    private void pickNext(int step) {
        if (tracks.isEmpty()) return;
        if (shuffle && tracks.size() > 1) {
            int next = ThreadLocalRandom.current().nextInt(tracks.size() - 1);
            currentIndex = next >= currentIndex ? next + 1 : next;
        } else {
            currentIndex = Math.floorMod(currentIndex + step, tracks.size());
        }
    }

    public void play(long now, long chunkNanos) {
        play(now, chunkNanos, now);
    }

    public void play(long now, long chunkNanos, long readyAt) {
        if (tracks.isEmpty()) return;
        if (finished) {
            finished = false;
            currentIndex = 0;
            nextChunk = 0;
        }
        if (playing) return;
        playing = true;
        long startChunkAt = Math.max(now, readyAt);
        songStart = startChunkAt - (nextChunk * chunkNanos);
    }

    public void pause(long now, long chunkNanos) {
        if (!playing) return;
        if (chunkNanos > 0) {
            nextChunk = (int) Math.max(0L, Math.floorDiv(now - songStart, chunkNanos) + 1);
        }
        playing = false;
    }

    public void stop() {
        playing = false;
        nextChunk = 0;
    }

    public void skip(long now, int step) {
        skip(now, step, now);
    }

    public void skip(long now, int step, long readyAt) {
        if (tracks.isEmpty()) return;
        finished = false;
        pickNext(step);
        songStart = Math.max(now, readyAt);
        nextChunk = 0;
        playing = true;
    }

    public void playIndex(long now, int index) {
        playIndex(now, index, now);
    }

    public void playIndex(long now, int index, long readyAt) {
        if (tracks.isEmpty()) return;
        finished = false;
        currentIndex = Math.max(0, Math.min(index, tracks.size() - 1));
        songStart = Math.max(now, readyAt);
        nextChunk = 0;
        playing = true;
    }

    public long nextChunkTime(long chunkNanos) {
        return songStart + (nextChunk * chunkNanos);
    }

    public boolean isWaiting(long now, long chunkNanos) {
        return playing && !finished && currentSong() != null && now < nextChunkTime(chunkNanos);
    }

    public int secondsUntilPlay(long now, long chunkNanos) {
        if (!isWaiting(now, chunkNanos)) return 0;
        return Math.max(0, (int) Math.ceil((nextChunkTime(chunkNanos) - now) / 1_000_000_000.0));
    }

    public int elapsedSeconds(long now, long chunkNanos) {
        Song song = currentSong();
        if (song == null || chunkNanos <= 0) return 0;
        long chunkSeconds = Math.max(1L, chunkNanos / 1_000_000_000L);
        int totalSec = song.durationSeconds((int) chunkSeconds);
        if (!playing) {
            return (int) Math.min(totalSec, Math.max(0L, nextChunk * chunkSeconds));
        }
        if (now < nextChunkTime(chunkNanos)) {
            return nextChunk == 0 ? 0 : (int) Math.min(totalSec, Math.max(0L, nextChunk * chunkSeconds));
        }
        long elapsedNanos = Math.max(0L, now - songStart);
        int elapsedSec = (int) (elapsedNanos / 1_000_000_000L);
        return Math.min(totalSec, Math.max(0, elapsedSec));
    }
}

package io.github.imjustmario.radio.backend;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What every station plays, shared by all Minecraft servers. Each change bumps {@link #version},
 * and servers waiting in {@link #await} get the new state at once.
 */
final class Radio {

    private final long chunkMs;
    private final Map<String, Station> stations = new LinkedHashMap<>();
    private long version = 1;
    private String hash = "";

    Radio(int chunkSeconds) {
        this.chunkMs = chunkSeconds * 1000L;
    }

    static long now() {
        return System.nanoTime() / 1_000_000;
    }

    synchronized void setSongs(List<Song> songs, String hash) {
        Map<String, List<Song>> byStation = new LinkedHashMap<>();
        byStation.put("main", new ArrayList<>());
        for (Song s : songs) byStation.computeIfAbsent(s.station(), k -> new ArrayList<>()).add(s);
        stations.keySet().forEach(name -> byStation.putIfAbsent(name, List.of()));
        long now = now();
        byStation.forEach((name, list) -> station(name, now).setSongs(list, now));
        this.hash = hash;
        changed();
    }

    /** Runs a play/pause/stop/next/prev/shuffle/loop/queue/unqueue/clearqueue command; "play id" plays that song. Answers what it did. */
    synchronized String control(String name, String command) {
        long now = now();
        Station s = station(name, now);
        String[] parts = command.trim().split(" ", 2);
        boolean needsSongs = !parts[0].equals("shuffle") && !parts[0].equals("loop")
                && !parts[0].equals("clearqueue") && !parts[0].equals("unqueue");
        if (needsSongs && s.song() == null) throw new IllegalArgumentException(name + " has no songs yet");
        String done = switch (parts[0]) {
            case "play" -> {
                if (parts.length == 1) {
                    s.play(now);
                } else {
                    int i = indexOf(s, parts[1]);
                    if (i < 0) throw new IllegalArgumentException("no song " + parts[1] + " on " + name);
                    s.playSong(now, i);
                }
                yield "play";
            }
            case "pause" -> {
                s.pause(now);
                yield "pause";
            }
            case "stop" -> {
                s.stop();
                yield "stop";
            }
            case "next" -> {
                s.skip(now, 1);
                yield "next";
            }
            case "prev" -> {
                s.skip(now, -1);
                yield "prev";
            }
            case "shuffle" -> {
                s.shuffle = !s.shuffle;
                yield "shuffle " + (s.shuffle ? "on" : "off");
            }
            case "loop" -> {
                s.loop = !s.loop;
                yield "repeat " + (s.loop ? "on" : "off");
            }
            case "queue" -> {
                if (parts.length < 2 || parts[1].isBlank()) {
                    throw new IllegalArgumentException("missing song id");
                }
                String songId = parts[1].trim();
                boolean added = s.enqueue(songId);
                yield added ? "queued " + songId : "already queued " + songId;
            }
            case "unqueue" -> {
                if (parts.length < 2 || parts[1].isBlank()) {
                    throw new IllegalArgumentException("missing song id");
                }
                String songId = parts[1].trim();
                if (!s.unqueue(songId)) {
                    throw new IllegalArgumentException("not in queue: " + songId);
                }
                yield "unqueued " + songId;
            }
            case "clearqueue" -> {
                s.clearQueue();
                yield "queue cleared";
            }
            default -> throw new IllegalArgumentException("unknown command " + parts[0]);
        };
        changed();
        return done;
    }

    /** Moves stations on to their next song; run it a few times a second. */
    synchronized void tick() {
        long now = now();
        boolean moved = false;
        for (Station s : stations.values()) moved |= s.update(now);
        if (moved) changed();
    }

    /** The state once its version is no longer {@code since}, or after {@code timeoutMs} anyway. */
    synchronized String await(long since, long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000;
        while (version == since) {
            long left = (deadline - System.nanoTime()) / 1_000_000;
            if (left <= 0) break;
            wait(left);
        }
        return snapshot();
    }

    /** First line "version\tpackHash\tchunkSeconds", then "station\tplaying\tshuffle\tloop\tsongId\tmsIntoSong\tqueueCsv" each. */
    synchronized String snapshot() {
        long now = now();
        StringBuilder out = new StringBuilder(version + "\t" + hash + "\t" + chunkMs / 1000 + "\n");
        for (Station s : stations.values()) {
            String queueCsv = s.queue.isEmpty() ? "-" : String.join(",", s.queue);
            out.append(s.name).append('\t').append(s.playing).append('\t').append(s.shuffle).append('\t').append(s.loop)
                    .append('\t').append(s.song() == null ? "-" : s.song().id()).append('\t').append(s.position(now))
                    .append('\t').append(queueCsv).append('\n');
        }
        return out.toString();
    }

    private Station station(String name, long now) {
        return stations.computeIfAbsent(name, n -> new Station(n, chunkMs, now));
    }

    private static int indexOf(Station s, String id) {
        for (int i = 0; i < s.songs.size(); i++) {
            if (s.songs.get(i).id().equals(id)) return i;
        }
        return -1;
    }

    private void changed() {
        version++;
        notifyAll();
    }
}

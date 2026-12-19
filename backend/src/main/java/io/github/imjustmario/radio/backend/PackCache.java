package io.github.imjustmario.radio.backend;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Disk-backed LRU cache of dynamically built <= 45 MB resource packs (station volumes + custom playlist packs).
 * Each pack is addressed by its deterministic SHA-1 hash so identical song sets always share cache entries.
 */
final class PackCache {

    record BuiltPack(String hash, long bytes, List<String> songIds, int volumeIndex, int totalVolumes) {
    }

    private static final int MAX_CACHED_PACKS = 32;

    private final Songs store;
    private final File packsDir;
    /** Ordered key -> built hash (access-order LRU). */
    private final Map<String, BuiltPack> keyToPack = new LinkedHashMap<>(16, 0.75f, true);
    /** Hash -> last touch timestamp for evicting old zip files on disk. */
    private final Map<String, Long> hashLastUsed = new LinkedHashMap<>(16, 0.75f, true);
    private String protectedHash = "";

    PackCache(Songs store) {
        this.store = store;
        this.packsDir = new File(store.dir(), "packs");
        this.packsDir.mkdirs();
    }

    synchronized void setProtectedHash(String hash) {
        this.protectedHash = hash == null ? "" : hash;
    }

    long totalLibraryBytes(List<Song> allSongs) {
        long total = 0L;
        for (Song s : allSongs) total += store.songBytes(s);
        return total;
    }

    /** Greedily partitions {@code songs} into volumes each <= {@code budgetBytes} (always >= 1 song per volume). */
    List<List<Song>> partitionIntoVolumes(List<Song> songs, long budgetBytes) {
        List<List<Song>> volumes = new ArrayList<>();
        if (songs.isEmpty()) return volumes;
        List<Song> current = new ArrayList<>();
        long currentBytes = 0L;
        for (Song s : songs) {
            long sb = store.songBytes(s);
            if (!current.isEmpty() && currentBytes + sb > budgetBytes) {
                volumes.add(current);
                current = new ArrayList<>();
                currentBytes = 0L;
            }
            current.add(s);
            currentBytes += sb;
        }
        if (!current.isEmpty()) volumes.add(current);
        return volumes;
    }

    synchronized BuiltPack packForStation(List<Song> allSongs, String stationName,
                                          Integer requestedVolume, String aroundSongId, long budgetBytes) throws Exception {
        if (allSongs.isEmpty()) {
            BuiltPack built = buildAndCache(List.of(), 0, 1);
            return built;
        }
        if (totalLibraryBytes(allSongs) <= budgetBytes) {
            return buildAndCache(allSongs, 0, 1);
        }

        List<Song> stationSongs = allSongs.stream()
                .filter(s -> s.station().equals(stationName))
                .toList();
        if (stationSongs.isEmpty()) {
            stationSongs = allSongs;
        }
        List<List<Song>> volumes = partitionIntoVolumes(stationSongs, budgetBytes);
        int volIdx = 0;
        if (aroundSongId != null && !aroundSongId.isBlank()) {
            for (int i = 0; i < volumes.size(); i++) {
                if (volumes.get(i).stream().anyMatch(s -> s.id().equals(aroundSongId))) {
                    volIdx = i;
                    break;
                }
            }
        } else if (requestedVolume != null) {
            volIdx = Math.floorMod(requestedVolume, volumes.size());
        }
        return buildAndCache(volumes.get(volIdx), volIdx, volumes.size());
    }

    synchronized BuiltPack packForCustom(List<Song> allSongs, List<String> requestedIds, long budgetBytes) throws Exception {
        if (allSongs.isEmpty()) {
            return buildAndCache(List.of(), 0, 1);
        }
        if (totalLibraryBytes(allSongs) <= budgetBytes) {
            return buildAndCache(allSongs, 0, 1);
        }

        Map<String, Song> byId = new HashMap<>();
        for (Song s : allSongs) byId.put(s.id(), s);

        Set<String> seen = new LinkedHashSet<>();
        List<Song> chosen = new ArrayList<>();
        long accumulated = 0L;
        for (String id : requestedIds) {
            if (id == null || id.isBlank() || !seen.add(id.trim())) continue;
            Song s = byId.get(id.trim());
            if (s == null) continue;
            long sb = store.songBytes(s);
            if (!chosen.isEmpty() && accumulated + sb > budgetBytes) continue;
            chosen.add(s);
            accumulated += sb;
        }
        if (chosen.isEmpty()) {
            return packForStation(allSongs, "main", 0, null, budgetBytes);
        }
        return buildAndCache(chosen, 0, 1);
    }

    private BuiltPack buildAndCache(List<Song> songs, int volumeIndex, int totalVolumes) throws Exception {
        List<Song> sorted = new ArrayList<>(songs);
        sorted.sort(Comparator.comparingInt(s -> Integer.parseInt(s.id().substring(1))));
        List<String> ids = sorted.stream().map(Song::id).toList();
        String key = String.join(",", ids);

        BuiltPack cached = keyToPack.get(key);
        if (cached != null) {
            File file = resolvePackFile(cached.hash());
            if (file != null && file.isFile()) {
                hashLastUsed.put(cached.hash(), System.nanoTime());
                return new BuiltPack(cached.hash(), file.length(), ids, volumeIndex, totalVolumes);
            }
            keyToPack.remove(key);
        }

        File tmp = new File(packsDir, "build-" + System.nanoTime() + ".zip");
        String hash = store.buildPackTo(sorted, tmp);
        File finalFile = new File(packsDir, hash + ".zip");
        if (!finalFile.isFile()) {
            Files.move(tmp.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } else {
            Files.deleteIfExists(tmp.toPath());
        }
        long length = finalFile.length();
        BuiltPack result = new BuiltPack(hash, length, ids, volumeIndex, totalVolumes);
        keyToPack.put(key, result);
        hashLastUsed.put(hash, System.nanoTime());
        evictIfNeeded();
        return result;
    }

    File resolvePackFile(String hash) {
        if (hash == null || !hash.matches("[0-9a-f]{40}")) return null;
        File f = new File(packsDir, hash + ".zip");
        if (f.isFile()) {
            synchronized (this) {
                hashLastUsed.put(hash, System.nanoTime());
            }
            return f;
        }
        return null;
    }

    synchronized void clearCache() {
        keyToPack.clear();
        hashLastUsed.clear();
        File[] files = packsDir.listFiles(f -> f.isFile() && f.getName().endsWith(".zip"));
        if (files != null) {
            for (File f : files) {
                if (!f.getName().equals(protectedHash + ".zip")) {
                    try {
                        Files.deleteIfExists(f.toPath());
                    } catch (IOException ignored) {
                        // best effort
                    }
                }
            }
        }
    }

    private void evictIfNeeded() {
        while (hashLastUsed.size() > MAX_CACHED_PACKS) {
            String candidate = null;
            for (String h : hashLastUsed.keySet()) {
                if (!h.equals(protectedHash)) {
                    candidate = h;
                    break;
                }
            }
            if (candidate == null) break;
            final String evictHash = candidate;
            hashLastUsed.remove(evictHash);
            keyToPack.entrySet().removeIf(e -> e.getValue().hash().equals(evictHash));
            try {
                Files.deleteIfExists(new File(packsDir, evictHash + ".zip").toPath());
            } catch (IOException ignored) {
                // best effort
            }
        }
    }
}

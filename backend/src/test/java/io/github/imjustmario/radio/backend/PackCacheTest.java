package io.github.imjustmario.radio.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PackCacheTest {

    private static Song makeFakeSong(Path songsDir, String id, String station, int sizeBytes) throws Exception {
        File folder = songsDir.resolve(id).toFile();
        folder.mkdirs();
        Files.write(folder.toPath().resolve("000.ogg"), new byte[sizeBytes]);
        Files.writeString(folder.toPath().resolve("title.txt"), "Title " + id);
        Files.writeString(folder.toPath().resolve("station.txt"), station);
        return new Song(id, "Title " + id, "", station, 1);
    }

    @Test
    void partitionsIntoVolumesAndSelectsAroundSong(@TempDir Path tmp) throws Exception {
        Path songsDir = tmp.resolve("songs");
        Song s1 = makeFakeSong(songsDir, "s1", "main", 4000);
        Song s2 = makeFakeSong(songsDir, "s2", "main", 4000);
        Song s3 = makeFakeSong(songsDir, "s3", "main", 4000);
        Song s4 = makeFakeSong(songsDir, "s4", "main", 4000);
        List<Song> all = List.of(s1, s2, s3, s4);

        Songs store = new Songs(songsDir.toFile(), "yt-dlp", "ffmpeg", 5, "1");
        PackCache cache = new PackCache(store);

        // Each song is ~4000 + 4096 = 8096 bytes -> budget 17000 fits 2 songs per volume
        List<List<Song>> volumes = cache.partitionIntoVolumes(all, 17_000L);
        assertEquals(2, volumes.size());
        assertEquals(2, volumes.get(0).size());
        assertEquals(2, volumes.get(1).size());

        // When library exceeds budget, packForStation selects the volume containing aroundSongId
        PackCache.BuiltPack vol2 = cache.packForStation(all, "main", null, "s3", 17_000L);
        assertEquals(1, vol2.volumeIndex());
        assertEquals(2, vol2.totalVolumes());
        assertEquals(List.of("s3", "s4"), vol2.songIds());
        assertNotNull(cache.resolvePackFile(vol2.hash()));

        // When total library fits in budget, all songs are included in one pack
        PackCache.BuiltPack single = cache.packForStation(all, "main", 0, null, 100_000L);
        assertEquals(0, single.volumeIndex());
        assertEquals(1, single.totalVolumes());
        assertEquals(4, single.songIds().size());
    }

    @Test
    void customPackIsDeterministicAndRespectsBudget(@TempDir Path tmp) throws Exception {
        Path songsDir = tmp.resolve("songs");
        Song s1 = makeFakeSong(songsDir, "s1", "main", 4000);
        Song s2 = makeFakeSong(songsDir, "s2", "rock", 4000);
        Song s3 = makeFakeSong(songsDir, "s3", "pop", 4000);
        List<Song> all = List.of(s1, s2, s3);

        Songs store = new Songs(songsDir.toFile(), "yt-dlp", "ffmpeg", 5, "1");
        PackCache cache = new PackCache(store);

        PackCache.BuiltPack a = cache.packForCustom(all, List.of("s3", "s1"), 17_000L);
        PackCache.BuiltPack b = cache.packForCustom(all, List.of("s1", "s3"), 17_000L);
        assertEquals(a.hash(), b.hash(), "same set of songs must always produce identical hash");
        assertTrue(a.songIds().contains("s1"));
        assertTrue(a.songIds().contains("s3"));
        assertEquals(2, a.songIds().size());

        // Budget only fits 1 song -> prioritizes the first requested ID
        PackCache.BuiltPack tight = cache.packForCustom(all, List.of("s3", "s1", "s2"), 10_000L);
        assertEquals(List.of("s3"), tight.songIds());
    }
}

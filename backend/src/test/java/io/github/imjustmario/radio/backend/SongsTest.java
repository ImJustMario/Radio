package io.github.imjustmario.radio.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SongsTest {

    /** 12 s of noise: music-like enough to trip the decoder bug a pure tone can slip past. */
    private static File noise(Path tmp) throws Exception {
        File src = tmp.resolve("noise.wav").toFile();
        assumeTrue(ffmpeg("-f", "lavfi", "-i", "anoisesrc=duration=12:amplitude=0.3", src.getPath()), "ffmpeg not available");
        return src;
    }

    private static boolean ffmpeg(String... args) throws Exception {
        List<String> command = new java.util.ArrayList<>(List.of("ffmpeg", "-y", "-loglevel", "error"));
        command.addAll(List.of(args));
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        p.getInputStream().readAllBytes();
        return p.waitFor() == 0;
    }

    @Test
    void cutsChecksAndPacksSongs(@TempDir Path tmp) throws Exception {
        File src = noise(tmp);
        Songs store = new Songs(tmp.resolve("songs").toFile(), "yt-dlp", "ffmpeg", 5, "1");
        File folder = tmp.resolve("songs/s1").toFile();
        folder.mkdirs();
        store.cut(src, folder);
        store.validate(folder); // the 1.8 decoder gets through every chunk
        Files.writeString(folder.toPath().resolve("title.txt"), "Noise");
        Files.writeString(folder.toPath().resolve("station.txt"), "lofi");

        List<Song> songs = store.loadAll();
        Song song = songs.getFirst();
        assertEquals("s1", song.id());
        assertEquals("Noise", song.title());
        assertEquals("lofi", song.station());
        assertEquals(3, song.chunks()); // 12 s in 5 s pieces

        String hash = store.buildPack(songs);
        assertEquals(40, hash.length());
        assertEquals(hash, store.buildPack(songs), "same songs must give the same hash, or clients re-download");

        try (ZipFile zip = new ZipFile(store.packFile())) {
            assertNotNull(zip.getEntry("pack.mcmeta"));
            assertNotNull(zip.getEntry("assets/radio/sounds/s1/002.ogg"));
            String sounds = new String(zip.getInputStream(zip.getEntry("assets/radio/sounds.json")).readAllBytes());
            assertTrue(sounds.contains("\"s1.2\":{\"category\":\"record\",\"sounds\":[{\"name\":\"s1/002\",\"stream\":true}]}"), sounds);
        }

        store.remove("s1");
        assertTrue(store.loadAll().isEmpty());
    }

    @Test
    void rejectsChunksThatHangThe18Decoder(@TempDir Path tmp) throws Exception {
        File src = noise(tmp);
        File folder = tmp.resolve("songs/s1").toFile();
        folder.mkdirs();
        // How chunks used to be made; these froze the game.
        assumeTrue(ffmpeg("-i", src.getPath(), "-ac", "2", "-c:a", "libvorbis", "-f", "segment", "-segment_time", "5",
                "-segment_format", "ogg", "-reset_timestamps", "1", new File(folder, "%03d.ogg").getPath()));

        Songs store = new Songs(tmp.resolve("songs").toFile(), "yt-dlp", "ffmpeg", 5, "1");
        assertThrows(java.io.IOException.class, () -> store.validate(folder));
    }

    @Test
    void extractsLatestErrorReasonFromStderr() {
        List<String> stderr = List.of(
                "WARNING: [youtube] No supported JavaScript runtime could be found.",
                "ERROR: unable to download video data: HTTP Error 403: Forbidden"
        );
        assertEquals("unable to download video data: HTTP Error 403: Forbidden", Songs.extractErrorReason(stderr));
        assertEquals("", Songs.extractErrorReason(List.of()));
    }

    @Test
    void addsCookiesAndRotatesProxies(@TempDir Path tmp) throws Exception {
        Path cookiesFile = tmp.resolve("cookies.txt");
        Files.writeString(cookiesFile, "# Netscape HTTP Cookie File\n");

        Songs store = new Songs(tmp.resolve("songs").toFile(), "yt-dlp", "ffmpeg", 5, "1",
                "none", cookiesFile.toString(), "socks5h://127.0.0.1:40000, http://127.0.0.1:8080 , ");

        List<String> cmd1 = new java.util.ArrayList<>();
        store.addYtDlpArgs(cmd1);
        assertEquals(List.of("--cookies", cookiesFile.toString(), "--proxy", "socks5h://127.0.0.1:40000"), cmd1);

        List<String> cmd2 = new java.util.ArrayList<>();
        store.addYtDlpArgs(cmd2);
        assertEquals(List.of("--cookies", cookiesFile.toString(), "--proxy", "http://127.0.0.1:8080"), cmd2);

        List<String> cmd3 = new java.util.ArrayList<>();
        store.addYtDlpArgs(cmd3);
        assertEquals(List.of("--cookies", cookiesFile.toString(), "--proxy", "socks5h://127.0.0.1:40000"), cmd3);

        // Missing cookies file is skipped cleanly
        Songs noCookies = new Songs(tmp.resolve("songs2").toFile(), "yt-dlp", "ffmpeg", 5, "1",
                "none", tmp.resolve("missing.txt").toString(), "");
        List<String> cmd4 = new java.util.ArrayList<>();
        noCookies.addYtDlpArgs(cmd4);
        assertEquals(List.of(), cmd4);
    }
}

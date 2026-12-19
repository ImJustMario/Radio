package io.github.imjustmario.radio.backend;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Songs on disk: downloads them with yt-dlp, cuts them with ffmpeg and puts them all in one resource pack. */
final class Songs {

    /** 1.8 clients refuse a server pack bigger than 50 MB; keep generated packs safely under 45 MB. */
    static final long MAX_PACK_BYTES = 50L * 1024 * 1024;
    static final long PACK_BUDGET_BYTES = 45L * 1024 * 1024;
    static final String STATION_PATTERN = "[a-z0-9_-]{1,16}";

    private final File dir;
    private final String ytdlp;
    private final String ffmpeg;
    private final int chunkSeconds;
    private final String quality;

    Songs(File dir, String ytdlp, String ffmpeg, int chunkSeconds, String quality) {
        this.dir = dir;
        this.ytdlp = ytdlp;
        this.ffmpeg = ffmpeg;
        this.chunkSeconds = chunkSeconds;
        this.quality = quality;
        dir.mkdirs();
    }

    File dir() {
        return dir;
    }

    File packFile() {
        return new File(dir, "radio.zip");
    }

    /** Approximate zip size of a single song: sum of its .ogg chunk files plus zip/sounds.json overhead. */
    long songBytes(Song song) {
        long sum = 0L;
        for (File ogg : chunks(new File(dir, song.id()))) {
            sum += ogg.length();
        }
        return sum + (song.chunks() * 4096L);
    }

    List<Song> loadAll() throws IOException {
        List<Song> songs = new ArrayList<>();
        File[] folders = dir.listFiles(f -> f.isDirectory() && f.getName().matches("s\\d+"));
        for (File folder : folders == null ? new File[0] : folders) {
            // title.txt is written last, so a folder without it is a download that did not finish.
            File title = new File(folder, "title.txt");
            if (!title.isFile()) continue;
            int chunks = chunks(folder).size();
            if (chunks == 0) continue;
            songs.add(new Song(folder.getName(), Files.readString(title.toPath()).trim(),
                    read(folder, "source.txt", ""), read(folder, "station.txt", "main"), chunks));
        }
        songs.sort(Comparator.comparingInt(s -> Integer.parseInt(s.id().substring(1))));
        return songs;
    }

    /** Writes radio.zip with every song and returns its SHA-1 in hex. The same songs always give the same hash. */
    String buildPack(List<Song> songs) throws Exception {
        return buildPackTo(songs, packFile());
    }

    /** Writes a resource pack containing {@code songs} to {@code target} and returns its SHA-1 hex hash. */
    String buildPackTo(List<Song> songs, File target) throws Exception {
        List<Song> sorted = new ArrayList<>(songs);
        sorted.sort(Comparator.comparingInt(s -> Integer.parseInt(s.id().substring(1))));

        StringBuilder sounds = new StringBuilder("{");
        for (Song song : sorted) {
            for (int i = 0; i < song.chunks(); i++) {
                if (sounds.length() > 1) sounds.append(',');
                sounds.append("\"%s.%d\":{\"category\":\"record\",\"sounds\":[{\"name\":\"%s/%03d\",\"stream\":true}]}"
                        .formatted(song.id(), i, song.id(), i));
            }
        }
        sounds.append('}');

        MessageDigest sha = MessageDigest.getInstance("SHA-1");
        File parent = target.getParentFile();
        if (parent != null) parent.mkdirs();
        File tmp = new File(parent != null ? parent : dir, target.getName() + ".tmp");
        try (ZipOutputStream zip = new ZipOutputStream(new DigestOutputStream(Files.newOutputStream(tmp.toPath()), sha))) {
            zip.setLevel(Deflater.NO_COMPRESSION); // ogg does not compress, so don't spend time trying
            // pack_format 1 is 1.8; the range fields let newer clients (e.g. through ViaVersion) load it too.
            put(zip, "pack.mcmeta", "{\"pack\":{\"description\":\"Radio\",\"pack_format\":1,"
                    + "\"supported_formats\":[1,999],\"min_format\":1,\"max_format\":999}}");
            put(zip, "assets/radio/sounds.json", sounds.toString());
            for (Song song : sorted) {
                for (File ogg : chunks(new File(dir, song.id()))) {
                    zip.putNextEntry(entry("assets/radio/sounds/" + song.id() + "/" + ogg.getName()));
                    Files.copy(ogg.toPath(), zip);
                    zip.closeEntry();
                }
            }
        }
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        return HexFormat.of().formatHex(sha.digest());
    }

    /** Blocks for as long as the download takes: call it off the main thread. */
    Song download(String input, String station) throws Exception {
        return download(input, station, null);
    }

    /** Downloads a song with an optional display title override (used for Spotify imports). */
    Song download(String input, String station, String titleOverride) throws Exception {
        if (!station.matches(STATION_PATTERN)) throw new IOException("bad station name: " + station);
        File folder = newFolder();
        try {
            String target = input.startsWith("http://") || input.startsWith("https://") ? input : "ytsearch1:" + input;
            List<String> out = run(List.of(ytdlp, "--encoding", "utf-8", "-f", "bestaudio", "--no-playlist", "--no-progress", "--no-simulate",
                    // A live stream never ends and a long mix would fill the 50 MB pack on its own.
                    "--match-filter", "!is_live & duration < 900",
                    "--print", "after_move:title", "--print", "after_move:filepath",
                    "-o", new File(folder, "src.%(ext)s").getPath(), "--", target), 600);
            if (out.size() < 2) throw new IOException("nothing found, or it is live or over 15 minutes: " + input);
            String title = out.get(out.size() - 2);
            if (titleOverride != null && !titleOverride.isBlank()) {
                title = titleOverride.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
            }
            File src = new File(out.getLast());

            cut(src, folder);
            Files.delete(src.toPath());
            validate(folder);
            Files.writeString(folder.toPath().resolve("source.txt"), input);
            Files.writeString(folder.toPath().resolve("station.txt"), station);
            Files.writeString(folder.toPath().resolve("title.txt"), title);
            return new Song(folder.getName(), title, input, station, chunks(folder).size());
        } catch (Exception e) {
            deleteTree(folder.toPath());
            throw e;
        }
    }

    void remove(String id) throws IOException {
        if (!id.matches("s\\d+") || !new File(dir, id).isDirectory()) throw new IOException("no song " + id);
        deleteTree(dir.toPath().resolve(id));
    }

    /**
     * A folder for a new song. Ids are never reused: a client still holding an older pack would
     * otherwise play the deleted song under the new one's name.
     */
    private synchronized File newFolder() throws IOException {
        Path counter = dir.toPath().resolve("next-id.txt");
        int n = Files.exists(counter) ? Integer.parseInt(Files.readString(counter).trim()) : 1;
        File[] existing = dir.listFiles(f -> f.isDirectory() && f.getName().matches("s\\d+"));
        for (File f : existing == null ? new File[0] : existing) n = Math.max(n, Integer.parseInt(f.getName().substring(1)) + 1);
        Files.writeString(counter, String.valueOf(n + 1));
        File folder = new File(dir, "s" + n);
        folder.mkdirs();
        return folder;
    }

    /** yt-dlp search results as {video id, title} pairs. */
    List<String[]> search(String query, int count) throws Exception {
        List<String[]> results = new ArrayList<>();
        for (String line : run(List.of(ytdlp, "--encoding", "utf-8", "--flat-playlist", "--print", "%(id)s %(title)s",
                "--", "ytsearch" + count + ":" + query), 60)) {
            String[] parts = line.split(" ", 2);
            if (parts.length == 2 && parts[0].matches("[A-Za-z0-9_-]{11}")) results.add(parts);
        }
        return results;
    }

    /** Cuts any audio file into 000.ogg, 001.ogg ... in folder. Stereo, so the client plays it without panning. */
    void cut(File src, File folder) throws Exception {
        // Split as WAV and encode each piece on its own: oggs written by ffmpeg's segment muxer
        // make 1.8's decoder (jorbis) loop forever, which freezes and then crashes the game.
        run(List.of(ffmpeg, "-y", "-loglevel", "error", "-i", src.getPath(), "-vn", "-ac", "2", "-ar", "44100",
                "-f", "segment", "-segment_time", String.valueOf(chunkSeconds), new File(folder, "%03d.wav").getPath()), 600);
        File[] wavs = folder.listFiles((d, name) -> name.matches("\\d{3}\\.wav"));
        for (File wav : wavs == null ? new File[0] : wavs) {
            run(List.of(ffmpeg, "-y", "-loglevel", "error", "-i", wav.getPath(), "-c:a", "libvorbis", "-q:a", quality,
                    wav.getPath().replace(".wav", ".ogg")), 120);
            Files.delete(wav.toPath());
        }
    }

    /**
     * Decodes every chunk with the 1.8 client's own decoder, in a separate process because on a bad
     * file it never returns. A song that fails here would freeze every player who hears it.
     */
    void validate(File folder) throws Exception {
        List<String> command = new ArrayList<>(List.of(ProcessHandle.current().info().command().orElse("java"),
                "-cp", System.getProperty("java.class.path"), Check.class.getName()));
        chunks(folder).forEach(f -> command.add(f.getPath()));
        try {
            run(command, 30);
        } catch (IOException e) {
            throw new IOException("the 1.8 client could not play it (" + e.getMessage() + ")");
        }
    }

    private static List<File> chunks(File folder) {
        File[] oggs = folder.listFiles((d, name) -> name.matches("\\d{3}\\.ogg"));
        return oggs == null ? List.of() : Arrays.stream(oggs).sorted().toList();
    }

    private static String read(File folder, String name, String fallback) throws IOException {
        File file = new File(folder, name);
        return file.isFile() ? Files.readString(file.toPath()).trim() : fallback;
    }

    private static void put(ZipOutputStream zip, String name, String text) throws IOException {
        zip.putNextEntry(entry(name));
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    /** Fixed timestamp, so rebuilding the same songs gives the same hash and players keep their cached pack. */
    private static ZipEntry entry(String name) {
        ZipEntry e = new ZipEntry(name);
        e.setTime(315532800000L);
        return e;
    }

    /** Runs a program without a shell and returns its output lines; its errors go to log.txt. */
    private List<String> run(List<String> command, int timeoutSeconds) throws Exception {
        File log = new File(dir, "log.txt");
        Process process = new ProcessBuilder(command)
                .redirectError(ProcessBuilder.Redirect.appendTo(log))
                .start();
        // Read on another thread, so a process that hangs without closing its output still times out.
        var output = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try (var in = process.getInputStream()) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
            } catch (IOException e) {
                return List.<String>of();
            }
        });
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IOException(new File(command.getFirst()).getName() + " timed out");
        }
        if (process.exitValue() != 0) throw new IOException(new File(command.getFirst()).getName() + " failed, see " + log);
        return output.get();
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (var paths = Files.walk(root)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
        }
    }
}

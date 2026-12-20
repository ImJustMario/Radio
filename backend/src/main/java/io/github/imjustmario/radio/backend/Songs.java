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
import java.util.concurrent.atomic.AtomicInteger;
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
    private final List<String> jsRuntimes;
    private final String cookies;
    private final List<String> proxies;
    private final AtomicInteger proxyIndex = new AtomicInteger();

    Songs(File dir, String ytdlp, String ffmpeg, int chunkSeconds, String quality) {
        this(dir, ytdlp, ffmpeg, chunkSeconds, quality, "auto", "", "");
    }

    Songs(File dir, String ytdlp, String ffmpeg, int chunkSeconds, String quality,
          String jsRuntimesConfig, String cookiesConfig, String proxiesConfig) {
        this.dir = dir;
        this.ytdlp = ytdlp;
        this.ffmpeg = ffmpeg;
        this.chunkSeconds = chunkSeconds;
        this.quality = quality;
        this.jsRuntimes = resolveJsRuntimes(jsRuntimesConfig);
        this.cookies = cookiesConfig == null ? "" : cookiesConfig.trim();
        this.proxies = parseProxies(proxiesConfig);
        if (!this.jsRuntimes.isEmpty()) {
            System.out.println("yt-dlp JS runtimes: " + String.join(", ", this.jsRuntimes));
        }
        if (!this.cookies.isEmpty()) {
            if (Files.isRegularFile(Path.of(this.cookies))) {
                System.out.println("yt-dlp cookies: " + this.cookies);
            } else {
                System.err.println("WARNING: yt-dlp cookies file not found: " + this.cookies);
            }
        }
        if (!this.proxies.isEmpty()) {
            System.out.println("yt-dlp proxies: " + this.proxies.size() + " configured");
        }
        dir.mkdirs();
    }

    static List<String> parseProxies(String config) {
        if (config == null || config.isBlank()) {
            return List.of();
        }
        return Arrays.stream(config.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    String nextProxy() {
        if (proxies.isEmpty()) return null;
        return proxies.get(Math.floorMod(proxyIndex.getAndIncrement(), proxies.size()));
    }

    private static List<String> resolveJsRuntimes(String config) {
        if (config == null || config.isBlank() || config.equalsIgnoreCase("none")) {
            return List.of();
        }
        if (!config.equalsIgnoreCase("auto")) {
            return Arrays.stream(config.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toList();
        }
        List<String> found = new ArrayList<>();
        for (String candidate : List.of("deno", "node", "bun", "quickjs")) {
            if (isExecutableAvailable(candidate)) {
                found.add(candidate);
            }
        }
        return found;
    }

    private static boolean isExecutableAvailable(String name) {
        try {
            Process p = new ProcessBuilder(name, "--version")
                    .redirectErrorStream(true)
                    .start();
            boolean finished = p.waitFor(3, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0;
        } catch (Exception ignored) {
            return false;
        }
    }

    void addYtDlpArgs(List<String> cmd) {
        for (String rt : jsRuntimes) {
            cmd.add("--js-runtimes");
            cmd.add(rt);
        }
        if (!cookies.isEmpty() && Files.isRegularFile(Path.of(cookies))) {
            cmd.add("--cookies");
            cmd.add(cookies);
        }
        String proxy = nextProxy();
        if (proxy != null) {
            cmd.add("--proxy");
            cmd.add(proxy);
        }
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
            boolean isUrl = input.startsWith("http://") || input.startsWith("https://");
            List<String> out = downloadWithFallback(input, isUrl, folder);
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

    private List<String> downloadWithFallback(String input, boolean isUrl, File folder) throws Exception {
        String outputTemplate = new File(folder, "src.%(ext)s").getPath();
        String target1 = isUrl ? input : "ytsearch1:" + input;
        Exception lastError;

        // Attempt 1: standard yt-dlp with auto-detected JS runtimes
        try {
            return runYtDlpDownload(target1, outputTemplate, null, null);
        } catch (Exception e) {
            lastError = e;
        }

        cleanPartialDownloads(folder);
        Thread.sleep(1500);

        // Attempt 2: fallback player_client (helps bypass intermittent YouTube 403 errors)
        try {
            return runYtDlpDownload(target1, outputTemplate, "youtube:player_client=android_vr,web", null);
        } catch (Exception e) {
            lastError = e;
        }

        // Attempt 3 (search queries only): try the 2nd YouTube search result in case #1 is blocked or >15 min
        if (!isUrl) {
            cleanPartialDownloads(folder);
            Thread.sleep(1000);
            try {
                return runYtDlpDownload("ytsearch2:" + input, outputTemplate, null, "2");
            } catch (Exception e) {
                lastError = e;
            }
        }
        throw lastError;
    }

    private List<String> runYtDlpDownload(String target, String outputTemplate,
                                          String extractorArgs, String playlistItems) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add(ytdlp);
        addYtDlpArgs(cmd);
        cmd.addAll(List.of(
                "--encoding", "utf-8",
                "-f", "bestaudio",
                "--retries", "3",
                "--fragment-retries", "3",
                "--no-progress",
                "--no-simulate",
                "--match-filter", "!is_live & duration < 900",
                "--print", "after_move:title",
                "--print", "after_move:filepath",
                "-o", outputTemplate
        ));
        if (playlistItems != null) {
            cmd.add("--playlist-items");
            cmd.add(playlistItems);
        } else {
            cmd.add("--no-playlist");
        }
        if (extractorArgs != null) {
            cmd.add("--extractor-args");
            cmd.add(extractorArgs);
        }
        cmd.add("--");
        cmd.add(target);
        return run(cmd, 600);
    }

    private static void cleanPartialDownloads(File folder) {
        File[] files = folder.listFiles((d, name) -> name.startsWith("src."));
        if (files == null) return;
        for (File f : files) {
            try {
                Files.deleteIfExists(f.toPath());
            } catch (IOException ignored) {
                // best effort
            }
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
        List<String> cmd = new ArrayList<>();
        cmd.add(ytdlp);
        addYtDlpArgs(cmd);
        cmd.addAll(List.of("--encoding", "utf-8", "--flat-playlist", "--print", "%(id)s %(title)s",
                "--", "ytsearch" + count + ":" + query));
        for (String line : run(cmd, 60)) {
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

    /** Runs a program without a shell and returns its output lines; stderr is logged and summarized on failure. */
    private List<String> run(List<String> command, int timeoutSeconds) throws Exception {
        File log = new File(dir, "log.txt");
        Process process = new ProcessBuilder(command).start();
        // Read stdout and stderr on separate threads so pipes cannot fill up or block timeouts.
        var output = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try (var in = process.getInputStream()) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
            } catch (IOException e) {
                return List.<String>of();
            }
        });
        var errors = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try (var err = process.getErrorStream()) {
                return new String(err.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
            } catch (IOException e) {
                return List.<String>of();
            }
        });
        String exeName = new File(command.getFirst()).getName();
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IOException(exeName + " timed out");
        }
        List<String> stderrLines = errors.get();
        if (!stderrLines.isEmpty()) {
            appendLog(log, exeName, stderrLines);
        }
        if (process.exitValue() != 0) {
            String reason = extractErrorReason(stderrLines);
            throw new IOException(reason.isEmpty() ? exeName + " failed, see " + log : exeName + " failed: " + reason);
        }
        return output.get();
    }

    private synchronized void appendLog(File log, String exeName, List<String> lines) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("[").append(java.time.Instant.now()).append("] ").append(exeName).append('\n');
            for (String line : lines) {
                sb.append(line).append('\n');
            }
            Files.writeString(log.toPath(), sb.toString(), StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // best effort logging
        }
    }

    static String extractErrorReason(List<String> stderrLines) {
        if (stderrLines == null || stderrLines.isEmpty()) return "";
        String chosen = "";
        for (int i = stderrLines.size() - 1; i >= 0; i--) {
            String line = stderrLines.get(i).trim();
            if (line.startsWith("ERROR:")) {
                chosen = line.substring("ERROR:".length()).trim();
                break;
            }
        }
        if (chosen.isEmpty()) {
            for (int i = stderrLines.size() - 1; i >= 0; i--) {
                String line = stderrLines.get(i).trim();
                if (!line.isEmpty() && !line.startsWith("WARNING:")) {
                    chosen = line;
                    break;
                }
            }
        }
        if (chosen.length() > 140) {
            chosen = chosen.substring(0, 137) + "...";
        }
        return chosen;
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (var paths = Files.walk(root)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
        }
    }
}

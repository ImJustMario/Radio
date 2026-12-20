package io.github.imjustmario.radio.backend;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Radio backend: keeps the songs, builds radio.zip and serves it to players, and lets Minecraft
 * servers list, search and download songs. Everything but radio.zip needs the token.
 *
 * <p>API (plain text, UTF-8):
 * <ul>
 *   <li>GET /radio.zip - the resource pack, public</li>
 *   <li>GET /songs - first line "packHash\tchunkSeconds\tpackBytes", then "id\tchunks\tstation\ttitle" per song</li>
 *   <li>POST /download?station=name - body is a link or search text; answers a song line when done</li>
 *   <li>POST /remove - body is a song id</li>
 *   <li>GET /search?q=text - "videoId\ttitle" per result</li>
 *   <li>GET /state?since=version - what every station plays (see {@link Radio#snapshot}); waits up to 25 s
 *       for a newer version, so servers hear of changes at once</li>
 *   <li>POST /control?station=name - body is play [songId], pause, stop, next, prev, shuffle or loop</li>
 *   <li>GET /listener?uuid=id - the station that player listens to, or nothing;
 *       POST /listener - body "uuid station", or "uuid" to turn it off</li>
 * </ul>
 */
public final class Main {

    private record State(List<Song> songs, String hash, long packBytes, long totalLibraryBytes) {
    }

    private static volatile State state;
    private static Radio radio;
    private static PackCache packCache;

    public static void main(String[] args) throws Exception {
        Properties cfg = loadConfig(Path.of("backend.properties"));
        int chunkSeconds = Math.max(1, Integer.parseInt(cfg.getProperty("chunk-seconds")));
        Songs store = new Songs(new File("songs"), cfg.getProperty("yt-dlp"), cfg.getProperty("ffmpeg"), chunkSeconds,
                cfg.getProperty("quality"), cfg.getProperty("js-runtimes"),
                cfg.getProperty("cookies"), cfg.getProperty("proxies"));
        packCache = new PackCache(store);
        radio = new Radio(chunkSeconds);
        refresh(store);
        Executors.newSingleThreadScheduledExecutor().scheduleAtFixedRate(radio::tick, 100, 100, TimeUnit.MILLISECONDS);

        Path listenersFile = Path.of("listeners.properties");
        Properties listeners = new Properties();
        if (Files.exists(listenersFile)) {
            try (var in = Files.newBufferedReader(listenersFile)) {
                listeners.load(in);
            }
        }

        // One at a time: each download or removal rebuilds the whole pack.
        ExecutorService downloads = Executors.newSingleThreadExecutor();
        byte[] auth = ("Bearer " + cfg.getProperty("token")).getBytes(StandardCharsets.UTF_8);

        HttpServer http = HttpServer.create(new InetSocketAddress(Integer.parseInt(cfg.getProperty("port"))), 0);
        http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());

        http.createContext("/radio.zip", ex -> {
            String method = ex.getRequestMethod();
            if (!method.equals("GET") && !method.equals("HEAD")) {
                reply(ex, 405, "use GET or HEAD");
                return;
            }
            File pack = store.packFile();
            if (!pack.isFile()) {
                reply(ex, 404, "no pack");
                return;
            }
            long length = pack.length();
            ex.getResponseHeaders().set("Content-Type", "application/zip");
            ex.getResponseHeaders().set("Cache-Control",
                    query(ex, "v").isEmpty() ? "no-cache" : "public, max-age=31536000, immutable");
            if (method.equals("HEAD")) {
                ex.getResponseHeaders().set("Content-Length", String.valueOf(length));
                ex.sendResponseHeaders(200, -1);
                ex.close();
                return;
            }
            ex.sendResponseHeaders(200, length);
            try (var body = ex.getResponseBody()) {
                Files.copy(pack.toPath(), body);
            }
        });

        http.createContext("/pack/", ex -> {
            String method = ex.getRequestMethod();
            if (!method.equals("GET") && !method.equals("HEAD")) {
                reply(ex, 405, "use GET or HEAD");
                return;
            }
            String path = ex.getRequestURI().getPath();
            String fileName = path.startsWith("/pack/") ? path.substring("/pack/".length()) : "";
            String hash = fileName.endsWith(".zip") ? fileName.substring(0, fileName.length() - 4) : fileName;
            File pack = packCache.resolvePackFile(hash);
            if (pack == null || !pack.isFile()) {
                reply(ex, 404, "pack not found");
                return;
            }
            long length = pack.length();
            ex.getResponseHeaders().set("Content-Type", "application/zip");
            ex.getResponseHeaders().set("Cache-Control", "public, max-age=31536000, immutable");
            if (method.equals("HEAD")) {
                ex.getResponseHeaders().set("Content-Length", String.valueOf(length));
                ex.sendResponseHeaders(200, -1);
                ex.close();
                return;
            }
            ex.sendResponseHeaders(200, length);
            try (var body = ex.getResponseBody()) {
                Files.copy(pack.toPath(), body);
            }
        });

        http.createContext("/pack", authed(auth, ex -> {
            if (!ex.getRequestMethod().equals("POST")) {
                reply(ex, 405, "use POST");
                return;
            }
            String mode = query(ex, "mode");
            State s = state;
            try {
                PackCache.BuiltPack built;
                if ("custom".equalsIgnoreCase(mode)) {
                    String raw = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).trim();
                    List<String> ids = raw.isEmpty() ? List.of() : java.util.Arrays.stream(raw.split(","))
                            .map(String::trim)
                            .filter(id -> !id.isEmpty())
                            .toList();
                    built = packCache.packForCustom(s.songs(), ids, Songs.PACK_BUDGET_BYTES);
                } else {
                    String station = query(ex, "station");
                    if (station.isEmpty()) station = "main";
                    String volRaw = query(ex, "volume");
                    Integer volume = null;
                    if (!volRaw.isEmpty()) {
                        try {
                            volume = Integer.parseInt(volRaw);
                        } catch (NumberFormatException ignored) {
                            // keep null
                        }
                    }
                    String around = query(ex, "around");
                    built = packCache.packForStation(s.songs(), station, volume, around, Songs.PACK_BUDGET_BYTES);
                }
                String idsCsv = built.songIds().isEmpty() ? "-" : String.join(",", built.songIds());
                reply(ex, 200, built.hash() + "\t" + built.bytes() + "\t" + built.volumeIndex() + "\t"
                        + built.totalVolumes() + "\n" + idsCsv + "\n");
            } catch (Exception e) {
                reply(ex, 500, String.valueOf(e.getMessage()));
            }
        }));

        http.createContext("/songs", authed(auth, ex -> {
            State s = state;
            StringBuilder out = new StringBuilder(s.hash() + "\t" + chunkSeconds + "\t" + s.totalLibraryBytes() + "\n");
            for (Song song : s.songs()) out.append(line(store, song)).append('\n');
            reply(ex, 200, out.toString());
        }));

        http.createContext("/download", authed(auth, ex -> {
            if (!ex.getRequestMethod().equals("POST")) {
                reply(ex, 405, "use POST");
                return;
            }
            String input = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (input.isEmpty() || input.length() > 500 || input.contains("\n")) {
                reply(ex, 400, "send one link or search text");
                return;
            }
            String station = query(ex, "station");
            if (!station.matches(Songs.STATION_PATTERN)) {
                reply(ex, 400, "station names are 1-16 of a-z 0-9 _ -");
                return;
            }
            boolean rebuild = !"false".equalsIgnoreCase(query(ex, "rebuild"));
            String titleOverride = query(ex, "title");
            try {
                reply(ex, 200, line(downloads.submit(() -> download(store, input, station, rebuild, titleOverride)).get()));
            } catch (ExecutionException e) {
                reply(ex, 500, String.valueOf(e.getCause().getMessage()));
            } catch (InterruptedException e) {
                reply(ex, 500, "interrupted");
            }
        }));

        http.createContext("/rebuild", authed(auth, ex -> {
            if (!ex.getRequestMethod().equals("POST")) {
                reply(ex, 405, "use POST");
                return;
            }
            try {
                downloads.submit(() -> {
                    refresh(store);
                    return null;
                }).get();
                State s = state;
                reply(ex, 200, s.hash() + "\t" + s.packBytes());
            } catch (ExecutionException e) {
                reply(ex, 500, String.valueOf(e.getCause().getMessage()));
            } catch (InterruptedException e) {
                reply(ex, 500, "interrupted");
            }
        }));

        http.createContext("/spotify", authed(auth, ex -> {
            String url = query(ex, "url");
            if (url.isEmpty() || url.length() > 500) {
                reply(ex, 400, "send ?url=https://open.spotify.com/...");
                return;
            }
            try {
                Spotify.Collection col = Spotify.fetch(url);
                StringBuilder out = new StringBuilder(col.name()).append('\t').append(col.type()).append('\n');
                for (Spotify.Track t : col.tracks()) {
                    out.append(t.id()).append('\t')
                            .append(t.durationMs()).append('\t')
                            .append(t.artist()).append('\t')
                            .append(t.title()).append('\n');
                }
                reply(ex, 200, out.toString());
            } catch (IllegalArgumentException e) {
                reply(ex, 400, e.getMessage());
            } catch (Exception e) {
                reply(ex, 500, String.valueOf(e.getMessage()));
            }
        }));

        http.createContext("/remove", authed(auth, ex -> {
            if (!ex.getRequestMethod().equals("POST")) {
                reply(ex, 405, "use POST");
                return;
            }
            String id = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).trim();
            try {
                downloads.submit(() -> {
                    store.remove(id);
                    refresh(store);
                    System.out.println("Removed " + id);
                    return null;
                }).get();
                reply(ex, 200, "removed " + id);
            } catch (ExecutionException e) {
                reply(ex, 400, String.valueOf(e.getCause().getMessage()));
            } catch (InterruptedException e) {
                reply(ex, 500, "interrupted");
            }
        }));

        http.createContext("/search", authed(auth, ex -> {
            String query = query(ex, "q");
            if (query.isEmpty() || query.length() > 200) {
                reply(ex, 400, "send ?q=text");
                return;
            }
            try {
                StringBuilder out = new StringBuilder();
                for (String[] r : store.search(query, 5)) out.append(r[0]).append('\t').append(r[1]).append('\n');
                reply(ex, 200, out.toString());
            } catch (Exception e) {
                reply(ex, 500, String.valueOf(e.getMessage()));
            }
        }));

        http.createContext("/state", authed(auth, ex -> {
            long since;
            try {
                since = Long.parseLong(query(ex, "since"));
            } catch (NumberFormatException e) {
                since = 0;
            }
            try {
                reply(ex, 200, radio.await(since, 25_000));
            } catch (InterruptedException e) {
                reply(ex, 500, "interrupted");
            }
        }));

        http.createContext("/control", authed(auth, ex -> {
            if (!ex.getRequestMethod().equals("POST")) {
                reply(ex, 405, "use POST");
                return;
            }
            String station = query(ex, "station");
            String command = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (!station.matches(Songs.STATION_PATTERN)) {
                reply(ex, 400, "station names are 1-16 of a-z 0-9 _ -");
                return;
            }
            try {
                reply(ex, 200, radio.control(station, command));
            } catch (IllegalArgumentException e) {
                reply(ex, 400, e.getMessage());
            }
        }));

        http.createContext("/listener", authed(auth, ex -> {
            if (!ex.getRequestMethod().equals("POST")) {
                reply(ex, 200, listeners.getProperty(query(ex, "uuid"), ""));
                return;
            }
            String[] parts = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).trim().split(" ");
            try {
                String id = UUID.fromString(parts[0]).toString();
                if (parts.length > 2 || parts.length == 2 && !parts[1].matches(Songs.STATION_PATTERN)) {
                    throw new IllegalArgumentException();
                }
                synchronized (listeners) {
                    if (parts.length == 2) listeners.setProperty(id, parts[1]);
                    else listeners.remove(id);
                    try (var out = Files.newBufferedWriter(listenersFile)) {
                        listeners.store(out, "Station each player listens to");
                    }
                }
                reply(ex, 200, "ok");
            } catch (IllegalArgumentException e) {
                reply(ex, 400, "send \"uuid station\" or \"uuid\"");
            }
        }));

        http.start();
        System.out.println("Radio backend on port " + cfg.getProperty("port") + " with " + state.songs().size() + " songs");

        Path playlist = Path.of("playlist.txt");
        if (Files.exists(playlist)) {
            Set<String> have = new HashSet<>();
            state.songs().forEach(s -> have.add(s.source()));
            for (String source : Files.readAllLines(playlist)) {
                String input = source.trim();
                if (input.isEmpty() || input.startsWith("#") || !have.add(input)) continue;
                downloads.submit(() -> {
                    try {
                        download(store, input, "main");
                    } catch (Exception e) {
                        System.out.println("Playlist download of " + input + " failed: " + e.getMessage());
                    }
                });
            }
        }
    }

    private static Song download(Songs store, String input, String station) throws Exception {
        return download(store, input, station, true, null);
    }

    private static Song download(Songs store, String input, String station, boolean rebuild, String titleOverride) throws Exception {
        Song song = store.download(input, station, titleOverride);
        if (rebuild) refresh(store);
        System.out.println("Added " + song.id() + " " + song.title() + (rebuild ? "" : " (deferred rebuild)"));
        return song;
    }

    private static void refresh(Songs store) throws Exception {
        List<Song> songs = store.loadAll();
        long totalBytes = packCache.totalLibraryBytes(songs);
        PackCache.BuiltPack defaultPack = packCache.packForStation(songs, "main", 0, null, Songs.PACK_BUDGET_BYTES);
        packCache.setProtectedHash(defaultPack.hash());
        File cachedFile = packCache.resolvePackFile(defaultPack.hash());
        if (cachedFile != null && cachedFile.isFile()) {
            Files.copy(cachedFile.toPath(), store.packFile().toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        state = new State(songs, defaultPack.hash(), defaultPack.bytes(), totalBytes);
        radio.setSongs(songs, defaultPack.hash());
        if (totalBytes > Songs.PACK_BUDGET_BYTES) {
            System.out.printf("Library is %.1f MB; dynamic packs (<= 45 MB each) enabled.%n",
                    totalBytes / (1024.0 * 1024.0));
        }
    }

    private static String line(Song song) {
        return song.id() + "\t" + song.chunks() + "\t" + song.station() + "\t" + song.title().replace('\t', ' ');
    }

    private static String line(Songs store, Song song) {
        return line(song) + "\t" + store.songBytes(song);
    }

    /** A query parameter, decoded, or "" when missing. */
    private static String query(HttpExchange ex, String name) {
        String raw = ex.getRequestURI().getRawQuery();
        if (raw == null) return "";
        for (String pair : raw.split("&")) {
            if (pair.startsWith(name + "=")) return URLDecoder.decode(pair.substring(name.length() + 1), StandardCharsets.UTF_8).trim();
        }
        return "";
    }

    /** Reads the config, filling in defaults and a random token the first time, and writes it back. */
    private static Properties loadConfig(Path file) throws IOException {
        Properties cfg = new Properties();
        if (Files.exists(file)) {
            try (var in = Files.newBufferedReader(file)) {
                cfg.load(in);
            }
        }
        cfg.putIfAbsent("port", "8790");
        cfg.putIfAbsent("chunk-seconds", "5");
        cfg.putIfAbsent("yt-dlp", "yt-dlp");
        cfg.putIfAbsent("ffmpeg", "ffmpeg");
        // Vorbis quality, -1 (smallest) to 10. 1 fits about 35-40 songs in the 50 MB 1.8 allows.
        cfg.putIfAbsent("quality", "1");
        // JS runtime(s) for yt-dlp (e.g. "auto", "node", "deno,node", or "none").
        cfg.putIfAbsent("js-runtimes", "auto");
        // Optional Netscape cookies.txt path passed to yt-dlp as --cookies.
        cfg.putIfAbsent("cookies", "");
        // Optional proxy URL or comma-separated list of proxies rotated per yt-dlp call.
        cfg.putIfAbsent("proxies", "");
        if (cfg.getProperty("token", "").isBlank()) {
            byte[] token = new byte[24];
            new SecureRandom().nextBytes(token);
            cfg.setProperty("token", HexFormat.of().formatHex(token));
        }
        try (var out = Files.newBufferedWriter(file)) {
            cfg.store(out, "Radio backend. Put the token in each plugin's config.yml.");
        }
        return cfg;
    }

    private static HttpHandler authed(byte[] expected, HttpHandler handler) {
        return ex -> {
            String got = ex.getRequestHeaders().getFirst("Authorization");
            if (got == null || !MessageDigest.isEqual(expected, got.getBytes(StandardCharsets.UTF_8))) {
                reply(ex, 401, "bad token");
                return;
            }
            handler.handle(ex);
        };
    }

    private static void reply(HttpExchange ex, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        ex.sendResponseHeaders(code, bytes.length == 0 ? -1 : bytes.length);
        try (var out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}

package io.github.imjustmario.radio.backend;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses public Spotify playlists, albums, and tracks via Spotify's embed endpoint (no API keys needed). */
final class Spotify {

    record Track(String id, String title, String artist, long durationMs) {
    }

    record Collection(String type, String name, List<Track> tracks) {
    }

    record Target(String type, String id) {
    }

    private static final Pattern URL_PATTERN = Pattern.compile(
            "^https?://open\\.spotify\\.com/(?:intl-[a-zA-Z-]+/)?(playlist|album|track)/([A-Za-z0-9]{16,32})(?:[/?#].*)?$"
    );
    private static final Pattern URI_PATTERN = Pattern.compile(
            "^spotify:(playlist|album|track):([A-Za-z0-9]{16,32})$"
    );
    private static final Pattern NEXT_DATA_PATTERN = Pattern.compile(
            "<script id=\"__NEXT_DATA__\" type=\"application/json\">(.+?)</script>",
            Pattern.DOTALL
    );

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private Spotify() {
    }

    static Target parseTarget(String rawUrl) {
        if (rawUrl == null) return null;
        String trimmed = rawUrl.trim();
        Matcher urlMatcher = URL_PATTERN.matcher(trimmed);
        if (urlMatcher.matches()) {
            return new Target(urlMatcher.group(1), urlMatcher.group(2));
        }
        Matcher uriMatcher = URI_PATTERN.matcher(trimmed);
        if (uriMatcher.matches()) {
            return new Target(uriMatcher.group(1), uriMatcher.group(2));
        }
        return null;
    }

    static Collection fetch(String rawUrl) throws Exception {
        String url = rawUrl == null ? "" : rawUrl.trim();
        if (url.startsWith("https://spotify.link/") || url.startsWith("http://spotify.link/")) {
            HttpRequest resolveReq = HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", "Mozilla/5.0")
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<Void> resolved = HTTP.send(resolveReq, HttpResponse.BodyHandlers.discarding());
            url = resolved.uri().toString();
        }
        Target target = parseTarget(url);
        if (target == null) {
            throw new IllegalArgumentException("invalid Spotify playlist/album/track link");
        }
        String embedUrl = "https://open.spotify.com/embed/" + target.type() + "/" + target.id();
        HttpRequest req = HttpRequest.newBuilder(URI.create(embedUrl))
                .header("User-Agent", "Mozilla/5.0")
                .timeout(Duration.ofSeconds(15))
                .GET()
                .build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new IOException("Spotify returned HTTP " + resp.statusCode());
        }
        return parseEmbedHtml(resp.body());
    }

    @SuppressWarnings("unchecked")
    static Collection parseEmbedHtml(String html) throws IOException {
        if (html == null) throw new IOException("empty Spotify response");
        Matcher m = NEXT_DATA_PATTERN.matcher(html);
        if (!m.find()) {
            throw new IOException("Spotify embed data not found (playlist may be private or unavailable)");
        }
        Object parsed = Json.parse(m.group(1));
        Map<String, Object> entity = asMap(getPath(parsed, "props", "pageProps", "state", "data", "entity"));
        if (entity == null) {
            throw new IOException("Spotify entity missing (playlist may be private or deleted)");
        }

        String type = clean(asString(entity.get("type")));
        if (type.isEmpty()) type = "playlist";
        String name = clean(asString(entity.get("name")));
        if (name.isEmpty()) name = clean(asString(entity.get("title")));
        if (name.isEmpty()) name = "Spotify " + type;

        List<Track> tracks = new ArrayList<>();
        if ("track".equals(type)) {
            String id = extractUriId(asString(entity.get("uri")));
            String title = clean(asString(entity.get("name")));
            if (title.isEmpty()) title = clean(asString(entity.get("title")));
            String artist = joinArtists(entity.get("artists"));
            if (artist.isEmpty()) artist = clean(asString(entity.get("subtitle")));
            long durationMs = asLong(entity.get("duration"));
            if (!title.isEmpty()) {
                tracks.add(new Track(id, title, artist, durationMs));
            }
        } else {
            List<Object> trackList = asList(entity.get("trackList"));
            if (trackList != null) {
                for (Object item : trackList) {
                    Map<String, Object> t = asMap(item);
                    if (t == null) continue;
                    String title = clean(asString(t.get("title")));
                    if (title.isEmpty()) title = clean(asString(t.get("name")));
                    if (title.isEmpty()) continue;
                    String artist = clean(asString(t.get("subtitle")));
                    long durationMs = asLong(t.get("duration"));
                    String id = extractUriId(asString(t.get("uri")));
                    tracks.add(new Track(id, title, artist, durationMs));
                }
            }
        }
        return new Collection(type, name, tracks);
    }

    private static String extractUriId(String uri) {
        if (uri == null || uri.isBlank()) return "";
        int idx = uri.lastIndexOf(':');
        return idx >= 0 ? uri.substring(idx + 1).trim() : uri.trim();
    }

    private static String joinArtists(Object raw) {
        List<Object> list = asList(raw);
        if (list == null) return "";
        List<String> names = new ArrayList<>();
        for (Object o : list) {
            Map<String, Object> m = asMap(o);
            if (m != null) {
                String n = clean(asString(m.get("name")));
                if (!n.isEmpty()) names.add(n);
            }
        }
        return String.join(", ", names);
    }

    private static String clean(String raw) {
        if (raw == null) return "";
        return raw.replace('\u00A0', ' ')
                .replace('\t', ' ')
                .replace('\r', ' ')
                .replace('\n', ' ')
                .trim();
    }

    private static Object getPath(Object root, String... keys) {
        Object cur = root;
        for (String key : keys) {
            Map<String, Object> map = asMap(cur);
            if (map == null) return null;
            cur = map.get(key);
        }
        return cur;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object o) {
        return o instanceof List<?> l ? (List<Object>) l : null;
    }

    private static String asString(Object o) {
        return o instanceof String str ? str : "";
    }

    private static long asLong(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }
}

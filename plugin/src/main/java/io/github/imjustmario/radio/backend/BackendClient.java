package io.github.imjustmario.radio.backend;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.bukkit.plugin.java.JavaPlugin;

/** Async HTTP client talking to the standalone radio backend. All callbacks run on the Bukkit main thread. */
public final class BackendClient {

    private final JavaPlugin plugin;
    private final ExecutorService executor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "radio-http");
        t.setDaemon(true);
        return t;
    });
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .executor(executor)
            .build();

    private String backendUrl;
    private String token;
    private volatile CompletableFuture<HttpResponse<String>> watchRequest;
    private volatile boolean stopped;

    public BackendClient(JavaPlugin plugin, String backendUrl, String token) {
        this.plugin = plugin;
        this.backendUrl = backendUrl;
        this.token = token;
    }

    public void updateConfig(String backendUrl, String token) {
        this.backendUrl = backendUrl;
        this.token = token;
    }

    public void shutdown() {
        stopped = true;
        CompletableFuture<HttpResponse<String>> pending = watchRequest;
        if (pending != null) pending.cancel(true);
        executor.shutdownNow();
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(backendUrl + path))
                .header("Authorization", "Bearer " + token);
    }

    private void call(HttpRequest request, Consumer<String> ok, Consumer<String> failed) {
        if (stopped || !plugin.isEnabled()) return;
        client.sendAsync(request, HttpResponse.BodyHandlers.ofString()).whenComplete((response, error) -> {
            String message = error != null ? "backend unreachable (" + error.getMessage() + ")"
                    : response.statusCode() != 200 ? response.body() : null;
            if (stopped || !plugin.isEnabled()) return;
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (message == null) ok.accept(response.body());
                else failed.accept(message);
            });
        });
    }

    public void fetchSongs(Consumer<String> ok, Consumer<String> failed) {
        call(request("/songs").timeout(Duration.ofSeconds(10)).build(), ok, failed);
    }

    public void watchState(long sinceVersion, BiConsumer<String, Long> ok, Runnable failed) {
        if (stopped || !plugin.isEnabled()) return;
        HttpRequest req = request("/state?since=" + sinceVersion).timeout(Duration.ofSeconds(40)).build();
        CompletableFuture<HttpResponse<String>> future = client.sendAsync(req, HttpResponse.BodyHandlers.ofString());
        watchRequest = future;
        future.whenComplete((response, error) -> {
            long received = System.nanoTime();
            if (stopped || !plugin.isEnabled()) return;
            if (error == null && response.statusCode() == 200) {
                plugin.getServer().getScheduler().runTask(plugin, () -> ok.accept(response.body(), received));
            } else {
                plugin.getServer().getScheduler().runTaskLater(plugin, failed, 20L * 5);
            }
        });
    }

    public void control(String station, String command, Consumer<String> ok, Consumer<String> failed) {
        HttpRequest req = request("/control?station=" + encode(station))
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.ofString(command))
                .build();
        call(req, ok, failed);
    }

    public void download(String station, String input, Consumer<String> ok, Consumer<String> failed) {
        download(station, input, true, null, ok, failed);
    }

    public void download(String station, String input, boolean rebuild, String titleOverride,
                         Consumer<String> ok, Consumer<String> failed) {
        StringBuilder path = new StringBuilder("/download?station=").append(encode(station))
                .append("&rebuild=").append(rebuild);
        if (titleOverride != null && !titleOverride.isBlank()) {
            path.append("&title=").append(encode(titleOverride));
        }
        HttpRequest req = request(path.toString())
                .timeout(Duration.ofMinutes(15))
                .POST(HttpRequest.BodyPublishers.ofString(input))
                .build();
        call(req, ok, failed);
    }

    public void rebuildPack(Consumer<String> ok, Consumer<String> failed) {
        HttpRequest req = request("/rebuild")
                .timeout(Duration.ofMinutes(5))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        call(req, ok, failed);
    }

    public void fetchSpotify(String url, Consumer<String> ok, Consumer<String> failed) {
        HttpRequest req = request("/spotify?url=" + encode(url))
                .timeout(Duration.ofSeconds(30))
                .build();
        call(req, ok, failed);
    }

    public void requestStationPack(String station, Integer volume, String aroundSongId,
                                   Consumer<String> ok, Consumer<String> failed) {
        StringBuilder path = new StringBuilder("/pack?station=").append(encode(station));
        if (volume != null) {
            path.append("&volume=").append(volume);
        }
        if (aroundSongId != null && !aroundSongId.isBlank() && !aroundSongId.equals("-")) {
            path.append("&around=").append(encode(aroundSongId));
        }
        HttpRequest req = request(path.toString())
                .timeout(Duration.ofMinutes(2))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        call(req, ok, failed);
    }

    public void requestCustomPack(List<String> songIds, Consumer<String> ok, Consumer<String> failed) {
        String csv = String.join(",", songIds);
        HttpRequest req = request("/pack?mode=custom")
                .timeout(Duration.ofMinutes(2))
                .POST(HttpRequest.BodyPublishers.ofString(csv))
                .build();
        call(req, ok, failed);
    }

    public void remove(String songId, Consumer<String> ok, Consumer<String> failed) {
        HttpRequest req = request("/remove")
                .timeout(Duration.ofMinutes(2))
                .POST(HttpRequest.BodyPublishers.ofString(songId))
                .build();
        call(req, ok, failed);
    }

    public void search(String query, Consumer<String> ok, Consumer<String> failed) {
        HttpRequest req = request("/search?q=" + encode(query))
                .timeout(Duration.ofMinutes(1))
                .build();
        call(req, ok, failed);
    }

    public void saveListener(UUID uuid, String station, Consumer<String> failed) {
        String body = uuid + (station == null ? "" : " " + station);
        HttpRequest req = request("/listener")
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        call(req, ok -> {
        }, failed);
    }

    public void lookupListener(UUID uuid, Consumer<String> ok, Consumer<String> failed) {
        HttpRequest req = request("/listener?uuid=" + uuid)
                .timeout(Duration.ofSeconds(10))
                .build();
        call(req, ok, failed);
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}

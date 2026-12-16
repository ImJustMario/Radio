package dev.radio;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.ComponentBuilder;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Radio stations for the whole server. The backend cuts songs into chunks and puts every chunk in
 * one resource pack as a sound; this plays the chunks back to back, so pausing and tuning in
 * mid-song work even though 1.8 can neither stop a sound nor start one part way through.
 */
public final class RadioPlugin extends JavaPlugin implements Listener {

    private static final String MAIN = "main";
    private static final String STATION_PATTERN = "[a-z0-9_-]{1,16}";
    private static final List<String> PLAYER_COMMANDS = List.of("list", "now", "info", "station", "update");
    private static final List<String> ADMIN_COMMANDS = List.of(
            "play", "pause", "stop", "next", "prev", "shuffle", "loop", "download", "search", "remove");
    /** 1.8 hears a sound up to 16 * volume blocks away, so a big volume keeps it from fading as the player walks. */
    private static final float VOLUME = 1000f;
    /** 1.8 clients reject server resource packs over 50 MB. */
    private static final long MAX_PACK_BYTES = 50L * 1024 * 1024;
    private static final long WARN_PACK_BYTES = 45L * 1024 * 1024;

    private final Map<String, Station> stations = new LinkedHashMap<>();
    /** Station each online player has the radio on for; the backend keeps it across servers and joins. */
    private final Map<UUID, String> listening = new HashMap<>();
    /** Pack hash each player was last sent this session. */
    private final Map<UUID, String> sentPack = new HashMap<>();
    private final ExecutorService httpExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "radio-http");
        t.setDaemon(true);
        return t;
    });
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .executor(httpExecutor)
            .build();

    private String backendUrl;
    private String publicUrl;
    private String token;
    private String packHash = "";
    private long packBytes;
    private long chunkNanos = Duration.ofSeconds(5).toNanos();
    private long stateVersion;
    private boolean backendDown;
    private volatile CompletableFuture<HttpResponse<String>> watchRequest;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        backendUrl = getConfig().getString("backend-url", "").replaceAll("/+$", "");
        String configured = getConfig().getString("public-url", "").replaceAll("/+$", "");
        publicUrl = configured.isEmpty() ? backendUrl : configured;
        token = getConfig().getString("token", "");
        if (token.isEmpty()) getLogger().warning("No token in config.yml: copy it from the backend's backend.properties.");

        stations.put(MAIN, new Station(MAIN));

        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 1, 1);
        watch();
        // Players already online after a reload.
        getServer().getOnlinePlayers().forEach(p -> restore(p, false));
    }

    @Override
    public void onDisable() {
        CompletableFuture<HttpResponse<String>> pending = watchRequest;
        if (pending != null) pending.cancel(true);
        httpExecutor.shutdownNow();
        listening.clear();
        sentPack.clear();
    }

    // ---- backend ----

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(backendUrl + path)).header("Authorization", "Bearer " + token);
    }

    /** Sends a request off the main thread and hands the answer back on it; non-200 answers become errors. */
    private void call(HttpRequest request, Consumer<String> ok, Consumer<String> failed) {
        client.sendAsync(request, HttpResponse.BodyHandlers.ofString()).whenComplete((response, error) -> {
            String message = error != null ? "backend unreachable (" + error.getMessage() + ")"
                    : response.statusCode() != 200 ? response.body() : null;
            if (!isEnabled()) return;
            getServer().getScheduler().runTask(this, () -> {
                if (message == null) ok.accept(response.body());
                else failed.accept(message);
            });
        });
    }

    private void refresh() {
        refresh(() -> {
        });
    }

    /** Asks the backend for the song list, then runs {@code then} on the main thread whether or not that worked. */
    private void refresh(Runnable then) {
        call(request("/songs").timeout(Duration.ofSeconds(10)).build(), body -> {
            if (backendDown) getLogger().info("Backend is back.");
            backendDown = false;
            apply(body);
            then.run();
        }, error -> {
            if (!backendDown) getLogger().warning("Could not list songs: " + error);
            backendDown = true;
            then.run();
        });
    }

    private void apply(String body) {
        List<String> lines = body.lines().toList();
        if (lines.isEmpty()) return;
        String[] header = lines.get(0).split("\t");
        Map<String, List<Song>> byStation = new LinkedHashMap<>();
        byStation.put(MAIN, new ArrayList<>());
        for (String line : lines.subList(1, lines.size())) {
            String[] parts = line.split("\t", 4);
            if (parts.length == 4) {
                byStation.computeIfAbsent(parts[2], k -> new ArrayList<>()).add(new Song(parts[0], parts[3], parts[2], Integer.parseInt(parts[1])));
            }
        }
        // Keep empty stations someone is tuned to, so an admin can fill a new one.
        for (String name : listening.values()) byStation.putIfAbsent(name, new ArrayList<>());
        stations.keySet().retainAll(byStation.keySet());
        byStation.forEach((name, songs) -> {
            Station s = stations.computeIfAbsent(name, Station::new);
            s.songs.clear();
            s.songs.addAll(songs);
        });
        chunkNanos = Duration.ofSeconds(Long.parseLong(header[1])).toNanos();
        if (header.length >= 3) {
            try {
                packBytes = Long.parseLong(header[2]);
            } catch (NumberFormatException ignored) {
                packBytes = 0;
            }
        }

        if (!header[0].equals(packHash)) {
            packHash = header[0];
            // Loading a pack freezes the game for a moment, so the player picks when.
            onlineListeners().forEach(this::offerUpdate);
        }
    }

    /**
     * Waits on the backend for what the stations play and follows it. Every server does the same,
     * so a command on one is heard on all of them.
     */
    private void watch() {
        if (!isEnabled()) return;
        HttpRequest req = request("/state?since=" + stateVersion).timeout(Duration.ofSeconds(40)).build();
        CompletableFuture<HttpResponse<String>> future = client.sendAsync(req, HttpResponse.BodyHandlers.ofString());
        watchRequest = future;
        future.whenComplete((response, error) -> {
            // Taken here, not on the main thread, so a busy tick does not shift the timeline.
            long received = System.nanoTime();
            if (!isEnabled()) return;
            if (error == null && response.statusCode() == 200) {
                getServer().getScheduler().runTask(this, () -> {
                    if (backendDown) getLogger().info("Backend is back.");
                    backendDown = false;
                    applyState(response.body(), received);
                    watch();
                });
            } else {
                getServer().getScheduler().runTaskLater(this, this::watch, 20 * 5);
            }
        });
    }

    private void applyState(String body, long received) {
        List<String> lines = body.lines().toList();
        if (lines.isEmpty()) return;
        String[] header = lines.get(0).split("\t");
        stateVersion = Long.parseLong(header[0]);
        chunkNanos = Duration.ofSeconds(Long.parseLong(header[2])).toNanos();
        // Songs added or removed, maybe from another server.
        if (!header[1].equals(packHash)) refresh();
        for (String line : lines.subList(1, lines.size())) {
            String[] p = line.split("\t");
            if (p.length != 6) continue;
            Station s = stations.computeIfAbsent(p[0], Station::new);
            s.shuffle = Boolean.parseBoolean(p[2]);
            s.loop = Boolean.parseBoolean(p[3]);
            s.sync(Boolean.parseBoolean(p[1]), p[4], Long.parseLong(p[5]) * 1_000_000, received, chunkNanos);
        }
    }

    // ---- playback ----

    private void tick() {
        // Timed by the clock, not by ticks, so lag does not stretch the gaps between chunks.
        long now = System.nanoTime();
        for (Station s : stations.values()) {
            int chunk = s.due(now, chunkNanos);
            if (chunk < 0) continue;
            Song song = s.song();
            List<Player> players = listenersOf(s.name);
            if (chunk == 0) players.forEach(p -> nowPlaying(p, song));
            String key = song.key(chunk);
            for (Player p : players) p.playSound(p.getLocation(), key, VOLUME, 1f);
        }
    }

    private List<Player> onlineListeners() {
        List<Player> players = new ArrayList<>();
        for (UUID id : listening.keySet()) {
            Player p = getServer().getPlayer(id);
            if (p != null) players.add(p);
        }
        return players;
    }

    private List<Player> listenersOf(String station) {
        return onlineListeners().stream().filter(p -> station.equals(listening.get(p.getUniqueId()))).toList();
    }

    /** The station a sender's commands act on: the one they listen to, else main. */
    private Station stationOf(CommandSender sender) {
        String name = sender instanceof Player p ? listening.getOrDefault(p.getUniqueId(), MAIN) : MAIN;
        return stations.computeIfAbsent(name, Station::new);
    }

    private void tuneIn(Player p, String station) {
        listening.put(p.getUniqueId(), station);
        stations.computeIfAbsent(station, Station::new);
        saveListener(p, station);
        sendPack(p);
    }

    /** Tells the backend, so the radio stays on when the player moves to another server. Null turns it off. */
    private void saveListener(Player p, String station) {
        String body = p.getUniqueId() + (station == null ? "" : " " + station);
        call(request("/listener").timeout(Duration.ofSeconds(10)).POST(HttpRequest.BodyPublishers.ofString(body)).build(), ok -> {
        }, error -> getLogger().warning("Could not save " + p.getName() + "'s station: " + error));
    }

    /** Turns the radio back on for a player who had it on, here or on another server. */
    private void restore(Player p, boolean greet) {
        call(request("/listener?uuid=" + p.getUniqueId()).timeout(Duration.ofSeconds(10)).build(), body -> {
            String station = body.trim();
            if (!p.isOnline() || !station.matches(STATION_PATTERN)) return;
            listening.put(p.getUniqueId(), station);
            stations.computeIfAbsent(station, Station::new);
            // Ask the backend first: a pack hash even a minute old can be one the game has cached and loads as is.
            refresh(() -> {
                if (!p.isOnline()) return;
                sendPack(p);
                if (greet) p.sendMessage(ChatColor.GRAY + "Radio on (" + station + "). /radio to turn it off.");
            });
        }, error -> getLogger().warning("Could not look up " + p.getName() + "'s station: " + error));
    }

    // ---- resource pack ----

    private void sendPack(Player p) {
        if (packHash.isEmpty() || packHash.equals(sentPack.put(p.getUniqueId(), packHash))) return;
        String url = publicUrl + "/radio.zip?v=" + packHash;
        try {
            // 1.8's API cannot pass the hash, and without it the game downloads the pack again on every join.
            Object handle = p.getClass().getMethod("getHandle").invoke(p);
            handle.getClass().getMethod("setResourcePack", String.class, String.class).invoke(handle, url, packHash);
        } catch (ReflectiveOperationException e) {
            p.setResourcePack(url);
        }
    }

    private void offerUpdate(Player p) {
        if (packHash.equals(sentPack.get(p.getUniqueId()))) return;
        TextComponent text = new TextComponent(ChatColor.YELLOW + "New songs on the radio. " + ChatColor.GREEN + "[Click to update]");
        text.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/radio update"));
        text.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new ComponentBuilder("Reloads the radio resource pack").create()));
        p.spigot().sendMessage(text);
    }

    // ---- events ----

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        restore(event.getPlayer(), true);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        sentPack.remove(event.getPlayer().getUniqueId());
        listening.remove(event.getPlayer().getUniqueId());
    }

    // ---- commands ----

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "" : args[0].toLowerCase();
        String rest = String.join(" ", List.of(args).subList(Math.min(1, args.length), args.length)).trim();

        if (sub.isEmpty() || PLAYER_COMMANDS.contains(sub)) {
            if (!sender.hasPermission("radio.use")) return deny(sender);
            switch (sub) {
                case "" -> toggle(sender);
                case "list" -> list(sender);
                case "now" -> now(sender);
                case "info" -> info(sender);
                case "station" -> station(sender, rest.toLowerCase());
                case "update" -> {
                    if (sender instanceof Player p && listening.containsKey(p.getUniqueId())) refresh(() -> sendPack(p));
                }
                default -> {
                }
            }
            return true;
        }

        if (!ADMIN_COMMANDS.contains(sub)) return false;
        if (!sender.hasPermission("radio.admin")) return deny(sender);
        Station s = stationOf(sender);

        switch (sub) {
            case "download" -> {
                if (rest.isEmpty()) return false;
                download(sender, s.name, rest);
                return true;
            }
            case "search" -> {
                if (rest.isEmpty()) return false;
                search(sender, rest);
                return true;
            }
            case "shuffle", "loop" -> {
                control(sender, s, sub);
                return true;
            }
            default -> {
            }
        }

        if (s.songs.isEmpty()) {
            sender.sendMessage(ChatColor.RED + s.name + " has no songs yet: /radio download <link>");
            return true;
        }
        int n = 0;
        if ((sub.equals("play") || sub.equals("remove")) && !rest.isEmpty()) {
            try {
                n = Integer.parseInt(rest);
            } catch (NumberFormatException ignored) {
                // stays 0, rejected below
            }
            if (n < 1 || n > s.songs.size()) {
                sender.sendMessage(ChatColor.RED + "Pick a number from /radio list.");
                return true;
            }
        }
        switch (sub) {
            case "play" -> control(sender, s, n > 0 ? "play " + s.songs.get(n - 1).id() : "play");
            case "pause", "stop", "next", "prev" -> control(sender, s, sub);
            case "remove" -> {
                if (n == 0) return false;
                remove(sender, s.songs.get(n - 1));
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /** Playback lives in the backend, so the change reaches every server. */
    private void control(CommandSender who, Station s, String command) {
        HttpRequest req = request("/control?station=" + URLEncoder.encode(s.name, StandardCharsets.UTF_8))
                .timeout(Duration.ofSeconds(10)).POST(HttpRequest.BodyPublishers.ofString(command)).build();
        call(req, done -> who.sendMessage(ChatColor.GRAY + "Radio " + s.name + ": " + done + " (takes effect when the current piece ends)"),
                error -> who.sendMessage(ChatColor.RED + "Radio " + s.name + ": " + error));
    }

    private void toggle(CommandSender sender) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Only players can listen.");
            return;
        }
        if (listening.remove(p.getUniqueId()) != null) {
            saveListener(p, null);
            p.sendMessage(ChatColor.GRAY + "Radio off.");
            return;
        }
        refresh(() -> {
            if (!p.isOnline() || listening.containsKey(p.getUniqueId())) return;
            tuneIn(p, MAIN);
            p.sendMessage(ChatColor.GRAY + "Radio on (main). Volume: the Jukebox/Note Blocks slider. Other stations: /radio station");
            Song song = stations.get(MAIN).song();
            if (song != null) nowPlaying(p, song);
        });
    }

    private void list(CommandSender sender) {
        Station s = stationOf(sender);
        sender.sendMessage(ChatColor.GRAY + "Station " + s.name + (s.shuffle ? ", shuffle" : "") + (s.loop ? ", repeat" : "")
                + (s.playing ? "" : ", paused") + ":");
        if (s.songs.isEmpty()) sender.sendMessage(ChatColor.GRAY + "  No songs yet.");
        for (int i = 0; i < s.songs.size(); i++) {
            sender.sendMessage((i == s.index() ? ChatColor.GOLD + "▶ " : ChatColor.WHITE + "  ") + (i + 1) + ". " + s.songs.get(i).title());
        }
    }

    private void now(CommandSender sender) {
        Station s = stationOf(sender);
        Song song = s.song();
        if (song == null) {
            sender.sendMessage(ChatColor.GRAY + "Station " + s.name + ": nothing playing.");
            return;
        }
        String status = s.playing ? "playing" : "paused";
        String modes = (s.shuffle ? ", shuffle" : "") + (s.loop ? ", repeat" : "");
        sender.sendMessage(ChatColor.GOLD + "♪ " + song.title());
        sender.sendMessage(ChatColor.GRAY + "Station " + ChatColor.WHITE + s.name + ChatColor.GRAY
                + " (" + (s.index() + 1) + "/" + s.songs.size() + ") - " + status + modes);
    }

    private void info(CommandSender sender) {
        Station s = stationOf(sender);
        Song song = s.song();
        int totalSongs = stations.values().stream().mapToInt(st -> st.songs.size()).sum();
        String tuned = sender instanceof Player p
                ? listening.getOrDefault(p.getUniqueId(), "off (viewing " + MAIN + ")")
                : s.name;
        ChatColor packColor = packBytes > MAX_PACK_BYTES ? ChatColor.RED
                : packBytes >= WARN_PACK_BYTES ? ChatColor.YELLOW : ChatColor.GREEN;
        String packLimitNote = packBytes > MAX_PACK_BYTES ? " (over 1.8 limit!)" : "";
        String shortHash = packHash.isEmpty() ? "none" : packHash.substring(0, Math.min(8, packHash.length()));

        sender.sendMessage(ChatColor.GOLD + "Radio Info:");
        sender.sendMessage(ChatColor.GRAY + "  Backend: " + (backendDown ? ChatColor.RED + "unreachable" : ChatColor.GREEN + "connected"));
        sender.sendMessage(ChatColor.GRAY + "  Station: " + ChatColor.WHITE + tuned
                + ChatColor.GRAY + " (" + listenersOf(s.name).size() + " listening, " + onlineListeners().size() + " total)");
        sender.sendMessage(ChatColor.GRAY + "  Now playing: " + (song == null ? ChatColor.WHITE + "none"
                : ChatColor.WHITE + song.title() + ChatColor.GRAY + (s.playing ? "" : " (paused)")));
        sender.sendMessage(ChatColor.GRAY + "  Library: " + ChatColor.WHITE + totalSongs + " songs"
                + ChatColor.GRAY + " across " + ChatColor.WHITE + stations.size() + " stations");
        sender.sendMessage(ChatColor.GRAY + "  Resource pack: " + packColor + formatMb(packBytes) + " / 50.0 MB" + packLimitNote
                + ChatColor.GRAY + " (" + shortHash + ")");
    }

    private void station(CommandSender sender, String name) {
        if (name.isEmpty()) {
            sender.sendMessage(ChatColor.GRAY + "Stations (/radio station <name>):");
            stations.values().forEach(s -> sender.sendMessage(ChatColor.WHITE + "  " + s.name + ChatColor.GRAY
                    + " - " + s.songs.size() + " songs, " + listenersOf(s.name).size() + " listening"));
            return;
        }
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Only players can listen.");
            return;
        }
        if (!name.matches(STATION_PATTERN)) {
            p.sendMessage(ChatColor.RED + "Station names are 1-16 of a-z 0-9 _ -");
            return;
        }
        if (!stations.containsKey(name) && !p.hasPermission("radio.admin")) {
            p.sendMessage(ChatColor.RED + "No station " + name + ". /radio station lists them.");
            return;
        }
        refresh(() -> {
            if (!p.isOnline()) return;
            tuneIn(p, name);
            Station s = stations.get(name);
            p.sendMessage(ChatColor.GRAY + "Tuned in to " + name + (s.songs.isEmpty() ? " (empty: /radio download <link> fills it)" : "") + ".");
            if (s.song() != null) nowPlaying(p, s.song());
        });
    }

    private void download(CommandSender who, String station, String input) {
        who.sendMessage(ChatColor.GRAY + "Downloading " + input + " to " + station + "...");
        HttpRequest req = request("/download?station=" + URLEncoder.encode(station, StandardCharsets.UTF_8))
                .timeout(Duration.ofMinutes(15)).POST(HttpRequest.BodyPublishers.ofString(input)).build();
        call(req, body -> {
            String[] parts = body.trim().split("\t", 4);
            who.sendMessage(ChatColor.GREEN + "Added " + (parts.length == 4 ? parts[3] : body) + " to " + station + ".");
            refresh(() -> warnPackSize(who));
        }, error -> who.sendMessage(ChatColor.RED + "Download failed: " + error));
    }

    private void warnPackSize(CommandSender who) {
        if (packBytes > MAX_PACK_BYTES) {
            who.sendMessage(ChatColor.RED + "Warning: radio.zip is " + formatMb(packBytes)
                    + " / 50.0 MB — Minecraft 1.8 clients will reject it! Remove some songs.");
        } else if (packBytes >= WARN_PACK_BYTES) {
            who.sendMessage(ChatColor.YELLOW + "Heads up: radio.zip is " + formatMb(packBytes)
                    + " / 50.0 MB (near the 1.8 client limit).");
        }
    }

    private static String formatMb(long bytes) {
        return String.format(Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0));
    }

    private void remove(CommandSender who, Song song) {
        call(request("/remove").timeout(Duration.ofMinutes(2)).POST(HttpRequest.BodyPublishers.ofString(song.id())).build(), body -> {
            who.sendMessage(ChatColor.GREEN + "Removed " + song.title() + ".");
            refresh();
        }, error -> who.sendMessage(ChatColor.RED + "Remove failed: " + error));
    }

    private void search(CommandSender who, String query) {
        who.sendMessage(ChatColor.GRAY + "Searching...");
        HttpRequest req = request("/search?q=" + URLEncoder.encode(query, StandardCharsets.UTF_8)).timeout(Duration.ofMinutes(1)).build();
        call(req, body -> {
            List<String> lines = body.lines().filter(l -> l.contains("\t")).toList();
            if (lines.isEmpty()) who.sendMessage(ChatColor.RED + "Nothing found.");
            for (String line : lines) {
                String[] r = line.split("\t", 2);
                String command = "/radio download https://youtu.be/" + r[0];
                if (!(who instanceof Player p)) {
                    who.sendMessage(r[1] + " -> " + command);
                    continue;
                }
                TextComponent text = new TextComponent(ChatColor.AQUA + "+ " + r[1]);
                text.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command));
                text.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new ComponentBuilder("Click to download").create()));
                p.spigot().sendMessage(text);
            }
        }, error -> who.sendMessage(ChatColor.RED + "Search failed: " + error));
    }

    private void nowPlaying(CommandSender who, Song song) {
        who.sendMessage(ChatColor.GOLD + "♪ " + song.title());
    }

    private boolean deny(CommandSender sender) {
        sender.sendMessage(ChatColor.RED + "You can't do that.");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 2 && args[0].equalsIgnoreCase("station")) {
            return stations.keySet().stream().filter(s -> s.startsWith(args[1].toLowerCase())).toList();
        }
        if (args.length != 1) return List.of();
        List<String> options = new ArrayList<>(PLAYER_COMMANDS);
        if (sender.hasPermission("radio.admin")) options.addAll(ADMIN_COMMANDS);
        return options.stream().filter(s -> s.startsWith(args[0].toLowerCase())).toList();
    }
}

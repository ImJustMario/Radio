package io.github.imjustmario.radio.manager;

import io.github.imjustmario.radio.backend.BackendClient;
import io.github.imjustmario.radio.gui.RadioGui;
import io.github.imjustmario.radio.gui.SpotifyImportGui;
import io.github.imjustmario.radio.model.LoadedPack;
import io.github.imjustmario.radio.model.PersonalPlayer;
import io.github.imjustmario.radio.model.Playlist;
import io.github.imjustmario.radio.model.Song;
import io.github.imjustmario.radio.model.SpotifyPlaylist;
import io.github.imjustmario.radio.model.SpotifyPlaylist.SpotifyTrack;
import io.github.imjustmario.radio.model.Station;
import io.github.imjustmario.radio.model.StationMeta;
import io.github.imjustmario.radio.util.TextUtil;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.ComponentBuilder;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.ChatColor;
import org.bukkit.Sound;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.plugin.java.JavaPlugin;

/** Core radio coordinator: stations, personal playback, vote-skip, resource pack and live GUI refresh. */
public final class RadioManager implements Listener {

    public static final String MAIN = "main";
    public static final String STATION_PATTERN = "[a-z0-9_-]{1,16}";
    /** 1.8 hears a sound up to 16 * volume blocks away, so a big volume keeps it from fading as the player walks. */
    private static final float VOLUME = 1000f;
    /** 1.8 clients reject server resource packs over 50 MB. */
    public static final long MAX_PACK_BYTES = 50L * 1024 * 1024;
    public static final long WARN_PACK_BYTES = 45L * 1024 * 1024;

    private final JavaPlugin plugin;
    private final BackendClient backend;
    private final PlaylistManager playlists;

    private final Map<String, Station> stations = new LinkedHashMap<>();
    private final Map<String, StationMeta> metaCache = new HashMap<>();
    /** Station each online player has the radio on for; the backend keeps it across servers and joins. */
    private final Map<UUID, String> listening = new HashMap<>();
    /** Players currently listening on-demand (personal song/playlist mode). */
    private final Map<UUID, PersonalPlayer> personalPlayers = new HashMap<>();
    /** Seamless local-pack fallback players for live listeners when the global station plays a song outside their pack. */
    private final Map<UUID, PersonalPlayer> fallbackPlayers = new HashMap<>();
    /** Dynamic <= 45 MB pack each player currently has loaded. */
    private final Map<UUID, LoadedPack> loadedPacks = new HashMap<>();
    /** Number of live songs heard on the player's currently loaded pack. */
    private final Map<UUID, Integer> songsHeardOnPack = new HashMap<>();
    /** Last missing song ID we already prompted this player about (avoids spamming every chunk). */
    private final Map<UUID, String> promptedMissingSong = new HashMap<>();
    /** Prevents duplicate concurrent /pack requests for the same player. */
    private final Set<UUID> packRequestsInFlight = new HashSet<>();
    /** Vote-skip voters per station, cleared whenever the station's song changes. */
    private final Map<String, Set<UUID>> voteSkips = new HashMap<>();
    /** Monotonic timestamp (System.nanoTime()) when each player's currently sounding chunk finishes. */
    private final Map<UUID, Long> audioBusyUntil = new HashMap<>();
    /** Audio stream identifier that last sent a chunk to each player ("station:<name>" or "personal:<streamId>"). */
    private final Map<UUID, String> lastAudioSource = new HashMap<>();
    /** Pending chat prompts waiting for a Spotify URL from an admin. */
    private final Map<UUID, SpotifyPrompt> spotifyPrompts = new ConcurrentHashMap<>();
    /** Admins currently running a sequential Spotify batch import. */
    private final Set<UUID> activeImports = ConcurrentHashMap.newKeySet();
    /** Failed tracks from each admin's most recent Spotify import, for one-click retry. */
    private final Map<UUID, FailedSpotifyImport> lastFailedImports = new HashMap<>();

    private record SpotifyPrompt(long expiresAt, String targetStation) {
    }

    private record FailedSpotifyImport(String stationName, String playlistName,
                                       List<SpotifyTrack> tracks, Map<String, String> errors) {
    }

    private String publicUrl;
    private double voteSkipRatio;
    private int moreMusicPromptSongs = 3;
    private String packHash = "";
    private long packBytes;
    private long libraryBytes;
    private long chunkNanos = Duration.ofSeconds(5).toNanos();
    private long stateVersion;
    private boolean backendDown;

    public RadioManager(JavaPlugin plugin, BackendClient backend, PlaylistManager playlists) {
        this.plugin = plugin;
        this.backend = backend;
        this.playlists = playlists;
        this.stations.put(MAIN, new Station(MAIN));
        reloadConfigSettings();
    }

    public void reloadConfigSettings() {
        String backendUrl = plugin.getConfig().getString("backend-url", "http://127.0.0.1:8790").replaceAll("/+$", "");
        String configured = plugin.getConfig().getString("public-url", "").replaceAll("/+$", "");
        this.publicUrl = configured.isEmpty() ? backendUrl : configured;
        this.voteSkipRatio = Math.max(0.1, Math.min(1.0, plugin.getConfig().getDouble("voteskip-ratio", 0.5)));
        this.moreMusicPromptSongs = Math.max(0, plugin.getConfig().getInt("more-music-prompt-songs", 3));
        String token = plugin.getConfig().getString("token", "");
        backend.updateConfig(backendUrl, token);
        metaCache.clear();
    }

    public void start() {
        watch();
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tickGuis, 20L, 20L);
        plugin.getServer().getOnlinePlayers().forEach(p -> restore(p, false));
    }

    public void shutdown() {
        listening.clear();
        personalPlayers.clear();
        fallbackPlayers.clear();
        loadedPacks.clear();
        songsHeardOnPack.clear();
        promptedMissingSong.clear();
        packRequestsInFlight.clear();
        voteSkips.clear();
        audioBusyUntil.clear();
        lastAudioSource.clear();
        lastFailedImports.clear();
    }

    // ---- accessors ----

    public PlaylistManager playlists() {
        return playlists;
    }

    public BackendClient backend() {
        return backend;
    }

    public Collection<Station> getStations() {
        return stations.values();
    }

    public Set<String> getStationNames() {
        return stations.keySet();
    }

    public Station getStation(String name) {
        return stations.get(name);
    }

    public Station stationOf(CommandSender sender) {
        String name = sender instanceof Player p ? listening.getOrDefault(p.getUniqueId(), MAIN) : MAIN;
        return stations.computeIfAbsent(name, Station::new);
    }

    public StationMeta getStationMeta(String name) {
        return metaCache.computeIfAbsent(name, k -> {
            ConfigurationSection section = plugin.getConfig().getConfigurationSection("stations." + k);
            return StationMeta.forStation(k, section);
        });
    }

    public PersonalPlayer getPersonalPlayer(UUID uuid) {
        return personalPlayers.get(uuid);
    }

    public PersonalPlayer getFallbackPlayer(UUID uuid) {
        return fallbackPlayers.get(uuid);
    }

    public boolean isListening(UUID uuid) {
        return listening.containsKey(uuid) || personalPlayers.containsKey(uuid);
    }

    public boolean isInPersonalMode(UUID uuid) {
        return personalPlayers.containsKey(uuid);
    }

    public String getTunedStation(UUID uuid) {
        return listening.get(uuid);
    }

    public boolean isBackendDown() {
        return backendDown;
    }

    public String getPackHash() {
        return packHash;
    }

    public long getPackBytes() {
        return packBytes;
    }

    public long getChunkNanos() {
        return chunkNanos;
    }

    public int getChunkSeconds() {
        return (int) Math.max(1L, chunkNanos / 1_000_000_000L);
    }

    public long getLibraryBytes() {
        return libraryBytes > 0 ? libraryBytes : packBytes;
    }

    public LoadedPack getLoadedPack(UUID uuid) {
        return loadedPacks.get(uuid);
    }

    public boolean hasMoreSongsOutsidePack(UUID uuid) {
        LoadedPack lp = loadedPacks.get(uuid);
        int total = getAllSongs().size();
        return lp != null && total > 0 && lp.songIds().size() < total;
    }

    public boolean hasPackUpdate(UUID uuid) {
        if (packHash.isEmpty()) return false;
        LoadedPack lp = loadedPacks.get(uuid);
        if (lp == null) return true;
        if (getLibraryBytes() <= WARN_PACK_BYTES) {
            return !packHash.equals(lp.hash());
        }
        String stName = listening.get(uuid);
        Station s = stName == null ? null : stations.get(stName);
        if (s != null && s.song() != null && !isInPersonalMode(uuid)) {
            return !lp.contains(s.song().id());
        }
        return false;
    }

    public List<Song> getAllSongs() {
        List<Song> all = new ArrayList<>();
        for (Station s : stations.values()) {
            all.addAll(s.songs);
        }
        return all;
    }

    public Song findSongById(String id) {
        if (id == null) return null;
        for (Station s : stations.values()) {
            for (Song song : s.songs) {
                if (song.id().equals(id)) return song;
            }
        }
        return null;
    }

    public List<Song> resolvePlaylist(Playlist playlist) {
        List<Song> resolved = new ArrayList<>();
        if (playlist == null) return resolved;
        for (String id : playlist.songIds()) {
            Song s = findSongById(id);
            if (s != null) resolved.add(s);
        }
        return resolved;
    }

    public List<Player> onlineListeners() {
        Set<UUID> ids = new HashSet<>(listening.keySet());
        ids.addAll(personalPlayers.keySet());
        List<Player> players = new ArrayList<>();
        for (UUID id : ids) {
            Player p = plugin.getServer().getPlayer(id);
            if (p != null) players.add(p);
        }
        return players;
    }

    public List<Player> liveListenersOf(String station) {
        List<Player> players = new ArrayList<>();
        for (Map.Entry<UUID, String> e : listening.entrySet()) {
            if (!station.equals(e.getValue())) continue;
            if (personalPlayers.containsKey(e.getKey())) continue;
            Player p = plugin.getServer().getPlayer(e.getKey());
            if (p != null) players.add(p);
        }
        return players;
    }

    public List<Player> listenersOf(String station) {
        List<Player> players = new ArrayList<>();
        for (Map.Entry<UUID, String> e : listening.entrySet()) {
            if (!station.equals(e.getValue())) continue;
            Player p = plugin.getServer().getPlayer(e.getKey());
            if (p != null) players.add(p);
        }
        return players;
    }

    public int getVoteSkipCount(String stationName) {
        Set<UUID> votes = voteSkips.get(stationName);
        if (votes == null) return 0;
        votes.removeIf(uuid -> plugin.getServer().getPlayer(uuid) == null);
        return votes.size();
    }

    public int getVoteSkipRequired(String stationName) {
        int listeners = Math.max(1, liveListenersOf(stationName).size());
        return Math.max(1, (int) Math.ceil(listeners * voteSkipRatio));
    }

    // ---- backend sync ----

    public void refresh() {
        refresh(() -> {
        });
    }

    public void refresh(Runnable then) {
        backend.fetchSongs(body -> {
            if (backendDown) plugin.getLogger().info("Backend is back.");
            backendDown = false;
            applySongs(body);
            then.run();
        }, error -> {
            if (!backendDown) plugin.getLogger().warning("Could not list songs: " + error);
            backendDown = true;
            then.run();
        });
    }

    private void applySongs(String body) {
        List<String> lines = body.lines().toList();
        if (lines.isEmpty()) return;
        String[] header = lines.get(0).split("\t");
        Map<String, List<Song>> byStation = new LinkedHashMap<>();
        byStation.put(MAIN, new ArrayList<>());
        for (String line : lines.subList(1, lines.size())) {
            String[] parts = line.split("\t", 5);
            if (parts.length >= 4) {
                long sb = 0L;
                if (parts.length == 5) {
                    try {
                        sb = Long.parseLong(parts[4].trim());
                    } catch (NumberFormatException ignored) {
                        sb = 0L;
                    }
                }
                byStation.computeIfAbsent(parts[2], k -> new ArrayList<>())
                        .add(new Song(parts[0], parts[3], parts[2], Integer.parseInt(parts[1]), sb));
            }
        }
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
                libraryBytes = Long.parseLong(header[2]);
                packBytes = libraryBytes;
            } catch (NumberFormatException ignored) {
                libraryBytes = 0;
                packBytes = 0;
            }
        }

        if (!header[0].equals(packHash)) {
            packHash = header[0];
            onlineListeners().forEach(this::offerUpdate);
        }
    }

    private void watch() {
        backend.watchState(stateVersion, (body, received) -> {
            if (backendDown) plugin.getLogger().info("Backend is back.");
            backendDown = false;
            applyState(body, received);
            watch();
        }, this::watch);
    }

    private void applyState(String body, long received) {
        List<String> lines = body.lines().toList();
        if (lines.isEmpty()) return;
        String[] header = lines.get(0).split("\t");
        stateVersion = Long.parseLong(header[0]);
        chunkNanos = Duration.ofSeconds(Long.parseLong(header[2])).toNanos();
        if (!header[1].equals(packHash)) refresh();
        for (String line : lines.subList(1, lines.size())) {
            String[] p = line.split("\t");
            if (p.length < 6) continue;
            Station s = stations.computeIfAbsent(p[0], Station::new);
            String previousSongId = s.songId;
            s.shuffle = Boolean.parseBoolean(p[2]);
            s.loop = Boolean.parseBoolean(p[3]);
            s.sync(Boolean.parseBoolean(p[1]), p[4], Long.parseLong(p[5]) * 1_000_000, received, chunkNanos);
            s.queue.clear();
            if (p.length >= 7 && !p[6].isBlank() && !p[6].equals("-")) {
                Arrays.stream(p[6].split(","))
                        .map(String::trim)
                        .filter(id -> !id.isEmpty())
                        .forEach(s.queue::add);
            }
            if (!previousSongId.equals(s.songId)) {
                voteSkips.remove(s.name);
            }
        }
    }

    // ---- playback tick ----

    private long readyAt(UUID id, long now) {
        return Math.max(now, audioBusyUntil.getOrDefault(id, 0L));
    }

    private boolean canPlayChunk(UUID id, String source, long now) {
        if (source.equals(lastAudioSource.get(id))) return true;
        return now >= audioBusyUntil.getOrDefault(id, 0L);
    }

    private void playAudioChunk(Player p, String source, String soundKey, long now) {
        p.playSound(p.getLocation(), soundKey, VOLUME, 1f);
        audioBusyUntil.put(p.getUniqueId(), now + chunkNanos);
        lastAudioSource.put(p.getUniqueId(), source);
    }

    private void tick() {
        long now = System.nanoTime();
        for (Station s : stations.values()) {
            int chunk = s.due(now, chunkNanos);
            if (chunk < 0) continue;
            Song song = s.song();
            if (song == null) continue;
            String source = "station:" + s.name;
            String key = song.key(chunk);
            StationMeta meta = chunk == 0 ? getStationMeta(s.name) : null;
            for (Player p : liveListenersOf(s.name)) {
                UUID pid = p.getUniqueId();
                LoadedPack lp = loadedPacks.get(pid);
                if (lp != null && !lp.contains(song.id())) {
                    ensureFallbackPlayer(p, s, lp, now);
                    if (!song.id().equals(promptedMissingSong.get(pid))) {
                        promptedMissingSong.put(pid, song.id());
                        offerLoadMissingSong(p, getStationMeta(s.name), song);
                    }
                    continue;
                }
                fallbackPlayers.remove(pid);
                if (!canPlayChunk(pid, source, now)) continue;
                if (chunk == 0) {
                    sendNowPlaying(p, meta, song);
                    onSongHeardOnPack(p, lp);
                }
                playAudioChunk(p, source, key, now);
            }
        }

        for (Map.Entry<UUID, PersonalPlayer> entry : new ArrayList<>(personalPlayers.entrySet())) {
            Player p = plugin.getServer().getPlayer(entry.getKey());
            if (p == null) {
                personalPlayers.remove(entry.getKey());
                continue;
            }
            PersonalPlayer pp = entry.getValue();
            int chunk = pp.due(now, chunkNanos);
            if (chunk < 0) continue;
            Song song = pp.currentSong();
            if (song == null) continue;
            String source = "personal:" + pp.streamId;
            if (!canPlayChunk(p.getUniqueId(), source, now)) continue;
            if (chunk == 0) {
                p.sendMessage(TextUtil.color("&b♪ &3" + pp.label + " &8» &f" + song.title()));
            }
            playAudioChunk(p, source, song.key(chunk), now);
        }

        for (Map.Entry<UUID, PersonalPlayer> entry : new ArrayList<>(fallbackPlayers.entrySet())) {
            UUID pid = entry.getKey();
            Player p = plugin.getServer().getPlayer(pid);
            if (p == null || !listening.containsKey(pid) || personalPlayers.containsKey(pid)) {
                fallbackPlayers.remove(pid);
                continue;
            }
            String stName = listening.get(pid);
            Station st = stName == null ? null : stations.get(stName);
            LoadedPack lp = loadedPacks.get(pid);
            if (st != null && st.song() != null && (lp == null || lp.contains(st.song().id()))) {
                fallbackPlayers.remove(pid);
                continue;
            }
            PersonalPlayer fb = entry.getValue();
            int chunk = fb.due(now, chunkNanos);
            if (chunk < 0) continue;
            Song fbSong = fb.currentSong();
            if (fbSong == null || (lp != null && !lp.contains(fbSong.id()))) continue;
            String source = "fallback:" + fb.streamId;
            if (!canPlayChunk(pid, source, now)) continue;
            if (chunk == 0 && st != null) {
                StationMeta meta = getStationMeta(st.name);
                p.sendMessage(TextUtil.color(meta.color() + "♪ " + meta.frequency() + " &8(tu bloque) » &f" + fbSong.title()));
                onSongHeardOnPack(p, lp);
            }
            playAudioChunk(p, source, fbSong.key(chunk), now);
        }
    }

    private void ensureFallbackPlayer(Player p, Station s, LoadedPack lp, long now) {
        UUID pid = p.getUniqueId();
        if (fallbackPlayers.containsKey(pid)) return;
        List<Song> local = new ArrayList<>();
        for (Song candidate : s.songs) {
            if (lp.contains(candidate.id())) local.add(candidate);
        }
        if (local.isEmpty()) {
            for (Song candidate : getAllSongs()) {
                if (lp.contains(candidate.id())) local.add(candidate);
            }
        }
        if (local.isEmpty()) return;
        Collections.shuffle(local);
        StationMeta meta = getStationMeta(s.name);
        PersonalPlayer fb = new PersonalPlayer(meta.displayName(), local, 0, readyAt(pid, now));
        fb.shuffle = s.shuffle;
        fallbackPlayers.put(pid, fb);
    }

    private void tickGuis() {
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            if (p.getOpenInventory() == null || p.getOpenInventory().getTopInventory() == null) continue;
            InventoryHolder holder = p.getOpenInventory().getTopInventory().getHolder();
            if (holder instanceof RadioGui gui) {
                gui.refresh();
            }
        }
    }

    // ---- listener actions ----

    public void toggleRadio(Player p) {
        if (listening.containsKey(p.getUniqueId()) || personalPlayers.containsKey(p.getUniqueId())) {
            turnOff(p);
            return;
        }
        refresh(() -> {
            if (!p.isOnline() || isListening(p.getUniqueId())) return;
            tuneIn(p, MAIN);
            StationMeta meta = getStationMeta(MAIN);
            p.sendMessage(TextUtil.color("&a✔ Radio encendida &8(&f" + meta.frequency() + " " + meta.displayName() + "&8)"));
            p.sendMessage(TextUtil.color("&7Volumen: &fBloques musicales/Tocadiscos &8│ &7Menú: &e/radio"));
            p.playSound(p.getLocation(), Sound.ORB_PICKUP, 1f, 1.2f);
            Song song = stations.get(MAIN).song();
            if (song != null) sendNowPlaying(p, meta, song);
        });
    }

    public void turnOff(Player p) {
        listening.remove(p.getUniqueId());
        personalPlayers.remove(p.getUniqueId());
        fallbackPlayers.remove(p.getUniqueId());
        backend.saveListener(p.getUniqueId(), null, error ->
                plugin.getLogger().warning("Could not save " + p.getName() + "'s station: " + error));
        p.sendMessage(TextUtil.color("&7Radio apagada. Usa &e/radio &7para volver a escuchar."));
        p.playSound(p.getLocation(), Sound.CLICK, 0.8f, 0.7f);
    }

    public void tuneIn(Player p, String station) {
        String previousStation = listening.get(p.getUniqueId());
        boolean wasPersonal = personalPlayers.remove(p.getUniqueId()) != null;
        fallbackPlayers.remove(p.getUniqueId());
        listening.put(p.getUniqueId(), station);
        Station st = stations.computeIfAbsent(station, Station::new);
        backend.saveListener(p.getUniqueId(), station, error ->
                plugin.getLogger().warning("Could not save " + p.getName() + "'s station: " + error));
        String aroundId = st.song() != null ? st.song().id() : null;
        loadStationPack(p, station, null, aroundId, null);
        boolean switched = wasPersonal || (previousStation != null && !previousStation.equals(station));
        if (switched && audioBusyUntil.getOrDefault(p.getUniqueId(), 0L) > System.nanoTime()) {
            p.sendMessage(TextUtil.color("&8(el audio cambiará al terminar el fragmento actual)"));
        }
    }

    public void startPersonal(Player p, String label, List<Song> tracks, int startIndex) {
        if (tracks == null || tracks.isEmpty()) {
            p.sendMessage(TextUtil.color("&cNo hay canciones para reproducir."));
            return;
        }
        int safeStart = Math.max(0, Math.min(startIndex, tracks.size() - 1));
        Song first = tracks.get(safeStart);
        UUID id = p.getUniqueId();
        LoadedPack current = loadedPacks.get(id);
        boolean libraryFitsSinglePack = getLibraryBytes() <= WARN_PACK_BYTES;
        boolean allLoaded = current != null && tracks.stream().allMatch(t -> current.contains(t.id()));
        boolean firstLoaded = current != null && current.contains(first.id());

        if (firstLoaded && (allLoaded || libraryFitsSinglePack)) {
            beginPersonalPlayback(p, label, tracks, safeStart, false);
            return;
        }

        if (!packRequestsInFlight.add(id)) {
            p.sendMessage(TextUtil.color("&eYa se está preparando un pack de audio para ti..."));
            return;
        }
        List<String> orderedIds = new ArrayList<>(tracks.size());
        for (int i = 0; i < tracks.size(); i++) {
            orderedIds.add(tracks.get((safeStart + i) % tracks.size()).id());
        }
        p.sendMessage(TextUtil.color("&b♫ Preparando pack personalizado para &f" + label + "&7..."));
        backend.requestCustomPack(orderedIds, body -> {
            packRequestsInFlight.remove(id);
            if (!p.isOnline()) return;
            LoadedPack pack = LoadedPack.parse(body, label);
            boolean reloaded = sendPack(p, pack);
            List<Song> playable = new ArrayList<>();
            playable.add(first);
            for (Song s : tracks) {
                if (!s.id().equals(first.id()) && pack.contains(s.id())) {
                    playable.add(s);
                }
            }
            if (reloaded) {
                p.sendMessage(TextUtil.color("&b✔ Pack listo &8(&f" + formatMb(pack.bytes()) + " MB, "
                        + playable.size() + " canciones&8). ¡Cargando audio!"));
            }
            beginPersonalPlayback(p, label, playable, 0, reloaded);
        }, error -> {
            packRequestsInFlight.remove(id);
            if (p.isOnline()) {
                p.sendMessage(TextUtil.color("&cNo se pudo preparar el pack personalizado: " + error));
            }
        });
    }

    private void beginPersonalPlayback(Player p, String label, List<Song> tracks, int startIndex, boolean reloadedPack) {
        boolean wasPersonal = personalPlayers.containsKey(p.getUniqueId());
        long now = System.nanoTime();
        long startAt = readyAt(p.getUniqueId(), now);
        if (reloadedPack) {
            // Give the 1.8.8 client a brief moment to finish applying the newly sent resource pack.
            startAt = Math.max(startAt, now + 2_500_000_000L);
        }
        PersonalPlayer pp = new PersonalPlayer(label, tracks, startIndex, startAt);
        fallbackPlayers.remove(p.getUniqueId());
        personalPlayers.put(p.getUniqueId(), pp);
        Song song = pp.currentSong();
        if (startAt > now) {
            int waitSec = Math.max(1, (int) Math.ceil((startAt - now) / 1_000_000_000.0));
            p.sendMessage(TextUtil.color("&e⏳ Preparando &f" + (song == null ? "" : song.title())
                    + " &8(empieza en ~" + waitSec + "s)..."));
        } else if (!wasPersonal) {
            p.sendMessage(TextUtil.color("&7Modo Personal &8(&3" + label + "&8) — usa &e/radio live &7para volver en vivo."));
        }
        p.playSound(p.getLocation(), Sound.NOTE_PLING, 1f, 1.4f);
    }

    public void personalPlay(Player p) {
        PersonalPlayer pp = personalPlayers.get(p.getUniqueId());
        if (pp == null) return;
        long now = System.nanoTime();
        long startAt = readyAt(p.getUniqueId(), now);
        pp.play(now, chunkNanos, startAt);
        if (startAt > now) {
            int waitSec = Math.max(1, (int) Math.ceil((startAt - now) / 1_000_000_000.0));
            p.sendMessage(TextUtil.color("&e⏳ Reanudando en ~" + waitSec + "s al terminar el fragmento actual..."));
        }
    }

    public void personalPause(Player p) {
        PersonalPlayer pp = personalPlayers.get(p.getUniqueId());
        if (pp == null) return;
        pp.pause(System.nanoTime(), chunkNanos);
    }

    public void personalStop(Player p) {
        PersonalPlayer pp = personalPlayers.get(p.getUniqueId());
        if (pp == null) return;
        pp.stop();
    }

    public void personalSkip(Player p, int step) {
        PersonalPlayer pp = personalPlayers.get(p.getUniqueId());
        if (pp == null) return;
        long now = System.nanoTime();
        long startAt = readyAt(p.getUniqueId(), now);
        pp.skip(now, step, startAt);
        Song s = pp.currentSong();
        if (startAt > now) {
            int waitSec = Math.max(1, (int) Math.ceil((startAt - now) / 1_000_000_000.0));
            p.sendMessage(TextUtil.color("&e⏳ Siguiente canción en ~" + waitSec + "s al acabar el fragmento actual: &f"
                    + (s == null ? "-" : s.title())));
        }
        p.playSound(p.getLocation(), Sound.NOTE_PLING, 1f, 1.3f);
    }

    public void returnToLive(Player p) {
        String target = listening.getOrDefault(p.getUniqueId(), MAIN);
        boolean waiting = audioBusyUntil.getOrDefault(p.getUniqueId(), 0L) > System.nanoTime();
        personalPlayers.remove(p.getUniqueId());
        fallbackPlayers.remove(p.getUniqueId());
        listening.put(p.getUniqueId(), target);
        stations.computeIfAbsent(target, Station::new);
        backend.saveListener(p.getUniqueId(), target, error ->
                plugin.getLogger().warning("Could not save " + p.getName() + "'s station: " + error));
        Station s = stations.get(target);
        String aroundId = s != null && s.song() != null ? s.song().id() : null;
        loadStationPack(p, target, null, aroundId, null);
        StationMeta meta = getStationMeta(target);
        p.sendMessage(TextUtil.color("&a✔ De vuelta en vivo: " + meta.color() + meta.frequency() + " " + meta.displayName()
                + (waiting ? " &8(el audio cambiará al terminar el fragmento actual)" : "")));
        p.playSound(p.getLocation(), Sound.ORB_PICKUP, 1f, 1.2f);
        if (!waiting && s != null && s.song() != null) {
            sendNowPlaying(p, meta, s.song());
        }
    }

    public void voteSkip(Player p) {
        if (isInPersonalMode(p.getUniqueId())) {
            personalSkip(p, 1);
            return;
        }
        String stName = listening.get(p.getUniqueId());
        if (stName == null) {
            p.sendMessage(TextUtil.color("&cEnciende la radio primero con &e/radio&c."));
            return;
        }
        Station s = stations.get(stName);
        if (s == null || s.song() == null) {
            p.sendMessage(TextUtil.color("&cNo hay ninguna canción sonando."));
            return;
        }
        Set<UUID> votes = voteSkips.computeIfAbsent(stName, k -> new HashSet<>());
        if (!votes.add(p.getUniqueId())) {
            int current = getVoteSkipCount(stName);
            int needed = getVoteSkipRequired(stName);
            p.sendMessage(TextUtil.color("&eYa votaste para saltar esta canción &8(&f" + current + "&7/&f" + needed + "&8)&e."));
            return;
        }
        int current = getVoteSkipCount(stName);
        int needed = getVoteSkipRequired(stName);
        StationMeta meta = getStationMeta(stName);
        String msg = TextUtil.color(meta.color() + "[" + meta.frequency() + "] &e" + p.getName()
                + " &7votó saltar la canción &8(&f" + current + "&7/&f" + needed + "&8)");
        for (Player listener : liveListenersOf(stName)) listener.sendMessage(msg);
        if (current >= needed) {
            votes.clear();
            backend.control(stName, "next", ok -> {
                String skipped = TextUtil.color(meta.color() + "[" + meta.frequency() + "] &a✔ ¡Canción saltada por votación!");
                for (Player listener : liveListenersOf(stName)) listener.sendMessage(skipped);
            }, err -> p.sendMessage(TextUtil.color("&cError al saltar: " + err)));
        }
    }

    public void queueSong(Player p, Station station, Song song) {
        if (station == null || song == null) return;
        if (!station.name.equals(song.station())) {
            p.sendMessage(TextUtil.color("&cEsa canción pertenece a la emisora &f" + song.station() + "&c. Cambia a ella para ponerla en cola."));
            return;
        }
        backend.control(station.name, "queue " + song.id(), result -> {
            StationMeta meta = getStationMeta(station.name);
            if (result.startsWith("already")) {
                p.sendMessage(TextUtil.color("&eEsa canción ya está en la cola de " + meta.color() + meta.frequency() + "&e."));
                return;
            }
            p.playSound(p.getLocation(), Sound.NOTE_PLING, 1f, 1.5f);
            String announce = TextUtil.color(meta.color() + "[" + meta.frequency() + "] &e" + p.getName()
                    + " &7seleccionó para la cola: &f" + song.title());
            for (Player listener : liveListenersOf(station.name)) {
                listener.sendMessage(announce);
            }
        }, err -> p.sendMessage(TextUtil.color("&cNo se pudo añadir a la cola: " + err)));
    }

    public void controlLive(CommandSender who, Station s, String command) {
        backend.control(s.name, command,
                done -> who.sendMessage(TextUtil.color("&7Radio &f" + s.name + "&7: &a" + done + " &8(se aplica al terminar el fragmento actual)")),
                error -> who.sendMessage(TextUtil.color("&cRadio " + s.name + ": " + error)));
    }

    public void download(CommandSender who, String station, String input) {
        if (SpotifyPlaylist.isSpotifyUrl(input) && who instanceof Player p) {
            openSpotifyImporter(p, input, station);
            return;
        }
        who.sendMessage(TextUtil.color("&7Descargando &f" + input + " &7en &e" + station + "&7..."));
        backend.download(station, input, body -> {
            String[] parts = body.trim().split("\t", 4);
            who.sendMessage(TextUtil.color("&a✔ Añadida &f" + (parts.length == 4 ? parts[3] : body) + " &aa &e" + station + "&a."));
            refresh(() -> warnPackSize(who));
        }, error -> who.sendMessage(TextUtil.color("&cDescarga fallida: " + error)));
    }

    public void promptSpotifyImport(Player player, String defaultStation) {
        spotifyPrompts.put(player.getUniqueId(),
                new SpotifyPrompt(System.currentTimeMillis() + 30_000L, defaultStation));
        player.closeInventory();
        player.sendMessage(TextUtil.color("&8&m--------------------------------"));
        player.sendMessage(TextUtil.color("&a&l♫ Importar desde Spotify"));
        player.sendMessage(TextUtil.color("&7Pega en el chat el link de una &eplaylist&7, &eálbum &7o &ecanción &7de Spotify."));
        player.sendMessage(TextUtil.color("&7Escribe &ccancelar &7para salir. &8(30s)"));
        player.sendMessage(TextUtil.color("&8&m--------------------------------"));
        player.playSound(player.getLocation(), Sound.ORB_PICKUP, 1f, 1.2f);
    }

    public void openSpotifyImporter(Player player, String url, String targetStation) {
        if (!SpotifyPlaylist.isSpotifyUrl(url)) {
            player.sendMessage(TextUtil.color("&cEse enlace no parece ser de Spotify. Usa un link de playlist, álbum o canción."));
            return;
        }
        String station = (targetStation == null || !targetStation.matches(STATION_PATTERN)) ? MAIN : targetStation;
        player.sendMessage(TextUtil.color("&a♫ &7Cargando canciones de Spotify..."));
        backend.fetchSpotify(url, body -> {
            if (!player.isOnline()) return;
            SpotifyPlaylist playlist = SpotifyPlaylist.parse(body);
            if (playlist.tracks().isEmpty()) {
                player.sendMessage(TextUtil.color("&cNo se encontraron canciones (la playlist puede ser privada o estar vacía)."));
                return;
            }
            player.playSound(player.getLocation(), Sound.NOTE_PLING, 0.9f, 1.4f);
            new SpotifyImportGui(this, player, playlist, station).open(player);
        }, error -> {
            if (player.isOnline()) {
                player.sendMessage(TextUtil.color("&cNo se pudo cargar Spotify: &f" + error));
            }
        });
    }

    public void importSpotifyTracks(Player player, String stationName, String playlistNameOrNull,
                                    List<SpotifyTrack> selected) {
        if (selected == null || selected.isEmpty()) {
            player.sendMessage(TextUtil.color("&cNo seleccionaste ninguna canción."));
            return;
        }
        if (!activeImports.add(player.getUniqueId())) {
            player.sendMessage(TextUtil.color("&eYa tienes una importación de Spotify en curso."));
            return;
        }
        stations.computeIfAbsent(stationName, Station::new);
        String finalPlaylistName = null;
        if (playlistNameOrNull != null && !playlistNameOrNull.isBlank()) {
            String clean = PlaylistManager.sanitizeName(playlistNameOrNull);
            if (!clean.isEmpty()) {
                Playlist existing = playlists.getPlaylist(player.getUniqueId(), clean);
                if (existing == null) {
                    if (playlists.createPlaylist(player.getUniqueId(), clean)) {
                        finalPlaylistName = clean;
                    }
                } else {
                    finalPlaylistName = existing.name();
                }
            }
        }
        player.sendMessage(TextUtil.color("&8&m--------------------------------"));
        player.sendMessage(TextUtil.color("&a&l♫ Importación de Spotify iniciada"));
        player.sendMessage(TextUtil.color("&7Canciones: &f" + selected.size() + " &8│ &7Emisora: &e" + stationName
                + (finalPlaylistName != null ? " &8│ &7Playlist: &d" + finalPlaylistName : "")));
        player.sendMessage(TextUtil.color("&8&m--------------------------------"));

        downloadNextSpotifyTrack(player, stationName, finalPlaylistName, selected, 0, 0,
                new ArrayList<>(), new LinkedHashMap<>());
    }

    private void downloadNextSpotifyTrack(Player player, String stationName, String playlistName,
                                          List<SpotifyTrack> tracks, int index, int succeeded,
                                          List<SpotifyTrack> failedTracks, Map<String, String> failedReasons) {
        if (index >= tracks.size()) {
            finishSpotifyImport(player, stationName, playlistName, succeeded, failedTracks, failedReasons, tracks.size());
            return;
        }
        SpotifyTrack track = tracks.get(index);
        int num = index + 1;
        int total = tracks.size();
        if (player.isOnline()) {
            player.sendMessage(TextUtil.color("&a[Spotify] &7(&f" + num + "&7/&f" + total + "&7) Descargando: &f"
                    + track.displayTitle() + "&7..."));
        }
        backend.download(stationName, track.searchQuery(), false, track.displayTitle(), body -> {
            String[] parts = body.trim().split("\t", 4);
            String songId = parts.length >= 1 ? parts[0].trim() : "";
            String title = parts.length == 4 ? parts[3] : track.displayTitle();
            if (playlistName != null && !songId.isEmpty()) {
                playlists.addSong(player.getUniqueId(), playlistName, songId);
            }
            if (player.isOnline()) {
                player.sendMessage(TextUtil.color("&a[Spotify] ✔ &7(&f" + num + "&7/&f" + total + "&7) Añadida: &f" + title));
            }
            plugin.getServer().getScheduler().runTaskLater(plugin,
                    () -> downloadNextSpotifyTrack(player, stationName, playlistName, tracks, index + 1,
                            succeeded + 1, failedTracks, failedReasons),
                    20L);
        }, error -> {
            String reason = error == null || error.isBlank() ? "error desconocido" : error.trim();
            failedTracks.add(track);
            failedReasons.put(track.displayTitle(), reason);
            if (player.isOnline()) {
                player.sendMessage(TextUtil.color("&c[Spotify] ✖ &7(&f" + num + "&7/&f" + total + "&7) Falló &f"
                        + track.displayTitle() + "&7: " + reason));
            }
            plugin.getServer().getScheduler().runTaskLater(plugin,
                    () -> downloadNextSpotifyTrack(player, stationName, playlistName, tracks, index + 1,
                            succeeded, failedTracks, failedReasons),
                    20L);
        });
    }

    private void finishSpotifyImport(Player player, String stationName, String playlistName,
                                     int succeeded, List<SpotifyTrack> failedTracks,
                                     Map<String, String> failedReasons, int total) {
        int failed = failedTracks.size();
        if (failed > 0) {
            lastFailedImports.put(player.getUniqueId(),
                    new FailedSpotifyImport(stationName, playlistName, new ArrayList<>(failedTracks),
                            new LinkedHashMap<>(failedReasons)));
        } else {
            lastFailedImports.remove(player.getUniqueId());
        }

        if (succeeded == 0) {
            activeImports.remove(player.getUniqueId());
            if (player.isOnline()) {
                player.sendMessage(TextUtil.color("&c[Spotify] No se pudo descargar ninguna canción (" + failed + "/" + total + " fallaron)."));
                sendRetryButton(player, failedTracks, failedReasons);
            }
            return;
        }
        if (player.isOnline()) {
            player.sendMessage(TextUtil.color("&a[Spotify] &7Empaquetando pack de audio..."));
        }
        backend.rebuildPack(ok -> refresh(() -> {
            activeImports.remove(player.getUniqueId());
            if (!player.isOnline()) return;
            player.playSound(player.getLocation(), Sound.LEVEL_UP, 0.9f, 1.2f);
            player.sendMessage(TextUtil.color("&8&m--------------------------------"));
            player.sendMessage(TextUtil.color("&a&l✔ ¡Importación de Spotify completada!"));
            player.sendMessage(TextUtil.color("&7Descargadas: &a" + succeeded + "&7/&f" + total
                    + (failed > 0 ? " &8(&c" + failed + " fallidas&8)" : "")
                    + " &8│ &7Emisora: &e" + stationName));
            warnPackSize(player);

            TextComponent tuneBtn = new TextComponent(TextUtil.color("&a&l[Abrir Emisora] "));
            tuneBtn.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/radio station " + stationName));
            tuneBtn.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                    new ComponentBuilder(TextUtil.color("&7Sintoniza " + stationName)).create()));
            if (playlistName != null) {
                TextComponent plBtn = new TextComponent(TextUtil.color("&d&l[Escuchar Playlist]"));
                plBtn.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/radio playlist play " + playlistName));
                plBtn.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        new ComponentBuilder(TextUtil.color("&7Reproduce tu playlist " + playlistName)).create()));
                tuneBtn.addExtra(plBtn);
            }
            player.spigot().sendMessage(tuneBtn);
            if (failed > 0) {
                sendRetryButton(player, failedTracks, failedReasons);
            }
            player.sendMessage(TextUtil.color("&8&m--------------------------------"));
        }), err -> {
            activeImports.remove(player.getUniqueId());
            if (player.isOnline()) {
                player.sendMessage(TextUtil.color("&c[Spotify] Las canciones se descargaron pero falló al empaquetar: " + err));
            }
        });
    }

    private void sendRetryButton(Player player, List<SpotifyTrack> failedTracks, Map<String, String> failedReasons) {
        StringBuilder hover = new StringBuilder("&eCanciones fallidas:\n");
        int limit = Math.min(5, failedTracks.size());
        for (int i = 0; i < limit; i++) {
            String title = failedTracks.get(i).displayTitle();
            String reason = failedReasons.getOrDefault(title, "error");
            hover.append("&c✖ &f").append(TextUtil.truncate(title, 30))
                    .append(" &7(").append(TextUtil.truncate(reason, 36)).append(")\n");
        }
        if (failedTracks.size() > limit) {
            hover.append("&7... y ").append(failedTracks.size() - limit).append(" más");
        }
        TextComponent retryBtn = new TextComponent(TextUtil.color("&e&l[↻ Reintentar " + failedTracks.size() + " fallidas] "));
        retryBtn.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/radio spotify retry"));
        retryBtn.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                new ComponentBuilder(TextUtil.color(hover.toString().trim())).create()));

        TextComponent listBtn = new TextComponent(TextUtil.color("&7[Ver motivos]"));
        listBtn.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/radio spotify failed"));
        listBtn.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                new ComponentBuilder(TextUtil.color("&7Muestra la lista completa con el error de cada canción")).create()));
        retryBtn.addExtra(listBtn);
        player.spigot().sendMessage(retryBtn);
    }

    public void retryFailedSpotifyImport(Player player) {
        FailedSpotifyImport prev = lastFailedImports.remove(player.getUniqueId());
        if (prev == null || prev.tracks().isEmpty()) {
            player.sendMessage(TextUtil.color("&7No tienes canciones fallidas pendientes de reintentar."));
            return;
        }
        importSpotifyTracks(player, prev.stationName(), prev.playlistName(), prev.tracks());
    }

    public void showFailedSpotifyImport(Player player) {
        FailedSpotifyImport prev = lastFailedImports.get(player.getUniqueId());
        if (prev == null || prev.tracks().isEmpty()) {
            player.sendMessage(TextUtil.color("&7No hay canciones fallidas de tu última importación."));
            return;
        }
        player.sendMessage(TextUtil.color("&8&m--------------------------------"));
        player.sendMessage(TextUtil.color("&c&l✖ Canciones fallidas &8(" + prev.tracks().size() + ")"));
        for (SpotifyTrack t : prev.tracks()) {
            String reason = prev.errors().getOrDefault(t.displayTitle(), "error desconocido");
            player.sendMessage(TextUtil.color("  &c• &f" + t.displayTitle() + " &8— &7" + reason));
        }
        sendRetryButton(player, prev.tracks(), prev.errors());
        player.sendMessage(TextUtil.color("&8&m--------------------------------"));
    }

    public void removeSong(CommandSender who, Song song) {
        backend.remove(song.id(), body -> {
            who.sendMessage(TextUtil.color("&a✔ Eliminada &f" + song.title() + "&a."));
            refresh();
        }, error -> who.sendMessage(TextUtil.color("&cError al eliminar: " + error)));
    }

    public void search(CommandSender who, String query) {
        who.sendMessage(TextUtil.color("&7Buscando &f" + query + "&7..."));
        backend.search(query, body -> {
            List<String> lines = body.lines().filter(l -> l.contains("\t")).toList();
            if (lines.isEmpty()) {
                who.sendMessage(TextUtil.color("&cNo se encontraron resultados."));
                return;
            }
            who.sendMessage(TextUtil.color("&6Resultados para &f" + query + "&6:"));
            for (String line : lines) {
                String[] r = line.split("\t", 2);
                String command = "/radio download https://youtu.be/" + r[0];
                if (!(who instanceof Player p)) {
                    who.sendMessage(r[1] + " -> " + command);
                    continue;
                }
                TextComponent text = new TextComponent(ChatColor.AQUA + " + " + ChatColor.WHITE + r[1]);
                text.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command));
                text.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        new ComponentBuilder(TextUtil.color("&aClick para descargar a tu emisora actual")).create()));
                p.spigot().sendMessage(text);
            }
        }, error -> who.sendMessage(TextUtil.color("&cBúsqueda fallida: " + error)));
    }

    public void warnPackSize(CommandSender who) {
        long lib = getLibraryBytes();
        if (lib > WARN_PACK_BYTES) {
            int estPacks = (int) Math.max(2, Math.ceil((double) lib / WARN_PACK_BYTES));
            who.sendMessage(TextUtil.color("&aℹ Biblioteca total: &f" + formatMb(lib)
                    + " MB &8— dividida automáticamente en ~" + estPacks + " packs dinámicos (≤ 45 MB cada uno)."));
        }
    }

    public static String formatMb(long bytes) {
        return String.format(Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0));
    }

    public void sendNowPlaying(CommandSender who, StationMeta meta, Song song) {
        who.sendMessage(TextUtil.color(meta.color() + "♪ " + meta.frequency() + " &8» &f" + song.title()));
    }

    public void sendInfo(CommandSender sender) {
        Station s = stationOf(sender);
        Song song = s.song();
        int totalSongs = stations.values().stream().mapToInt(st -> st.songs.size()).sum();
        String tuned = sender instanceof Player p
                ? (isInPersonalMode(p.getUniqueId())
                    ? "&bModo Personal (" + personalPlayers.get(p.getUniqueId()).label + ")"
                    : listening.getOrDefault(p.getUniqueId(), "apagada (viendo " + MAIN + ")"))
                : s.name;
        long lib = getLibraryBytes();
        LoadedPack lp = sender instanceof Player p ? loadedPacks.get(p.getUniqueId()) : null;
        String packLine;
        if (lp != null) {
            String shortHash = lp.hash().isEmpty() ? "none" : lp.hash().substring(0, Math.min(8, lp.hash().length()));
            String volNote = lp.totalVolumes() > 1
                    ? " &8[Bloque " + (lp.volumeIndex() + 1) + "/" + lp.totalVolumes() + "]"
                    : "";
            packLine = "&a" + formatMb(lp.bytes()) + " / 45.0 MB &8(" + lp.songIds().size() + " canciones, " + shortHash + ")" + volNote;
        } else {
            packLine = "&7ninguno cargado";
        }

        sender.sendMessage(TextUtil.color("&8&m--------------------------------"));
        sender.sendMessage(TextUtil.color("&6&l♫ Radio FM &7— Información"));
        sender.sendMessage(TextUtil.color("  &7Backend: " + (backendDown ? "&cDesconectado" : "&aConectado")));
        sender.sendMessage(TextUtil.color("  &7Sintonía: &f" + tuned
                + " &8(" + listenersOf(s.name).size() + " aquí, " + onlineListeners().size() + " total)"));
        sender.sendMessage(TextUtil.color("  &7Sonando: &f" + (song == null ? "nada"
                : song.title() + (s.playing ? "" : " &c(pausada)"))));
        sender.sendMessage(TextUtil.color("  &7Cola en emisora: &e" + s.queue.size() + " canciones"));
        sender.sendMessage(TextUtil.color("  &7Biblioteca total: &f" + totalSongs + " canciones &8(" + formatMb(lib)
                + " MB en " + stations.size() + " emisoras)"));
        sender.sendMessage(TextUtil.color("  &7Pack cargado: " + packLine));
        sender.sendMessage(TextUtil.color("&8&m--------------------------------"));
    }

    // ---- dynamic resource packs ----

    /** Sends a specific <= 45 MB pack to a player; returns true if a reload was actually pushed. */
    public boolean sendPack(Player p, LoadedPack pack) {
        if (pack == null || pack.hash().isEmpty()) return false;
        UUID id = p.getUniqueId();
        LoadedPack prev = loadedPacks.get(id);
        loadedPacks.put(id, pack);
        if (prev != null && pack.hash().equals(prev.hash())) {
            return false;
        }
        songsHeardOnPack.put(id, 0);
        promptedMissingSong.remove(id);
        fallbackPlayers.remove(id);
        String url = publicUrl + "/pack/" + pack.hash() + ".zip";
        try {
            Object handle = p.getClass().getMethod("getHandle").invoke(p);
            handle.getClass().getMethod("setResourcePack", String.class, String.class).invoke(handle, url, pack.hash());
        } catch (ReflectiveOperationException e) {
            p.setResourcePack(url);
        }
        return true;
    }

    public void loadStationPack(Player p, String station, Integer volume, String aroundSongId, Runnable onReady) {
        UUID id = p.getUniqueId();
        if (!packRequestsInFlight.add(id)) return;
        backend.requestStationPack(station, volume, aroundSongId, body -> {
            packRequestsInFlight.remove(id);
            if (!p.isOnline()) return;
            StationMeta meta = getStationMeta(station);
            LoadedPack pack = LoadedPack.parse(body, meta.displayName());
            sendPack(p, pack);
            if (onReady != null) onReady.run();
        }, error -> {
            packRequestsInFlight.remove(id);
            if (p.isOnline()) {
                plugin.getLogger().warning("Could not load pack for " + p.getName() + ": " + error);
            }
        });
    }

    public void loadNextPack(Player p) {
        UUID id = p.getUniqueId();
        LoadedPack current = loadedPacks.get(id);
        List<Song> allSongs = getAllSongs();
        if (allSongs.isEmpty()) {
            p.sendMessage(TextUtil.color("&cNo hay canciones en el servidor."));
            return;
        }
        if (current != null && current.songIds().size() >= allSongs.size()) {
            p.sendMessage(TextUtil.color("&7Ya tienes todas las canciones cargadas en tu pack actual &8(&f" + allSongs.size() + "&8)&7."));
            return;
        }
        Station s = stationOf(p);
        if (current != null && current.totalVolumes() > 1) {
            int nextVol = (current.volumeIndex() + 1) % current.totalVolumes();
            p.sendMessage(TextUtil.color("&a♫ Cargando bloque &f" + (nextVol + 1) + "&7/&f" + current.totalVolumes()
                    + " &7de &e" + s.name + "&7..."));
            if (!packRequestsInFlight.add(id)) return;
            backend.requestStationPack(s.name, nextVol, null, body -> {
                packRequestsInFlight.remove(id);
                if (!p.isOnline()) return;
                LoadedPack pack = LoadedPack.parse(body, s.name + " Vol." + (nextVol + 1));
                boolean reloaded = sendPack(p, pack);
                List<Song> volSongs = s.songs.stream().filter(song -> pack.contains(song.id())).toList();
                Song liveSong = s.song();
                if (liveSong != null && pack.contains(liveSong.id())) {
                    personalPlayers.remove(id);
                    p.sendMessage(TextUtil.color("&a✔ Bloque " + (pack.volumeIndex() + 1) + "/" + pack.totalVolumes()
                            + " cargado &8(" + formatMb(pack.bytes()) + " MB, " + pack.songIds().size() + " canciones)&a."));
                } else if (!volSongs.isEmpty()) {
                    beginPersonalPlayback(p, "Bloque " + (pack.volumeIndex() + 1) + "/" + pack.totalVolumes(),
                            volSongs, 0, reloaded);
                    p.sendMessage(TextUtil.color("&a✔ Bloque " + (pack.volumeIndex() + 1) + "/" + pack.totalVolumes()
                            + " cargado &8(" + formatMb(pack.bytes()) + " MB, " + volSongs.size() + " canciones)&7 — usa &e/radio live &7para volver en vivo."));
                }
            }, error -> {
                packRequestsInFlight.remove(id);
                if (p.isOnline()) p.sendMessage(TextUtil.color("&cError al cargar más música: " + error));
            });
            return;
        }
        // Current station fits in 1 volume, so discover songs from other stations via a custom pack!
        List<Song> fresh = allSongs.stream()
                .filter(song -> current == null || !current.contains(song.id()))
                .toList();
        if (fresh.isEmpty()) {
            p.sendMessage(TextUtil.color("&7Ya tienes todas las canciones cargadas."));
            return;
        }
        startPersonal(p, "Descubrir más música", fresh, 0);
    }

    public void forceUpdatePack(Player p) {
        refresh(() -> {
            if (!p.isOnline()) return;
            Station s = stationOf(p);
            String aroundId = s.song() != null ? s.song().id() : null;
            loadedPacks.remove(p.getUniqueId());
            loadStationPack(p, s.name, null, aroundId, () -> {
                p.sendMessage(TextUtil.color("&a✔ Pack de audio actualizado."));
                if (isInPersonalMode(p.getUniqueId())) {
                    returnToLive(p);
                }
            });
        });
    }

    private void onSongHeardOnPack(Player p, LoadedPack lp) {
        if (moreMusicPromptSongs <= 0 || lp == null) return;
        int totalSongs = getAllSongs().size();
        int remaining = totalSongs - lp.songIds().size();
        if (remaining <= 0) return;
        UUID id = p.getUniqueId();
        int count = songsHeardOnPack.getOrDefault(id, 0) + 1;
        if (count >= moreMusicPromptSongs) {
            songsHeardOnPack.put(id, 0);
            TextComponent msg = new TextComponent(TextUtil.color("&6♫ &e¿Aburrido de estas canciones? &7Hay &f+" + remaining + " &7temas más. "));
            TextComponent loadBtn = new TextComponent(TextUtil.color("&a&l[▶ Cargar más música] "));
            loadBtn.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/radio nextpack"));
            loadBtn.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                    new ComponentBuilder(TextUtil.color("&7Carga otro bloque de canciones (≤ 45 MB)")).create()));
            TextComponent menuBtn = new TextComponent(TextUtil.color("&b&l[♫ Menú]"));
            menuBtn.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/radio"));
            menuBtn.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                    new ComponentBuilder(TextUtil.color("&7Abre el menú de emisoras y playlists")).create()));
            msg.addExtra(loadBtn);
            msg.addExtra(menuBtn);
            p.spigot().sendMessage(msg);
        } else {
            songsHeardOnPack.put(id, count);
        }
    }

    private void offerLoadMissingSong(Player p, StationMeta meta, Song song) {
        TextComponent text = new TextComponent(TextUtil.color(meta.color() + "♫ [" + meta.frequency()
                + "] &7La emisora pasó a otro bloque &8(sigues escuchando tu bloque actual). "));
        TextComponent btn = new TextComponent(TextUtil.color("&a&l[Click para cargar nuevas canciones]"));
        btn.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/radio update"));
        btn.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                new ComponentBuilder(TextUtil.color("&7En vivo ahora: &f" + TextUtil.truncate(song.title(), 32))).create()));
        text.addExtra(btn);
        p.spigot().sendMessage(text);
    }

    private void offerUpdate(Player p) {
        LoadedPack lp = loadedPacks.get(p.getUniqueId());
        if (lp != null && packHash.equals(lp.hash())) return;
        TextComponent text = new TextComponent(TextUtil.color("&e♫ Nuevas canciones en la radio. &a&l[Click para actualizar]"));
        text.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/radio update"));
        text.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                new ComponentBuilder(TextUtil.color("&7Recarga el pack de recursos de la radio")).create()));
        p.spigot().sendMessage(text);
    }

    private void restore(Player p, boolean greet) {
        backend.lookupListener(p.getUniqueId(), body -> {
            String station = body.trim();
            if (!p.isOnline() || !station.matches(STATION_PATTERN)) return;
            listening.put(p.getUniqueId(), station);
            Station st = stations.computeIfAbsent(station, Station::new);
            refresh(() -> {
                if (!p.isOnline()) return;
                String aroundId = st.song() != null ? st.song().id() : null;
                loadStationPack(p, station, null, aroundId, () -> {
                    if (greet && p.isOnline()) {
                        StationMeta meta = getStationMeta(station);
                        p.sendMessage(TextUtil.color("&7Radio sintonizada en " + meta.color() + meta.frequency()
                                + " &8│ &e/radio &7para abrir el menú."));
                    }
                });
            });
        }, error -> plugin.getLogger().warning("Could not look up " + p.getName() + "'s station: " + error));
    }

    // ---- events ----

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        restore(event.getPlayer(), true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onSpotifyChat(AsyncPlayerChatEvent event) {
        Player player = event.getPlayer();
        SpotifyPrompt prompt = spotifyPrompts.remove(player.getUniqueId());
        if (prompt == null) return;
        if (System.currentTimeMillis() > prompt.expiresAt()) return;

        event.setCancelled(true);
        String msg = event.getMessage().trim();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) return;
            if (msg.equalsIgnoreCase("cancelar") || msg.equalsIgnoreCase("cancel")) {
                player.sendMessage(TextUtil.color("&7Importación de Spotify cancelada."));
                return;
            }
            openSpotifyImporter(player, msg, prompt.targetStation());
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        loadedPacks.remove(id);
        songsHeardOnPack.remove(id);
        promptedMissingSong.remove(id);
        packRequestsInFlight.remove(id);
        listening.remove(id);
        personalPlayers.remove(id);
        fallbackPlayers.remove(id);
        audioBusyUntil.remove(id);
        lastAudioSource.remove(id);
        spotifyPrompts.remove(id);
        lastFailedImports.remove(id);
        voteSkips.values().forEach(set -> set.remove(id));
    }
}

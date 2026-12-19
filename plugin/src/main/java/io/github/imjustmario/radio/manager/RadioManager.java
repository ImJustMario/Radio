package io.github.imjustmario.radio.manager;

import io.github.imjustmario.radio.backend.BackendClient;
import io.github.imjustmario.radio.gui.RadioGui;
import io.github.imjustmario.radio.model.PersonalPlayer;
import io.github.imjustmario.radio.model.Playlist;
import io.github.imjustmario.radio.model.Song;
import io.github.imjustmario.radio.model.Station;
import io.github.imjustmario.radio.model.StationMeta;
import io.github.imjustmario.radio.util.TextUtil;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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
import org.bukkit.event.Listener;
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
    /** Pack hash each player was last sent this session. */
    private final Map<UUID, String> sentPack = new HashMap<>();
    /** Vote-skip voters per station, cleared whenever the station's song changes. */
    private final Map<String, Set<UUID>> voteSkips = new HashMap<>();
    /** Monotonic timestamp (System.nanoTime()) when each player's currently sounding chunk finishes. */
    private final Map<UUID, Long> audioBusyUntil = new HashMap<>();
    /** Audio stream identifier that last sent a chunk to each player ("station:<name>" or "personal:<streamId>"). */
    private final Map<UUID, String> lastAudioSource = new HashMap<>();

    private String publicUrl;
    private double voteSkipRatio;
    private String packHash = "";
    private long packBytes;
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
        sentPack.clear();
        voteSkips.clear();
        audioBusyUntil.clear();
        lastAudioSource.clear();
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

    public boolean hasPackUpdate(UUID uuid) {
        return !packHash.isEmpty() && !packHash.equals(sentPack.get(uuid));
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
            String[] parts = line.split("\t", 4);
            if (parts.length == 4) {
                byStation.computeIfAbsent(parts[2], k -> new ArrayList<>())
                        .add(new Song(parts[0], parts[3], parts[2], Integer.parseInt(parts[1])));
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
                packBytes = Long.parseLong(header[2]);
            } catch (NumberFormatException ignored) {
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
                if (!canPlayChunk(p.getUniqueId(), source, now)) continue;
                if (chunk == 0) sendNowPlaying(p, meta, song);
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
        backend.saveListener(p.getUniqueId(), null, error ->
                plugin.getLogger().warning("Could not save " + p.getName() + "'s station: " + error));
        p.sendMessage(TextUtil.color("&7Radio apagada. Usa &e/radio &7para volver a escuchar."));
        p.playSound(p.getLocation(), Sound.CLICK, 0.8f, 0.7f);
    }

    public void tuneIn(Player p, String station) {
        String previousStation = listening.get(p.getUniqueId());
        boolean wasPersonal = personalPlayers.remove(p.getUniqueId()) != null;
        listening.put(p.getUniqueId(), station);
        stations.computeIfAbsent(station, Station::new);
        backend.saveListener(p.getUniqueId(), station, error ->
                plugin.getLogger().warning("Could not save " + p.getName() + "'s station: " + error));
        sendPack(p);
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
        sendPack(p);
        boolean wasPersonal = personalPlayers.containsKey(p.getUniqueId());
        long now = System.nanoTime();
        long startAt = readyAt(p.getUniqueId(), now);
        PersonalPlayer pp = new PersonalPlayer(label, tracks, startIndex, startAt);
        personalPlayers.put(p.getUniqueId(), pp);
        Song song = pp.currentSong();
        if (startAt > now) {
            int waitSec = Math.max(1, (int) Math.ceil((startAt - now) / 1_000_000_000.0));
            p.sendMessage(TextUtil.color("&e⏳ Preparando &f" + (song == null ? "" : song.title())
                    + " &8(empieza en ~" + waitSec + "s al terminar el fragmento actual)..."));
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
        listening.put(p.getUniqueId(), target);
        stations.computeIfAbsent(target, Station::new);
        backend.saveListener(p.getUniqueId(), target, error ->
                plugin.getLogger().warning("Could not save " + p.getName() + "'s station: " + error));
        sendPack(p);
        Station s = stations.get(target);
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
        who.sendMessage(TextUtil.color("&7Descargando &f" + input + " &7en &e" + station + "&7..."));
        backend.download(station, input, body -> {
            String[] parts = body.trim().split("\t", 4);
            who.sendMessage(TextUtil.color("&a✔ Añadida &f" + (parts.length == 4 ? parts[3] : body) + " &aa &e" + station + "&a."));
            refresh(() -> warnPackSize(who));
        }, error -> who.sendMessage(TextUtil.color("&cDescarga fallida: " + error)));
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
        if (packBytes > MAX_PACK_BYTES) {
            who.sendMessage(TextUtil.color("&c⚠ Aviso: radio.zip pesa &f" + formatMb(packBytes)
                    + " / 50.0 MB &c— los clientes 1.8 lo rechazarán. Elimina canciones."));
        } else if (packBytes >= WARN_PACK_BYTES) {
            who.sendMessage(TextUtil.color("&e⚠ radio.zip pesa &f" + formatMb(packBytes)
                    + " / 50.0 MB &e(cerca del límite de 1.8)."));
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
        ChatColor packColor = packBytes > MAX_PACK_BYTES ? ChatColor.RED
                : packBytes >= WARN_PACK_BYTES ? ChatColor.YELLOW : ChatColor.GREEN;
        String packLimitNote = packBytes > MAX_PACK_BYTES ? " (¡supera 50 MB!)" : "";
        String shortHash = packHash.isEmpty() ? "none" : packHash.substring(0, Math.min(8, packHash.length()));

        sender.sendMessage(TextUtil.color("&8&m--------------------------------"));
        sender.sendMessage(TextUtil.color("&6&l♫ Radio FM &7— Información"));
        sender.sendMessage(TextUtil.color("  &7Backend: " + (backendDown ? "&cDesconectado" : "&aConectado")));
        sender.sendMessage(TextUtil.color("  &7Sintonía: &f" + tuned
                + " &8(" + listenersOf(s.name).size() + " aquí, " + onlineListeners().size() + " total)"));
        sender.sendMessage(TextUtil.color("  &7Sonando: &f" + (song == null ? "nada"
                : song.title() + (s.playing ? "" : " &c(pausada)"))));
        sender.sendMessage(TextUtil.color("  &7Cola en emisora: &e" + s.queue.size() + " canciones"));
        sender.sendMessage(TextUtil.color("  &7Biblioteca: &f" + totalSongs + " canciones &7en &f" + stations.size() + " emisoras"));
        sender.sendMessage(TextUtil.color("  &7Pack: " + packColor + formatMb(packBytes) + " / 50.0 MB" + packLimitNote
                + " &8(" + shortHash + ")"));
        sender.sendMessage(TextUtil.color("&8&m--------------------------------"));
    }

    // ---- resource pack ----

    public void sendPack(Player p) {
        if (packHash.isEmpty() || packHash.equals(sentPack.put(p.getUniqueId(), packHash))) return;
        String url = publicUrl + "/radio.zip?v=" + packHash;
        try {
            Object handle = p.getClass().getMethod("getHandle").invoke(p);
            handle.getClass().getMethod("setResourcePack", String.class, String.class).invoke(handle, url, packHash);
        } catch (ReflectiveOperationException e) {
            p.setResourcePack(url);
        }
    }

    public void forceUpdatePack(Player p) {
        refresh(() -> {
            if (!p.isOnline()) return;
            sentPack.remove(p.getUniqueId());
            sendPack(p);
            p.sendMessage(TextUtil.color("&a✔ Pack de radio enviado."));
        });
    }

    private void offerUpdate(Player p) {
        if (packHash.equals(sentPack.get(p.getUniqueId()))) return;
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
            stations.computeIfAbsent(station, Station::new);
            refresh(() -> {
                if (!p.isOnline()) return;
                sendPack(p);
                if (greet) {
                    StationMeta meta = getStationMeta(station);
                    p.sendMessage(TextUtil.color("&7Radio sintonizada en " + meta.color() + meta.frequency()
                            + " &8│ &e/radio &7para abrir el menú."));
                }
            });
        }, error -> plugin.getLogger().warning("Could not look up " + p.getName() + "'s station: " + error));
    }

    // ---- events ----

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        restore(event.getPlayer(), true);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        sentPack.remove(id);
        listening.remove(id);
        personalPlayers.remove(id);
        audioBusyUntil.remove(id);
        lastAudioSource.remove(id);
        voteSkips.values().forEach(set -> set.remove(id));
    }
}

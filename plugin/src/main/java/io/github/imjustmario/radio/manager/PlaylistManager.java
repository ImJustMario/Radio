package io.github.imjustmario.radio.manager;

import io.github.imjustmario.radio.model.Playlist;
import io.github.imjustmario.radio.util.TextUtil;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Stores per-player playlists (including permanent "Favoritas") in plugins/Radio/playlists.yml. */
public final class PlaylistManager implements Listener {

    public static final String FAVORITES = "Favoritas";
    private static final int MAX_PLAYLISTS = 18;
    private static final int MAX_NAME_LEN = 24;
    private static final long PROMPT_TIMEOUT_MS = 30_000L;

    private final JavaPlugin plugin;
    private final File file;
    private final Map<UUID, Map<String, Playlist>> data = new LinkedHashMap<>();
    private final Map<UUID, Prompt> prompts = new ConcurrentHashMap<>();

    private record Prompt(long expiresAt, Consumer<String> callback) {
    }

    public PlaylistManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "playlists.yml");
        load();
    }

    public void load() {
        data.clear();
        if (!file.exists()) return;
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        for (String uuidKey : yaml.getKeys(false)) {
            UUID uuid;
            try {
                uuid = UUID.fromString(uuidKey);
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            ConfigurationSection section = yaml.getConfigurationSection(uuidKey);
            if (section == null) continue;
            Map<String, Playlist> map = new LinkedHashMap<>();
            for (String plName : section.getKeys(false)) {
                map.put(plName, new Playlist(plName, section.getStringList(plName)));
            }
            ensureFavorites(map);
            data.put(uuid, map);
        }
    }

    public synchronized void save() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<UUID, Map<String, Playlist>> entry : data.entrySet()) {
            String uuidKey = entry.getKey().toString();
            for (Playlist pl : entry.getValue().values()) {
                yaml.set(uuidKey + "." + pl.name(), new ArrayList<>(pl.songIds()));
            }
        }
        try {
            if (!plugin.getDataFolder().exists()) {
                plugin.getDataFolder().mkdirs();
            }
            yaml.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not save playlists.yml: " + e.getMessage());
        }
    }

    private Map<String, Playlist> mapFor(UUID uuid) {
        Map<String, Playlist> map = data.computeIfAbsent(uuid, k -> new LinkedHashMap<>());
        ensureFavorites(map);
        return map;
    }

    private void ensureFavorites(Map<String, Playlist> map) {
        if (!map.containsKey(FAVORITES)) {
            Map<String, Playlist> reordered = new LinkedHashMap<>();
            reordered.put(FAVORITES, new Playlist(FAVORITES, Collections.emptyList()));
            reordered.putAll(map);
            map.clear();
            map.putAll(reordered);
        }
    }

    public List<Playlist> getPlaylists(UUID uuid) {
        return new ArrayList<>(mapFor(uuid).values());
    }

    public List<String> getPlaylistNames(UUID uuid) {
        return new ArrayList<>(mapFor(uuid).keySet());
    }

    public Playlist getPlaylist(UUID uuid, String name) {
        Map<String, Playlist> map = mapFor(uuid);
        Playlist exact = map.get(name);
        if (exact != null) return exact;
        for (Playlist pl : map.values()) {
            if (pl.name().equalsIgnoreCase(name)) return pl;
        }
        return null;
    }

    public boolean createPlaylist(UUID uuid, String rawName) {
        String name = sanitizeName(rawName);
        if (name.isEmpty()) return false;
        Map<String, Playlist> map = mapFor(uuid);
        if (map.size() >= MAX_PLAYLISTS) return false;
        if (getPlaylist(uuid, name) != null) return false;
        map.put(name, new Playlist(name, Collections.emptyList()));
        save();
        return true;
    }

    public boolean deletePlaylist(UUID uuid, String name) {
        Playlist pl = getPlaylist(uuid, name);
        if (pl == null || FAVORITES.equalsIgnoreCase(pl.name())) return false;
        mapFor(uuid).remove(pl.name());
        save();
        return true;
    }

    public boolean isFavorite(UUID uuid, String songId) {
        return mapFor(uuid).get(FAVORITES).contains(songId);
    }

    public boolean toggleFavorite(UUID uuid, String songId) {
        Playlist fav = mapFor(uuid).get(FAVORITES);
        boolean added;
        if (fav.contains(songId)) {
            fav.remove(songId);
            added = false;
        } else {
            fav.add(songId);
            added = true;
        }
        save();
        return added;
    }

    public boolean addSong(UUID uuid, String playlistName, String songId) {
        Playlist pl = getPlaylist(uuid, playlistName);
        if (pl == null) return false;
        boolean added = pl.add(songId);
        if (added) save();
        return added;
    }

    public boolean removeSong(UUID uuid, String playlistName, String songId) {
        Playlist pl = getPlaylist(uuid, playlistName);
        if (pl == null) return false;
        boolean removed = pl.remove(songId);
        if (removed) save();
        return removed;
    }

    public void promptCreatePlaylist(Player player, Consumer<String> onCreated) {
        prompts.put(player.getUniqueId(), new Prompt(System.currentTimeMillis() + PROMPT_TIMEOUT_MS, onCreated));
        player.closeInventory();
        player.sendMessage(TextUtil.color("&8&m--------------------------------"));
        player.sendMessage(TextUtil.color("&d♫ &fEscribe el &enombre &fde tu nueva playlist en el chat."));
        player.sendMessage(TextUtil.color("&7Escribe &ccancelar &7para salir. &8(30s)"));
        player.sendMessage(TextUtil.color("&8&m--------------------------------"));
        player.playSound(player.getLocation(), Sound.ORB_PICKUP, 1f, 1.2f);
    }

    public static String sanitizeName(String raw) {
        if (raw == null) return "";
        String cleaned = raw.trim().replaceAll("[^a-zA-Z0-9áéíóúÁÉÍÓÚñÑ _-]", "").trim();
        if (cleaned.length() > MAX_NAME_LEN) {
            cleaned = cleaned.substring(0, MAX_NAME_LEN).trim();
        }
        return cleaned;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncPlayerChatEvent event) {
        Player player = event.getPlayer();
        Prompt prompt = prompts.remove(player.getUniqueId());
        if (prompt == null) return;
        if (System.currentTimeMillis() > prompt.expiresAt()) return;

        event.setCancelled(true);
        String msg = event.getMessage().trim();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) return;
            if (msg.equalsIgnoreCase("cancelar") || msg.equalsIgnoreCase("cancel")) {
                player.sendMessage(TextUtil.color("&7Creación de playlist cancelada."));
                return;
            }
            String clean = sanitizeName(msg);
            if (clean.isEmpty()) {
                player.sendMessage(TextUtil.color("&cNombre inválido. Usa letras, números o espacios."));
                return;
            }
            if (!createPlaylist(player.getUniqueId(), clean)) {
                player.sendMessage(TextUtil.color("&cNo se pudo crear &f" + clean + " &c(ya existe o alcanzaste el límite)."));
                return;
            }
            player.sendMessage(TextUtil.color("&a✔ Playlist &f" + clean + " &acreada."));
            player.playSound(player.getLocation(), Sound.NOTE_PLING, 1f, 1.5f);
            if (prompt.callback() != null) {
                prompt.callback().accept(clean);
            }
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        prompts.remove(event.getPlayer().getUniqueId());
    }
}

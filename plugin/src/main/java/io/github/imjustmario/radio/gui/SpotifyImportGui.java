package io.github.imjustmario.radio.gui;

import io.github.imjustmario.radio.manager.RadioManager;
import io.github.imjustmario.radio.model.Song;
import io.github.imjustmario.radio.model.SpotifyPlaylist;
import io.github.imjustmario.radio.model.SpotifyPlaylist.SpotifyTrack;
import io.github.imjustmario.radio.model.Station;
import io.github.imjustmario.radio.model.StationMeta;
import io.github.imjustmario.radio.util.ItemBuilder;
import io.github.imjustmario.radio.util.TextUtil;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/**
 * Interactive Spotify playlist / album / track importer with track selection,
 * live 50 MB pack-size estimator, destination station picker, and optional personal playlist creation.
 */
public final class SpotifyImportGui extends RadioGui {

    private final SpotifyPlaylist spotify;
    private final Set<Integer> selected = new LinkedHashSet<>();
    private final String slugName;
    private String targetStation;
    private boolean createNewStationMode;
    private boolean savePersonalPlaylist = true;
    private int page;

    public SpotifyImportGui(RadioManager manager, Player viewer, SpotifyPlaylist spotify, String initialStation) {
        super(54, "&8♫ &aSpotify &8» &f" + TextUtil.truncate(spotify.name(), 16), manager, viewer);
        this.spotify = spotify;
        this.slugName = SpotifyPlaylist.toStationSlug(spotify.name());
        this.targetStation = initialStation != null && initialStation.matches(RadioManager.STATION_PATTERN)
                ? initialStation : RadioManager.MAIN;
        // Pre-select single track imports automatically if valid
        if (spotify.tracks().size() == 1 && !spotify.tracks().get(0).isTooLong()) {
            selected.add(0);
        }
        refresh();
    }

    @Override
    public void refresh() {
        fillBorders();
        clearInnerSlots();

        List<SpotifyTrack> tracks = spotify.tracks();
        int pageSize = INNER_SLOTS.length;
        int maxPage = Math.max(0, (tracks.size() - 1) / pageSize);
        if (page > maxPage) page = maxPage;

        String effectiveStation = createNewStationMode ? slugName : targetStation;
        long currentLibraryBytes = manager.getLibraryBytes();
        long addedBytes = estimateSelectedBytes();
        long projectedBytes = currentLibraryBytes + addedBytes;
        int estPacks = (int) Math.max(1, Math.ceil((double) projectedBytes / RadioManager.WARN_PACK_BYTES));
        String projColor = estPacks > 1 ? "&b" : "&a";

        // Slot 2: Toggle Select All / Clear All
        boolean anySelected = !selected.isEmpty();
        setItem(2, ItemBuilder.of(Material.HOPPER)
                .name(anySelected ? "&c&lQuitar Selección" : "&a&lSeleccionar Todas")
                .lore(
                        anySelected
                                ? "&7Desmarca todas las canciones."
                                : "&7Selecciona todas las canciones",
                        anySelected ? "" : "&7válidas (sin duplicadas ni >15m).",
                        "",
                        "&e▸ Click para aplicar"
                ).build(), e -> {
            playClick();
            if (anySelected) {
                selected.clear();
            } else {
                autoSelect(tracks.size(), effectiveStation);
            }
            refresh();
        });

        // Slot 4: Spotify Info + Dynamic Pack Estimator
        List<String> infoLore = new ArrayList<>();
        infoLore.add("&7Tipo: &a" + spotify.type() + " &8│ &7Canciones: &f" + tracks.size());
        infoLore.add("&7Seleccionadas: &a&l" + selected.size() + "&7/&f" + tracks.size());
        infoLore.add("");
        infoLore.add("&7Biblioteca actual: &f" + RadioManager.formatMb(currentLibraryBytes) + " MB");
        infoLore.add("&7Añadido (est.): &a+" + RadioManager.formatMb(addedBytes) + " MB");
        infoLore.add("&7Total (est.): " + projColor + RadioManager.formatMb(projectedBytes) + " MB"
                + (estPacks > 1 ? " &8(~" + estPacks + " packs auto ≤45MB)" : " &8(1 pack)"));
        if (estPacks > 1) {
            infoLore.add("&a✔ Packs dinámicos automáticos activos");
        }
        setItem(4, ItemBuilder.of(Material.JUKEBOX)
                .name("&a&l♫ " + TextUtil.truncate(spotify.name(), 28))
                .lore(infoLore)
                .glow(true)
                .build());

        // Slot 6: Destination Station & Personal Playlist toggle
        StationMeta effMeta = manager.getStationMeta(effectiveStation);
        setItem(6, ItemBuilder.of(Material.COMPASS)
                .name("&6&lDestino: " + effMeta.color() + effectiveStation)
                .lore(
                        "&7Emisora: " + (createNewStationMode
                                ? "&a+ Nueva emisora &f" + slugName
                                : effMeta.color() + effMeta.frequency() + " &f" + effMeta.displayName()),
                        "&7Playlist personal: " + (savePersonalPlaylist
                                ? "&d✔ Crear \"" + TextUtil.truncate(spotify.name(), 20) + "\""
                                : "&7No guardar como playlist"),
                        "",
                        "&e▸ Click izq. &7Cambiar emisora existente",
                        "&a▸ Click der. &7Usar nueva emisora (&f" + slugName + "&7)",
                        "&d▸ Shift+Click &7Activar/desactivar playlist"
                ).glow(createNewStationMode).build(), e -> {
            playClick();
            if (e.isShiftClick()) {
                savePersonalPlaylist = !savePersonalPlaylist;
            } else if (e.isRightClick()) {
                createNewStationMode = !createNewStationMode;
            } else {
                createNewStationMode = false;
                cycleStation();
            }
            refresh();
        });

        // Inner 28 slots: Track list
        int start = page * pageSize;
        int end = Math.min(tracks.size(), start + pageSize);
        for (int i = start; i < end; i++) {
            final int idx = i;
            SpotifyTrack track = tracks.get(i);
            boolean tooLong = track.isTooLong();
            boolean exists = !createNewStationMode && alreadyInStation(effectiveStation, track);
            boolean isSel = selected.contains(idx);

            Material icon;
            String titlePrefix;
            List<String> lore = new ArrayList<>();
            lore.add("&7Artista: &f" + (track.artist().isBlank() ? "Desconocido" : TextUtil.truncate(track.artist(), 30)));
            lore.add("&7Duración: &f" + Song.formatTime(track.durationSeconds())
                    + " &8(~" + RadioManager.formatMb(track.estimatedBytes()) + " MB)");
            lore.add("");

            if (tooLong) {
                icon = Material.BARRIER;
                titlePrefix = "&c✖ #" + (i + 1) + " &7";
                lore.add("&cNo disponible: supera 15 minutos.");
            } else if (exists) {
                icon = Material.RECORD_5;
                titlePrefix = (isSel ? "&a✔ " : "&2★ ") + "#" + (i + 1) + " &f";
                lore.add("&2Ya existe en " + effectiveStation + ".");
                lore.add(isSel ? "&c▸ Click para quitar de la selección" : "&e▸ Click para descargar de nuevo");
            } else if (isSel) {
                icon = Material.RECORD_10;
                titlePrefix = "&a✔ #" + (i + 1) + " &f";
                lore.add("&aSeleccionada para descargar.");
                lore.add("&c▸ Click para desmarcar");
            } else {
                icon = ItemBuilder.discForIndex(i);
                titlePrefix = "&7☐ #" + (i + 1) + " &f";
                lore.add("&e▸ Click para seleccionar");
            }

            setItem(INNER_SLOTS[i - start], ItemBuilder.of(icon)
                    .name(titlePrefix + TextUtil.truncate(track.title(), 26))
                    .lore(lore)
                    .glow(isSel && !tooLong)
                    .build(), e -> {
                if (tooLong) {
                    playError();
                    viewer.sendMessage(TextUtil.color("&cEsa canción dura más de 15 minutos y el backend la filtraría."));
                    return;
                }
                if (selected.contains(idx)) {
                    selected.remove(idx);
                    playClick();
                } else {
                    selected.add(idx);
                    playSuccess();
                }
                refresh();
            });
        }

        // Bottom bar
        if (page > 0) {
            setItem(45, ItemBuilder.of(Material.ARROW).name("&e◀ Página anterior").build(), e -> {
                playClick();
                page--;
                refresh();
            });
        } else {
            setItem(45, ItemBuilder.of(Material.STAINED_GLASS_PANE, (short) 15).name(" ").build());
        }

        setItem(47, ItemBuilder.of(Material.FEATHER)
                .name("&b&l⚡ Top 10 Rápido")
                .lore("&7Selecciona las primeras 10 canciones", "&7válidas sin duplicadas.", "", "&b▸ Click para seleccionar")
                .build(), e -> {
            playSuccess();
            selected.clear();
            autoSelect(10, effectiveStation);
            refresh();
        });

        setItem(49, ItemBuilder.of(anySelected ? Material.EMERALD_BLOCK : Material.REDSTONE_BLOCK)
                .name(anySelected
                        ? "&a&l⬇ DESCARGAR (" + selected.size() + ")"
                        : "&c&lSelecciona al menos 1")
                .lore(
                        "&7Emisora destino: &e" + effectiveStation,
                        savePersonalPlaylist
                                ? "&7Playlist personal: &d" + TextUtil.truncate(spotify.name(), 22)
                                : "&7Playlist personal: &8no",
                        "&7Biblioteca est.: " + projColor + RadioManager.formatMb(projectedBytes) + " MB"
                                + (estPacks > 1 ? " &8(~" + estPacks + " packs)" : ""),
                        "",
                        anySelected ? "&a▸ Click para iniciar descarga" : "&7Elige canciones arriba."
                )
                .glow(anySelected)
                .build(), e -> {
            if (!anySelected) {
                playError();
                return;
            }
            List<SpotifyTrack> chosen = new ArrayList<>();
            for (int idx : selected) {
                if (idx >= 0 && idx < tracks.size()) {
                    chosen.add(tracks.get(idx));
                }
            }
            playSuccess();
            viewer.closeInventory();
            manager.importSpotifyTracks(viewer, effectiveStation,
                    savePersonalPlaylist ? spotify.name() : null, chosen);
        });

        setItem(51, ItemBuilder.of(Material.BARRIER)
                .name("&c&lCancelar")
                .lore("&7Volver al menú principal.")
                .build(), e -> {
            playClick();
            new MainRadioGui(manager, viewer).open(viewer);
        });

        if (page < maxPage) {
            setItem(53, ItemBuilder.of(Material.ARROW).name("&ePágina siguiente ▶").build(), e -> {
                playClick();
                page++;
                refresh();
            });
        } else {
            setItem(53, ItemBuilder.of(Material.STAINED_GLASS_PANE, (short) 15).name(" ").build());
        }
    }

    private void autoSelect(int maxCount, String stationName) {
        int added = 0;
        List<SpotifyTrack> tracks = spotify.tracks();
        for (int i = 0; i < tracks.size() && added < maxCount; i++) {
            SpotifyTrack t = tracks.get(i);
            if (t.isTooLong()) continue;
            if (!createNewStationMode && alreadyInStation(stationName, t)) continue;
            selected.add(i);
            added++;
        }
    }

    private long estimateSelectedBytes() {
        long sum = 0L;
        List<SpotifyTrack> tracks = spotify.tracks();
        for (int idx : selected) {
            if (idx >= 0 && idx < tracks.size()) {
                sum += tracks.get(idx).estimatedBytes();
            }
        }
        return sum;
    }

    private boolean alreadyInStation(String stationName, SpotifyTrack track) {
        Station s = manager.getStation(stationName);
        if (s == null) return false;
        String wantFull = track.displayTitle().toLowerCase(Locale.ROOT);
        String wantTitle = track.title().toLowerCase(Locale.ROOT);
        for (Song song : s.songs) {
            String have = song.title().toLowerCase(Locale.ROOT);
            if (have.equals(wantFull) || have.equals(wantTitle)) {
                return true;
            }
        }
        return false;
    }

    private void cycleStation() {
        List<String> names = new ArrayList<>(manager.getStationNames());
        if (names.isEmpty()) {
            targetStation = RadioManager.MAIN;
            return;
        }
        int idx = names.indexOf(targetStation);
        targetStation = names.get((idx + 1) % names.size());
    }
}

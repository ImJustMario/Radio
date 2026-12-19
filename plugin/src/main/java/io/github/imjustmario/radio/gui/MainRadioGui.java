package io.github.imjustmario.radio.gui;

import io.github.imjustmario.radio.manager.RadioManager;
import io.github.imjustmario.radio.model.LoadedPack;
import io.github.imjustmario.radio.model.PersonalPlayer;
import io.github.imjustmario.radio.model.Song;
import io.github.imjustmario.radio.model.Station;
import io.github.imjustmario.radio.model.StationMeta;
import io.github.imjustmario.radio.util.ItemBuilder;
import io.github.imjustmario.radio.util.TextUtil;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Main FM Radio Hub menu. */
public final class MainRadioGui extends RadioGui {

    public MainRadioGui(RadioManager manager, Player viewer) {
        super(45, "&8♫ &6Radio FM &8» &fEmisora", manager, viewer);
        refresh();
    }

    @Override
    public void refresh() {
        fillBackground();
        fillBorders();

        // Subtle inner highlight row around center buttons
        var accentPane = ItemBuilder.of(Material.STAINED_GLASS_PANE, (short) 8).name(" ").build();
        for (int slot : new int[]{10, 11, 12, 13, 14, 15, 16, 19, 25, 28, 29, 30, 31, 32, 33, 34}) {
            setItem(slot, accentPane);
        }

        Station station = manager.stationOf(viewer);
        StationMeta meta = manager.getStationMeta(station.name);
        PersonalPlayer pp = manager.getPersonalPlayer(viewer.getUniqueId());
        boolean listening = manager.isListening(viewer.getUniqueId());
        long now = System.nanoTime();
        int chunkSec = manager.getChunkSeconds();

        // Slot 4: Now Playing / Tuner
        List<String> npLore = new ArrayList<>();
        if (pp != null) {
            Song song = pp.currentSong();
            npLore.add("&7Modo: &bPersonal &8(" + pp.label + ")");
            if (song != null) {
                int elapsed = pp.elapsedSeconds(now, manager.getChunkNanos());
                int total = song.durationSeconds(chunkSec);
                boolean waiting = pp.isWaiting(now, manager.getChunkNanos());
                npLore.add("&7Canción: &f" + TextUtil.truncate(song.title(), 34));
                if (waiting) {
                    npLore.add("&7Estado: &e⏳ Iniciando en " + pp.secondsUntilPlay(now, manager.getChunkNanos()) + "s...");
                } else {
                    npLore.add("&7Estado: " + (pp.playing ? "&a▶ Reproduciendo" : "&c❚❚ Pausado"));
                }
                npLore.add("");
                npLore.add(TextUtil.progressBar(elapsed, total, 14, "&b"));
            } else {
                npLore.add("&7Sin canciones cargadas.");
            }
            npLore.add("");
            npLore.add("&e▸ Click &7para " + (pp.playing ? "pausar" : "reanudar"));
            npLore.add("&b▸ Shift+Click &7para volver en vivo");
            setItem(4, ItemBuilder.of(pp.playing ? Material.JUKEBOX : Material.RECORD_11)
                    .name("&b&l♫ REPRODUCTOR PERSONAL")
                    .lore(npLore)
                    .glow(pp.playing)
                    .build(), e -> {
                playClick();
                if (e.isShiftClick()) {
                    manager.returnToLive(viewer);
                } else if (pp.playing) {
                    manager.personalPause(viewer);
                } else {
                    manager.personalPlay(viewer);
                }
                refresh();
            });
        } else {
            PersonalPlayer fb = manager.getFallbackPlayer(viewer.getUniqueId());
            Song fbSong = fb != null ? fb.currentSong() : null;
            Song song = station.song();
            int listeners = manager.listenersOf(station.name).size();
            npLore.add("&7Frecuencia: " + meta.color() + meta.frequency());
            npLore.add("&7Emisora: &f" + meta.displayName());
            npLore.add("&7Oyentes: &f" + listeners + " &8│ &7En cola: &e" + station.queue.size());
            if (fbSong != null) {
                int elapsed = fb.elapsedSeconds(now, manager.getChunkNanos());
                int total = fbSong.durationSeconds(chunkSec);
                npLore.add("");
                npLore.add("&7Sonando (tu bloque): &f" + TextUtil.truncate(fbSong.title(), 30));
                npLore.add("&7Estado: &a▶ Continuo &8(sin cortes)");
                npLore.add(TextUtil.progressBar(elapsed, total, 14, "&a"));
                if (song != null) {
                    npLore.add("&eEn vivo ahora: &7" + TextUtil.truncate(song.title(), 26) + " &8(/radio update)");
                }
            } else if (song != null) {
                int elapsed = station.elapsedSeconds(now, manager.getChunkNanos());
                int total = song.durationSeconds(chunkSec);
                npLore.add("");
                npLore.add("&7Sonando: &f" + TextUtil.truncate(song.title(), 34));
                String statusText = station.isWaiting(now)
                        ? "&e⏳ Cambiando en " + station.secondsUntilStart(now) + "s..."
                        : (station.playing ? "&a▶ EN VIVO" : "&c❚❚ Pausada");
                npLore.add("&7Estado: " + statusText
                        + (station.shuffle ? " &8│ &dAleatorio" : "")
                        + (station.loop ? " &8│ &bRepetir" : ""));
                npLore.add(TextUtil.progressBar(elapsed, total, 14, "&a"));
            } else {
                npLore.add("");
                npLore.add("&7No hay canciones en esta emisora.");
            }
            npLore.add("");
            npLore.add(listening ? "&e▸ Click &7para apagar la radio" : "&a▸ Click &7para sintonizar en vivo");
            setItem(4, ItemBuilder.of(listening && station.playing ? Material.JUKEBOX : meta.disc())
                    .name(meta.color() + "&l♫ " + meta.frequency() + " &8— &f" + meta.displayName())
                    .lore(npLore)
                    .glow(listening && station.playing)
                    .build(), e -> {
                playClick();
                manager.toggleRadio(viewer);
                refresh();
            });
        }

        // Slot 20: Emisoras FM
        setItem(20, ItemBuilder.of(Material.COMPASS)
                .name("&6&lEmisoras FM")
                .lore(
                        "&7Explora el dial y sintoniza",
                        "&7cualquier emisora en vivo.",
                        "",
                        "&7Emisoras disponibles: &f" + manager.getStations().size(),
                        "",
                        "&e▸ Click para abrir el dial"
                ).build(), e -> {
            playClick();
            new StationsGui(manager, viewer, 0).open(viewer);
        });

        // Slot 21: Canciones de la emisora
        setItem(21, ItemBuilder.of(meta.disc())
                .name("&e&lCanciones de la Emisora")
                .lore(
                        "&7Mira todas las canciones de",
                        meta.color() + meta.frequency() + " " + meta.displayName() + "&7.",
                        "",
                        "&7Canciones: &f" + station.songs.size(),
                        "&7En cola: &e" + station.queue.size(),
                        "",
                        "&e▸ Click para ver y elegir"
                ).build(), e -> {
            playClick();
            new StationSongsGui(manager, viewer, station.name, 0).open(viewer);
        });

        // Slot 22: Catálogo Global
        setItem(22, ItemBuilder.of(Material.NETHER_STAR)
                .name("&b&lCatálogo Global")
                .lore(
                        "&7Todas las canciones de todas",
                        "&7las emisoras en un solo lugar.",
                        "",
                        "&7Total: &f" + manager.getAllSongs().size() + " canciones",
                        "&7Escucha la que quieras al instante.",
                        "",
                        "&e▸ Click para explorar"
                ).glow(true).build(), e -> {
            playClick();
            new CatalogGui(manager, viewer, null, 0).open(viewer);
        });

        // Slot 23: Mis Playlists y Favoritas
        int plCount = manager.playlists().getPlaylists(viewer.getUniqueId()).size();
        setItem(23, ItemBuilder.of(Material.BOOK)
                .name("&d&lMis Playlists y Favoritas")
                .lore(
                        "&7Crea tus propias playlists y",
                        "&7guarda tus canciones favoritas.",
                        "",
                        "&7Tus playlists: &f" + plCount,
                        "",
                        "&e▸ Click para gestionar"
                ).build(), e -> {
            playClick();
            new PlaylistsGui(manager, viewer).open(viewer);
        });

        // Slot 24: Panel de Control / DJ
        setItem(24, ItemBuilder.of(Material.NOTE_BLOCK)
                .name("&a&lPanel de Control &8/ &6DJ")
                .lore(
                        "&7Controles de reproducción,",
                        "&7votar saltar y modo DJ.",
                        "",
                        "&7Modo activo: " + (pp != null ? "&bPersonal" : "&6En Vivo"),
                        "",
                        "&e▸ Click para abrir controles"
                ).build(), e -> {
            playClick();
            new ControlsGui(manager, viewer).open(viewer);
        });

        // Slot 37: Toggle Radio On/Off
        setItem(37, ItemBuilder.of(Material.INK_SACK, listening ? (short) 10 : (short) 8)
                .name(listening ? "&a&lRadio: ENCENDIDA" : "&7&lRadio: APAGADA")
                .lore(
                        listening ? "&7Estación: " + meta.color() + meta.frequency() : "&7No estás escuchando ahora.",
                        "",
                        listening ? "&c▸ Click para apagar" : "&a▸ Click para encender"
                ).build(), e -> {
            playClick();
            manager.toggleRadio(viewer);
            refresh();
        });

        // Slot 39: Canciones Seleccionadas (Cola)
        List<String> queueLore = new ArrayList<>();
        queueLore.add("&7Próximas canciones elegidas");
        queueLore.add("&7para sonar en " + meta.color() + meta.frequency() + "&7.");
        queueLore.add("");
        List<Song> queued = station.queuedSongs();
        if (queued.isEmpty()) {
            queueLore.add("&8La cola está vacía.");
        } else {
            int limit = Math.min(3, queued.size());
            for (int i = 0; i < limit; i++) {
                queueLore.add("&e" + (i + 1) + ". &f" + TextUtil.truncate(queued.get(i).title(), 28));
            }
            if (queued.size() > limit) {
                queueLore.add("&7... y " + (queued.size() - limit) + " más");
            }
        }
        queueLore.add("");
        queueLore.add("&e▸ Click para abrir la cola");
        setItem(39, ItemBuilder.of(Material.HOPPER)
                .name("&e&lCola Seleccionada &8(&f" + queued.size() + "&8)")
                .lore(queueLore)
                .glow(!queued.isEmpty())
                .build(), e -> {
            playClick();
            new QueueGui(manager, viewer, station.name, 0).open(viewer);
        });

        // Slot 40: Disco / Pack dinámico de audio
        LoadedPack lp = manager.getLoadedPack(viewer.getUniqueId());
        boolean needsUpdate = manager.hasPackUpdate(viewer.getUniqueId());
        boolean hasMore = manager.hasMoreSongsOutsidePack(viewer.getUniqueId());
        int totalSongs = manager.getAllSongs().size();
        List<String> packLore = new ArrayList<>();
        if (lp != null) {
            packLore.add("&7Pack cargado: &f" + RadioManager.formatMb(lp.bytes()) + " / 45.0 MB");
            packLore.add("&7Canciones en pack: &f" + lp.songIds().size() + "&7/&f" + totalSongs);
            if (lp.totalVolumes() > 1) {
                packLore.add("&7Bloque: &e" + (lp.volumeIndex() + 1) + "&7/&e" + lp.totalVolumes());
            }
        } else {
            packLore.add("&7Ningún pack cargado aún.");
        }
        packLore.add("&7Biblioteca total: &f" + RadioManager.formatMb(manager.getLibraryBytes()) + " MB");
        packLore.add("");
        if (needsUpdate) {
            packLore.add("&e▸ Click &7para cargar el bloque en vivo");
        } else if (hasMore) {
            packLore.add("&e▸ Click izq. &7Cargar otro lote de canciones");
            packLore.add("&a▸ Click der. &7Sincronizar con emisora en vivo");
        } else {
            packLore.add("&e▸ Click &7para recargar pack");
        }
        setItem(40, ItemBuilder.of(needsUpdate ? Material.REDSTONE_TORCH_ON
                        : (hasMore ? Material.RECORD_10 : Material.EMERALD))
                .name(needsUpdate ? "&e&l¡Nuevas Canciones en Vivo!"
                        : (hasMore ? "&b&lCambiar Bloque de Música" : "&a&lPack de Audio al Día"))
                .lore(packLore)
                .glow(needsUpdate || hasMore)
                .build(), e -> {
            playSuccess();
            if (hasMore && !needsUpdate && e.isLeftClick()) {
                manager.loadNextPack(viewer);
            } else {
                manager.forceUpdatePack(viewer);
            }
            refresh();
        });

        // Slot 41: Info de la Radio
        String shortHash = lp != null && !lp.hash().isEmpty()
                ? lp.hash().substring(0, Math.min(8, lp.hash().length()))
                : (manager.getPackHash().isEmpty() ? "none"
                    : manager.getPackHash().substring(0, Math.min(8, manager.getPackHash().length())));
        setItem(41, ItemBuilder.of(Material.PAPER)
                .name("&f&lInformación de la Radio")
                .lore(
                        "&7Backend: " + (manager.isBackendDown() ? "&cDesconectado" : "&aConectado"),
                        "&7Oyentes online: &f" + manager.onlineListeners().size(),
                        "&7Biblioteca: &f" + totalSongs + " canciones &8(" + RadioManager.formatMb(manager.getLibraryBytes()) + " MB)",
                        "&7Emisoras: &f" + manager.getStations().size(),
                        "&7Pack activo: &f" + (lp == null ? "none" : RadioManager.formatMb(lp.bytes()) + " MB")
                                + " &8(" + shortHash + ")",
                        "",
                        "&7Comandos: &e/radio help"
                ).build(), e -> {
            playClick();
            viewer.closeInventory();
            manager.sendInfo(viewer);
        });

        // Slot 8: Importar de Spotify (admin)
        if (viewer.hasPermission("radio.admin")) {
            setItem(8, ItemBuilder.of(Material.RECORD_10)
                    .name("&a&l♫ Importar de Spotify")
                    .lore(
                            "&7Pega un link de playlist,",
                            "&7álbum o canción de Spotify",
                            "&7y elige cuáles descargar.",
                            "",
                            "&a▸ Click para pegar enlace &8(DJ)"
                    ).glow(true).build(), e -> {
                playSuccess();
                manager.promptSpotifyImport(viewer, station.name);
            });
        }

        // Slot 43: Cerrar
        setItem(43, ItemBuilder.of(Material.BARRIER)
                .name("&c&lCerrar")
                .build(), e -> {
            playClick();
            viewer.closeInventory();
        });
    }
}

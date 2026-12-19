package io.github.imjustmario.radio.gui;

import io.github.imjustmario.radio.manager.RadioManager;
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

/** Paginated list of songs belonging to a station, with live queue selection & favorites. */
public final class StationSongsGui extends RadioGui {

    private final String stationName;
    private int page;

    public StationSongsGui(RadioManager manager, Player viewer, String stationName, int page) {
        super(54, "&8♫ &6" + manager.getStationMeta(stationName).frequency() + " &8» &fCanciones", manager, viewer);
        this.stationName = stationName;
        this.page = Math.max(0, page);
        refresh();
    }

    @Override
    public void refresh() {
        fillBorders();
        clearInnerSlots();

        Station station = manager.getStation(stationName);
        StationMeta meta = manager.getStationMeta(stationName);
        if (station == null) {
            setItem(22, ItemBuilder.of(Material.BARRIER).name("&cEmisora no encontrada").build());
            setItem(49, ItemBuilder.of(Material.WOOD_DOOR).name("&c◀ Volver").build(), e -> {
                playClick();
                new MainRadioGui(manager, viewer).open(viewer);
            });
            return;
        }

        // Top slot 4: Selected Queue button
        List<Song> queued = station.queuedSongs();
        List<String> queueLore = new ArrayList<>();
        queueLore.add("&7Canciones seleccionadas para");
        queueLore.add("&7sonar próximamente en vivo:");
        queueLore.add("");
        if (queued.isEmpty()) {
            queueLore.add("&8(Cola vacía)");
        } else {
            int show = Math.min(3, queued.size());
            for (int i = 0; i < show; i++) {
                queueLore.add("&e" + (i + 1) + ". &f" + TextUtil.truncate(queued.get(i).title(), 28));
            }
            if (queued.size() > show) queueLore.add("&7... y " + (queued.size() - show) + " más");
        }
        queueLore.add("");
        queueLore.add("&e▸ Click para ver la cola");
        setItem(4, ItemBuilder.of(Material.HOPPER)
                .name("&e&lCola Seleccionada &8(&f" + queued.size() + "&8)")
                .lore(queueLore)
                .glow(!queued.isEmpty())
                .build(), e -> {
            playClick();
            new QueueGui(manager, viewer, stationName, 0).open(viewer);
        });

        List<Song> songs = station.songs;
        int pageSize = INNER_SLOTS.length;
        int maxPage = Math.max(0, (songs.size() - 1) / pageSize);
        if (page > maxPage) page = maxPage;
        int chunkSec = manager.getChunkSeconds();
        long chunkNanos = manager.getChunkNanos();
        long now = System.nanoTime();
        PersonalPlayer pp = manager.getPersonalPlayer(viewer.getUniqueId());
        String personalSongId = pp != null && pp.currentSong() != null ? pp.currentSong().id() : null;
        boolean isAdmin = viewer.hasPermission("radio.admin");
        boolean canQueue = viewer.hasPermission("radio.queue");

        if (songs.isEmpty()) {
            setItem(22, ItemBuilder.of(Material.GLASS_BOTTLE)
                    .name("&7Esta emisora no tiene canciones")
                    .lore(isAdmin ? "&eUsa /radio download <link|texto>" : "&7Un admin puede añadir canciones.")
                    .build());
        } else {
            int start = page * pageSize;
            int end = Math.min(songs.size(), start + pageSize);
            for (int i = start; i < end; i++) {
                Song song = songs.get(i);
                int trackNum = i;
                boolean personalPlaying = song.id().equals(personalSongId);
                boolean livePlaying = song.id().equals(station.songId);
                boolean fav = manager.playlists().isFavorite(viewer.getUniqueId(), song.id());
                int qPos = station.queuePosition(song.id());

                List<String> lore = new ArrayList<>();
                lore.add("&7Duración: &f" + Song.formatTime(song.durationSeconds(chunkSec)));
                if (personalPlaying) {
                    boolean waiting = pp.isWaiting(now, chunkNanos);
                    lore.add(waiting ? "&e⏳ INICIANDO EN TU REPRODUCTOR..." : "&b▶ SONANDO EN TU REPRODUCTOR");
                } else if (livePlaying && pp == null) {
                    lore.add(station.isWaiting(now) ? "&e⏳ INICIANDO EN VIVO..." : "&a▶ SONANDO AHORA EN VIVO");
                } else if (livePlaying) {
                    lore.add("&7(Sonando en vivo en la emisora)");
                }
                if (qPos >= 0) lore.add("&e⏳ #" + (qPos + 1) + " en cola seleccionada");
                if (fav) lore.add("&c♥ En tus Favoritas");
                lore.add("");
                lore.add("&b▸ Click izq. &7Escuchar (Modo Personal)");
                lore.add("&c▸ Click der. &7" + (fav ? "Quitar de Favoritas" : "Añadir a Favoritas"));
                if (canQueue) {
                    lore.add("&e▸ Shift+Izq. &7Añadir a cola en vivo");
                }
                if (isAdmin) {
                    lore.add("&6▸ Shift+Der. &7Reproducir en vivo ahora (DJ)");
                }

                String prefix = (personalPlaying ? "&b▶ "
                        : (livePlaying && pp == null ? "&a▶ " : meta.color())) + "&f#" + (i + 1) + " ";
                String suffix = fav ? " &c♥" : "";
                boolean shouldGlow = personalPlaying || (livePlaying && pp == null) || qPos >= 0;
                setItem(INNER_SLOTS[i - start], ItemBuilder.of(ItemBuilder.discForIndex(i))
                        .name(prefix + TextUtil.truncate(song.title(), 26) + suffix)
                        .lore(lore)
                        .glow(shouldGlow)
                        .build(), e -> {
                    if (e.isShiftClick() && e.isRightClick() && isAdmin) {
                        playSuccess();
                        manager.controlLive(viewer, station, "play " + song.id());
                        refresh();
                    } else if (e.isShiftClick() && e.isLeftClick()) {
                        if (!canQueue) {
                            playError();
                            viewer.sendMessage(TextUtil.color("&cNo tienes permiso para añadir a la cola."));
                            return;
                        }
                        playSuccess();
                        manager.queueSong(viewer, station, song);
                        refresh();
                    } else if (e.isRightClick()) {
                        boolean added = manager.playlists().toggleFavorite(viewer.getUniqueId(), song.id());
                        if (added) {
                            playSuccess();
                            viewer.sendMessage(TextUtil.color("&c♥ &f" + song.title() + " &7añadida a Favoritas."));
                        } else {
                            playClick();
                            viewer.sendMessage(TextUtil.color("&7Quitada de Favoritas: &f" + song.title()));
                        }
                        refresh();
                    } else {
                        playSuccess();
                        manager.startPersonal(viewer, meta.displayName(), songs, trackNum);
                        refresh();
                    }
                });
            }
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

        setItem(48, ItemBuilder.of(Material.NOTE_BLOCK).name("&aPanel de Control").build(), e -> {
            playClick();
            new ControlsGui(manager, viewer).open(viewer);
        });

        setItem(49, ItemBuilder.of(Material.WOOD_DOOR).name("&c◀ Volver al Menú").build(), e -> {
            playClick();
            new MainRadioGui(manager, viewer).open(viewer);
        });

        setItem(50, ItemBuilder.of(Material.NETHER_STAR).name("&bCatálogo Global").build(), e -> {
            playClick();
            new CatalogGui(manager, viewer, null, 0).open(viewer);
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
}

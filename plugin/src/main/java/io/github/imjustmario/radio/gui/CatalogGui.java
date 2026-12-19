package io.github.imjustmario.radio.gui;

import io.github.imjustmario.radio.manager.RadioManager;
import io.github.imjustmario.radio.model.PersonalPlayer;
import io.github.imjustmario.radio.model.Playlist;
import io.github.imjustmario.radio.model.Song;
import io.github.imjustmario.radio.model.Station;
import io.github.imjustmario.radio.model.StationMeta;
import io.github.imjustmario.radio.util.ItemBuilder;
import io.github.imjustmario.radio.util.TextUtil;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/**
 * Global catalog of all songs across all stations.
 * When {@code targetPlaylist} is non-null, clicking a song toggles it inside that personal playlist.
 */
public final class CatalogGui extends RadioGui {

    private final String targetPlaylist;
    private int page;

    public CatalogGui(RadioManager manager, Player viewer, String targetPlaylist, int page) {
        super(54, targetPlaylist == null
                ? "&8♫ &bCatálogo Global"
                : "&8♫ &dAñadir a &f" + TextUtil.truncate(targetPlaylist, 18), manager, viewer);
        this.targetPlaylist = targetPlaylist;
        this.page = Math.max(0, page);
        refresh();
    }

    @Override
    public void refresh() {
        fillBorders();
        clearInnerSlots();

        List<Song> songs = manager.getAllSongs();
        int pageSize = INNER_SLOTS.length;
        int maxPage = Math.max(0, (songs.size() - 1) / pageSize);
        if (page > maxPage) page = maxPage;
        int chunkSec = manager.getChunkSeconds();
        long chunkNanos = manager.getChunkNanos();
        long now = System.nanoTime();
        PersonalPlayer pp = manager.getPersonalPlayer(viewer.getUniqueId());
        String personalSongId = pp != null && pp.currentSong() != null ? pp.currentSong().id() : null;
        Playlist target = targetPlaylist == null ? null : manager.playlists().getPlaylist(viewer.getUniqueId(), targetPlaylist);
        boolean canQueue = viewer.hasPermission("radio.queue");

        setItem(4, ItemBuilder.of(targetPlaylist == null ? Material.NETHER_STAR : Material.BOOK_AND_QUILL)
                .name(targetPlaylist == null ? "&b&lCatálogo Global" : "&d&lAñadir a: &f" + targetPlaylist)
                .lore(
                        "&7Total de canciones: &f" + songs.size(),
                        "&7Página: &f" + (page + 1) + "&7/&f" + (maxPage + 1),
                        "",
                        targetPlaylist == null
                                ? "&7Elige cualquier canción de cualquier emisora."
                                : "&7Haz click para añadir o quitar canciones."
                ).glow(true).build());

        if (songs.isEmpty()) {
            setItem(22, ItemBuilder.of(Material.GLASS_BOTTLE)
                    .name("&7No hay canciones en el servidor")
                    .lore("&7Añade canciones con /radio download")
                    .build());
        } else {
            int start = page * pageSize;
            int end = Math.min(songs.size(), start + pageSize);
            for (int i = start; i < end; i++) {
                Song song = songs.get(i);
                int trackIdx = i;
                StationMeta stMeta = manager.getStationMeta(song.station());
                boolean fav = manager.playlists().isFavorite(viewer.getUniqueId(), song.id());
                boolean inTarget = target != null && target.contains(song.id());
                boolean personalPlaying = target == null && song.id().equals(personalSongId);

                List<String> lore = new ArrayList<>();
                lore.add("&7Emisora: " + stMeta.color() + stMeta.frequency() + " &8(" + stMeta.displayName() + ")");
                lore.add("&7Duración: &f" + Song.formatTime(song.durationSeconds(chunkSec)));
                if (target != null) {
                    lore.add(inTarget ? "&a✔ Ya está en " + target.name() : "&7No está en " + target.name());
                    lore.add("");
                    lore.add(inTarget ? "&c▸ Click para quitar" : "&a▸ Click para añadir");
                } else {
                    if (personalPlaying) {
                        lore.add(pp.isWaiting(now, chunkNanos)
                                ? "&e⏳ INICIANDO EN TU REPRODUCTOR..."
                                : "&b▶ SONANDO EN TU REPRODUCTOR");
                    }
                    if (fav) lore.add("&c♥ En tus Favoritas");
                    lore.add("");
                    lore.add("&b▸ Click izq. &7Escuchar (Modo Personal)");
                    lore.add("&c▸ Click der. &7" + (fav ? "Quitar de Favoritas" : "Añadir a Favoritas"));
                    if (canQueue) {
                        lore.add("&e▸ Shift+Izq. &7Añadir a cola de " + stMeta.frequency());
                    }
                }

                setItem(INNER_SLOTS[i - start], ItemBuilder.of(ItemBuilder.discForIndex(i))
                        .name((inTarget ? "&a✔ " : (personalPlaying ? "&b▶ " : stMeta.color() + "♪ "))
                                + "&f" + TextUtil.truncate(song.title(), 26)
                                + (target == null && fav ? " &c♥" : ""))
                        .lore(lore)
                        .glow(inTarget || personalPlaying)
                        .build(), e -> {
                    if (target != null) {
                        if (inTarget) {
                            manager.playlists().removeSong(viewer.getUniqueId(), target.name(), song.id());
                            playClick();
                        } else {
                            manager.playlists().addSong(viewer.getUniqueId(), target.name(), song.id());
                            playSuccess();
                        }
                        refresh();
                    } else if (e.isShiftClick() && e.isLeftClick()) {
                        if (!canQueue) {
                            playError();
                            viewer.sendMessage(TextUtil.color("&cNo tienes permiso para añadir a la cola."));
                            return;
                        }
                        Station st = manager.getStation(song.station());
                        if (st != null) {
                            playSuccess();
                            manager.queueSong(viewer, st, song);
                        }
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
                        manager.startPersonal(viewer, "Catálogo Global", songs, trackIdx);
                        refresh();
                    }
                });
            }
        }

        if (page > 0) {
            setItem(45, ItemBuilder.of(Material.ARROW).name("&e◀ Página anterior").build(), e -> {
                playClick();
                page--;
                refresh();
            });
        } else {
            setItem(45, ItemBuilder.of(Material.STAINED_GLASS_PANE, (short) 15).name(" ").build());
        }

        setItem(49, ItemBuilder.of(Material.WOOD_DOOR)
                .name(targetPlaylist == null ? "&c◀ Volver al Menú" : "&c◀ Volver a la Playlist")
                .build(), e -> {
            playClick();
            if (targetPlaylist == null) {
                new MainRadioGui(manager, viewer).open(viewer);
            } else {
                new PlaylistDetailGui(manager, viewer, targetPlaylist, 0).open(viewer);
            }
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

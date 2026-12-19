package io.github.imjustmario.radio.gui;

import io.github.imjustmario.radio.manager.PlaylistManager;
import io.github.imjustmario.radio.manager.RadioManager;
import io.github.imjustmario.radio.model.PersonalPlayer;
import io.github.imjustmario.radio.model.Playlist;
import io.github.imjustmario.radio.model.Song;
import io.github.imjustmario.radio.model.StationMeta;
import io.github.imjustmario.radio.util.ItemBuilder;
import io.github.imjustmario.radio.util.TextUtil;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Detail view of a single personal playlist: play, shuffle, add songs, remove songs, or delete. */
public final class PlaylistDetailGui extends RadioGui {

    private final String playlistName;
    private int page;

    public PlaylistDetailGui(RadioManager manager, Player viewer, String playlistName, int page) {
        super(54, "&8♫ &dPlaylist: &f" + TextUtil.truncate(playlistName, 20), manager, viewer);
        this.playlistName = playlistName;
        this.page = Math.max(0, page);
        refresh();
    }

    @Override
    public void refresh() {
        fillBorders();
        clearInnerSlots();

        Playlist pl = manager.playlists().getPlaylist(viewer.getUniqueId(), playlistName);
        if (pl == null) {
            setItem(22, ItemBuilder.of(Material.BARRIER).name("&cPlaylist no encontrada").build());
            setItem(49, ItemBuilder.of(Material.WOOD_DOOR).name("&c◀ Volver").build(), e -> {
                playClick();
                new PlaylistsGui(manager, viewer).open(viewer);
            });
            return;
        }

        boolean isFav = PlaylistManager.FAVORITES.equalsIgnoreCase(pl.name());
        List<Song> tracks = manager.resolvePlaylist(pl);
        int chunkSec = manager.getChunkSeconds();

        // Top action bar
        setItem(2, ItemBuilder.of(Material.EMERALD)
                .name("&a&l▶ Reproducir Playlist")
                .lore("&7Canciones: &f" + tracks.size(), "", "&a▸ Click para escuchar")
                .glow(!tracks.isEmpty())
                .build(), e -> {
            if (tracks.isEmpty()) {
                playError();
                viewer.sendMessage(TextUtil.color("&cAñade canciones primero."));
                return;
            }
            playSuccess();
            manager.startPersonal(viewer, pl.name(), tracks, 0);
        });

        setItem(4, ItemBuilder.of(Material.FEATHER)
                .name("&b&l🔀 Reproducir en Aleatorio")
                .lore("&7Mezcla las canciones de", "&7tu playlist al azar.", "", "&b▸ Click para escuchar")
                .build(), e -> {
            if (tracks.isEmpty()) {
                playError();
                viewer.sendMessage(TextUtil.color("&cAñade canciones primero."));
                return;
            }
            List<Song> shuffled = new ArrayList<>(tracks);
            Collections.shuffle(shuffled);
            playSuccess();
            manager.startPersonal(viewer, pl.name() + " (Aleatorio)", shuffled, 0);
        });

        setItem(6, ItemBuilder.of(Material.NETHER_STAR)
                .name("&d&l+ Añadir Canciones")
                .lore("&7Abre el catálogo global para", "&7añadir o quitar canciones.", "", "&d▸ Click para abrir")
                .build(), e -> {
            playClick();
            new CatalogGui(manager, viewer, pl.name(), 0).open(viewer);
        });

        if (!isFav) {
            setItem(8, ItemBuilder.of(Material.REDSTONE_BLOCK)
                    .name("&c&lEliminar Playlist")
                    .lore("&7Borra permanentemente", "&f" + pl.name() + "&7.", "", "&c▸ Click para eliminar")
                    .build(), e -> {
                playClick();
                manager.playlists().deletePlaylist(viewer.getUniqueId(), pl.name());
                viewer.sendMessage(TextUtil.color("&7Playlist &f" + pl.name() + " &7eliminada."));
                new PlaylistsGui(manager, viewer).open(viewer);
            });
        }

        // Songs
        int pageSize = INNER_SLOTS.length;
        int maxPage = Math.max(0, (tracks.size() - 1) / pageSize);
        if (page > maxPage) page = maxPage;

        if (tracks.isEmpty()) {
            setItem(22, ItemBuilder.of(Material.GLASS_BOTTLE)
                    .name("&7Esta playlist está vacía")
                    .lore("&e▸ Pulsa '+ Añadir Canciones' arriba")
                    .build());
        } else {
            int start = page * pageSize;
            int end = Math.min(tracks.size(), start + pageSize);
            long chunkNanos = manager.getChunkNanos();
            long now = System.nanoTime();
            PersonalPlayer pp = manager.getPersonalPlayer(viewer.getUniqueId());
            String personalSongId = pp != null && pp.currentSong() != null ? pp.currentSong().id() : null;
            for (int i = start; i < end; i++) {
                Song song = tracks.get(i);
                int trackIdx = i;
                StationMeta stMeta = manager.getStationMeta(song.station());
                boolean personalPlaying = song.id().equals(personalSongId);

                List<String> lore = new ArrayList<>();
                lore.add("&7Emisora: " + stMeta.color() + stMeta.frequency());
                lore.add("&7Duración: &f" + Song.formatTime(song.durationSeconds(chunkSec)));
                if (personalPlaying) {
                    lore.add(pp.isWaiting(now, chunkNanos)
                            ? "&e⏳ INICIANDO EN TU REPRODUCTOR..."
                            : "&b▶ SONANDO EN TU REPRODUCTOR");
                }
                lore.add("");
                lore.add("&b▸ Click izq. &7Escuchar desde aquí");
                lore.add("&c▸ Click der. &7Quitar de la playlist");

                setItem(INNER_SLOTS[i - start], ItemBuilder.of(ItemBuilder.discForIndex(i))
                        .name((personalPlaying ? "&b▶ " : "&d") + "#" + (i + 1) + " &f" + TextUtil.truncate(song.title(), 26))
                        .lore(lore)
                        .glow(personalPlaying)
                        .build(), e -> {
                    if (e.isRightClick()) {
                        playClick();
                        manager.playlists().removeSong(viewer.getUniqueId(), pl.name(), song.id());
                        refresh();
                    } else {
                        playSuccess();
                        manager.startPersonal(viewer, pl.name(), tracks, trackIdx);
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

        setItem(49, ItemBuilder.of(Material.WOOD_DOOR).name("&c◀ Volver a Playlists").build(), e -> {
            playClick();
            new PlaylistsGui(manager, viewer).open(viewer);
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

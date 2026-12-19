package io.github.imjustmario.radio.gui;

import io.github.imjustmario.radio.manager.RadioManager;
import io.github.imjustmario.radio.model.Song;
import io.github.imjustmario.radio.model.Station;
import io.github.imjustmario.radio.model.StationMeta;
import io.github.imjustmario.radio.util.ItemBuilder;
import io.github.imjustmario.radio.util.TextUtil;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Ordered view of selected/queued songs upcoming on a live station. */
public final class QueueGui extends RadioGui {

    private final String stationName;
    private int page;

    public QueueGui(RadioManager manager, Player viewer, String stationName, int page) {
        super(54, "&8♫ &eCola Seleccionada &8» &f" + manager.getStationMeta(stationName).frequency(), manager, viewer);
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
            return;
        }

        List<Song> queued = station.queuedSongs();
        int pageSize = INNER_SLOTS.length;
        int maxPage = Math.max(0, (queued.size() - 1) / pageSize);
        if (page > maxPage) page = maxPage;
        boolean isAdmin = viewer.hasPermission("radio.admin");
        int chunkSec = manager.getChunkSeconds();

        setItem(4, ItemBuilder.of(Material.BOOK_AND_QUILL)
                .name("&e&lPróximas en " + meta.color() + meta.frequency())
                .lore(
                        "&7Total en cola: &f" + queued.size(),
                        "&7Se reproducen en orden al",
                        "&7terminar la canción actual.",
                        "",
                        "&b▸ Añade canciones desde la lista",
                        "&b  de la emisora con Shift+Click."
                ).build());

        if (queued.isEmpty()) {
            setItem(22, ItemBuilder.of(Material.HOPPER)
                    .name("&7La cola está vacía")
                    .lore(
                            "&7Las canciones seguirán en orden",
                            "&7normal (o aleatorio si está activo).",
                            "",
                            "&e▸ Click para elegir canciones"
                    ).build(), e -> {
                playClick();
                new StationSongsGui(manager, viewer, stationName, 0).open(viewer);
            });
        } else {
            int start = page * pageSize;
            int end = Math.min(queued.size(), start + pageSize);
            for (int i = start; i < end; i++) {
                Song song = queued.get(i);
                List<String> lore = new ArrayList<>();
                lore.add("&7Posición en cola: &e#" + (i + 1));
                lore.add("&7Duración: &f" + Song.formatTime(song.durationSeconds(chunkSec)));
                lore.add("");
                if (isAdmin) {
                    lore.add("&c▸ Click para quitar de la cola (DJ)");
                } else {
                    lore.add("&7Sonará próximamente en vivo.");
                }

                setItem(INNER_SLOTS[i - start], ItemBuilder.of(ItemBuilder.discForIndex(i))
                        .name("&e#" + (i + 1) + " &f" + TextUtil.truncate(song.title(), 28))
                        .lore(lore)
                        .glow(i == 0)
                        .build(), e -> {
                    if (!isAdmin) return;
                    playClick();
                    manager.controlLive(viewer, station, "unqueue " + song.id());
                    refresh();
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

        setItem(49, ItemBuilder.of(Material.WOOD_DOOR).name("&c◀ Volver a Canciones").build(), e -> {
            playClick();
            new StationSongsGui(manager, viewer, stationName, 0).open(viewer);
        });

        if (isAdmin && !queued.isEmpty()) {
            setItem(51, ItemBuilder.of(Material.BARRIER)
                    .name("&c&lVaciar Cola &8(DJ)")
                    .lore("&7Elimina todas las canciones", "&7pendientes en la cola.", "", "&c▸ Click para vaciar")
                    .build(), e -> {
                playClick();
                manager.controlLive(viewer, station, "clearqueue");
                refresh();
            });
        } else {
            setItem(51, ItemBuilder.of(Material.STAINED_GLASS_PANE, (short) 15).name(" ").build());
        }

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

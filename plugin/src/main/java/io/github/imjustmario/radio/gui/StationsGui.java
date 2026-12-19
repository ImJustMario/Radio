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

/** Paginated FM Dial listing all radio stations. */
public final class StationsGui extends RadioGui {

    private int page;

    public StationsGui(RadioManager manager, Player viewer, int page) {
        super(54, "&8♫ &6Emisoras FM &8» &fDial", manager, viewer);
        this.page = Math.max(0, page);
        refresh();
    }

    @Override
    public void refresh() {
        fillBorders();
        clearInnerSlots();

        List<Station> list = new ArrayList<>(manager.getStations());
        int pageSize = INNER_SLOTS.length;
        int maxPage = Math.max(0, (list.size() - 1) / pageSize);
        if (page > maxPage) page = maxPage;

        String tuned = manager.getTunedStation(viewer.getUniqueId());
        boolean personal = manager.isInPersonalMode(viewer.getUniqueId());

        int start = page * pageSize;
        int end = Math.min(list.size(), start + pageSize);
        for (int i = start; i < end; i++) {
            Station s = list.get(i);
            StationMeta meta = manager.getStationMeta(s.name);
            boolean isTuned = !personal && s.name.equals(tuned);
            Song current = s.song();

            List<String> lore = new ArrayList<>();
            lore.add("&8" + meta.description());
            lore.add("");
            lore.add("&7Frecuencia: " + meta.color() + meta.frequency());
            lore.add("&7Canciones: &f" + s.songs.size() + " &8│ &7En cola: &e" + s.queue.size());
            lore.add("&7Oyentes: &f" + manager.listenersOf(s.name).size());
            lore.add("&7Sonando: " + (current == null ? "&8nada" : "&f" + TextUtil.truncate(current.title(), 28)));
            lore.add("");
            if (isTuned) {
                lore.add("&a✔ Sintonizada actualmente");
            } else {
                lore.add("&e▸ Click izq. &7para sintonizar en vivo");
            }
            lore.add("&b▸ Click der. &7para ver sus canciones");

            setItem(INNER_SLOTS[i - start], ItemBuilder.of(meta.disc())
                    .name((isTuned ? "&a▶ " : "") + meta.color() + "&l" + meta.frequency() + " &8— &f" + meta.displayName())
                    .lore(lore)
                    .glow(isTuned)
                    .build(), e -> {
                if (e.isRightClick()) {
                    playClick();
                    new StationSongsGui(manager, viewer, s.name, 0).open(viewer);
                } else {
                    playSuccess();
                    manager.tuneIn(viewer, s.name);
                    viewer.sendMessage(TextUtil.color("&a✔ Sintonizado en " + meta.color() + meta.frequency()
                            + " &f" + meta.displayName()));
                    if (s.song() != null) {
                        manager.sendNowPlaying(viewer, meta, s.song());
                    }
                    refresh();
                }
            });
        }

        // Bottom controls
        setItem(4, ItemBuilder.of(Material.COMPASS)
                .name("&6&lDial FM")
                .lore("&7Página &f" + (page + 1) + "&7/&f" + (maxPage + 1),
                        "&7Emisoras totales: &f" + list.size())
                .build());

        if (page > 0) {
            setItem(45, ItemBuilder.of(Material.ARROW).name("&e◀ Página anterior").build(), e -> {
                playClick();
                page--;
                refresh();
            });
        } else {
            setItem(45, ItemBuilder.of(Material.STAINED_GLASS_PANE, (short) 15).name(" ").build());
        }

        setItem(49, ItemBuilder.of(Material.WOOD_DOOR).name("&c◀ Volver al Menú").build(), e -> {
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
}

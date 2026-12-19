package io.github.imjustmario.radio.gui;

import io.github.imjustmario.radio.manager.PlaylistManager;
import io.github.imjustmario.radio.manager.RadioManager;
import io.github.imjustmario.radio.model.Playlist;
import io.github.imjustmario.radio.model.Song;
import io.github.imjustmario.radio.util.ItemBuilder;
import io.github.imjustmario.radio.util.TextUtil;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Lists a player's personal playlists (starting with Favoritas) and lets them create new ones. */
public final class PlaylistsGui extends RadioGui {

    public PlaylistsGui(RadioManager manager, Player viewer) {
        super(54, "&8♫ &dMis Playlists", manager, viewer);
        refresh();
    }

    @Override
    public void refresh() {
        fillBorders();
        clearInnerSlots();

        List<Playlist> list = manager.playlists().getPlaylists(viewer.getUniqueId());
        int chunkSec = manager.getChunkSeconds();

        setItem(4, ItemBuilder.of(Material.BOOK)
                .name("&d&lTus Playlists Personales")
                .lore(
                        "&7Crea listas personalizadas y escucha",
                        "&7tu música sin afectar la emisora en vivo.",
                        "",
                        "&7Total: &f" + list.size() + " playlists"
                ).build());

        for (int i = 0; i < Math.min(list.size(), INNER_SLOTS.length); i++) {
            Playlist pl = list.get(i);
            boolean isFav = PlaylistManager.FAVORITES.equalsIgnoreCase(pl.name());
            List<Song> resolved = manager.resolvePlaylist(pl);
            int totalSec = resolved.stream().mapToInt(s -> s.durationSeconds(chunkSec)).sum();

            setItem(INNER_SLOTS[i], ItemBuilder.of(isFav ? Material.NETHER_STAR : ItemBuilder.discForIndex(i))
                    .name((isFav ? "&c♥ &f&l" : "&d♪ &f&l") + pl.name())
                    .lore(
                            "&7Canciones: &f" + resolved.size(),
                            "&7Duración total: &f" + Song.formatTime(totalSec),
                            "",
                            "&e▸ Click izq. &7Abrir y editar playlist",
                            "&b▸ Click der. &7Reproducir ahora"
                    )
                    .glow(isFav)
                    .build(), e -> {
                if (e.isRightClick()) {
                    if (resolved.isEmpty()) {
                        playError();
                        viewer.sendMessage(TextUtil.color("&cEsta playlist está vacía."));
                        return;
                    }
                    playSuccess();
                    manager.startPersonal(viewer, pl.name(), resolved, 0);
                } else {
                    playClick();
                    new PlaylistDetailGui(manager, viewer, pl.name(), 0).open(viewer);
                }
            });
        }

        setItem(48, ItemBuilder.of(Material.EMERALD)
                .name("&a&l+ Crear Nueva Playlist")
                .lore(
                        "&7Crea una playlist con el",
                        "&7nombre que tú quieras.",
                        "",
                        "&a▸ Click para escribir nombre en el chat"
                ).glow(true).build(), e -> {
            playClick();
            manager.playlists().promptCreatePlaylist(viewer, created ->
                    new PlaylistDetailGui(manager, viewer, created, 0).open(viewer));
        });

        setItem(49, ItemBuilder.of(Material.WOOD_DOOR)
                .name("&c◀ Volver al Menú")
                .build(), e -> {
            playClick();
            new MainRadioGui(manager, viewer).open(viewer);
        });
    }
}

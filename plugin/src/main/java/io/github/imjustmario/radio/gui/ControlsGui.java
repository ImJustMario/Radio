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

/** Playback controls for Personal Mode or Live FM Mode (vote-skip + DJ admin controls). */
public final class ControlsGui extends RadioGui {

    public ControlsGui(RadioManager manager, Player viewer) {
        super(45, "&8♫ &6Panel de Control", manager, viewer);
        refresh();
    }

    @Override
    public void refresh() {
        fillBackground();
        fillBorders();

        PersonalPlayer pp = manager.getPersonalPlayer(viewer.getUniqueId());
        long now = System.nanoTime();
        int chunkSec = manager.getChunkSeconds();

        if (pp != null) {
            renderPersonal(pp, now, chunkSec);
        } else {
            renderLive(now, chunkSec);
        }

        setItem(40, ItemBuilder.of(Material.WOOD_DOOR).name("&c◀ Volver al Menú").build(), e -> {
            playClick();
            new MainRadioGui(manager, viewer).open(viewer);
        });
    }

    private void renderPersonal(PersonalPlayer pp, long now, int chunkSec) {
        Song song = pp.currentSong();
        List<String> infoLore = new ArrayList<>();
        infoLore.add("&7Lista: &b" + pp.label);
        if (song != null) {
            int elapsed = pp.elapsedSeconds(now, manager.getChunkNanos());
            int total = song.durationSeconds(chunkSec);
            boolean waiting = pp.isWaiting(now, manager.getChunkNanos());
            infoLore.add("&7Canción: &f" + TextUtil.truncate(song.title(), 32));
            infoLore.add("&7Pista: &f" + (pp.currentIndex + 1) + "/" + pp.tracks.size());
            infoLore.add("&7Estado: " + (waiting
                    ? "&e⏳ Iniciando en " + pp.secondsUntilPlay(now, manager.getChunkNanos()) + "s..."
                    : (pp.playing ? "&a▶ Reproduciendo" : "&c❚❚ Pausado")));
            infoLore.add(TextUtil.progressBar(elapsed, total, 14, "&b"));
        }
        setItem(4, ItemBuilder.of(Material.JUKEBOX)
                .name("&b&lModo Personal")
                .lore(infoLore)
                .glow(pp.playing)
                .build());

        setItem(19, ItemBuilder.of(Material.SKULL_ITEM).name("&e&l⏮ Anterior").build(), e -> {
            playClick();
            manager.personalSkip(viewer, -1);
            refresh();
        });

        setItem(20, ItemBuilder.of(pp.playing ? Material.GOLD_BLOCK : Material.EMERALD_BLOCK)
                .name(pp.playing ? "&e&l❚❚ Pausar" : "&a&l▶ Reanudar")
                .glow(true)
                .build(), e -> {
            playClick();
            if (pp.playing) manager.personalPause(viewer);
            else manager.personalPlay(viewer);
            refresh();
        });

        setItem(21, ItemBuilder.of(Material.REDSTONE_BLOCK)
                .name("&c&l⏹ Detener")
                .build(), e -> {
            playClick();
            manager.personalStop(viewer);
            refresh();
        });

        setItem(22, ItemBuilder.of(Material.ARROW)
                .name("&e&l⏭ Siguiente")
                .build(), e -> {
            playClick();
            manager.personalSkip(viewer, 1);
            refresh();
        });

        setItem(23, ItemBuilder.of(Material.FEATHER)
                .name("&d&lAleatorio: " + (pp.shuffle ? "&aON" : "&cOFF"))
                .glow(pp.shuffle)
                .build(), e -> {
            playClick();
            pp.shuffle = !pp.shuffle;
            refresh();
        });

        setItem(24, ItemBuilder.of(Material.SLIME_BALL)
                .name("&b&lRepetir: " + (pp.loop ? "&aON" : "&cOFF"))
                .glow(pp.loop)
                .build(), e -> {
            playClick();
            pp.loop = !pp.loop;
            refresh();
        });

        setItem(25, ItemBuilder.of(Material.COMPASS)
                .name("&a&l📡 Volver en Vivo")
                .lore("&7Regresa a la emisora FM", "&7en directo.", "", "&a▸ Click para sintonizar")
                .glow(true)
                .build(), e -> {
            playSuccess();
            manager.returnToLive(viewer);
            refresh();
        });
    }

    private void renderLive(long now, int chunkSec) {
        Station s = manager.stationOf(viewer);
        StationMeta meta = manager.getStationMeta(s.name);
        Song song = s.song();
        boolean isAdmin = viewer.hasPermission("radio.admin");

        List<String> infoLore = new ArrayList<>();
        infoLore.add("&7Emisora: " + meta.color() + meta.frequency() + " &f" + meta.displayName());
        infoLore.add("&7Oyentes: &f" + manager.listenersOf(s.name).size() + " &8│ &7En cola: &e" + s.queue.size());
        PersonalPlayer fb = manager.getFallbackPlayer(viewer.getUniqueId());
        Song fbSong = fb != null ? fb.currentSong() : null;
        if (fbSong != null) {
            int elapsed = fb.elapsedSeconds(now, manager.getChunkNanos());
            int total = fbSong.durationSeconds(chunkSec);
            infoLore.add("&7Sonando (tu bloque): &f" + TextUtil.truncate(fbSong.title(), 28));
            infoLore.add("&7Estado: &a▶ Continuo &8(sin cortes)");
            infoLore.add(TextUtil.progressBar(elapsed, total, 14, "&a"));
            if (song != null) {
                infoLore.add("&eEn vivo ahora: &7" + TextUtil.truncate(song.title(), 26) + " &8(/radio update)");
            }
        } else if (song != null) {
            int elapsed = s.elapsedSeconds(now, manager.getChunkNanos());
            int total = song.durationSeconds(chunkSec);
            infoLore.add("&7Sonando: &f" + TextUtil.truncate(song.title(), 32));
            infoLore.add("&7Estado: " + (s.isWaiting(now)
                    ? "&e⏳ Cambiando en " + s.secondsUntilStart(now) + "s..."
                    : (s.playing ? "&a▶ EN VIVO" : "&c❚❚ Pausada")));
            infoLore.add(TextUtil.progressBar(elapsed, total, 14, "&a"));
        }
        setItem(4, ItemBuilder.of(Material.JUKEBOX)
                .name(meta.color() + "&lEn Vivo: " + meta.frequency())
                .lore(infoLore)
                .glow(s.playing)
                .build());

        int votes = manager.getVoteSkipCount(s.name);
        int needed = manager.getVoteSkipRequired(s.name);
        setItem(isAdmin ? 25 : 22, ItemBuilder.of(Material.FEATHER)
                .name("&e&lVotar Saltar Canción")
                .lore(
                        "&7Votos actuales: &f" + votes + "&7/&f" + needed,
                        "",
                        "&e▸ Click para votar saltar"
                ).glow(votes > 0).build(), e -> {
            playClick();
            manager.voteSkip(viewer);
            refresh();
        });

        if (!isAdmin) {
            setItem(20, ItemBuilder.of(Material.HOPPER)
                    .name("&e&lCola Seleccionada &8(&f" + s.queue.size() + "&8)")
                    .lore("&7Ver canciones próximas", "", "&e▸ Click para abrir")
                    .build(), e -> {
                playClick();
                new QueueGui(manager, viewer, s.name, 0).open(viewer);
            });
            setItem(24, ItemBuilder.of(Material.BOOK)
                    .name("&d&lMis Playlists")
                    .lore("&7Escucha tu propia música", "&7sin esperar a la radio.", "", "&d▸ Click para abrir")
                    .build(), e -> {
                playClick();
                new PlaylistsGui(manager, viewer).open(viewer);
            });
            return;
        }

        // DJ Admin controls
        setItem(19, ItemBuilder.of(Material.COMPASS)
                .name("&6&l⏮ Anterior &8(DJ)")
                .build(), e -> {
            playClick();
            manager.controlLive(viewer, s, "prev");
            refresh();
        });

        setItem(20, ItemBuilder.of(s.playing ? Material.GOLD_BLOCK : Material.EMERALD_BLOCK)
                .name(s.playing ? "&e&l❚❚ Pausar &8(DJ)" : "&a&l▶ Reanudar &8(DJ)")
                .glow(true)
                .build(), e -> {
            playClick();
            manager.controlLive(viewer, s, s.playing ? "pause" : "play");
            refresh();
        });

        setItem(21, ItemBuilder.of(Material.REDSTONE_BLOCK)
                .name("&c&l⏹ Detener &8(DJ)")
                .build(), e -> {
            playClick();
            manager.controlLive(viewer, s, "stop");
            refresh();
        });

        setItem(22, ItemBuilder.of(Material.ARROW)
                .name("&e&l⏭ Siguiente &8(DJ)")
                .build(), e -> {
            playClick();
            manager.controlLive(viewer, s, "next");
            refresh();
        });

        setItem(23, ItemBuilder.of(Material.REDSTONE_COMPARATOR)
                .name("&d&lAleatorio: " + (s.shuffle ? "&aON" : "&cOFF") + " &8(DJ)")
                .glow(s.shuffle)
                .build(), e -> {
            playClick();
            manager.controlLive(viewer, s, "shuffle");
            refresh();
        });

        setItem(24, ItemBuilder.of(Material.SLIME_BALL)
                .name("&b&lRepetir: " + (s.loop ? "&aON" : "&cOFF") + " &8(DJ)")
                .glow(s.loop)
                .build(), e -> {
            playClick();
            manager.controlLive(viewer, s, "loop");
            refresh();
        });

        setItem(31, ItemBuilder.of(Material.BARRIER)
                .name("&c&lVaciar Cola &8(DJ)")
                .lore("&7Canciones en cola: &f" + s.queue.size())
                .build(), e -> {
            playClick();
            manager.controlLive(viewer, s, "clearqueue");
            refresh();
        });
    }
}

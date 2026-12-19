package io.github.imjustmario.radio.command;

import co.aikar.commands.BaseCommand;
import co.aikar.commands.CommandHelp;
import co.aikar.commands.annotation.CommandAlias;
import co.aikar.commands.annotation.CommandCompletion;
import co.aikar.commands.annotation.CommandPermission;
import co.aikar.commands.annotation.Default;
import co.aikar.commands.annotation.Description;
import co.aikar.commands.annotation.HelpCommand;
import co.aikar.commands.annotation.Optional;
import co.aikar.commands.annotation.Subcommand;
import co.aikar.commands.annotation.Syntax;
import io.github.imjustmario.radio.RadioPlugin;
import io.github.imjustmario.radio.gui.MainRadioGui;
import io.github.imjustmario.radio.gui.PlaylistsGui;
import io.github.imjustmario.radio.gui.StationsGui;
import io.github.imjustmario.radio.manager.RadioManager;
import io.github.imjustmario.radio.model.PersonalPlayer;
import io.github.imjustmario.radio.model.Playlist;
import io.github.imjustmario.radio.model.Song;
import io.github.imjustmario.radio.model.Station;
import io.github.imjustmario.radio.model.StationMeta;
import io.github.imjustmario.radio.util.TextUtil;
import java.util.List;
import java.util.Locale;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.ComponentBuilder;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** Aikar's ACF command handler for /radio (aliases: /fm, /musica, /music). */
@CommandAlias("radio|fm|musica|music")
public final class RadioCommand extends BaseCommand {

    private final RadioPlugin plugin;
    private final RadioManager manager;

    public RadioCommand(RadioPlugin plugin, RadioManager manager) {
        this.plugin = plugin;
        this.manager = manager;
    }

    @Default
    @CommandPermission("radio.use")
    @Description("Abre el menú principal de la radio FM.")
    public void onDefault(CommandSender sender) {
        if (sender instanceof Player p) {
            new MainRadioGui(manager, p).open(p);
        } else {
            manager.sendInfo(sender);
        }
    }

    @HelpCommand
    @Description("Muestra la ayuda de comandos de la radio.")
    public void onHelp(CommandSender sender, CommandHelp help) {
        help.showHelp();
    }

    @Subcommand("menu|gui")
    @CommandPermission("radio.use")
    @Description("Abre el menú interactivo de la radio.")
    public void onMenu(Player player) {
        new MainRadioGui(manager, player).open(player);
    }

    @Subcommand("toggle|on|off")
    @CommandPermission("radio.use")
    @Description("Enciende o apaga la radio.")
    public void onToggle(Player player) {
        manager.toggleRadio(player);
    }

    @Subcommand("station|emisora|s")
    @CommandPermission("radio.use")
    @CommandCompletion("@stations")
    @Syntax("[emisora]")
    @Description("Abre el dial FM o sintoniza una emisora.")
    public void onStation(CommandSender sender, @Optional String name) {
        if (name == null || name.isBlank()) {
            if (sender instanceof Player p) {
                new StationsGui(manager, p, 0).open(p);
            } else {
                sender.sendMessage(TextUtil.color("&6Emisoras disponibles:"));
                for (Station s : manager.getStations()) {
                    StationMeta meta = manager.getStationMeta(s.name);
                    sender.sendMessage(TextUtil.color("  " + meta.color() + meta.frequency() + " &f" + s.name
                            + " &7- " + s.songs.size() + " canciones, " + manager.listenersOf(s.name).size() + " oyentes"));
                }
            }
            return;
        }
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Solo los jugadores pueden sintonizar emisoras.");
            return;
        }
        String clean = name.toLowerCase(Locale.ROOT);
        if (!clean.matches(RadioManager.STATION_PATTERN)) {
            p.sendMessage(TextUtil.color("&cLos nombres de emisora usan 1-16 caracteres: a-z 0-9 _ -"));
            return;
        }
        if (manager.getStation(clean) == null && !p.hasPermission("radio.admin")) {
            p.sendMessage(TextUtil.color("&cNo existe la emisora &f" + clean + "&c. Usa &e/radio station&c."));
            return;
        }
        manager.refresh(() -> {
            if (!p.isOnline()) return;
            manager.tuneIn(p, clean);
            Station s = manager.getStation(clean);
            StationMeta meta = manager.getStationMeta(clean);
            p.sendMessage(TextUtil.color("&a✔ Sintonizado en " + meta.color() + meta.frequency()
                    + " &f" + meta.displayName()
                    + (s.songs.isEmpty() ? " &8(vacía)" : "")));
            if (s.song() != null) manager.sendNowPlaying(p, meta, s.song());
        });
    }

    @Subcommand("list|songs|canciones")
    @CommandPermission("radio.use")
    @Description("Muestra la lista de canciones de la emisora actual.")
    public void onList(CommandSender sender) {
        Station s = manager.stationOf(sender);
        StationMeta meta = manager.getStationMeta(s.name);
        sender.sendMessage(TextUtil.color(meta.color() + "&l♫ " + meta.frequency() + " &8— &f" + meta.displayName()
                + (s.shuffle ? " &d[Aleatorio]" : "")
                + (s.loop ? " &b[Repetir]" : "")
                + (s.playing ? "" : " &c[Pausada]")));
        if (s.songs.isEmpty()) {
            sender.sendMessage(TextUtil.color("  &7Sin canciones todavía."));
            return;
        }
        for (int i = 0; i < s.songs.size(); i++) {
            Song song = s.songs.get(i);
            boolean current = i == s.index();
            String prefix = (current ? ChatColor.GOLD + "▶ " : ChatColor.GRAY + "  ")
                    + ChatColor.WHITE + (i + 1) + ". " + song.title();
            if (sender instanceof Player p) {
                TextComponent line = new TextComponent(prefix);
                if (p.hasPermission("radio.queue")) {
                    line.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/radio queue " + (i + 1)));
                    line.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                            new ComponentBuilder(TextUtil.color("&eClick para añadir a la cola en vivo")).create()));
                }
                p.spigot().sendMessage(line);
            } else {
                sender.sendMessage(prefix);
            }
        }
    }

    @Subcommand("now|np")
    @CommandPermission("radio.use")
    @Description("Muestra qué canción está sonando ahora.")
    public void onNow(CommandSender sender) {
        long now = System.nanoTime();
        int chunkSec = manager.getChunkSeconds();
        if (sender instanceof Player p && manager.isInPersonalMode(p.getUniqueId())) {
            PersonalPlayer pp = manager.getPersonalPlayer(p.getUniqueId());
            Song song = pp.currentSong();
            if (song == null) {
                p.sendMessage(TextUtil.color("&bModo Personal: nada reproduciéndose."));
                return;
            }
            int elapsed = pp.elapsedSeconds(now, manager.getChunkNanos());
            int total = song.durationSeconds(chunkSec);
            p.sendMessage(TextUtil.color("&b♪ " + song.title()));
            p.sendMessage(TextUtil.color("&7Modo Personal &8(" + pp.label + ") &8│ "
                    + (pp.playing ? "&a▶" : "&c❚❚") + " " + TextUtil.progressBar(elapsed, total, 14, "&b")));
            return;
        }
        Station s = manager.stationOf(sender);
        StationMeta meta = manager.getStationMeta(s.name);
        Song song = s.song();
        if (song == null) {
            sender.sendMessage(TextUtil.color(meta.color() + meta.frequency() + ": &7nada sonando."));
            return;
        }
        int elapsed = s.elapsedSeconds(now, manager.getChunkNanos());
        int total = song.durationSeconds(chunkSec);
        String modes = (s.shuffle ? " &d[Aleatorio]" : "") + (s.loop ? " &b[Repetir]" : "");
        sender.sendMessage(TextUtil.color(meta.color() + "♪ " + song.title()));
        sender.sendMessage(TextUtil.color(meta.color() + meta.frequency()
                + " &7(" + (s.index() + 1) + "/" + s.songs.size() + ") &8│ "
                + (s.playing ? "&aEN VIVO " : "&cPAUSADA ")
                + TextUtil.progressBar(elapsed, total, 14, "&a") + modes));
    }

    @Subcommand("info")
    @CommandPermission("radio.use")
    @Description("Muestra información del backend, oyentes y pack.")
    public void onInfo(CommandSender sender) {
        manager.sendInfo(sender);
    }

    @Subcommand("update|loadpack")
    @CommandPermission("radio.use")
    @Description("Carga el bloque de audio actual de tu emisora.")
    public void onUpdate(Player player) {
        manager.forceUpdatePack(player);
    }

    @Subcommand("nextpack|more|mas|disco")
    @CommandPermission("radio.use")
    @Description("Carga otro bloque o pack de canciones nuevas (≤ 45 MB).")
    public void onNextPack(Player player) {
        manager.loadNextPack(player);
    }

    @Subcommand("voteskip|vs|skip")
    @CommandPermission("radio.use")
    @Description("Vota para saltar la canción actual en vivo.")
    public void onVoteSkip(Player player) {
        manager.voteSkip(player);
    }

    @Subcommand("live|vivo")
    @CommandPermission("radio.use")
    @Description("Vuelve del Modo Personal a la emisora en vivo.")
    public void onLive(Player player) {
        manager.returnToLive(player);
    }

    @Subcommand("queue|cola")
    @CommandPermission("radio.queue")
    @Syntax("[número]")
    @Description("Muestra la cola de canciones seleccionadas o añade una por número.")
    public void onQueue(CommandSender sender, @Optional Integer number) {
        Station s = manager.stationOf(sender);
        StationMeta meta = manager.getStationMeta(s.name);
        if (number == null) {
            List<Song> queued = s.queuedSongs();
            sender.sendMessage(TextUtil.color("&e&lCola seleccionada &8(" + meta.color() + meta.frequency() + "&8):"));
            if (queued.isEmpty()) {
                sender.sendMessage(TextUtil.color("  &7Vacía. Usa &e/radio queue <n> &7o el menú."));
                return;
            }
            for (int i = 0; i < queued.size(); i++) {
                sender.sendMessage(TextUtil.color("  &e#" + (i + 1) + " &f" + queued.get(i).title()));
            }
            return;
        }
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Usa este comando como jugador.");
            return;
        }
        if (s.songs.isEmpty() || number < 1 || number > s.songs.size()) {
            p.sendMessage(TextUtil.color("&cElige un número válido de &e/radio list&c."));
            return;
        }
        manager.queueSong(p, s, s.songs.get(number - 1));
    }

    @Subcommand("playlist|pl")
    @CommandPermission("radio.use")
    @Description("Gestiona tus playlists personales.")
    public class PlaylistSubcommand extends BaseCommand {

        @Default
        public void onDefault(Player player) {
            new PlaylistsGui(manager, player).open(player);
        }

        @Subcommand("create|crear")
        @Syntax("<nombre>")
        public void onCreate(Player player, String name) {
            if (manager.playlists().createPlaylist(player.getUniqueId(), name)) {
                player.sendMessage(TextUtil.color("&a✔ Playlist &f" + name + " &acreada."));
            } else {
                player.sendMessage(TextUtil.color("&cNo se pudo crear &f" + name + " &c(ya existe o nombre inválido)."));
            }
        }

        @Subcommand("delete|borrar|remove")
        @CommandCompletion("@playlists")
        @Syntax("<nombre>")
        public void onDelete(Player player, String name) {
            if (manager.playlists().deletePlaylist(player.getUniqueId(), name)) {
                player.sendMessage(TextUtil.color("&7Playlist &f" + name + " &7eliminada."));
            } else {
                player.sendMessage(TextUtil.color("&cNo se pudo eliminar &f" + name + "&c."));
            }
        }

        @Subcommand("play|reproducir")
        @CommandCompletion("@playlists")
        @Syntax("<nombre>")
        public void onPlay(Player player, String name) {
            Playlist pl = manager.playlists().getPlaylist(player.getUniqueId(), name);
            if (pl == null) {
                player.sendMessage(TextUtil.color("&cNo existe la playlist &f" + name + "&c."));
                return;
            }
            List<Song> tracks = manager.resolvePlaylist(pl);
            if (tracks.isEmpty()) {
                player.sendMessage(TextUtil.color("&cLa playlist &f" + pl.name() + " &cestá vacía."));
                return;
            }
            manager.startPersonal(player, pl.name(), tracks, 0);
        }

        @Subcommand("add|añadir")
        @CommandCompletion("@playlists")
        @Syntax("<playlist> <número>")
        public void onAdd(Player player, String playlistName, int number) {
            Station s = manager.stationOf(player);
            if (number < 1 || number > s.songs.size()) {
                player.sendMessage(TextUtil.color("&cElige un número válido de &e/radio list&c."));
                return;
            }
            Song song = s.songs.get(number - 1);
            if (manager.playlists().addSong(player.getUniqueId(), playlistName, song.id())) {
                player.sendMessage(TextUtil.color("&a✔ Añadida &f" + song.title() + " &aa &d" + playlistName + "&a."));
            } else {
                player.sendMessage(TextUtil.color("&cNo se pudo añadir (playlist inexistente o canción duplicada)."));
            }
        }
    }

    // ---- Admin / DJ commands ----

    @Subcommand("play")
    @CommandPermission("radio.admin")
    @Syntax("[número]")
    @Description("Reanuda la emisora o reproduce la canción #n.")
    public void onPlay(CommandSender sender, @Optional Integer number) {
        Station s = manager.stationOf(sender);
        if (s.songs.isEmpty()) {
            sender.sendMessage(TextUtil.color("&c" + s.name + " no tiene canciones: /radio download <link>"));
            return;
        }
        if (number == null) {
            manager.controlLive(sender, s, "play");
            return;
        }
        if (number < 1 || number > s.songs.size()) {
            sender.sendMessage(TextUtil.color("&cElige un número válido de /radio list."));
            return;
        }
        manager.controlLive(sender, s, "play " + s.songs.get(number - 1).id());
    }

    @Subcommand("pause")
    @CommandPermission("radio.admin")
    @Description("Pausa la emisora actual.")
    public void onPause(CommandSender sender) {
        Station s = manager.stationOf(sender);
        manager.controlLive(sender, s, "pause");
    }

    @Subcommand("stop")
    @CommandPermission("radio.admin")
    @Description("Detiene la emisora actual.")
    public void onStop(CommandSender sender) {
        Station s = manager.stationOf(sender);
        manager.controlLive(sender, s, "stop");
    }

    @Subcommand("next")
    @CommandPermission("radio.admin")
    @Description("Pasa a la siguiente canción en la emisora.")
    public void onNext(CommandSender sender) {
        Station s = manager.stationOf(sender);
        manager.controlLive(sender, s, "next");
    }

    @Subcommand("prev")
    @CommandPermission("radio.admin")
    @Description("Vuelve a la canción anterior en la emisora.")
    public void onPrev(CommandSender sender) {
        Station s = manager.stationOf(sender);
        manager.controlLive(sender, s, "prev");
    }

    @Subcommand("shuffle")
    @CommandPermission("radio.admin")
    @Description("Activa o desactiva el modo aleatorio en la emisora.")
    public void onShuffle(CommandSender sender) {
        Station s = manager.stationOf(sender);
        manager.controlLive(sender, s, "shuffle");
    }

    @Subcommand("loop|repeat")
    @CommandPermission("radio.admin")
    @Description("Activa o desactiva repetir canción en la emisora.")
    public void onLoop(CommandSender sender) {
        Station s = manager.stationOf(sender);
        manager.controlLive(sender, s, "loop");
    }

    @Subcommand("clearqueue|limpiarcola")
    @CommandPermission("radio.admin")
    @Description("Vacía la cola seleccionada de la emisora actual.")
    public void onClearQueue(CommandSender sender) {
        Station s = manager.stationOf(sender);
        manager.controlLive(sender, s, "clearqueue");
    }

    @Subcommand("search|buscar")
    @CommandPermission("radio.admin")
    @Syntax("<texto>")
    @Description("Busca canciones en YouTube para descargar.")
    public void onSearch(CommandSender sender, String query) {
        manager.search(sender, query);
    }

    @Subcommand("download|dl|descargar")
    @CommandPermission("radio.admin")
    @Syntax("<url|texto>")
    @Description("Descarga una canción en la emisora actual.")
    public void onDownload(CommandSender sender, String input) {
        Station s = manager.stationOf(sender);
        manager.download(sender, s.name, input);
    }

    @Subcommand("spotify|sp|import")
    @CommandPermission("radio.admin")
    @CommandCompletion("retry|failed @stations")
    @Syntax("[url|retry|failed] [emisora]")
    @Description("Importa canciones desde Spotify, ve errores o reintenta las fallidas.")
    public void onSpotify(Player player, @Optional String url, @Optional String targetStation) {
        if ("retry".equalsIgnoreCase(url) || "reintentar".equalsIgnoreCase(url)) {
            manager.retryFailedSpotifyImport(player);
            return;
        }
        if ("failed".equalsIgnoreCase(url) || "fallidas".equalsIgnoreCase(url)) {
            manager.showFailedSpotifyImport(player);
            return;
        }
        String station = (targetStation != null && !targetStation.isBlank())
                ? targetStation.toLowerCase(Locale.ROOT)
                : manager.stationOf(player).name;
        if (!station.matches(RadioManager.STATION_PATTERN)) {
            player.sendMessage(TextUtil.color("&cLos nombres de emisora usan 1-16 caracteres: a-z 0-9 _ -"));
            return;
        }
        if (url == null || url.isBlank()) {
            manager.promptSpotifyImport(player, station);
            return;
        }
        manager.openSpotifyImporter(player, url, station);
    }

    @Subcommand("remove|eliminar")
    @CommandPermission("radio.admin")
    @Syntax("<número>")
    @Description("Elimina la canción #n de la emisora actual.")
    public void onRemove(CommandSender sender, int number) {
        Station s = manager.stationOf(sender);
        if (number < 1 || number > s.songs.size()) {
            sender.sendMessage(TextUtil.color("&cElige un número válido de /radio list."));
            return;
        }
        manager.removeSong(sender, s.songs.get(number - 1));
    }

    @Subcommand("reload")
    @CommandPermission("radio.admin")
    @Description("Recarga config.yml y playlists.yml.")
    public void onReload(CommandSender sender) {
        plugin.reloadConfig();
        manager.reloadConfigSettings();
        manager.playlists().load();
        manager.refresh();
        sender.sendMessage(TextUtil.color("&a✔ Configuración y playlists recargadas."));
    }
}

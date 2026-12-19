package io.github.imjustmario.radio;

import co.aikar.commands.BukkitCommandManager;
import io.github.imjustmario.radio.backend.BackendClient;
import io.github.imjustmario.radio.command.RadioCommand;
import io.github.imjustmario.radio.manager.PlaylistManager;
import io.github.imjustmario.radio.manager.RadioManager;
import fr.mrmicky.fastinv.FastInvManager;
import java.util.Collections;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Server-wide FM radio plugin powered by ACF commands and FastInv live menus.
 */
public final class RadioPlugin extends JavaPlugin {

    private BackendClient backend;
    private PlaylistManager playlists;
    private RadioManager manager;
    private BukkitCommandManager commandManager;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        String backendUrl = getConfig().getString("backend-url", "http://127.0.0.1:8790").replaceAll("/+$", "");
        String token = getConfig().getString("token", "");
        if (token.isEmpty()) {
            getLogger().warning("No token in config.yml: copy it from the backend's backend.properties.");
        }

        FastInvManager.register(this);

        this.backend = new BackendClient(this, backendUrl, token);
        this.playlists = new PlaylistManager(this);
        this.manager = new RadioManager(this, backend, playlists);

        getServer().getPluginManager().registerEvents(manager, this);
        getServer().getPluginManager().registerEvents(playlists, this);

        this.commandManager = new BukkitCommandManager(this);
        this.commandManager.enableUnstableAPI("help");
        this.commandManager.getCommandCompletions().registerCompletion("stations",
                ctx -> manager.getStationNames());
        this.commandManager.getCommandCompletions().registerCompletion("playlists",
                ctx -> ctx.getPlayer() == null
                        ? Collections.emptyList()
                        : playlists.getPlaylistNames(ctx.getPlayer().getUniqueId()));
        this.commandManager.registerCommand(new RadioCommand(this, manager));

        manager.start();
    }

    @Override
    public void onDisable() {
        if (commandManager != null) {
            commandManager.unregisterCommands();
        }
        if (playlists != null) {
            playlists.save();
        }
        if (manager != null) {
            manager.shutdown();
        }
        if (backend != null) {
            backend.shutdown();
        }
    }

    public RadioManager manager() {
        return manager;
    }
}

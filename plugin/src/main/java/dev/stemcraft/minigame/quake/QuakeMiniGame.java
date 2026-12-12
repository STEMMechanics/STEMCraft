package dev.stemcraft.minigame.quake;

import dev.stemcraft.minigame.MinigameEditorDefinition.Setting;
import dev.stemcraft.minigame.MinigameEditorDefinition;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.config.ConfigSection;
import dev.stemcraft.api.minigame.MiniGame;
import dev.stemcraft.api.minigame.MiniGameArena;
import dev.stemcraft.minigame.MiniGameConfigSupport;
import dev.stemcraft.minigame.BaseMiniGame;
import dev.stemcraft.minigame.MiniGameHudConfigSupport;
import org.bukkit.World;

import java.util.List;


public final class QuakeMiniGame extends BaseMiniGame {
    public static final String NAMESPACE = "quake";
    public static final String TITLE = "Minecraft Quake";
    public static final String INSTRUCTIONS = "Right-click your railgun to fire. One hit scores a kill, then reload. First to the kill target wins.";
    MiniGame game;
    QuakeArenaHandler handler;
    private ConfigFile configFile;
    private QuakeConfig config;

    public QuakeMiniGame(STEMCraftAPI api) {
        super(api);
    }

    @Override
    public void onLoad() {
        handler = new QuakeArenaHandler(api, this);
        game = createMiniGame(NAMESPACE, handler);
        game.registerArenaPlaceholder("objective", (a, _, _) -> handler.objective(a));
        game.registerArenaPlaceholder("winner", (a, _, _) -> a == null ? "-" : a.get("winner", String.class, "-"));
        game.registerPlayerPlaceholder("progress", (_, _, p) -> p == null ? "-" : handler.progress(p.arena(), p.getPlayer()));
        game.registerArenaPlaceholder("kill-target", (a, _, _) -> a == null ? "-" : Integer.toString(settings(a).killTarget));
        configFile = MiniGameConfigSupport.loadFile(api, NAMESPACE, true);
        if (configFile == null) throw new IllegalStateException("Cannot load " + NAMESPACE + ".yml");
        applySettings();
        handler.registerListeners();
        new QuakeCommand(api, this).register();
        config = new QuakeConfig(api, this, configFile);
        config.loadArenas();
        watchConfigWhenSafe(configFile, game, this::reloadFromConfig);
    }

    private void applySettings() {
        configureRewards(game, configFile);
        MiniGameHudConfigSupport.applyTimedRound(game, configFile, TITLE, List.of(
                ":swords: <white>Kills</white> <red>{player:kills}</red><white> / </white><yellow>{arena:kill-target}</yellow>",
                ":skeleton_head_front: <white>Deaths</white> <red>{player:deaths}</red>"));
    }

    private boolean reloadFromConfig() {
        if (!reloadConfigFile(configFile)) return false;
        applySettings();
        unloadArenas(game);
        config.loadArenas();
        return true;
    }

    @Override
    public ConfigSection getConfig() {
        return configFile;
    }

    QuakeArenaSettings settings(MiniGameArena arena) {
        return arena.getOrCreate("quakeSettings", QuakeArenaSettings.class, QuakeArenaSettings::new);
    }

    MiniGameArena create(String id, World world) {
        MiniGameArena arena = game.createArena(id, world).setName(id).setMinPlayers(2).setMaxPlayers(8)
                .setLobbySpawn(world.getSpawnLocation()).setSpectatorSpawn(world.getSpawnLocation());
        settings(arena);
        return arena;
    }

    public MiniGame minigame() {
        return game;
    }

    void save(MiniGameArena arena) {
        config.save(arena);
    }

    void delete(MiniGameArena arena) {
        game.removeArena(arena.id());
        config.delete(arena.id());
    }

    @Override public MinigameEditorDefinition editorDefinition() {
        return new MinigameEditorDefinition(NAMESPACE, TITLE, configFile, java.util.List.of(
            Setting.text("name", "Arena name", "Arena details", 80),
            Setting.integer("min-players", "Minimum players to start", "Arena details", 1, 64),
            Setting.integer("countdown", "Lobby countdown (seconds)", "Round timing", 1, 60, 30),
            Setting.integer("round-seconds", "Round length (seconds)", "Round timing", 1, 3600),
            Setting.integer("kill-target", "Eliminations to win", "Game rules", 1, 1000, 20),
            Setting.integer("reload-ticks", "Reload time (ticks)", "Game rules", 5, 200, 30)), MinigameEditorDefinition.rewards(configFile));
    }
}

package dev.stemcraft.minigame.horserace;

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


public final class HorseRaceMiniGame extends BaseMiniGame {
    public static final String NAMESPACE = "horserace";
    public static final String TITLE = "Horse Racing";
    public static final String INSTRUCTIONS = "Ride through checkpoints in order and jump obstacles. First to finish all laps wins.";
    MiniGame game;
    HorseRaceArenaHandler handler;
    private ConfigFile configFile;
    private HorseRaceConfig config;

    public HorseRaceMiniGame(STEMCraftAPI api) {
        super(api);
    }

    @Override
    public void onLoad() {
        handler = new HorseRaceArenaHandler(api, this);
        game = createMiniGame(NAMESPACE, handler);
        game.registerArenaPlaceholder("objective", (a, _, _) -> handler.objective(a));
        game.registerArenaPlaceholder("winner", (a, _, _) -> a == null ? "-" : a.get("winner", String.class, "-"));
        game.registerPlayerPlaceholder("progress", (_, _, p) -> p == null ? "-" : handler.progress(p.arena(), p.getPlayer()));
        game.registerArenaPlaceholder("laps", (a, _, _) -> a == null ? "-" : Integer.toString(settings(a).laps));
        configFile = MiniGameConfigSupport.loadFile(api, NAMESPACE, true);
        if (configFile == null) throw new IllegalStateException("Cannot load " + NAMESPACE + ".yml");
        applySettings();
        handler.registerListeners();
        new HorseRaceCommand(api, this).register();
        config = new HorseRaceConfig(api, this, configFile);
        config.loadArenas();
        watchConfigWhenSafe(configFile, game, this::reloadFromConfig);
    }

    private void applySettings() {
        configureRewards(game, configFile);
        MiniGameHudConfigSupport.applyTimedRound(game, configFile, TITLE, List.of(
                ":location: <white>{player:progress}</white>",
                ":info_blue: <white>Laps</white> <aqua>{arena:laps}</aqua>"));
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

    HorseRaceArenaSettings settings(MiniGameArena arena) {
        return arena.getOrCreate("horseraceSettings", HorseRaceArenaSettings.class, HorseRaceArenaSettings::new);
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
            Setting.integer("laps", "Laps to win", "Game rules", 1, 100)), MinigameEditorDefinition.rewards(configFile));
    }
}

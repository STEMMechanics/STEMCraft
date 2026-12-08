package dev.stemcraft.minigame.mobshooter;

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


public final class MobShooterMiniGame extends BaseMiniGame {
    public static final String NAMESPACE = "mobshooter";
    public static final String TITLE = "Mob Shooter";
    public static final String INSTRUCTIONS = "Shoot moving mobs with your bow. Chickens score 3, rabbits 2, pigs 1. Highest score wins.";
    MiniGame game;
    MobShooterArenaHandler handler;
    private ConfigFile configFile;
    private MobShooterConfig config;

    public MobShooterMiniGame(STEMCraftAPI api) {
        super(api);
    }

    @Override
    public void onLoad() {
        handler = new MobShooterArenaHandler(api, this);
        game = createMiniGame(NAMESPACE, handler);
        game.registerArenaPlaceholder("objective", (a, _, _) -> handler.objective(a));
        game.registerArenaPlaceholder("winner", (a, _, _) -> a == null ? "-" : a.get("winner", String.class, "-"));
        game.registerPlayerPlaceholder("progress", (_, _, p) -> p == null ? "-" : handler.progress(p.arena(), p.getPlayer()));
        configFile = MiniGameConfigSupport.loadFile(api, NAMESPACE, true);
        if (configFile == null) throw new IllegalStateException("Cannot load " + NAMESPACE + ".yml");
        applySettings();
        handler.registerListeners();
        new MobShooterCommand(api, this).register();
        config = new MobShooterConfig(api, this, configFile);
        config.loadArenas();
        watchConfigWhenSafe(configFile, game, this::reloadFromConfig);
    }

    private void applySettings() {
        configureRewards(game, configFile);
        MiniGameHudConfigSupport.applyTimedRound(game, configFile, TITLE, List.of(
                ":info_green: <white>Score</white> <green>{player:score}</green>",
                ":steve: <white>Players</white> <aqua>{arena:players}</aqua>"));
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

    MobShooterArenaSettings settings(MiniGameArena arena) {
        return arena.getOrCreate("mobshooterSettings", MobShooterArenaSettings.class, MobShooterArenaSettings::new);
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
            Setting.integer("target-count", "Number of targets", "Game rules", 1, 64, 12)), MinigameEditorDefinition.rewards(configFile));
    }
}

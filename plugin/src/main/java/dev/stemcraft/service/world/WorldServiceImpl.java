/*
 * STEMCraft - Minecraft Plugin
 * Copyright (C) 2026 James Collins
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 *
 * @author STEMMechanics
 * @link https://github.com/STEMMechanics/STEMCraft
 */

package dev.stemcraft.service.world;

import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigSection;
import dev.stemcraft.api.service.world.WorldBaseSetting;
import dev.stemcraft.api.service.world.WorldChangeSession;
import dev.stemcraft.api.service.world.WorldGeneration;
import dev.stemcraft.api.service.world.WorldService;
import dev.stemcraft.api.util.PlayerUtil;
import dev.stemcraft.api.event.world.WorldDeleteEvent;
import dev.stemcraft.api.util.WorldUtil;
import dev.stemcraft.service.BaseService;
import dev.stemcraft.service.world.recorder.WorldChangeRecorder;
import dev.stemcraft.service.world.journal.WorldJournal;
import dev.stemcraft.service.world.trim.ChunkEditTracker;
import dev.stemcraft.service.world.trim.WorldTrimCommand;
import dev.stemcraft.service.world.setting.*;
import lombok.Setter;
import org.bukkit.*;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.event.EventPriority;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Implementation of the WorldService for managing worlds.
 */
public class WorldServiceImpl extends BaseService implements WorldService {
    private static final String DEFAULT_WORLD_OPERATION_ERROR = "unknown error";
    private static final Path PAPER_DIMENSIONS_DIRECTORY = Path.of("dimensions", "minecraft");
    private static final Set<String> RESERVED_PAPER_DIMENSION_NAMES = Set.of("overworld", "the_nether", "the_end");
    private final Map<String, WorldSettingData> settings = new ConcurrentHashMap<>();
    private final Map<String, String> lastWorldOperationErrors = new ConcurrentHashMap<>();
    private WorldCommand worldCommand;
    @Override public java.util.Optional<dev.stemcraft.api.service.world.portal.WorldPortalService> portals() {
        dev.stemcraft.feature.CustomPortals feature = plugin.feature(dev.stemcraft.feature.CustomPortals.class);
        return feature == null ? java.util.Optional.empty() : java.util.Optional.ofNullable(feature.survivalPortals());
    }

    private WorldGenerationImpl worldGeneration;
    private WorldChangeRecorder worldChangeRecorder;
    private ChunkEditTracker chunkEditTracker;
    private WorldTrimCommand worldTrim;
    private WorldJournal worldJournal;
    private boolean startupLoadComplete = false;

    /**
     * Data holder for world setting and its command mode.
     */
    private record WorldSettingData(WorldBaseSetting setting, SettingCommandMode mode) {}
    private record ConfiguredGeneratorSpec(String key, String options) {}
    private record TransitionCommands(@NotNull List<String> commands) {}
    private enum WorldStorageKind { ROOT, INTEGRATED_DIMENSION }
    private record ResolvedWorldPath(@NotNull Path path, @NotNull WorldStorageKind kind, @Nullable String baseWorldName) {}

    @Setter
    private World defaultWorld;

    /**
     * Creates a new WorldServiceImpl instance.
     *
     * @param plugin The STEMCraft plugin instance.
     * @param api The STEMCraft API instance.
     */
    public WorldServiceImpl(STEMCraft plugin, STEMCraftAPI api) {
        super(plugin, api, "worlds");
    }

    /**
     * Called when the service is enabled.
     */
    public void onEnable() {
        worldCommand = new WorldCommand(api, this);
        worldGeneration = new WorldGenerationImpl(api);
        worldChangeRecorder = new WorldChangeRecorder(api, this);
        chunkEditTracker = new ChunkEditTracker(api);
        worldTrim = new WorldTrimCommand(api,this,chunkEditTracker,plugin.getServer().getWorldContainer().toPath(),
            plugin.getDataFolder().toPath(),plugin.getLogger());
        try {
            chunkEditTracker.start();
        } catch (IllegalStateException exception) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE,"World trim tracking could not start.",exception);
        }

        defaultWorld = firstLoadedWorld();

        worldJournal = new WorldJournal(api);
        worldJournal.start();
        worldCommand.onEnable();
        worldGeneration.onEnable();

        api.tabComplete().register("world-any", (player, args, currentArgument) -> listWorlds());

        api.tabComplete().register("world-offline", (player, args, currentArgument) -> {
            List<String> suggestions = new ArrayList<>();
            for (String worldName : listWorlds()) {
                if (isWorldLoaded(worldName)) continue; // only offline
                suggestions.add(worldName);
            }

            return suggestions;
        });

        api.events().register(PlayerPortalEvent.class, event -> {
            Location to = handlePortalRouting(event);
            if(to != null) {
                event.setTo(to);
            }
        }, EventPriority.HIGHEST, true);

        api.events().register(EntityPortalEvent.class, event -> {
            Location to = handlePortalRouting(event);
            if (to != null) {
                event.setTo(to);
            }
        }, EventPriority.HIGHEST, true);

        api.events().register(WorldLoadEvent.class, event -> {
            if (isTemporaryWorld(event.getWorld().getName())) return;
            if (defaultWorld == null) {
                defaultWorld = event.getWorld();
            }
            ConfigSection worldConfig = getConfigSection(event.getWorld());
            seedDefaultDimensionLinks(event.getWorld().getName(), worldConfig);
            getConfigSection().set(event.getWorld().getName() + ".load", true);
            loadWorldSettings(event.getWorld());
        }, EventPriority.MONITOR, false);

        api.events().register(WorldUnloadEvent.class, event -> {
            if (isTemporaryWorld(event.getWorld().getName())) return;
            getConfigSection().set(event.getWorld().getName() + ".load", null);
            unloadWorldSettings(event.getWorld());
        }, EventPriority.MONITOR, false);

        api.events().register(WorldDeleteEvent.class, event -> {
            if (isTemporaryWorld(event.getWorldName())) return;
            getConfigSection().set(event.getWorldName() + ".load", null);
            deleteWorldSettings(event.getWorldName());
            purgeWorldScopedData(event.getWorldName());
        }, EventPriority.MONITOR, false);

        api.events().register(PlayerJoinEvent.class, event ->
            executeWorldTransitionCommands(event.getPlayer(), event.getPlayer().getWorld(), TransitionCommandPhase.JOIN)
        );

        api.events().register(PlayerChangedWorldEvent.class, event -> {
            executeWorldTransitionCommands(event.getPlayer(), event.getFrom(), TransitionCommandPhase.LEAVE);
            executeWorldTransitionCommands(event.getPlayer(), event.getPlayer().getWorld(), TransitionCommandPhase.JOIN);
        });

        api.events().register(PlayerQuitEvent.class, event ->
            executeWorldTransitionCommands(event.getPlayer(), event.getPlayer().getWorld(), TransitionCommandPhase.LEAVE)
        );

        registerSettingHandler(worldChangeRecorder, SettingCommandMode.SUBCOMMAND);
        registerSettingHandler(new WorldDenySpawnSetting(), SettingCommandMode.FLAG);
        registerSettingHandler(new WorldForceSpawnSetting(), SettingCommandMode.FLAG);
        registerSettingHandler(new WorldGameModeSetting(), SettingCommandMode.SUBCOMMAND);
        registerSettingHandler(new WorldNetherSetting(), SettingCommandMode.SUBCOMMAND);
        registerSettingHandler(new WorldNoDamageSetting(), SettingCommandMode.FLAG);
        registerSettingHandler(new WorldNoHungerSetting(), SettingCommandMode.FLAG);
        registerNaturalFlagSettings();
        registerSettingHandler(new WorldEndSetting(), SettingCommandMode.SUBCOMMAND);
        registerSettingHandler(new WorldRandomSpawnSetting(), SettingCommandMode.SUBCOMMAND);
        registerSettingHandler(new WorldTickSpeedSetting(), SettingCommandMode.SUBCOMMAND);
        registerSettingHandler(new WorldTimeSetting(), SettingCommandMode.SUBCOMMAND);
        registerSettingHandler(new WorldWeatherSetting(), SettingCommandMode.SUBCOMMAND);
    }

    private void registerNaturalFlagSettings() {
        registerSettingHandler(
            WorldStateFlagSetting.blockIgnite("lava-fire", event -> event.getCause() == BlockIgniteEvent.IgniteCause.LAVA),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.lightning("lightning", event -> true),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.blockFromTo("water-flow", event -> event.getBlock().getType() == Material.WATER),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.blockFromTo("lava-flow", event -> event.getBlock().getType() == Material.LAVA),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.blockForm("snow-fall", WorldStateFlagSetting.formsMaterial(Material.SNOW)),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.blockFade("snow-melt", WorldStateFlagSetting.fadesMaterial(Material.SNOW)),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.blockForm("ice-form", WorldStateFlagSetting.formsMaterial(Material.ICE)),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.blockFade("ice-melt", WorldStateFlagSetting.fadesMaterial(Material.ICE)),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.blockFade("frosted-ice-melt", WorldStateFlagSetting.fadesMaterial(Material.FROSTED_ICE)),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.combined(
                "mushroom-growth",
                WorldStateFlagSetting.blockSpread("mushroom-growth", WorldStateFlagSetting.spreadsMushroom()),
                new WorldStateFlagSetting("mushroom-growth", WorldStateFlagSetting.structureGrow(WorldStateFlagSetting.growsHugeMushroom()))
            ),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.leavesDecay("leaf-decay"),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.blockSpread("grass-growth", WorldStateFlagSetting.spreadsMaterial(Material.GRASS_BLOCK)),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.blockSpread("mycelium-spread", WorldStateFlagSetting.spreadsMaterial(Material.MYCELIUM)),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.combined(
                "vine-growth",
                WorldStateFlagSetting.blockGrow("vine-growth", WorldStateFlagSetting.growsVineLike()),
                WorldStateFlagSetting.blockSpread("vine-growth", WorldStateFlagSetting.spreadsVineLike())
            ),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.blockGrow("rock-growth", WorldStateFlagSetting.growsRockLike()),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.sculkBloom("sculk-growth"),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.blockGrow("crop-growth", WorldStateFlagSetting.growsCropLike()),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.blockFade("soil-dry", WorldStateFlagSetting.fadesMaterial(Material.FARMLAND)),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.blockFade("coral-fade", WorldStateFlagSetting.fadesLiveCoral()),
            SettingCommandMode.FLAG
        );
        registerSettingHandler(
            WorldStateFlagSetting.blockForm("copper-fade", WorldStateFlagSetting.copperWeathering()),
            SettingCommandMode.FLAG
        );
    }

    public void completeStartupLoad() {
        if (startupLoadComplete) {
            return;
        }
        startupLoadComplete = true;

        loadWorlds();
        api.tasks().runLater(1L, this::retryExternalGeneratorWorldLoads);
    }

    /**
     * Called when the service is disabled.
     */
    @Override
    public void onDisable() {
        settings.forEach((key, value) -> value.setting().onDisable());

        settings.clear();

        if (chunkEditTracker != null) {
            try {
                chunkEditTracker.stop();
            } catch (IllegalStateException exception) {
                plugin.getLogger().log(java.util.logging.Level.SEVERE,"Could not persist final world trim tracking records.",exception);
            }
        }
        if (worldJournal != null) worldJournal.stop();
        if(worldChangeRecorder != null) worldChangeRecorder.onDisable();
        if(worldGeneration != null) worldGeneration.onDisable();
        if(worldCommand != null) worldCommand.onDisable();
    }

    @Override
    public void onSave() {
        if (worldJournal != null) worldJournal.flush();
        if (worldChangeRecorder != null) worldChangeRecorder.onSave();
        if (chunkEditTracker != null) {
            try {
                chunkEditTracker.flush();
            } catch (IllegalStateException exception) {
                plugin.getLogger().log(java.util.logging.Level.WARNING,"Could not flush world trim tracking records.",exception);
            }
        }
    }

    void handleJournal(dev.stemcraft.api.command.CommandContext context) {
        worldJournal.execute(context);
    }

    void handleTrim(dev.stemcraft.api.command.CommandContext context) {
        worldTrim.execute(context);
    }

    /**
     * Get the world command instance.
     *
     * @return The WorldCommand instance.
     */
    public WorldCommand getCommand() {
        return worldCommand;
    }

    @Override
    public @NotNull World getDefaultWorld() {
        if (defaultWorld != null) {
            return defaultWorld;
        }

        World firstWorld = firstLoadedWorld();
        if (firstWorld != null) {
            defaultWorld = firstWorld;
            return firstWorld;
        }

        throw new IllegalStateException("No worlds are loaded yet.");
    }

    /**
     * Evict all players from the given world, teleporting them to the default world.
     *
     * @param world The world to evict players from.
     */
    @Override
    public void evictAllPlayers(@NotNull World world) {
        World firstWorld = firstLoadedWorld();
        if (firstWorld == null) {
            throw new IllegalStateException("Cannot evict players because no fallback world is loaded");
        }

        if (world.equals(firstWorld)) {
            throw new IllegalStateException("Cannot evict players from the main world");
        }

        world.getPlayers().forEach(player -> {
            api.messages().info(player, "WORLD_EVICTED", "world", world.getName());
            PlayerUtil.teleport(player, getDefaultWorld().getSpawnLocation());
        });
    }

    /**
     * Is the given world currently loaded?
     *
     * @param name The name of the world.
     * @return true if loaded, false otherwise.
     */
    @Override public boolean isWorldLoaded(@NotNull String name) {
        return Bukkit.getWorld(name) != null;
    }

    /**
     * Does the given world exist on disk or in config?
     *
     * @param name The name of the world.
     * @return true if exists, false otherwise.
     */
    @Override public boolean worldExists(@NotNull String name)   {
        return listWorlds().contains(name);
    }

    /**
     * Load the given world by name.
     *
     * @param name The name of the world.
     * @return The loaded World instance.
     */
    @Override public @Nullable World loadWorld(@NotNull String name) {
        if (isTemporaryWorld(name)) return null;
        clearLastWorldOperationError(name);

        try {
            return ensure(name, resolveStoredGenerator(name));
        } catch (RuntimeException exception) {
            rememberWorldOperationError(name, describeWorldOperationFailure(exception, true));
            plugin.getLogger().warning("Failed to load world '" + name + "': " + getLastWorldOperationErrorOrDefault(name));
            return null;
        }
    }

    /**
     * Unload the given world by name.
     *
     * @param name The name of the world.
     * @param save Whether to save the world before unloading.
     * @return true if unloaded, false otherwise.
     */
    @Override public boolean unloadWorld(@NotNull String name, boolean save) {
        World w = Bukkit.getWorld(name);
        if (w == null) return false;

        boolean result = Bukkit.unloadWorld(w, save);
        if (result) {
            getConfigSection().set(name + ".load", false);
            saveConfig();
        }

        return result;
    }

    /**
     * Create a new world with the given name and generator.
     *
     * @param name The name of the world.
     * @param generatorName The name of the custom generator to use (or null for default).
     * @param generatorOptions The options for the custom generator (or null for default).
     * @return The created World instance.
     */
    @Override public @Nullable World createWorld(@NotNull String name, @NotNull String generatorName, @NotNull String generatorOptions) {
        return createWorld(name, generatorName, generatorOptions, null);
    }

    @Override public @Nullable World createWorld(@NotNull String name,
                                                 @NotNull String generatorName,
                                                 @NotNull String generatorOptions,
                                                 @Nullable Long seed) {
        clearLastWorldOperationError(name);

        String resolvedGeneratorName = generatorName.trim().isEmpty() ? "normal" : generatorName.trim();
        String resolvedGeneratorOptions = generatorOptions.trim();
        try {
            if (Bukkit.getWorld(name) != null) throw new IllegalArgumentException("World is already loaded: " + name);
            World world = ensure(
                name,
                resolveConfiguredGenerator(name, new ConfiguredGeneratorSpec(resolvedGeneratorName, resolvedGeneratorOptions)),
                seed
            );
            if (world != null) {
                ConfigSection config = getConfigSection(name);
                config.set("generator.key", resolvedGeneratorName);
                if (resolvedGeneratorOptions.isBlank()) {
                    config.set("generator.options", null);
                } else {
                    config.set("generator.options", resolvedGeneratorOptions);
                }
                storeGeneratorMetadata(config, resolvedGeneratorName, world);
                seedDefaultDimensionLinks(name, config);
                config.save();
            }
            return world;
        } catch (RuntimeException exception) {
            rememberWorldOperationError(name, describeWorldOperationFailure(exception, false));
            plugin.getLogger().warning("Failed to create world '" + name + "': " + getLastWorldOperationErrorOrDefault(name));
            return null;
        }
    }

    void setStoredGenerator(@NotNull String worldName,
                            @NotNull String generatorName,
                            @NotNull String generatorOptions) {
        String resolvedGeneratorName = generatorName.trim().isEmpty() ? "normal" : generatorName.trim();
        String resolvedGeneratorOptions = generatorOptions.trim();

        resolveConfiguredGenerator(worldName, new ConfiguredGeneratorSpec(resolvedGeneratorName, resolvedGeneratorOptions));

        ConfigSection config = getConfigSection(worldName);
        config.set("generator.key", resolvedGeneratorName);
        if (resolvedGeneratorOptions.isBlank()) {
            config.set("generator.options", null);
        } else {
            config.set("generator.options", resolvedGeneratorOptions);
        }
        storeGeneratorMetadata(config, resolvedGeneratorName, Bukkit.getWorld(worldName));
        config.save();
    }

    /**
     * Check if a setting with the given key is registered.
     *
     * @param key The key of the setting.
     * @return True if the setting is registered, false otherwise.
     */
    @Override
    public boolean isSettingRegistered(@NotNull String key) {
        return settings.containsKey(key);
    }

    /**
     * Check if a setting exists for a specific world.
     *
     * @param world The world to check.
     * @param key The key of the setting.
     * @return True if the setting exists, false otherwise.
     */
    @Override
    public boolean settingExists(@NotNull World world, @NotNull String key) {
        WorldBaseSetting setting = getSettingHandler(key);
        if(setting != null) {
            String value = setting.get(world, getConfigSection(world));
            return !value.equals("unset");
        }
        return false;
    }

    /**
     * Get the value of a setting for a specific world.
     *
     * @param world The world to get the setting for.
     * @param key The key of the setting.
     * @return The value of the setting, or null if not found.
     */
    @Override
    public @Nullable String getSetting(@NotNull World world, @NotNull String key) {
        WorldBaseSetting setting = getSettingHandler(key);
        if(setting != null) {
            return setting.get(world, getConfigSection(world));
        }
        return null;
    }

    /**
     * Set the value of a setting for a specific world.
     *
     * @param world The world to set the setting for.
     * @param key The key of the setting.
     * @param value The value to set.
     * @throws IllegalArgumentException if the key or value is invalid.
     */
    @Override
    public void setSetting(@NotNull World world, @NotNull String key, @NotNull String value) {
        WorldBaseSetting setting = getSettingHandler(key);
        if(setting != null) {
            setting.set(world, getConfigSection(world), value);
        } else {
            throw new IllegalArgumentException("No setting registered with key '" + key + "'.");
        }
    }

    /**
     * Register a world base setting.
     *
     * @param setting The WorldBaseSetting to register.
     * @param commandMode The command mode for the setting.
     */
    @Override
    public void registerSettingHandler(@NotNull WorldBaseSetting setting, @NotNull SettingCommandMode commandMode) {
        String key = setting.key();

        if(settings.containsKey(key)) {
            throw new IllegalArgumentException("A world setting with the key '" + key + "' is already registered.");
        }

        setting.onEnable(api, this);
        settings.put(key, new WorldSettingData(setting, commandMode));

        setting.tabCompletions().forEach(completions -> {
            String[] out;
            if(commandMode == SettingCommandMode.FLAG) {
                out = new String[completions.length + 3];
                out[0] = "flags";
                out[1] = "{world-command-loaded}";
                out[2] = setting.key();
                System.arraycopy(completions, 0, out, 3, completions.length);
            } else {
                out = new String[completions.length + 2];
                out[0] = setting.key();
                out[1] = "{world-command-loaded}";
                System.arraycopy(completions, 0, out, 2, completions.length);
            }
            worldCommand.getCommand().addTabCompletion(out);
        });

        Bukkit.getWorlds().forEach(world -> {
            if (isTemporaryWorld(world.getName())) return;
            ConfigSection config = getConfigSection(world);
            setting.onWorldLoad(world, config);
        });
    }

    /**
     * Get a list of all registered setting handler keys.
     *
     * @return A list of setting handler keys.
     */
    public List<String> getSettingHandlerKeys(SettingCommandMode commandMode) {
        List<String> keys = new ArrayList<>();
        settings.forEach((key, value) -> {
            if(commandMode == null || value.mode() == commandMode) {
                keys.add(key);
            }
        });

        return keys;
    }

    /**
     * Get the setting handler for a specific key.
     *
     * @param key The key of the setting.
     * @param commandMode Filter by command mode or null for any.
     * @return The WorldBaseSetting handler, or null if not found.
     */
    public WorldBaseSetting getSettingHandler(String key, SettingCommandMode commandMode) {
        if(key == null) {
            return null;
        }

        WorldSettingData data = settings.get(key);
        if(data != null && (commandMode == null || data.mode() == commandMode)) {
            return data.setting();
        }

        return null;
    }

    public WorldBaseSetting getSettingHandler(String key) {
        return getSettingHandler(key, null);
    }

    /**
     * Get the config section for specific world.
     *
     * @param worldName The name of the world.
     * @return The ConfigSection for the world.
     */
    @Override
    public @NotNull ConfigSection getConfigSection(@NotNull String worldName) {
        return getConfigSection().getSection(worldName);
    }

    /** {@inheritDoc} */
    @Override
    public @NotNull ConfigSection getConfigSection(@NotNull World world) {
        return getConfigSection(world.getName());
    }

    @Override
    public @NotNull List<String> getWorldTransitionCommands(@NotNull String worldName, @NotNull TransitionCommandPhase phase) {
        return readTransitionCommands(worldName, phase).commands();
    }

    @Override
    public void setWorldTransitionCommands(@NotNull String worldName, @NotNull TransitionCommandPhase phase, @NotNull List<String> commands) {
        List<String> normalizedCommands = normalizeTransitionCommands(commands);
        writeTransitionCommands(worldName, phase, new TransitionCommands(normalizedCommands));
    }

    @Nullable ConfigSection getExistingConfigSection(@NotNull String worldName) {
        if (!getConfigSection().isSection(worldName)) {
            return null;
        }
        return getConfigSection().getSection(worldName, false);
    }

    private @NotNull TransitionCommands readTransitionCommands(@NotNull String worldName, @NotNull TransitionCommandPhase phase) {
        return readTransitionCommands(getExistingConfigSection(worldName), phase);
    }

    private @NotNull TransitionCommands readTransitionCommands(@Nullable ConfigSection worldConfig, @NotNull TransitionCommandPhase phase) {
        if (worldConfig == null) {
            return new TransitionCommands(List.of());
        }

        String path = phase.configPath();
        if (worldConfig.isSection(path)) {
            ConfigSection section = worldConfig.getSection(path, false);
            if (section == null) {
                return new TransitionCommands(List.of());
            }

            List<String> commands = new ArrayList<>();
            boolean legacyAsPlayer = section.getBoolean("as-player", true);

            String singleCommand = section.getString("command", "").trim();
            if (!singleCommand.isBlank()) {
                commands.add(applyLegacySenderPrefix(singleCommand, legacyAsPlayer));
            }

            for (String configuredCommand : section.getStringList("commands")) {
                if (configuredCommand == null) {
                    continue;
                }
                String normalized = configuredCommand.trim();
                if (!normalized.isBlank()) {
                    commands.add(applyLegacySenderPrefix(normalized, legacyAsPlayer));
                }
            }

            return new TransitionCommands(List.copyOf(commands));
        }

        Object raw = worldConfig.get(path);
        if (raw instanceof String singleCommand) {
            String normalized = singleCommand.trim();
            if (!normalized.isBlank()) {
                return new TransitionCommands(List.of(normalized));
            }
        }

        return new TransitionCommands(normalizeTransitionCommands(worldConfig.getStringList(path)));
    }

    private void writeTransitionCommands(
        @NotNull String worldName,
        @NotNull TransitionCommandPhase phase,
        @NotNull TransitionCommands transitionCommands
    ) {
        ConfigSection worldConfig = getConfigSection(worldName);
        ConfigSection section = worldConfig.createSection(phase.configPath(), true);
        section.set("command", null);
        section.set("commands", new ArrayList<>(transitionCommands.commands()));
        saveConfig();
    }

    private @NotNull List<String> normalizeTransitionCommands(@NotNull List<String> commands) {
        List<String> normalized = new ArrayList<>();
        for (String configuredCommand : commands) {
            if (configuredCommand == null) {
                continue;
            }
            String trimmed = configuredCommand.trim();
            if (!trimmed.isBlank()) {
                normalized.add(trimmed);
            }
        }
        return List.copyOf(normalized);
    }

    private @NotNull String applyLegacySenderPrefix(@NotNull String command, boolean asPlayer) {
        if (hasExplicitSenderPrefix(command)) {
            return command;
        }
        return asPlayer ? command : "server:" + command;
    }

    private boolean hasExplicitSenderPrefix(@NotNull String command) {
        String lowered = command.toLowerCase(Locale.ROOT);
        return lowered.startsWith("player:") || lowered.startsWith("server:");
    }

    private @Nullable ChunkGenerator resolveStoredGenerator(@NotNull String worldName) {
        ConfigSection config = getExistingConfigSection(worldName);
        ConfiguredGeneratorSpec spec = readConfiguredGenerator(config);
        if (spec != null && config != null) {
            int version = config.getInt("generator.version", 0);
            if (version > 0 || worldGeneration.definition(spec.key()).isPresent()) {
                // Versionless references to these generators mean v1, never the latest algorithm.
                return worldGeneration.get(spec.key(), spec.options(), version == 0 ? 1 : version);
            }
        }
        return resolveConfiguredGenerator(worldName, spec);
    }

    private void storeGeneratorMetadata(ConfigSection config, String key, @Nullable World world) {
        var definition = worldGeneration.definition(key);
        if (definition.isPresent()) {
            config.set("generator.key", definition.get().key().toString());
            config.set("generator.version", definition.get().version());
            if (world != null) config.set("generator.seed", world.getSeed());
        } else {
            config.set("generator.version", null);
            config.set("generator.seed", null);
        }
    }

    private @Nullable ConfiguredGeneratorSpec readConfiguredGenerator(@Nullable ConfigSection config) {
        if (config == null) {
            return null;
        }

        Object shorthand = config.get("generator");
        if (shorthand instanceof String value) {
            String generatorKey = value.trim();
            if (!generatorKey.isEmpty()) {
                return new ConfiguredGeneratorSpec(generatorKey, "");
            }
        }

        ConfigSection generatorSection = config.getSection("generator", false);
        if (generatorSection == null) {
            return null;
        }

        Object rawKey = generatorSection.get("key");
        String generatorKey = rawKey instanceof String value ? value.trim() : "";
        if (generatorKey.isEmpty()) {
            return null;
        }

        Object rawOptions = generatorSection.get("options");
        String generatorOptions = rawOptions instanceof String value ? value.trim() : "";
        return new ConfiguredGeneratorSpec(generatorKey, generatorOptions);
    }

    private @Nullable ChunkGenerator resolveConfiguredGenerator(
        @NotNull String worldName,
        @Nullable ConfiguredGeneratorSpec generator
    ) {
        if (generator == null) {
            return null;
        }

        if (worldGeneration.isRegistered(generator.key())) {
            return worldGeneration.get(generator.key(), generator.options());
        }

        return worldGeneration.resolveExternal(worldName, generator.key(), generator.options())
            .orElseThrow(() -> new IllegalArgumentException(
                "Unknown or unavailable Bukkit generator: " + formatExternalGeneratorSpec(generator.key(), generator.options())
            ));
    }

    private @NotNull String formatExternalGeneratorSpec(@NotNull String generatorKey, @NotNull String generatorOptions) {
        String key = generatorKey.trim();
        String options = generatorOptions.trim();
        return options.isEmpty() || key.contains(":") ? key : key + ":" + options;
    }
  
    /**
     * Load settings for the world.
     *
     * @param world The world to load settings for.
     */
    private void loadWorldSettings(World world) {
        if (isTemporaryWorld(world.getName())) return;
        ConfigSection config = getConfigSection(world);
        migrateLegacyNestedSettingConfig(config);

        settings.forEach((key, value) -> value.setting().onWorldLoad(world, config));
    }

    /**
     * Migrates legacy nested setting paths created by older command dispatch logic
     * that passed per-setting subsections instead of the world root config section.
     *
     * @param config Root config section for a world.
     */
    private void migrateLegacyNestedSettingConfig(@NotNull ConfigSection config) {
        boolean changed = false;

        changed |= migrateLegacyNestedString(config, "deny-spawn");
        changed |= migrateLegacyNestedBoolean(config, "no-damage");
        changed |= migrateLegacyNestedBoolean(config, "no-hunger");
        changed |= migrateLegacyNestedString(config, "gamemode");
        changed |= migrateLegacyNestedString(config, "tickspeed");

        if (!config.contains("time.set") && config.contains("time.time.set")) {
            config.set("time.set", config.getLong("time.time.set", -1L));
            changed = true;
        }
        if (!config.contains("time.always") && config.contains("time.time.always")) {
            config.set("time.always", config.getBoolean("time.time.always", false));
            changed = true;
        }
        if (config.contains("time.time")) {
            config.set("time.time", null);
            changed = true;
        }

        if (!config.contains("weather.state") && config.contains("weather.weather.state")) {
            config.set("weather.state", config.getString("weather.weather.state", "unset"));
            changed = true;
        }
        if (!config.contains("weather.always") && config.contains("weather.weather.always")) {
            config.set("weather.always", config.getBoolean("weather.weather.always", false));
            changed = true;
        }
        if (config.contains("weather.weather")) {
            config.set("weather.weather", null);
            changed = true;
        }

        if (changed) {
            config.save();
        }
    }

    private boolean migrateLegacyNestedString(@NotNull ConfigSection config, @NotNull String key) {
        String legacyPath = key + "." + key;
        if (!config.contains(key) && config.contains(legacyPath)) {
            config.set(key, config.getString(legacyPath, ""));
            config.set(legacyPath, null);
            return true;
        }
        return false;
    }

    private boolean migrateLegacyNestedBoolean(@NotNull ConfigSection config, @NotNull String key) {
        String legacyPath = key + "." + key;
        if (!config.contains(key) && config.contains(legacyPath)) {
            config.set(key, config.getBoolean(legacyPath, false));
            config.set(legacyPath, null);
            return true;
        }
        return false;
    }

    /**
     * Unload settings for the world.
     *
     * @param world The world to unload settings for.
     */
    private void unloadWorldSettings(World world) {
        if (isTemporaryWorld(world.getName())) return;
        ConfigSection config = getConfigSection(world);

        settings.forEach((key, value) -> value.setting().onWorldUnload(world, config));
    }

    /**
     * Delete settings for the world.
     *
     * @param worldName The name of the world to delete settings for.
     */
    private void deleteWorldSettings(String worldName) {
        ConfigSection config = getConfigSection().getSection(worldName);

        settings.forEach((key, value) -> value.setting().onWorldDeleted(worldName, config));
    }

    private void purgeWorldScopedData(@NotNull String worldName) {
        if (worldName.isBlank()) {
            return;
        }

        purgeWorldRows("random_first_spawn_seen", worldName);
        purgeWorldRows("random_first_spawn_spawns", worldName);
        purgeWorldRows("player_world_last_locations", worldName);
        purgeWorldRows("world_changes_blocks", worldName);
        purgeWorldRows("world_changes_entities", worldName);
    }

    private void purgeWorldRows(@NotNull String table, @NotNull String worldName) {
        if (!tableExists(table)) {
            return;
        }

        api.database().update(
            "DELETE FROM " + table + " WHERE lower(world) = lower(?)",
            ps -> ps.setString(1, worldName)
        );
    }

    private boolean tableExists(@NotNull String table) {
        Integer exists = api.database().querySingleMapped(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1",
            ps -> ps.setString(1, table),
            rs -> rs.getInt(1)
        );
        return exists != null && exists == 1;
    }

    /**
     * Handle portal routing for multi-world setups.
     *
     * @param event The PlayerPortalEvent to handle.
     * @return The target Location, or null if no special routing is needed.
     */
    private @Nullable Location handlePortalRouting(@NotNull PlayerPortalEvent event) {
        return handlePortalRouting(event.getFrom(), portalTypeFrom(event.getCause()));
    }

    private void executeWorldTransitionCommands(
        @NotNull org.bukkit.entity.Player player,
        @Nullable World world,
        @NotNull TransitionCommandPhase phase
    ) {
        if (world == null || isTemporaryWorld(world.getName())) {
            return;
        }

        TransitionCommands transitionCommands = readTransitionCommands(world.getName(), phase);
        if (transitionCommands.commands().isEmpty()) {
            return;
        }

        ConsoleCommandSender console = Bukkit.getConsoleSender();
        for (String command : transitionCommands.commands()) {
            String trimmed = command.trim();
            if (trimmed.isBlank()) {
                continue;
            }

            String lowered = trimmed.toLowerCase(Locale.ROOT);
            if (lowered.startsWith("server:")) {
                Bukkit.dispatchCommand(console, trimmed.substring("server:".length()).trim());
                continue;
            }

            String playerCommand = lowered.startsWith("player:")
                ? trimmed.substring("player:".length()).trim()
                : trimmed;
            if (!playerCommand.isBlank()) {
                Bukkit.dispatchCommand(player, playerCommand);
            }
        }
    }

    private @Nullable Location handlePortalRouting(@NotNull EntityPortalEvent event) {
        return handlePortalRouting(event.getFrom(), event.getPortalType());
    }

    private @Nullable Location handlePortalRouting(@Nullable Location from, @Nullable PortalType portalType) {
        if (from == null || (portalType != PortalType.NETHER && portalType != PortalType.ENDER)) {
            return null;
        }

        World fromWorld = from.getWorld();
        if (fromWorld == null) {
            return null;
        }

        String base = WorldUtil.baseName(fromWorld.getName());
        if (base == null || base.isEmpty()) {
            return null;
        }

        String targetName;
        if (portalType == PortalType.NETHER) {
            if (fromWorld.getEnvironment() == World.Environment.NORMAL) {
                targetName = resolveLinkedDimension(base, "nether-world", base + "_nether");
            } else if (fromWorld.getEnvironment() == World.Environment.NETHER) {
                targetName = resolveOverworldForDimension(fromWorld.getName(), "nether-world", "_nether", base);
            } else {
                return null;
            }
        } else {
            if (fromWorld.getEnvironment() == World.Environment.NORMAL) {
                targetName = resolveLinkedDimension(base, "end-world", base + "_the_end");
            } else if (fromWorld.getEnvironment() == World.Environment.THE_END) {
                targetName = resolveOverworldForDimension(fromWorld.getName(), "end-world", "_the_end", base);
            } else {
                return null;
            }
        }

        World targetWorld = Bukkit.getWorld(targetName);
        if (targetWorld == null) {
            targetWorld = loadWorld(targetName);
        }
        if (targetWorld == null) {
            return null;
        }

        Location to = from.clone();
        to.setWorld(targetWorld);

        if (portalType == PortalType.NETHER) {
            if (fromWorld.getEnvironment() == World.Environment.NORMAL
                && targetWorld.getEnvironment() == World.Environment.NETHER) {
                to.setX(from.getX() / 8.0);
                to.setZ(from.getZ() / 8.0);
            } else if (fromWorld.getEnvironment() == World.Environment.NETHER
                && targetWorld.getEnvironment() == World.Environment.NORMAL) {
                to.setX(from.getX() * 8.0);
                to.setZ(from.getZ() * 8.0);
            }
        }

        return to;
    }

    private @NotNull String resolveLinkedDimension(@NotNull String baseWorld,
                                                   @NotNull String configKey,
                                                   @NotNull String defaultValue) {
        ConfigSection worldConfig = getConfigSection(baseWorld);
        String configured = worldConfig.getString(configKey, "").trim();
        if (configured.isEmpty() || configured.equalsIgnoreCase("unset")) {
            return defaultValue;
        }
        return configured;
    }

    private @NotNull String resolveOverworldForDimension(@NotNull String dimensionWorld,
                                                         @NotNull String configKey,
                                                         @NotNull String defaultSuffix,
                                                         @NotNull String fallbackBase) {
        for (String worldName : listWorlds()) {
            if (WorldUtil.resolveEnvironment(worldName) != World.Environment.NORMAL) {
                continue;
            }

            String linked = resolveLinkedDimension(worldName, configKey, worldName + defaultSuffix);
            if (linked.equalsIgnoreCase(dimensionWorld)) {
                return worldName;
            }
        }

        return fallbackBase;
    }

    private @Nullable PortalType portalTypeFrom(@NotNull PlayerTeleportEvent.TeleportCause cause) {
        return switch (cause) {
            case NETHER_PORTAL -> PortalType.NETHER;
            case END_PORTAL -> PortalType.ENDER;
            default -> null;
        };
    }

    private void seedDefaultDimensionLinks(@NotNull String worldName, @NotNull ConfigSection config) {
        if (WorldUtil.resolveEnvironment(worldName) != World.Environment.NORMAL) {
            return;
        }

        if (!config.contains("nether-world")) {
            config.set("nether-world", worldName + "_nether");
        }
        if (!config.contains("end-world")) {
            config.set("end-world", worldName + "_the_end");
        }
    }

    /**
     * Ensure the world with the given name is loaded, creating it if necessary.
     *
     * @param name The name of the world.
     * @param gen The chunk generator to use, or null for default.
     * @return The World instance.
     */
    private World ensure(String name, ChunkGenerator gen) {
        return ensure(name, gen, null);
    }

    private World ensure(String name, ChunkGenerator gen, @Nullable Long seed) {
        clearLastWorldOperationError(name);

        World w = Bukkit.getWorld(name);
        if (w != null) {
            return w;
        }

        World.Environment env = WorldUtil.resolveEnvironment(name);

        WorldCreator wc = new WorldCreator(name).environment(env);
        if (gen != null) wc.generator(gen);
        if (seed != null) wc.seed(seed);

        World world;
        try {
            world = wc.createWorld();
        } catch (RuntimeException exception) {
            boolean existingWorldFolder = Files.exists(resolvedWorldPath(name).path());
            rememberWorldOperationError(name, describeWorldOperationFailure(exception, existingWorldFolder));
            plugin.getLogger().warning("Failed to load world '" + name + "': " + getLastWorldOperationErrorOrDefault(name));
            return null;
        }

        if (world != null) {
            worldGeneration.getGeneratedWorld(world).ifPresent(generated -> {
                ConfigSection config = getConfigSection(name);
                config.set("generator.key", generated.generator().key().toString());
                config.set("generator.version", generated.generator().version());
                config.set("generator.seed", generated.seed());
            });
            getConfigSection().set(name + ".load", true);
            saveConfig();
            loadWorldSettings(world);
            clearLastWorldOperationError(name);
        } else {
            rememberWorldOperationError(name, "Bukkit returned null while creating or loading the world.");
        }

        return world;
    }

    /**
     * Delete the world with the given name from disk.
     *
     * @param name The name of the world.
     * @throws IOException If an I/O error occurs.
     */
    @Override public void deleteWorld(@NotNull String name) throws IOException {
        requireUnloaded(name);
        Path root = resolvedWorldPath(name).path();
        if (!Files.exists(root)) return;
        try (var s = Files.walk(root)) {
            for (Path path : s.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }

        // Remove from config
        getConfigSection().set(name, null); // delete the whole section for this world
        saveConfig();

        Bukkit.getPluginManager().callEvent(new WorldDeleteEvent(name));
    }

    /**
     * Rename the world with the given old name to the new name.
     *
     * @param oldName The current name of the world.
     * @param newName The new name for the world.
     * @throws IOException If an I/O error occurs.
     */
    @Override public void renameWorld(@NotNull String oldName, @NotNull String newName) throws IOException {
        requireUnloaded(oldName); requireUnloaded(newName);
        ResolvedWorldPath source = resolvedWorldPath(oldName);
        if (source.kind() == WorldStorageKind.INTEGRATED_DIMENSION) {
            throw new IOException("Renaming integrated Paper dimensions is not supported. Rename the base world instead.");
        }
        Files.move(source.path(), worldRoot(newName), StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * Duplicate the world with the given source name to the destination name.
     *
     * @param src The source world name.
     * @param dst The destination world name.
     * @throws IOException If an I/O error occurs.
     */
    @Override public void duplicateWorld(@NotNull String src, @NotNull String dst) throws IOException {
        if (!dst.matches("[a-z0-9._-]+") || dst.equals(".") || dst.equals("..")) {
            throw new IOException("Destination world name must use lowercase letters, numbers, dots, underscores or hyphens.");
        }
        if (src.equalsIgnoreCase(dst) || Bukkit.getWorld(dst) != null
                || Files.exists(worldRoot(dst)) || Files.exists(resolvedWorldPath(dst).path())) {
            throw new FileAlreadyExistsException("Destination world already exists: " + dst);
        }
        ResolvedWorldPath source = resolvedWorldPath(src);
        Path s = source.path();
        // Integrated worlds are independent dimensions in the same Paper world storage.
        Path d = source.kind() == WorldStorageKind.INTEGRATED_DIMENSION ? s.resolveSibling(dst) : worldRoot(dst);
        if (!Files.isDirectory(s)) throw new IOException("Source world not found: " + src);
        if (Files.exists(d)) throw new FileAlreadyExistsException("Destination world already exists: " + dst);
        requireUnloaded(src);
        Files.createDirectory(d); // Claim a new destination; never merge into an existing world.
        try {
            Files.walkFileTree(s, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) throws IOException {
                    if (!directory.equals(s)) Files.createDirectory(d.resolve(s.relativize(directory)));
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    Path relative = s.relativize(file);
                    String name = file.getFileName().toString();
                    // Paper 26.1+ stores the world UUID separately from settings and PDC.
                    if (name.equals("uid.dat") || name.equals("session.lock")
                            || relative.endsWith(Path.of("data", "paper", "metadata.dat"))
                            || relative.endsWith(Path.of("data", "paper", "metadata.dat_old"))) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (attributes.isSymbolicLink()) throw new IOException("Cannot duplicate symbolic link: " + relative);
                    Files.copy(file, d.resolve(relative), StandardCopyOption.COPY_ATTRIBUTES);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException exception) {
            try (var paths = Files.walk(d)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            } catch (IOException cleanupException) {
                exception.addSuppressed(cleanupException);
            }
            throw exception;
        }
    }

    /**
     * Get a list of all worlds currently loaded and on disk.
     *
     * @return A list of world names.
     */
    @Override public @NotNull List<String> listWorlds() {
        Set<String> names = new LinkedHashSet<>();

        // 1) Loaded worlds
        for (World w : Bukkit.getWorlds()) {
            if (!isTemporaryWorld(w.getName())) names.add(w.getName());
        }

        // 2) World folders on disk
        try {
            names.addAll(discoverWorldNames(plugin.getServer().getWorldContainer().toPath()));
        } catch (IOException exception) {
            plugin.getLogger().warning("Failed to list worlds: " + exception.getMessage());
        }

        List<String> out = new ArrayList<>(names);
        Collections.sort(out);
        return out;
    }

    /**
     * Get the file system path to the world folder with the given name.
     *
     * @param name The name of the world.
     * @return The Path to the world folder.
     */
    @Override public @NotNull Path getWorldFolder(@NotNull String name) {
        return resolvedWorldPath(name).path();
    }

    /**
     * Get the WorldGeneration service instance.
     *
     * @return The WorldGeneration instance.
     */
    @Override
    public @NotNull WorldGeneration generator() {
        return worldGeneration;
    }

    @Nullable String getLastWorldOperationError(@NotNull String worldName) {
        return lastWorldOperationErrors.get(worldErrorKey(worldName));
    }

    @NotNull String getLastWorldOperationErrorOrDefault(@NotNull String worldName) {
        String error = getLastWorldOperationError(worldName);
        return error == null || error.isBlank() ? DEFAULT_WORLD_OPERATION_ERROR : error;
    }

    /**
     * Require that the world with the given name is not loaded.
     *
     * @param name The name of the world.
     * @throws IOException If the world is loaded.
     */
    private void requireUnloaded(String name) throws IOException {
        if (isWorldLoaded(name)) {

            // evict players if loaded and unload world
            World world = Bukkit.getWorld(name);
            if (world != null) {
                evictAllPlayers(world);
                if(!unloadWorld(name, true)) {
                    throw new IOException("World is loaded: " + name);
                }
            }
        }
    }

    /**
     * Get the root path of the world with the given name.
     *
     * @param name The name of the world.
     * @return The Path to the world root folder.
     */
    private Path worldRoot(String name) {
        return plugin.getServer().getWorldContainer().toPath().resolve(name);
    }

    private @NotNull ResolvedWorldPath resolvedWorldPath(@NotNull String worldName) {
        World loaded = Bukkit.getWorld(worldName);
        if (loaded != null) {
            Path path = loaded.getWorldPath();
            WorldStorageKind kind = isIntegratedDimensionPath(path)
                ? WorldStorageKind.INTEGRATED_DIMENSION
                : WorldStorageKind.ROOT;
            return new ResolvedWorldPath(path, kind, kind == WorldStorageKind.INTEGRATED_DIMENSION ? WorldUtil.baseName(worldName) : null);
        }

        Path directRoot = worldRoot(worldName);
        if (isRecognizedWorldRoot(directRoot)) {
            return new ResolvedWorldPath(directRoot, WorldStorageKind.ROOT, null);
        }

        World.Environment environment = WorldUtil.resolveEnvironment(worldName);
        Path integratedPath = findIntegratedWorldPath(plugin.getServer().getWorldContainer().toPath(), worldName, environment);
        if (integratedPath != null) {
            return new ResolvedWorldPath(integratedPath, WorldStorageKind.INTEGRATED_DIMENSION, baseWorldNameFor(worldName, environment));
        }

        return new ResolvedWorldPath(directRoot, WorldStorageKind.ROOT, null);
    }

    /**
     * Load worlds based on config and disk state.
     */
    private void loadWorlds() {
        // Load worlds
        ConfigSection worldsSection = getConfigSection();
        removeTemporaryWorldConfiguration(worldsSection);
        Set<String> configuredWorlds = new HashSet<>();
        if (worldsSection != null) {
            for (String worldName : worldsSection.getKeys(false)) {
                if(worldExists(worldName)) {
                    configuredWorlds.add(worldName);
                } else {
                    api.messages().warn("WORLD_CONFIG_WORLD_NOT_EXIST", "world", worldName);
                }
            }
        }

        List<String> discoveredWorlds = listWorlds();
        for (String worldName : discoveredWorlds) {
            World existing = Bukkit.getWorld(worldName);
            if (existing != null) {
                api.messages().log("WORLD_CONFIG_LOADED_BY_SERVER", "world", worldName);
                loadWorldSettings(existing);
            } else {
                if (configuredWorlds.contains(worldName)) {
                    boolean load = worldsSection.getBoolean(worldName + ".load", false);
                    if (load) {
                        World world = loadWorld(worldName);
                        if (world != null) {
                            api.messages().log("WORLD_CONFIG_LOADED", "world", worldName);
                        } else {
                            api.messages().warn("WORLD_CONFIG_FAILED_LOAD",
                                "world", worldName,
                                "reason", getLastWorldOperationErrorOrDefault(worldName));
                        }
                    }
                } else {
                    api.messages().log("WORLD_CONFIG_UNLOADED", "world", worldName);
                }
            }
        }
    }

    private void retryExternalGeneratorWorldLoads() {
        ConfigSection worldsSection = getConfigSection();
        for (String worldName : worldsSection.getKeys(false)) {
            if (!worldExists(worldName) || isWorldLoaded(worldName)) {
                continue;
            }
            if (!worldsSection.getBoolean(worldName + ".load", false)) {
                continue;
            }

            ConfiguredGeneratorSpec configuredGenerator = readConfiguredGenerator(getExistingConfigSection(worldName));
            if (configuredGenerator == null || worldGeneration.isRegistered(configuredGenerator.key())) {
                continue;
            }

            World world = loadWorld(worldName);
            if (world != null) {
                api.messages().log("WORLD_CONFIG_LOADED", "world", worldName);
            } else {
                api.messages().warn("WORLD_CONFIG_FAILED_LOAD",
                    "world", worldName,
                    "reason", getLastWorldOperationErrorOrDefault(worldName));
            }
        }
    }

    /**
     * Get or create a world change session for the given world.
     *
     * @param world The world to get the session for.
     * @return The WorldChangeSession instance.
     */
    public @NotNull WorldChangeSession changes(@NotNull World world) {
        return worldChangeRecorder.getSession(world);
    }

    static boolean isTemporaryWorld(String name) {
        return "faweregentempworld".equalsIgnoreCase(name);
    }

    static void removeTemporaryWorldConfiguration(ConfigSection worlds) {
        if (worlds == null) return;
        boolean changed = false;
        for (String name : new ArrayList<>(worlds.getKeys(false))) {
            if (isTemporaryWorld(name)) {
                worlds.set(name, null);
                changed = true;
            }
        }
        if (changed) worlds.save();
    }

    private @Nullable World firstLoadedWorld() {
        return Bukkit.getWorlds().stream().filter(world -> !isTemporaryWorld(world.getName())).findFirst().orElse(null);
    }

    static @NotNull Set<String> discoverWorldNames(@NotNull Path container) throws IOException {
        Set<String> names = new LinkedHashSet<>();

        for (Path path : recognizedWorldRoots(container)) {
            Path fileName = path.getFileName();
            if (fileName == null) {
                continue;
            }

            String rootWorldName = fileName.toString();
            if (isTemporaryWorld(rootWorldName)) continue;
            names.add(rootWorldName);

            if (Files.isDirectory(paperDimensionPath(path, World.Environment.NETHER))) {
                names.add(rootWorldName + "_nether");
            }
            if (Files.isDirectory(paperDimensionPath(path, World.Environment.THE_END))) {
                names.add(rootWorldName + "_the_end");
            }

            Path dimensionsRoot = path.resolve(PAPER_DIMENSIONS_DIRECTORY);
            if (Files.isDirectory(dimensionsRoot)) {
                try (var dimensions = Files.list(dimensionsRoot)) {
                    dimensions
                        .filter(Files::isDirectory)
                        .map(Path::getFileName)
                        .filter(Objects::nonNull)
                        .map(Path::toString)
                        .filter(name -> !RESERVED_PAPER_DIMENSION_NAMES.contains(name))
                        .filter(name -> !isTemporaryWorld(name))
                        .sorted()
                        .forEach(names::add);
                }
            }
        }

        return names;
    }

    static @Nullable Path findIntegratedWorldPath(@NotNull Path container, @NotNull String worldName, @NotNull World.Environment environment) {
        try {
            for (Path root : recognizedWorldRoots(container)) {
                Path customDimensionPath = root.resolve(PAPER_DIMENSIONS_DIRECTORY).resolve(worldName);
                if (Files.isDirectory(customDimensionPath)) {
                    return customDimensionPath;
                }
                if (environment == World.Environment.NORMAL) {
                    continue;
                }

                String baseWorldName = WorldUtil.baseName(worldName);
                Path fileName = root.getFileName();
                if (fileName == null || !fileName.toString().equals(baseWorldName)) {
                    continue;
                }

                Path dimensionPath = paperDimensionPath(root, environment);
                if (Files.isDirectory(dimensionPath)) {
                    return dimensionPath;
                }
            }
        } catch (IOException ignored) {
            return null;
        }

        return null;
    }

    private static @NotNull List<Path> recognizedWorldRoots(@NotNull Path container) throws IOException {
        List<Path> roots = new ArrayList<>();
        try (var ds = Files.newDirectoryStream(container)) {
            for (Path path : ds) {
                if (isRecognizedWorldRoot(path)) {
                    roots.add(path);
                }
            }
        }
        roots.sort(Comparator.comparing(path -> path.getFileName() == null ? "" : path.getFileName().toString()));
        return roots;
    }

    static boolean isRecognizedWorldRoot(@NotNull Path path) {
        if (!Files.isDirectory(path)) {
            return false;
        }

        return Files.exists(path.resolve("level.dat"))
            || Files.isDirectory(path.resolve("region"))
            || Files.isDirectory(path.resolve("playerdata"))
            || Files.isDirectory(path.resolve("data"))
            || Files.isDirectory(path.resolve("DIM-1").resolve("region"))
            || Files.isDirectory(path.resolve("DIM1").resolve("region"))
            || Files.isDirectory(path.resolve(PAPER_DIMENSIONS_DIRECTORY));
    }

    static @NotNull Path paperDimensionPath(@NotNull Path rootWorldPath, @NotNull World.Environment environment) {
        return switch (environment) {
            case NETHER -> rootWorldPath.resolve(PAPER_DIMENSIONS_DIRECTORY).resolve("the_nether");
            case THE_END -> rootWorldPath.resolve(PAPER_DIMENSIONS_DIRECTORY).resolve("the_end");
            default -> rootWorldPath.resolve(PAPER_DIMENSIONS_DIRECTORY).resolve("overworld");
        };
    }

    static boolean isIntegratedDimensionPath(@NotNull Path path) {
        String normalized = path.normalize().toString().replace('\\', '/');
        return normalized.contains("/dimensions/minecraft/")
            || normalized.endsWith("/dimensions/minecraft");
    }

    private static @Nullable String baseWorldNameFor(@NotNull String worldName, @NotNull World.Environment environment) {
        return environment == World.Environment.NORMAL ? null : WorldUtil.baseName(worldName);
    }

    private void rememberWorldOperationError(@NotNull String worldName, @NotNull String message) {
        lastWorldOperationErrors.put(worldErrorKey(worldName), message);
    }

    private void clearLastWorldOperationError(@NotNull String worldName) {
        lastWorldOperationErrors.remove(worldErrorKey(worldName));
    }

    private @NotNull String worldErrorKey(@NotNull String worldName) {
        return worldName.toLowerCase(Locale.ROOT);
    }

    private @NotNull String describeWorldOperationFailure(@NotNull Throwable throwable, boolean existingWorldFolder) {
        Throwable root = rootCause(throwable);
        String detail = root.getMessage();
        if (detail == null || detail.isBlank()) {
            detail = root.getClass().getSimpleName();
        }

        String normalized = detail.trim();
        if (normalized.equalsIgnoreCase("Overworld settings missing")) {
            return existingWorldFolder
                ? "existing world data is incomplete or invalid (missing overworld settings in level.dat)"
                : "world data is incomplete or invalid (missing overworld settings)";
        }
        return normalized;
    }

    private @NotNull Throwable rootCause(@NotNull Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }
}

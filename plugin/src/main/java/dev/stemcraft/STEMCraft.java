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

package dev.stemcraft;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.event.server.MaintenanceModeChangedEvent;
import dev.stemcraft.api.factory.ChunkGeneratorFactory;
import dev.stemcraft.api.util.PermissionUtil;
import dev.stemcraft.command.BaseCommand;
import dev.stemcraft.config.migration.HyphenatedConfigSchemaMigration;
import dev.stemcraft.config.migration.LegacyServiceConfigMigration;
import dev.stemcraft.minigame.BaseMiniGame;
import dev.stemcraft.service.*;
import dev.stemcraft.api.internal.InstanceHolder;
import dev.stemcraft.chunkgen.FlatGenerator;
import dev.stemcraft.chunkgen.WaterGenerator;
import dev.stemcraft.chunkgen.VoidGenerator;
import dev.stemcraft.feature.BaseFeature;
import dev.stemcraft.feature.CometFeature;
import dev.stemcraft.feature.Mailboxes;
import dev.stemcraft.api.service.comet.CometService;
import dev.stemcraft.api.service.mailbox.MailboxService;
import dev.stemcraft.api.service.save.SaveReport;
import dev.stemcraft.api.service.web.WebService;
import dev.stemcraft.api.service.workshop.WorkshopService;
import dev.stemcraft.api.service.contentpack.ContentPackService;
import dev.stemcraft.api.service.condition.ConditionService;
import dev.stemcraft.api.service.distance.DistanceDifficultyService;
import dev.stemcraft.api.service.loot.LootService;
import dev.stemcraft.api.service.ability.ItemAbilityService;
import dev.stemcraft.service.rules.RulesServiceImpl;
import dev.stemcraft.api.service.itemeditor.ItemEditorService;
import dev.stemcraft.service.command.CommandServiceImpl;
import dev.stemcraft.service.message.MessageServiceImpl;
import dev.stemcraft.service.minigame.MiniGameServiceImpl;
import dev.stemcraft.service.resourcepack.ResourcePackServiceImpl;
import dev.stemcraft.service.tabcompletion.TabCompleteServiceImpl;
import dev.stemcraft.service.firstjoin.FirstJoinService;
import dev.stemcraft.service.world.WorldServiceImpl;
import io.papermc.paper.connection.PlayerLoginConnection;
import io.papermc.paper.event.connection.PlayerConnectionValidateLoginEvent;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.experimental.Accessors;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;
import org.jspecify.annotations.NonNull;

import javax.annotation.Nullable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@SuppressWarnings("SameParameterValue")
@Getter
@Accessors(fluent = true)
public final class STEMCraft extends JavaPlugin {
    public static final String MINIMUM_MINECRAFT_VERSION = "26.3";
    private static final int[] MINIMUM_MINECRAFT_VERSION_COMPONENTS = {26, 3, 0};
    private static final Pattern VERSION_COMPONENT_PATTERN = Pattern.compile("\\d+");
    private static final String BOOTSTRAP_ERROR_LOAD_CONFIG = "Could not load config.yml.";
    private static STEMCraftAPI api;
    private File cacheDir;

    private ChatServiceImpl chat;
    private CommandServiceImpl commands;
    private DebugServiceImpl debug;
    private CoordinateBarServiceImpl coordinateBar;
    private ConfigServiceImpl config;
    private AuditServiceImpl audit;
    private DatabaseServiceImpl database;
    private DialogServiceImpl dialogs;
    private EventServiceImpl events;
    private GiftServiceImpl gifts;
    private HologramServiceImpl holograms;
    private ImageMapServiceImpl imageMaps;
    private ItemServiceImpl items;
    private PlayerLoginMessageServiceImpl playerLoginMessages;
    private LocaleServiceImpl locales;
    private MessageServiceImpl messages;
    private MiniGameServiceImpl minigames;
    private MotdServiceImpl motd;
    private CometService comets;
    private MailboxService mailboxes;
    private PlaceholderServiceImpl placeholders;
    private PlacedObjectServiceImpl placedObjects;
    private PlayerServiceImpl players;
    private PlayerStatsServiceImpl playerStats;
    private PlayerProfileServiceImpl playerProfiles;
    private EntitlementService entitlements;
    private PlayerResetServiceImpl playerResets;
    private ProtectionServiceImpl protections;
    private ProfanityFilterServiceImpl profanityFilter;
    private PunishmentServiceImpl punishments;
    private RecipeServiceImpl recipes;
    private RegionServiceImpl regions;
    private ResourcePackServiceImpl resourcePack;
    private SelectionServiceImpl selections;
    private SaveServiceImpl saves;
    private TabCompleteServiceImpl tabComplete;
    private TaskServiceImpl tasks;
    private FirstJoinService firstJoin;
    private dev.stemcraft.feature.StemBotFeature stemBot;
    private WebServiceImpl web;
    private EditorWebServiceImpl editorWeb;
    private WorldServiceImpl worlds;
    private WorkshopService workshops;
    private ContentPackServiceImpl contentPacks;
    private ConditionServiceImpl conditions;
    private LootServiceImpl loot;
    private ItemAbilityServiceImpl itemAbilities;
    private RulesServiceImpl rules;
    private ItemEditorServiceImpl itemEditor;
    private DistanceDifficultyService distanceDifficulty;

    @Getter(AccessLevel.NONE)
    private ConfigFile configFile;
    private final List<BaseFeature> loadedFeatures = new ArrayList<>();
    private final List<String> loadedCommandIds = new ArrayList<>();
    private final List<String> loadedMiniGameIds = new ArrayList<>();
    private final Map<String, String> loadFailures = new LinkedHashMap<>();

    private volatile boolean isMaintenanceMode = false;
    private boolean postWorldStartupComplete = false;

    @Getter
    private volatile boolean debugging = false;
    private static final String WHITE_LIST_MESSAGE = "This server is invite-only.";

    /** {@inheritDoc} */
    @Override
    public void onEnable() {

        // Check we are running Paper
        if(!isPaper()) {
            getLogger().severe("STEMCraft requires Paper to run.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        if (!isMinecraftVersionSupported(getMinecraftVersion())) {
            getLogger().severe(
                "STEMCraft requires Minecraft " + MINIMUM_MINECRAFT_VERSION + " or newer; this server is running "
                    + Bukkit.getMinecraftVersion() + ". STEMCraft will be disabled."
            );
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        initializeApi(this);
        InstanceHolder.set(api, this);

        // Load pre-early services
        config = new ConfigServiceImpl(this, api);
        tasks = new TaskServiceImpl(this, api);
        saves = new SaveServiceImpl(this, api);
        tasks.onEnable();
        config.onEnable();

        // Load configuration
        configFile = api.config().load("config.yml");
        if(configFile == null) {
            error(BOOTSTRAP_ERROR_LOAD_CONFIG);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        if (!configFile.exists()) {
            saveResource("config.yml", false);
        }

        // Temporary migration for legacy service config paths. Remove after old configs are retired.
        new LegacyServiceConfigMigration(this, configFile).apply();
        // Temporary migration for known snake_case schema keys. Remove after configs have been rewritten in the field.
        new HyphenatedConfigSchemaMigration(this, configFile).apply();

        // Load early services
        messages = new MessageServiceImpl(this, api);
        locales = new LocaleServiceImpl(this, api);

        messages.onEnable();
        locales.onEnable();

        // Check dependencies
        Plugin we = getServer().getPluginManager().getPlugin("WorldEdit");
        if (we == null && getServer().getPluginManager().getPlugin("FastAsyncWorldEdit") == null) {
            error("DEPENDENCY_WORLDEDIT_REQUIRED");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        debugging = configFile.getBoolean("debug", false);

        // Load managers
        audit = new AuditServiceImpl(this, api);
        chat = new ChatServiceImpl(this, api);
        commands = new CommandServiceImpl(this, api);
        debug = new DebugServiceImpl(this, api);
        coordinateBar = new CoordinateBarServiceImpl(this, api);
        conditions = new ConditionServiceImpl(this, api);
        contentPacks = new ContentPackServiceImpl(this, api);
        database = new DatabaseServiceImpl(this, api);
        dialogs = new DialogServiceImpl(this, api);
        events = new EventServiceImpl(this, api);
        gifts = new GiftServiceImpl(this, api);
        holograms = new HologramServiceImpl(this, api);
        imageMaps = new ImageMapServiceImpl(this, api);
        items = new ItemServiceImpl(this, api);
        playerLoginMessages = new PlayerLoginMessageServiceImpl(this, api);
        minigames = new MiniGameServiceImpl(this, api);
        motd = new MotdServiceImpl(this, api);
        placeholders = new PlaceholderServiceImpl(this, api);
        placedObjects = new PlacedObjectServiceImpl(this, api);
        players = new PlayerServiceImpl(this, api);
        playerStats = new PlayerStatsServiceImpl(this, api);
        playerProfiles = new PlayerProfileServiceImpl(this, api);
        entitlements = new EntitlementService(this, api);
        playerResets = new PlayerResetServiceImpl(this, api);
        protections = new ProtectionServiceImpl(this, api);
        profanityFilter = new ProfanityFilterServiceImpl(this, api);
        punishments = new PunishmentServiceImpl(this, api);
        recipes = new RecipeServiceImpl(this, api);
        loot = new LootServiceImpl(this, api);
        rules = new RulesServiceImpl(this, api);
        itemAbilities = new ItemAbilityServiceImpl(this, api);
        itemEditor = new ItemEditorServiceImpl(this, api);
        regions = new RegionServiceImpl(this, api);
        resourcePack = new ResourcePackServiceImpl(this, api);
        selections = new SelectionServiceImpl(this, api);
        tabComplete = new TabCompleteServiceImpl(this, api);
        web = new WebServiceImpl(this, api);
        editorWeb = new EditorWebServiceImpl(this, api);
        firstJoin = new FirstJoinService(this, api);
        worlds = new WorldServiceImpl(this, api);

        // Register core completion defaults before services provide overrides.
        tabComplete.onEnable();
        database.onEnable();
        dialogs.onEnable();
        firstJoin.onEnable();
        audit.onEnable();
        playerLoginMessages.onEnable();
        chat.onEnable();
        commands.onEnable();
        debug.onEnable();
        coordinateBar.onEnable();
        conditions.onEnable();
        contentPacks.onEnable();
        events.onEnable();
        holograms.onEnable();
        imageMaps.onEnable();
        items.onEnable();
        gifts.onEnable();
        minigames.onEnable();
        motd.onEnable();
        placeholders.onEnable();
        placedObjects.onEnable();
        players.onEnable();
        playerProfiles.onEnable();
        playerStats.onEnable();
        entitlements.onEnable();
        playerResets.onEnable();
        protections.onEnable();
        profanityFilter.onEnable();
        punishments.onEnable();
        recipes.onEnable();
        rules.onEnable();
        loot.onEnable();
        new dev.stemcraft.service.rules.MobScriptEvents(this);
        itemAbilities.onEnable();
        itemEditor.onEnable();
        regions.onEnable();
        resourcePack.onEnable();
        selections.onEnable();
        web.onEnable();
        editorWeb.onEnable();
        worlds.onEnable();

        registerBuiltInWorldGenerators();
        dev.stemcraft.chunkgen.BuiltInGenerators.register(this, api);

        info("STEMCRAFT_ENABLED");

        isMaintenanceMode = configFile.getBoolean("maintenance", false);

        api.commands().create("maintenance")
            .tabCompletion("on")
            .tabCompletion("off")
            .description("MAINTENANCE_DESCRIPTION")
            .usage("MAINTENANCE_USAGE")
            .permission("stemcraft.command.maintenance")
            .executor((unused, cmd, ctx) -> {
                if (ctx.args().isEmpty()) {
                    ctx.returnInfo("MAINTENANCE_STATUS", "state", isMaintenanceMode ? "on" : "off");
                }

                String state = ctx.args().getFirst().toLowerCase();
                if ("on".equals(state)) {
                    isMaintenanceMode = true;
                } else if ("off".equals(state)) {
                    isMaintenanceMode = false;
                } else {
                    ctx.returnError("MAINTENANCE_INVALID_OPTION");
                }

                configFile.set("maintenance", isMaintenanceMode);
                configFile.save();

                Bukkit.getPluginManager().callEvent(new MaintenanceModeChangedEvent(isMaintenanceMode));

                ctx.returnInfo("MAINTENANCE_STATUS", "state", isMaintenanceMode ? "on" : "off");
            })
            .register(this);

        //noinspection UnstableApiUsage
        api.events().register(PlayerConnectionValidateLoginEvent.class, event -> {
            if (isMaintenanceMode) {
                UUID uuid = getUuid(event);

                if (uuid == null) {
                    // may be null in the Paper API
                    // can’t reliably identify them here (offline mode / early stage / etc.)
                    return;
                }

                if(PermissionUtil.hasPermission(uuid, "stemcraft.maintenance.bypass")) {
                    return;
                }

                //noinspection UnstableApiUsage
                event.kickMessage(Component.text("Server is under maintenance. Please try again later."));
            }
        });

        // Also kick on join for safety as PlayerConnectionValidateLoginEvent may be bypassed in some cases
        api.events().register(PlayerJoinEvent.class, event -> {
            if(isMaintenanceMode) {
                Player player = event.getPlayer();
                if(!player.hasPermission("stemcraft.maintenance.bypass")) {
                    player.kick(Component.text("Server is under maintenance. Please try again later."), PlayerKickEvent.Cause.PLUGIN);
                } else {
                    info("The server is in maintenance mode");
                }
            }
        });

        api.events().register(ServerLoadEvent.class, event -> completePostWorldStartup());
    }

    @SuppressWarnings("UnstableApiUsage")
    private static @Nullable UUID getUuid(PlayerConnectionValidateLoginEvent event) {
        var conn = event.getConnection();
        UUID uuid = null;

        //noinspection UnstableApiUsage
        if (conn instanceof PlayerLoginConnection loginConn) {
            //noinspection UnstableApiUsage
            var profile = loginConn.getAuthenticatedProfile();
            if (profile == null) //noinspection UnstableApiUsage
                profile = loginConn.getUnsafeProfile();
            if (profile != null) uuid = profile.getId();
        }
        return uuid;
    }

    /** {@inheritDoc} */
    @Override
    public void onDisable() {
        if (Bukkit.isStopping() && api != null && api.web() != null) {
            publishServerShutdownEvents(api.web(), List.copyOf(Bukkit.getOnlinePlayers()));
        }

        if (saves != null) {
            SaveReport report = saves.saveAll();
            if (!report.successful()) {
                getLogger().severe("STEMCraft shutdown save completed with " + report.failures().size() + " failure(s): "
                    + String.join(", ", report.failures().keySet()));
            }
        }
        List<BaseFeature> featuresToDisable = new ArrayList<>(loadedFeatures);
        Collections.reverse(featuresToDisable);
        for (BaseFeature feature : featuresToDisable) {
            try {
                feature.stopLiveSettings();
                feature.onDisable();
            } catch (RuntimeException exception) {
                getLogger().log(java.util.logging.Level.SEVERE, "Could not disable feature " + feature.id(), exception);
            }
        }
        loadedFeatures.clear();
        disableService(minigames);
        disableService(worlds);
        disableService(editorWeb);
        disableService(web);
        disableService(tabComplete);
        disableService(resourcePack);
        disableService(loot);
        disableService(itemAbilities);
        disableService(itemEditor);
        disableService(rules);
        disableService(contentPacks);
        disableService(conditions);
        disableService(selections);
        disableService(regions);
        disableService(recipes);
        disableService(punishments);
        disableService(profanityFilter);
        disableService(entitlements);
        disableService(playerResets);
        disableService(playerStats);
        disableService(playerProfiles);
        disableService(placeholders);
        disableService(placedObjects);
        disableService(players);
        disableService(motd);
        disableService(gifts);
        disableService(items);
        disableService(imageMaps);
        disableService(holograms);
        disableService(events);
        disableService(firstJoin);
        disableService(audit);
        disableService(database);
        disableService(dialogs);
        disableService(commands);
        disableService(debug);
        disableService(coordinateBar);
        disableService(chat);
        disableService(playerLoginMessages);

        disableService(tasks);
        disableService(locales);
        disableService(messages);
    }

    static void publishServerShutdownEvents(@NotNull WebService webService,
                                            @NotNull List<? extends Player> onlinePlayers) {
        for (int index = 0; index < onlinePlayers.size(); index++) {
            Player player = onlinePlayers.get(index);
            webService.publishEvent(
                "minecraft.player_quit",
                player.getUniqueId(),
                player.getName(),
                Map.of("online_players", onlinePlayers.size() - index - 1)
            );
        }
        webService.publishEvent("minecraft.server_stop", null, null, Map.of());
    }

    /** Save all active STEMCraft features, services, configs, and registered extensions. */
    public SaveReport saveStemCraftState() {
        Map<String, String> failures = new LinkedHashMap<>();
        int attempted = 0;
        int succeeded = 0;

        for (BaseFeature feature : loadedFeatures) {
            attempted++;
            if (runSaveParticipant("feature:" + feature.id(), feature::onSave, failures)) succeeded++;
        }
        for (BaseService service : loadedCoreServices()) {
            attempted++;
            if (runSaveParticipant("service:" + service.getId(), service::onSave, failures)) succeeded++;
        }
        if (saves != null) {
            SaveReport extensions = saves.saveExtensions();
            attempted += extensions.attempted();
            succeeded += extensions.succeeded();
            failures.putAll(extensions.failures());
        }
        return new SaveReport(attempted, succeeded, failures);
    }

    private List<BaseService> loadedCoreServices() {
        List<BaseService> services = new ArrayList<>();
        for (Field field : STEMCraft.class.getDeclaredFields()) {
            if (!BaseService.class.isAssignableFrom(field.getType())) continue;
            try {
                Object value = field.get(this);
                if (value instanceof BaseService service && service != saves) services.add(service);
            } catch (IllegalAccessException exception) {
                throw new IllegalStateException("Could not inspect STEMCraft services", exception);
            }
        }
        services.sort(Comparator.comparing(BaseService::getId));
        return services;
    }

    private boolean runSaveParticipant(String id, Runnable participant, Map<String, String> failures) {
        try {
            participant.run();
            return true;
        } catch (RuntimeException exception) {
            String message = exception.getMessage();
            failures.put(id, exception.getClass().getSimpleName()
                + (message == null || message.isBlank() ? "" : ": " + message));
            getLogger().log(java.util.logging.Level.SEVERE, "Could not save " + id, exception);
            return false;
        }
    }

    /** {@inheritDoc} */
    @Override
    public @Nullable ChunkGenerator getDefaultWorldGenerator(@NotNull String worldName, String id) {
        // Plugins may probe this hook without selecting a generator (for example PlotSquared).
        if (id == null || id.isBlank()) {
            return null;
        }
        if (worlds != null && worlds.generator() != null && worlds.generator().isRegistered(id)) {
            return worlds.generator().get(id, "");
        }
        BuiltInGeneratorSpec spec = parseBuiltInGeneratorSpec(id);
        if (spec.key().isEmpty()) {
            return null;
        }

        return createBuiltInGenerator(spec.key(), spec.options());
    }

    private void registerBuiltInWorldGenerators() {
        worlds.generator().register("void", options -> createBuiltInGenerator("void", options));
        worlds.generator().register("flat", options -> createBuiltInGenerator("flat", options));
        worlds.generator().register("water", new ChunkGeneratorFactory() {
            @Override
            public ChunkGenerator create(String options) {
                return createBuiltInGenerator("water", options);
            }

            @Override
            public @NonNull List<String> tabCompleteOptions(@NonNull String options) {
                return WaterGenerator.tabCompleteOptions(options);
            }
        });
        worlds.generator().register("normal", options -> createBuiltInGenerator("normal", options));
        worlds.generator().register("default", options -> createBuiltInGenerator("default", options));
    }

    private void completePostWorldStartup() {
        if (postWorldStartupComplete) {
            return;
        }
        postWorldStartupComplete = true;

        worlds.completeStartupLoad();
        loadFeatures();
        if (contentPacks != null) contentPacks.activateEnabledPacks();
        loadCommands();
        loadMinigames();
    }

    private void disableService(@Nullable BaseService service) {
        if (service != null) {
            service.onDisable();
        }
    }

    private @Nullable ChunkGenerator createBuiltInGenerator(String key, @Nullable String options) {
        String normalizedKey = key == null ? "" : key.trim().toLowerCase(Locale.ROOT);
        String generatorOptions = options == null ? "" : options.trim();

        return switch (normalizedKey) {
            case "void" -> new VoidGenerator();
            case "flat" -> FlatGenerator.fromOptions(generatorOptions);
            case "water" -> WaterGenerator.fromOptions(generatorOptions);
            default -> null;
        };
    }

    private BuiltInGeneratorSpec parseBuiltInGeneratorSpec(@Nullable String id) {
        if (id == null) {
            return new BuiltInGeneratorSpec("", "");
        }

        String raw = id.trim();
        if (raw.isEmpty()) {
            return new BuiltInGeneratorSpec("", "");
        }

        int separator = raw.indexOf(':');
        if (separator < 0) {
            return new BuiltInGeneratorSpec(raw, "");
        }

        String key = raw.substring(0, separator).trim();
        String options = raw.substring(separator + 1).trim();
        return new BuiltInGeneratorSpec(key, options);
    }

    private record BuiltInGeneratorSpec(String key, String options) {}

    /**
     * Get the main STEMCraft plugin instance.
     *
     * @return The STEMCraft plugin instance.
     */
    public static STEMCraft getPlugin() {
        return JavaPlugin.getPlugin(STEMCraft.class);
    }

    /**
     * Check if the server is running Paper.
     *
     * @return true if the server is running Paper, false otherwise.
     */
    private boolean isPaper() {
        try {
            Class.forName("io.papermc.paper.ServerBuildInfo");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * Load STEMCraft Features within dev.stemcraft.features.
     */
    private void loadFeatures() {
        loadedFeatures.clear();
        iterateClasses(
                "dev/stemcraft/feature",
                BaseFeature.class,
                this::loadFeature,
                new Class<?>[]{STEMCraftAPI.class},
                api);
    }

    /**
     * Load a specific STEMCraft Feature if enabled.
     */
    private void loadFeature(BaseFeature feature) {
        if(!feature.isEnabled() && !feature.canEnableLive()) {
            debug("STEMCRAFT_FEATURE_DISABLED", "name", feature.id());
            return;
        }

        feature.onEnable();
        feature.startLiveSettings();
        if (feature instanceof dev.stemcraft.feature.StemBotFeature bot) stemBot = bot;
        if (feature instanceof CometFeature cometFeature) {
            comets = cometFeature;
        }
        if (feature instanceof Mailboxes mailboxFeature) {
            mailboxes = mailboxFeature;
        }
        if (feature instanceof WorkshopService workshopService) {
            workshops = workshopService;
        }
        if (feature instanceof DistanceDifficultyService distanceDifficultyService) {
            distanceDifficulty = distanceDifficultyService;
        }
        loadedFeatures.add(feature);
        debug("STEMCRAFT_FEATURE_LOADED", "name", feature.id());
    }

    /**
     * Load STEMCraft Commands within dev.stemcraft.command.
     */
    private void loadCommands() {
        loadedCommandIds.clear();
        iterateClasses(
                "dev/stemcraft/command",
                BaseCommand.class,
                this::loadCommand,
                new Class<?>[]{STEMCraft.class, STEMCraftAPI.class},
                this, api);
    }

    private void loadCommand(BaseCommand command) {
        command.onLoad();
        loadedCommandIds.add(command.getClass().getSimpleName());
    }

    /**
     * Load STEMCraft Minigames within dev.stemcraft.minigame.
     */
    private void loadMinigames() {
        loadedMiniGameIds.clear();
        iterateClasses(
                "dev/stemcraft/minigame",
                BaseMiniGame.class,
                this::loadMiniGame,
                new Class<?>[]{STEMCraftAPI.class},
                api);
    }

    private void loadMiniGame(BaseMiniGame miniGame) {
        miniGame.onLoad();
        var definition = miniGame.editorDefinition();
        if (definition != null) editorWeb.registerMinigameSettings(definition);
        loadedMiniGameIds.add(miniGame.getClass().getSimpleName());
    }

    /**
     * Get the plugin version.
     */
    public static String getVersion() {
        return getPlugin().getPluginMeta().getVersion();
    }

    /**
     * Get the current Minecraft version as major, minor, and patch components.
     *
     * @return a three-element array containing the parsed Minecraft version.
     */
    public static int[] getMinecraftVersion() {
        return parseMinecraftVersion(Bukkit.getMinecraftVersion());
    }

    static int[] parseMinecraftVersion(@Nullable String version) {
        int[] components = new int[] {0, 0, 0};
        if (version == null || version.isBlank()) {
            return components;
        }

        String normalizedVersion = version;
        int buildSeparator = normalizedVersion.indexOf(".build.");
        if (buildSeparator >= 0) {
            normalizedVersion = normalizedVersion.substring(0, buildSeparator);
        }

        Matcher matcher = VERSION_COMPONENT_PATTERN.matcher(normalizedVersion);
        int index = 0;
        while (matcher.find() && index < components.length) {
            components[index++] = Integer.parseInt(matcher.group());
        }
        return components;
    }

    static boolean isMinecraftVersionSupported(@Nullable int[] version) {
        if (version == null) return false;
        for (int index = 0; index < MINIMUM_MINECRAFT_VERSION_COMPONENTS.length; index++) {
            int actual = index < version.length ? version[index] : 0;
            int minimum = MINIMUM_MINECRAFT_VERSION_COMPONENTS[index];
            if (actual != minimum) return actual > minimum;
        }
        return true;
    }

    /**
     * Iterate through classes in the JAR file under the specified path,
     * filtering by the given type and executing a callback for each instance.
     *
     * @param path The path within the JAR to scan.
     * @param typeFilter The class type to filter by.
     * @param callback The callback to execute for each instance.
     * @param constructorTypes The constructor argument types. (e.g. new Class<?>[]{STEMCraftAPI.class, WorldService.class}).
     * @param constructorArgs The constructor arguments. (e.g. this.api, this.worlds).
     * @param <T> The type of the class to filter by.
     */
    private <T> void iterateClasses(
            String path,
            Class<T> typeFilter,
            Consumer<T> callback,
            @Nullable Class<?>[] constructorTypes,
            Object... constructorArgs
    ) {
        try (JarFile jar = new JarFile(getFile())) {
            Enumeration<JarEntry> entries = jar.entries();

            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();

                if (!name.startsWith(path) || !name.endsWith(".class")) continue;

                String className = name
                        .substring(0, name.length() - ".class".length())
                        .replace('/', '.');

                try {
                    Class<?> rawClass = Class.forName(className, true, getClassLoader());

                    if (!typeFilter.isAssignableFrom(rawClass) || rawClass == typeFilter) continue;
                    if (Modifier.isAbstract(rawClass.getModifiers())) continue;

                    @SuppressWarnings("unchecked")
                    Class<? extends T> castClass = (Class<? extends T>) rawClass;

                    if(constructorTypes == null) {
                        constructorTypes = new Class<?>[0];
                    }

                    Constructor<? extends T> constructor =
                            castClass.getDeclaredConstructor(constructorTypes);

                    constructor.setAccessible(true);
                    T instance = constructor.newInstance(constructorArgs);

                    callback.accept(instance);

                } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                    recordLoadFailure(className, ex.getClass().getSimpleName() + ": " + ex.getMessage());
                    error("STEMCRAFT_ERROR_LOAD_CLASS", ex,
                            "class", className,
                            "error", ex.getMessage());
                }
            }
        } catch (IOException ex) {
            error("STEMCRAFT_ERROR_SCAN_CLASS", ex, "error", ex.getMessage());
        }
    }

    private void recordLoadFailure(String id, String reason) {
        loadFailures.put(id, reason == null ? "unknown error" : reason);
    }

    public ReloadSummary reloadStemCraft(boolean localesOnly) {
        boolean configReloaded = true;
        if (!localesOnly && configFile != null) {
            configReloaded = configFile.reload();
            debugging = configFile.getBoolean("debug", false);
        }

        if (!localesOnly && chat != null) {
            chat.onReload();
        }
        if (!localesOnly && web != null) {
            web.onReload();
        }
        if (!localesOnly && contentPacks != null) {
            contentPacks.onReload();
        }
        if (!localesOnly && playerLoginMessages != null) {
            playerLoginMessages.onReload();
        }

        messages = new MessageServiceImpl(this, api);
        messages.onEnable();

        if (resourcePack != null) {
            resourcePack.onReload();
        }

        if (locales == null) {
            locales = new LocaleServiceImpl(this, api);
            locales.onEnable();
        } else {
            locales.reload();
        }

        int reloadedFeatures = 0;
        if (!localesOnly) {
            if (motd != null) {
                motd.onReload();
            }
            if (firstJoin != null) {
                firstJoin.onReload();
            }
            if (selections != null) {
                selections.onReload();
            }
            if (placeholders != null) {
                placeholders.onReload();
                entitlements.onReload();
            }
            for (BaseFeature feature : loadedFeatures) {
                try {
                    feature.onReload();
                    reloadedFeatures++;
                } catch (RuntimeException ex) {
                    recordLoadFailure("reload:" + feature.id(), ex.getClass().getSimpleName() + ": " + ex.getMessage());
                    error("STEMCRAFT_ERROR_LOAD_CLASS", ex,
                        "class", feature.getClass().getName(),
                        "error", ex.getMessage());
                }
            }
        }

        return new ReloadSummary(configReloaded, true, reloadedFeatures);
    }

    public List<String> loadedFeatureIds() {
        return loadedFeatures.stream().map(BaseFeature::id).sorted().toList();
    }

    public <T extends BaseFeature> @Nullable T feature(@NotNull Class<T> type) {
        for (BaseFeature feature : loadedFeatures) {
            if (type.isInstance(feature)) {
                return type.cast(feature);
            }
        }
        return null;
    }

    public List<String> loadedCommandIds() {
        return Collections.unmodifiableList(loadedCommandIds);
    }

    public List<String> loadedMiniGameIds() {
        return Collections.unmodifiableList(loadedMiniGameIds);
    }

    public Map<String, String> loadFailures() {
        return Collections.unmodifiableMap(loadFailures);
    }

    /**
     * Export a directory bundled within the JAR to the plugin's data folder.
     *
     * @param jarPath The root path within the JAR to export.
     * @param exportPath The subdirectory within the data folder to export to. Can be null to use the same as jarPath.
     */
    public void exportBundledDirectory(String jarPath, @Nullable String exportPath) {
        try (JarFile jf = new JarFile(getFile())) {
            String prefix = jarPath.endsWith("/") ? jarPath : jarPath + "/";
            String subDir = (exportPath == null || exportPath.isBlank()) ? jarPath : exportPath;

            File targetRoot = new File(getDataFolder(), subDir);
            if (!targetRoot.exists() && !targetRoot.mkdirs()) {
                getLogger().warning("Failed to create data folder: " + targetRoot);
                return;
            }

            Enumeration<JarEntry> entries = jf.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();

                if (!name.startsWith(prefix) || entry.isDirectory()) {
                    continue;
                }

                // name is like "data-packs/minecraft-icons/config.yml"
                String relative = name.substring(prefix.length()); // "minecraft-icons/config.yml"
                File out = new File(targetRoot, relative);

                if (!out.getParentFile().exists() && !out.getParentFile().mkdirs()) {
                    getLogger().warning("Failed to create parent dir for " + out);
                    continue;
                }

                if (!out.exists()) {
                    try (InputStream in = getResource(name)) {
                        if (in == null) {
                            getLogger().warning("Bundled resource not found: " + name);
                            continue;
                        }

                        try (OutputStream outStream = Files.newOutputStream(out.toPath())) {
                            in.transferTo(outStream);
                        }
                    } catch (IOException ioEx) {
                        getLogger().warning("Failed to export bundled resource " + name + " -> " + out + ": " + ioEx.getMessage());
                    }
                }
            }
        } catch (IOException ex) {
            error("Failed to export bundled directory {dir}: {error}", ex, "dir", jarPath, "error", ex.getMessage());
        }
    }

    public void exportBundledDirectory(String jarRoot) {
        exportBundledDirectory(jarRoot, jarRoot);
    }

    /**
     * Refresh a plugin-owned bundled file, replacing an older exported copy atomically.
     * Use this for application assets that must stay compatible with the running code;
     * operator-owned branding files should continue to use {@link #exportBundledDirectory(String, String)}.
     */
    public void refreshBundledFile(@NotNull String jarPath, @NotNull String exportPath) {
        Path target = new File(getDataFolder(), exportPath).toPath().toAbsolutePath();
        Path parent = target.getParent();
        Path temporary = null;
        try (InputStream resource = getResource(jarPath)) {
            if (resource == null) {
                getLogger().warning("Bundled resource not found: " + jarPath);
                return;
            }
            if (parent != null) Files.createDirectories(parent);
            temporary = Files.createTempFile(parent, ".stemcraft-" + target.getFileName() + "-", ".tmp");
            Files.copy(resource, temporary, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException exception) {
            getLogger().warning("Failed to refresh bundled resource " + jarPath + " -> " + target + ": " + exception.getMessage());
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // The exported file is already usable; a leftover temp file can be cleaned up later.
                }
            }
        }
    }

    // Messaging shortcuts
    private void debug(String message, Object... placeholders) {
        if (this.messages != null) {
            this.messages.debug(message, placeholders);
        } else {
            getLogger().fine(String.valueOf(message));
        }
    }

    private void log(String message, Object... placeholders) {
        if (this.messages != null) {
            this.messages.log(message, placeholders);
        } else {
            getLogger().info(String.valueOf(message));
        }
    }

    private void info(String message, Object... placeholders) {
        if (this.messages != null) {
            this.messages.info(message, placeholders);
        } else {
            getLogger().info(String.valueOf(message));
        }
    }

    private void warn(String message, Object... placeholders) {
        if (this.messages != null) {
            this.messages.warn(message, placeholders);
        } else {
            getLogger().warning(String.valueOf(message));
        }
    }

    private void error(String message, Object... placeholders) {
        if (this.messages != null) {
            this.messages.error(message, placeholders);
        } else {
            getLogger().severe(String.valueOf(message));
        }
    }

    private void error(String message, Throwable ex, Object... placeholders) {
        if (this.messages != null) {
            this.messages.error(message, ex, placeholders);
        } else {
            getLogger().severe(message + (ex != null ? ": " + ex.getMessage() : ""));
        }
    }

    private void success(String message, Object... placeholders) {
        if (this.messages != null) {
            this.messages.success(message, placeholders);
        } else {
            getLogger().info(String.valueOf(message));
        }
    }

    public record ReloadSummary(boolean configReloaded, boolean localesReloaded, int reloadedFeatures) { }

    private static void initializeApi(STEMCraft plugin) {
        api = new STEMCraftAPIImpl(plugin);
    }
}

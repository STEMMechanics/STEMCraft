/* STEMCraft - Minecraft Plugin */
package dev.stemcraft.feature;

import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.Region;
import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.command.Command;
import dev.stemcraft.api.command.CommandContext;
import dev.stemcraft.api.model.SCRegion;
import dev.stemcraft.api.service.event.EventHandler;
import dev.stemcraft.api.util.chatmenu.ChatMenuUtil;
import dev.stemcraft.integration.worldedit.WorldEditModeProtection;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.WeatherType;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.projectiles.ProjectileSource;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Player-defined SCRegion protection and flags for both saved regions and
 * automatically discovered NamedRegions areas.
 */
public final class RegionsFeature extends BaseFeature {
    private static final String ADMIN_PERMISSION = "stemcraft.region.admin";
    private static final String CREATE_PERMISSION = "stemcraft.region.create";
    private static final String ENTITY_USE = "entity-use";
    private static final NamespacedKey CREATIVE_ENTITY_EXEMPTION = Objects.requireNonNull(
        NamespacedKey.fromString("stemcraft:region-entity-use"));
    private static final Pattern ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_.-]{0,39}$");
    private static final Pattern AREA_TYPE_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-]{0,63}$");
    private static final List<String> FLAGS = List.of(
        "build", "block-break", "block-place", "use", ENTITY_USE, "chest-access", "pvp",
        "mob-spawning", "natural-spawning", "command-spawning", "damage-animals", "entry", "fall-damage", "fire-spread",
        "tnt", "creeper-explosion", "other-explosion", "item-drop", "item-pickup",
        "game-mode", "weather-lock", "time-lock"
    );
    private static final Set<String> STATE_FLAGS = Set.of(
        "build", "block-break", "block-place", "use", ENTITY_USE, "chest-access", "pvp",
        "mob-spawning", "natural-spawning", "command-spawning", "damage-animals", "entry", "fall-damage", "fire-spread",
        "tnt", "creeper-explosion", "other-explosion", "item-drop", "item-pickup"
    );
    private static final List<String> WEATHER_VALUES = List.of("clear", "rain", "snow");

    private static final class ManagedRegion {
        final String id;
        String worldName;
        String shape;
        int priority;
        SCRegion geometry;
        final Map<String, String> flags = new LinkedHashMap<>();

        ManagedRegion(String id, String worldName, String shape, int priority, SCRegion geometry) {
            this.id = id;
            this.worldName = worldName;
            this.shape = shape;
            this.priority = priority;
            this.geometry = geometry;
        }

        boolean contains(Location location) {
            return geometry != null && geometry.contains(location);
        }
    }

    private record RegionSession(GameMode previousGameMode) { }
    private record FlagRule(int sourceRank, int priority, int specificity, long volume,
                            String targetId, String flagSource, String value) { }
    private record ResolvedTarget(ManagedRegion region, String areaId, String areaType, String label) {
        boolean isManualRegion() { return region != null; }
        boolean isSpecificArea() { return areaId != null; }
        boolean isAreaType() { return areaType != null; }
    }

    private final Map<String, ManagedRegion> regions = new LinkedHashMap<>();
    private final Map<String, Map<String, String>> areaFlags = new HashMap<>();
    private final Map<String, Map<String, String>> areaTypeFlags = new HashMap<>();
    private final Map<UUID, RegionSession> playerSessions = new HashMap<>();
    private final Set<UUID> applyingGameMode = new HashSet<>();
    private final Set<UUID> weatherLockedPlayers = new HashSet<>();
    private final RegionTimeLock regionTime = new RegionTimeLock();
    private final Map<UUID, WeatherType> appliedWeather = new HashMap<>();
    private final List<Listener> listeners = new ArrayList<>();
    private final List<Permission> permissions = new ArrayList<>();
    private final java.util.function.Supplier<NamedRegions> namedRegionSource;
    private Command command;
    private WorldEditModeProtection worldEditModeProtection;
    private long maxRegionVolume = 100_000L;

    public RegionsFeature(STEMCraftAPI api) {
        this(api, () -> STEMCraft.getPlugin().feature(NamedRegions.class));
    }

    RegionsFeature(STEMCraftAPI api, java.util.function.Supplier<NamedRegions> namedRegionSource) {
        super(api);
        this.namedRegionSource = namedRegionSource;
    }

    @Override
    public void onEnable() {
        maxRegionVolume = Math.max(1L, getConfigSection().getLong("max-region-volume", 100_000L));
        registerPermission(CREATE_PERMISSION, "Create player-defined regions", PermissionDefault.FALSE);
        registerPermission(ADMIN_PERMISSION, "Create, update, and manage regions and area flags", PermissionDefault.OP);
        createTables();
        loadRegions();
        reloadAreaFlags();
        loadPlayerSessions();
        registerTabCompletion(this::namedAreas);
        registerCommand();
        registerProtectionEvents();
        registerCreativeEntityExemption();
        if (Bukkit.getPluginManager().getPlugin("WorldEdit") != null
                || Bukkit.getPluginManager().getPlugin("FastAsyncWorldEdit") != null) {
            worldEditModeProtection = new WorldEditModeProtection(this);
            worldEditModeProtection.start();
        }
        listen(WorldLoadEvent.class, event -> attachWorld(event.getWorld()), EventPriority.NORMAL, true);
        listen(PlayerJoinEvent.class, event -> api.tasks().runLater(1L, () -> updatePlayerContext(event.getPlayer())), EventPriority.MONITOR, true);
        listen(PlayerQuitEvent.class, event -> {
            clearPlayerWeather(event.getPlayer());
            regionTime.clear(event.getPlayer());
        }, EventPriority.MONITOR, true);
        listen(PlayerChangedWorldEvent.class, event -> api.tasks().runLater(1L, () -> updatePlayerContext(event.getPlayer())), EventPriority.MONITOR, true);
        listen(PlayerGameModeChangeEvent.class, event -> {
            if (!applyingGameMode.contains(event.getPlayer().getUniqueId()) && !event.isCancelled())
                api.tasks().runLater(1L, () -> updatePlayerContext(event.getPlayer()));
        }, EventPriority.MONITOR, true);
        for (World world : Bukkit.getWorlds()) attachWorld(world);
        refreshAllPlayers();
    }

    @Override
    public void onReload() {
        super.onReload();
        maxRegionVolume = Math.max(1L, getConfigSection().getLong("max-region-volume", 100_000L));
    }

    @Override
    public void onDisable() {
        api.protections().unregisterCreativeEntityInteractionExemption(CREATIVE_ENTITY_EXEMPTION);
        if (worldEditModeProtection != null) {
            worldEditModeProtection.close();
            worldEditModeProtection = null;
        }
        listeners.forEach(HandlerList::unregisterAll);
        listeners.clear();
        if (command != null) {
            command.unregister();
            command = null;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            restorePlayerGameMode(player);
            clearPlayerWeather(player);
            regionTime.clear(player);
        }
        permissions.forEach(Bukkit.getPluginManager()::removePermission);
        permissions.clear();
        regions.clear();
        areaFlags.clear();
        areaTypeFlags.clear();
        playerSessions.clear();
        applyingGameMode.clear();
        weatherLockedPlayers.clear();
        appliedWeather.clear();
    }

    private void registerPermission(String name, String description, PermissionDefault defaultValue) {
        if (Bukkit.getPluginManager().getPermission(name) != null) return;
        Permission permission = new Permission(name, description, defaultValue);
        Bukkit.getPluginManager().addPermission(permission);
        permissions.add(permission);
    }

    private <T extends org.bukkit.event.Event> void listen(Class<T> type,
                                                            EventHandler<T> callback,
                                                            EventPriority priority,
                                                            boolean ignoreCancelled) {
        listeners.add(api.events().register(type, callback, priority, ignoreCancelled));
    }

    private void createTables() {
        api.database().execute("""
            CREATE TABLE IF NOT EXISTS player_regions (
              id TEXT PRIMARY KEY,
              world_name TEXT NOT NULL,
              shape TEXT NOT NULL,
              priority INTEGER NOT NULL DEFAULT 0,
              created_at INTEGER NOT NULL
            )
            """);
        api.database().execute("DROP TABLE IF EXISTS player_region_members");
        migrateOwnerColumns();
        api.database().execute("""
            CREATE TABLE IF NOT EXISTS player_region_flags (
              region_id TEXT NOT NULL,
              flag TEXT NOT NULL,
              value TEXT NOT NULL,
              PRIMARY KEY(region_id, flag)
            )
            """);
        api.database().execute("""
            CREATE TABLE IF NOT EXISTS named_area_flags (
              area_id TEXT NOT NULL,
              flag TEXT NOT NULL,
              value TEXT NOT NULL,
              PRIMARY KEY(area_id, flag)
            )
            """);
        api.database().execute("""
            CREATE TABLE IF NOT EXISTS named_area_type_flags (
              area_type TEXT NOT NULL,
              flag TEXT NOT NULL,
              value TEXT NOT NULL,
              PRIMARY KEY(area_type, flag)
            )
            """);
        api.database().execute("""
            CREATE TABLE IF NOT EXISTS player_region_sessions (
              player_uuid TEXT PRIMARY KEY,
              previous_game_mode TEXT NOT NULL
            )
            """);
    }

    private void migrateOwnerColumns() {
        Set<String> columns = new HashSet<>();
        api.database().queryEach("PRAGMA table_info(player_regions)", null, rs -> columns.add(rs.getString("name")));
        if (!columns.contains("owner_uuid") && !columns.contains("owner_name")) return;

        boolean migrated = api.database().transaction(connection -> {
            try (var statement = connection.createStatement()) {
                statement.execute("DROP TABLE IF EXISTS player_regions_v2");
                statement.execute("CREATE TABLE player_regions_v2 ("
                    + "id TEXT PRIMARY KEY, world_name TEXT NOT NULL, shape TEXT NOT NULL, "
                    + "priority INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)");
                statement.execute("INSERT INTO player_regions_v2(id,world_name,shape,priority,created_at) "
                    + "SELECT id,world_name,shape,priority,created_at FROM player_regions");
                statement.execute("DROP TABLE player_regions");
                statement.execute("ALTER TABLE player_regions_v2 RENAME TO player_regions");
            }
        });
        if (!migrated) throw new IllegalStateException("Could not remove legacy region ownership data");
    }

    private void loadRegions() {
        regions.clear();
        api.database().queryEach("SELECT id,world_name,shape,priority FROM player_regions ORDER BY id", null, rs -> {
            try {
                String id = rs.getString("id");
                String worldName = rs.getString("world_name");
                World world = Bukkit.getWorld(worldName);
                SCRegion geometry = world == null ? null : SCRegion.fromString(rs.getString("shape"), world);
                regions.put(id, new ManagedRegion(id, worldName, rs.getString("shape"), rs.getInt("priority"), geometry));
            } catch (RuntimeException ex) {
                STEMCraft.getPlugin().getLogger().warning("Could not load player region: " + ex.getMessage());
            }
        });
        api.database().queryEach("SELECT region_id,flag,value FROM player_region_flags", null, rs -> {
            ManagedRegion region = regions.get(rs.getString("region_id"));
            String flag = normalizeFlag(rs.getString("flag"));
            if (region != null && FLAGS.contains(flag)) region.flags.put(flag, rs.getString("value"));
        });
    }

    private void loadPlayerSessions() {
        playerSessions.clear();
        api.database().queryEach("SELECT player_uuid,previous_game_mode FROM player_region_sessions", null, rs -> {
            try {
                playerSessions.put(UUID.fromString(rs.getString("player_uuid")),
                    new RegionSession(GameMode.valueOf(rs.getString("previous_game_mode"))));
            } catch (RuntimeException ex) {
                STEMCraft.getPlugin().getLogger().warning("Could not load a region player session: " + ex.getMessage());
            }
        });
    }

    void reloadAreaFlags() {
        areaFlags.clear();
        areaTypeFlags.clear();
        api.database().queryEach("SELECT area_id,flag,value FROM named_area_flags", null, rs ->
            areaFlags.computeIfAbsent(rs.getString("area_id"), ignored -> new LinkedHashMap<>())
                .put(normalizeFlag(rs.getString("flag")), rs.getString("value")));
        api.database().queryEach("SELECT area_type,flag,value FROM named_area_type_flags", null, rs ->
            areaTypeFlags.computeIfAbsent(rs.getString("area_type"), ignored -> new LinkedHashMap<>())
                .put(normalizeFlag(rs.getString("flag")), rs.getString("value")));
    }

    private void attachWorld(World world) {
        for (ManagedRegion region : regions.values()) {
            if (!region.worldName.equals(world.getName()) || region.geometry != null) continue;
            try {
                region.geometry = SCRegion.fromString(region.shape, world);
            } catch (RuntimeException ex) {
                STEMCraft.getPlugin().getLogger().warning(
                    "Could not restore region '" + region.id + "' in world '" + world.getName() + "': " + ex.getMessage());
            }
        }
    }

    void registerTabCompletion(java.util.function.Supplier<NamedRegions> namedRegions) {
        api.tabComplete().register("managed-region", (player, args, current) ->
            manualTargetSuggestions(player, current));
        api.tabComplete().register("managed-region-target", (player, args, current) -> {
            List<String> targets = new ArrayList<>(manualTargetSuggestions(player, current));
            NamedRegions areas = namedRegions.get();
            if (areas != null) targets.addAll(areas.regionTargetSuggestions(current));
            return targets.stream().distinct().sorted().toList();
        });
        api.tabComplete().register("managed-region-page", (player, args, current) ->
            java.util.stream.IntStream.rangeClosed(1, Math.max(1, (regions.size() + 7) / 8))
                .mapToObj(Integer::toString).toList());
        api.tabComplete().register("managed-region-flag", (player, args, current) ->
            matchingPrefix(FLAGS, current));
        api.tabComplete().register("managed-region-flag-value", (player, args, current) ->
            args.length == 0 ? List.of() : matchingPrefix(flagValues(normalizeFlag(args[0])), current));
    }

    private static List<String> matchingPrefix(List<String> values, String input) {
        String prefix = input.toLowerCase(Locale.ROOT);
        return values.stream().filter(value -> value.startsWith(prefix)).toList();
    }

    private List<String> manualTargetSuggestions(Player player, String current) {
        var targets = new ArrayList<>(regions.keySet());
        if (player != null) targets.add("~");
        String prefix = current.toLowerCase(Locale.ROOT);
        return targets.stream().filter(target -> target.startsWith(prefix)).sorted().toList();
    }

    private static List<String> flagValues(String flag) {
        if (STATE_FLAGS.contains(flag)) return List.of("allow", "deny", "unset");
        return switch (flag) {
            case "game-mode" -> List.of("survival", "creative", "adventure", "spectator", "unset");
            case "weather-lock" -> List.of("clear", "rain", "snow", "unset");
            case "time-lock" -> List.of("day", "noon", "night", "midnight", "unset");
            default -> List.of();
        };
    }

    private void registerCommand() {
        command = regionCommandBuilder(api)
            .executor((unused, cmd, ctx) -> execute(ctx))
            .register(STEMCraft.getPlugin());
    }

    static dev.stemcraft.api.command.CommandBuilder regionCommandBuilder(dev.stemcraft.api.STEMCraftAPI api) {
        var builder = api.commands().create("region")
            .aliases("rg")
            .ignoreArg(1) // Preserve area:id:... and area:type:... targets.
            .ignoreArg(2) // Preserve negative priorities as numbers, not command flags.
            .description("Create SCRegion protections and set region or area flags.")
            .usage("/region <list|here|info|flags|flag|create|update|priority|select|remove|help>");
        for (String action : List.of("create", "here", "help"))
            builder.tabCompletion(action);
        for (String action : List.of("update", "remove", "priority", "select"))
            builder.tabCompletion(action, "{managed-region}");
        for (String action : List.of("info", "flags", "flag"))
            builder.tabCompletion(action, "{managed-region-target}");
        return builder.tabCompletion("list", "{managed-region-page}")
            // Do not require a target to be in the suggestion list; exact IDs, explicit selectors
            // and current-location targets can all be entered directly.
            .tabCompletion("flag", "", "{managed-region-flag}")
            .tabCompletion("flag", "", "", "{managed-region-flag-value:$2}")
            .tabCompletion("priority", "", "0")
            .tabCompletion("priority", "", "10")
            .tabCompletion("priority", "", "100");
    }

    void execute(CommandContext ctx) {
        String action = ctx.getArg(0, "help").toLowerCase(Locale.ROOT);
        switch (action) {
            case "create", "define", "claim" -> create(ctx);
            case "update", "redefine" -> update(ctx);
            case "remove", "delete" -> remove(ctx);
            case "list" -> showList(ctx);
            case "info" -> {
                if (ctx.getArg(1) == null) showCurrentContext(ctx);
                else showInfo(ctx);
            }
            case "here" -> showCurrentContext(ctx);
            case "flags" -> showFlags(ctx);
            case "flag" -> setFlag(ctx);
            case "priority" -> setPriority(ctx);
            case "gamemode", "game-mode" -> setShortcutFlag(ctx, "game-mode");
            case "weather", "weather-lock" -> setShortcutFlag(ctx, "weather-lock");
            case "select", "sel" -> select(ctx);
            default -> showHelp(ctx);
        }
    }

    private void create(CommandContext ctx) {
        requirePlayer(ctx);
        String id = normalizeId(ctx.getArg(1, ""));
        if (!ID_PATTERN.matcher(id).matches())
            ctx.returnError("Region IDs must start with a letter or number and contain only letters, numbers, dots, dashes, or underscores (up to 40 characters).");
        if (regions.containsKey(id)) ctx.returnError("A region with that ID already exists.");
        Player player = ctx.asPlayer();
        if (!isAdmin(ctx.getSender()) && !player.hasPermission(CREATE_PERMISSION)) ctx.returnError("COMMAND_NO_PERMISSION");
        SCRegion selection = requireSelection(ctx, player);
        validateSelection(ctx, selection, null, player);
        ManagedRegion region = new ManagedRegion(id, selection.getWorld().getName(), selection.toString(), 0, selection.copy());
        region.flags.put("build", "deny");
        persistRegion(region);
        persistFlag(region.id, "build", "deny");
        regions.put(id, region);
        api.selections().showRegion(player, selection);
        ctx.returnSuccess("Created protected region '" + id + "' from your WorldEdit selection.");
    }

    private void update(CommandContext ctx) {
        requirePlayer(ctx);
        ManagedRegion region = requireManage(ctx, ctx.getArg(1, ""));
        SCRegion selection = requireSelection(ctx, ctx.asPlayer());
        validateSelection(ctx, selection, region.id, ctx.asPlayer());
        region.geometry = selection.copy();
        persistGeometry(region);
        api.selections().showRegion(ctx.asPlayer(), selection);
        refreshAllPlayers();
        ctx.returnSuccess("Updated the WorldEdit bounds for region '" + region.id + "'.");
    }

    private void validateSelection(CommandContext ctx, SCRegion selection, String replacingId, Player player) {
        World world = selection.getWorld();
        if (world == null || !world.equals(player.getWorld()))
            ctx.returnError("The WorldEdit selection must be in your current world.");
        if (!selection.isCuboid() && !selection.isPolygon())
            ctx.returnError("Only cuboid and polygon WorldEdit selections can be saved as regions.");
        long volume = selection.getRegion().getVolume();
        if (volume > maxRegionVolume && !isAdmin(ctx.getSender()))
            ctx.returnError("That selection is too large. The limit is " + maxRegionVolume + " blocks.");
    }

    private void remove(CommandContext ctx) {
        ManagedRegion region = requireManage(ctx, ctx.getArg(1, ""));
        regions.remove(region.id);
        api.database().update("DELETE FROM player_region_flags WHERE region_id=?", ps -> ps.setString(1, region.id));
        api.database().update("DELETE FROM player_regions WHERE id=?", ps -> ps.setString(1, region.id));
        refreshAllPlayers();
        ctx.returnSuccess("Removed region '" + region.id + "'.");
    }

    private void showList(CommandContext ctx) {
        List<ManagedRegion> found = regions.values().stream().sorted(Comparator.comparing(region -> region.id)).toList();
        if (found.isEmpty()) {
            renderMenu(ctx, "Player regions", "region list", 1,
                List.of(Component.text("No player regions.", NamedTextColor.GRAY)));
            return;
        }
        int page = ChatMenuUtil.getPageFromArgs(ctx.args(), 1, 1);
        ChatMenuUtil.render(ctx.getSender(), "Player regions", "region list", page, found.size(),
            (start, count, interactive) -> {
                List<Component> rows = new ArrayList<>();
                for (int i = start; i < start + count; i++) {
                    ManagedRegion region = found.get(i);
                    Component row = Component.text(region.id, NamedTextColor.GOLD)
                        .append(Component.text(" — " + region.worldName + " — priority " + region.priority, NamedTextColor.GRAY));
                    if (interactive) {
                        row = row.append(Component.space())
                            .append(link("[Info]", ClickEvent.runCommand("/region info " + region.id), "View this region"));
                        if (isAdmin(ctx.getSender())) row = row.append(Component.space())
                            .append(link("[Select]", ClickEvent.runCommand("/region select " + region.id), "Select its bounds in WorldEdit"));
                    }
                    rows.add(row);
                }
                return rows;
            }, "No player regions have been defined.");
    }

    private void showInfo(CommandContext ctx) {
        ResolvedTarget target = resolveTarget(ctx, ctx.getArg(1, "~"), true);
        if (target == null) {
            ctx.returnError("No region or area found for that target.");
            return;
        }
        String token = targetLabelForCommand(target);
        String world = target.isManualRegion() ? target.region.worldName : areaWorld(target.areaId);
        String geometry = target.isManualRegion() ? bounds(target.region.geometry) : areaBounds(target.areaId);
        int flagCount = readTargetFlags(target).size();
        List<Component> rows = new ArrayList<>();
        Component name = Component.text(target.label, NamedTextColor.GOLD);
        if (target.isSpecificArea()) name = name.hoverEvent(HoverEvent.showText(Component.text("ID: " + target.areaId)));
        rows.add(name);
        if (world != null) rows.add(Component.text("World: " + world, NamedTextColor.GRAY));
        if (geometry != null) rows.add(Component.text("Bounds: " + geometry, NamedTextColor.GRAY));
        if (target.isManualRegion()) rows.add(Component.text("Priority: " + target.region.priority, NamedTextColor.GRAY));
        Component flags = Component.text("Flags set: " + flagCount, NamedTextColor.GRAY);
        if (ctx.isPlayer()) flags = flags.append(Component.space())
            .append(link("[Flags]", ClickEvent.runCommand("/region flags " + token), "View or edit flags"));
        rows.add(flags);
        if (ctx.isPlayer() && canManage(ctx.getSender(), target)) {
            Component actions = link("[Set flag]", ClickEvent.suggestCommand("/region flag " + token + " "), "Choose a flag and value");
            if (target.isManualRegion()) {
                actions = actions.append(Component.space())
                    .append(link("[Select]", ClickEvent.runCommand("/region select " + token), "Select its bounds in WorldEdit"))
                    .append(Component.space())
                    .append(link("[Update]", ClickEvent.suggestCommand("/region update " + token), "Use your WorldEdit selection"))
                    .append(Component.space())
                    .append(link("[Priority]", ClickEvent.suggestCommand("/region priority " + token + " "), "Set overlap priority"));
            } else if (target.isSpecificArea() && dev.stemcraft.permission.PlayerCommandAccess.namedRegion(
                ctx.getSender(), List.of("rename"))) {
                actions = actions.append(Component.space())
                    .append(link("[Rename]", ClickEvent.suggestCommand("/area rename " + target.areaId + " "), "Enter a name"));
            }
            rows.add(actions);
        }
        renderMenu(ctx, "Region info", "region info " + token, 1, rows);
    }

    private void showCurrentContext(CommandContext ctx) {
        requirePlayer(ctx);
        Player player = ctx.asPlayer();
        Location location = player.getLocation();
        List<ManagedRegion> manualRegions = regions.values().stream()
            .filter(region -> region.contains(location))
            .sorted(Comparator.comparingInt((ManagedRegion region) -> region.priority).reversed()
                .thenComparingLong(region -> region.geometry.getRegion().getVolume())
                .thenComparing(region -> region.id))
            .toList();
        List<NamedRegions.Area> automaticAreas = areasAt(location);

        List<Component> rows = new ArrayList<>();
        rows.add(Component.text(location.getWorld().getName() + " "
            + location.getBlockX() + ", " + location.getBlockY() + ", " + location.getBlockZ(), NamedTextColor.GRAY));
        rows.add(Component.text("At this spot", NamedTextColor.AQUA));
        if (manualRegions.isEmpty() && automaticAreas.isEmpty()) {
            rows.add(Component.text("No regions or areas.", NamedTextColor.GRAY));
        }
        for (ManagedRegion region : manualRegions) {
            rows.add(Component.text(region.id + " (priority " + region.priority + ") ", NamedTextColor.GRAY)
                .append(link("[Info]", ClickEvent.runCommand("/region info " + region.id), "View region")));
        }
        for (NamedRegions.Area area : automaticAreas) {
            rows.add(Component.text(area.name() + " ", NamedTextColor.GRAY)
                .append(link("[Info]", ClickEvent.runCommand("/region info area:id:" + area.id()), "View area: " + area.id())));
        }

        rows.add(Component.text("Active flags", NamedTextColor.AQUA));
        int appliedFlags = 0;
        for (String flag : FLAGS) {
            String fallback = Set.of("block-break", "block-place", "use", "chest-access").contains(flag)
                ? "build" : null;
            FlagRule rule = effectiveRule(location, flag, fallback);
            if (rule == null) continue;
            String token = switch (rule.sourceRank) {
                case 3 -> rule.targetId;
                case 1 -> "area:type:" + rule.targetId;
                default -> "area:id:" + rule.targetId;
            };
            String inherited = rule.flagSource.equals(flag) ? "" : "; inherited from " + rule.flagSource;
            rows.add(Component.text(flag + ": " + rule.value + " ", NamedTextColor.GRAY)
                .append(link("[Source]", ClickEvent.runCommand("/region flags " + token), "From " + token + inherited)));
            appliedFlags++;
        }
        if (appliedFlags == 0) rows.add(Component.text("No active flags.", NamedTextColor.GRAY));
        int page = ctx.getArg(0, "").equalsIgnoreCase("here") ? ChatMenuUtil.getPageFromArgs(ctx.args(), 1, 1) : 1;
        renderMenu(ctx, "Region here", "region here", page, rows);
    }

    private void showFlags(CommandContext ctx) {
        ResolvedTarget target = resolveTarget(ctx, ctx.getArg(1, "~"), true);
        if (target == null) {
            ctx.returnError("Unknown region or area.");
            return;
        }
        String token = targetLabelForCommand(target);
        Map<String, String> flags = readTargetFlags(target);
        List<Component> rows = new ArrayList<>();
        Component heading = Component.text(target.label, NamedTextColor.GOLD);
        if (ctx.isPlayer()) heading = heading.append(Component.space())
            .append(link("[Info]", ClickEvent.runCommand("/region info " + token), "View this target"));
        rows.add(heading);
        // Active flags first, so settings are visible without paging through the unset defaults.
        var ordered = new ArrayList<>(FLAGS);
        ordered.sort(Comparator.comparing(flag -> !flags.containsKey(flag)));
        for (String flag : ordered) {
            Component row = Component.text(flag + ": " + flags.getOrDefault(flag, "unset"), NamedTextColor.GRAY);
            if (ctx.isPlayer() && canManage(ctx.getSender(), target)) row = row.append(Component.space())
                .append(link("[Edit]", ClickEvent.suggestCommand("/region flag " + token + " " + flag + " "),
                    "Use " + acceptedValues(flag)));
            rows.add(row);
        }
        int page = ctx.args().size() > 2 ? ChatMenuUtil.getPageFromArgs(ctx.args(), 2, 1) : 1;
        renderMenu(ctx, "Region flags", "region flags " + token, page, rows);
    }

    private void renderMenu(CommandContext ctx, String title, String command, int page, List<Component> rows) {
        ChatMenuUtil.render(ctx.getSender(), title, command, page, rows.size(),
            (start, count, interactive) -> rows.subList(start, start + count), "Nothing to show.");
    }

    private Map<String, String> readTargetFlags(ResolvedTarget target) {
        Map<String, String> flags = new LinkedHashMap<>();
        if (target.region != null) flags.putAll(target.region.flags);
        else if (target.areaId != null) flags.putAll(areaFlags.getOrDefault(target.areaId, Map.of()));
        else if (target.areaType != null) flags.putAll(areaTypeFlags.getOrDefault(target.areaType, Map.of()));
        return flags;
    }

    private void setFlag(CommandContext ctx) {
        ResolvedTarget target = resolveTarget(ctx, ctx.getArg(1, ""), true);
        if (target == null) {
            ctx.returnError("Unknown region, area ID, slug, or area type.");
            return;
        }
        if (!canManage(ctx.getSender(), target)) {
            ctx.returnError("COMMAND_NO_PERMISSION");
            return;
        }
        String flag = normalizeFlag(ctx.getArg(2, ""));
        if (!FLAGS.contains(flag)) {
            ctx.returnError("Unknown flag. See /region flags " + targetLabelForCommand(target) + ".");
            return;
        }
        String value = normalizeValue(flag, ctx.getArg(3, ""));
        if (value == null) {
            ctx.returnError("Invalid value for " + flag + ". Use " + acceptedValues(flag) + ".");
            return;
        }

        if (target.region != null) {
            setStoredFlag("player_region_flags", "region_id", target.region.id, flag, value);
            if (value.equals("unset")) target.region.flags.remove(flag); else target.region.flags.put(flag, value);
        } else if (target.areaId != null) {
            setStoredFlag("named_area_flags", "area_id", target.areaId, flag, value);
            updateCachedFlag(areaFlags, target.areaId, flag, value);
        } else {
            setStoredFlag("named_area_type_flags", "area_type", target.areaType, flag, value);
            updateCachedFlag(areaTypeFlags, target.areaType, flag, value);
        }
        refreshAllPlayers();
        ctx.returnSuccess("Set " + flag + " to " + value + " for " + target.label + ".");
    }

    private void setStoredFlag(String table, String keyColumn, String key, String flag, String value) {
        if (value.equals("unset")) {
            api.database().update("DELETE FROM " + table + " WHERE " + keyColumn + "=? AND flag=?", ps -> {
                ps.setString(1, key);
                ps.setString(2, flag);
            });
        } else {
            api.database().update("INSERT OR REPLACE INTO " + table + "(" + keyColumn + ",flag,value) VALUES(?,?,?)", ps -> {
                ps.setString(1, key);
                ps.setString(2, flag);
                ps.setString(3, value);
            });
        }
    }

    private void updateCachedFlag(Map<String, Map<String, String>> cache, String target, String flag, String value) {
        if (value.equals("unset")) {
            Map<String, String> flags = cache.get(target);
            if (flags != null) {
                flags.remove(flag);
                if (flags.isEmpty()) cache.remove(target);
            }
        } else cache.computeIfAbsent(target, ignored -> new LinkedHashMap<>()).put(flag, value);
    }

    private void setShortcutFlag(CommandContext ctx, String flag) {
        String value = ctx.getArg(2, "");
        ResolvedTarget target = resolveTarget(ctx, ctx.getArg(1, ""), true);
        if (target == null) {
            ctx.returnError("Unknown region, area ID, slug, or area type.");
            return;
        }
        if (!canManage(ctx.getSender(), target)) {
            ctx.returnError("COMMAND_NO_PERMISSION");
            return;
        }
        value = normalizeValue(flag, value);
        if (value == null) {
            ctx.returnError("Invalid value. Use " + acceptedValues(flag) + ".");
            return;
        }
        String key = target.region != null ? target.region.id : target.areaId != null ? target.areaId : target.areaType;
        String table = target.region != null ? "player_region_flags"
            : target.areaId != null ? "named_area_flags" : "named_area_type_flags";
        String keyColumn = target.region != null ? "region_id" : target.areaId != null ? "area_id" : "area_type";
        setStoredFlag(table, keyColumn, key, flag, value);
        if (target.region != null) {
            if (value.equals("unset")) target.region.flags.remove(flag); else target.region.flags.put(flag, value);
        } else if (target.areaId != null) updateCachedFlag(areaFlags, target.areaId, flag, value);
        else updateCachedFlag(areaTypeFlags, target.areaType, flag, value);
        refreshAllPlayers();
        ctx.returnSuccess("Set " + flag + " to " + value + " for " + target.label + ".");
    }

    private void setPriority(CommandContext ctx) {
        ManagedRegion region = requireManage(ctx, ctx.getArg(1, ""));
        int priority;
        try {
            priority = Integer.parseInt(ctx.getArg(2, ""));
        } catch (NumberFormatException ex) {
            ctx.returnError("Priority must be a whole number.");
            return;
        }
        region.priority = priority;
        api.database().update("UPDATE player_regions SET priority=? WHERE id=?", ps -> {
            ps.setInt(1, priority);
            ps.setString(2, region.id);
        });
        refreshAllPlayers();
        ctx.returnSuccess("Priority for region '" + region.id + "' is now " + priority + ".");
    }

    private void select(CommandContext ctx) {
        requirePlayer(ctx);
        ManagedRegion region = requireManage(ctx, ctx.getArg(1, "~"));
        if (region.geometry == null) {
            ctx.returnError("That region's world is not loaded.");
            return;
        }
        api.selections().setWorldEditSelection(ctx.asPlayer(), region.geometry);
        api.selections().showRegion(ctx.asPlayer(), region.geometry);
        ctx.returnSuccess("Loaded region '" + region.id + "' into your WorldEdit selection.");
    }

    private ManagedRegion requireManage(CommandContext ctx, String id) {
        ResolvedTarget target = resolveTarget(ctx, id, true);
        if (target == null || target.region == null) ctx.returnError("Unknown player-defined region.");
        if (!isAdmin(ctx.getSender())) ctx.returnError("COMMAND_NO_PERMISSION");
        return target.region;
    }

    private boolean canManage(CommandSender sender, ResolvedTarget target) {
        return isAdmin(sender);
    }

    private boolean isAdmin(CommandSender sender) {
        return !(sender instanceof Player) || sender.hasPermission(ADMIN_PERMISSION)
            || sender.hasPermission("stemcraft.command.region");
    }

    private void requirePlayer(CommandContext ctx) {
        if (!ctx.isPlayer()) ctx.returnError("This command can only be run by a player.");
    }

    private SCRegion requireSelection(CommandContext ctx, Player player) {
        SCRegion selection = api.selections().getWorldEditSelection(player);
        if (selection == null) ctx.returnError("No WorldEdit selection found. Make a selection first.");
        return selection;
    }

    private void persistRegion(ManagedRegion region) {
        api.database().update("""
            INSERT OR REPLACE INTO player_regions(id,world_name,shape,priority,created_at)
            VALUES(?,?,?,?,COALESCE((SELECT created_at FROM player_regions WHERE id=?),?))
            """, ps -> {
            ps.setString(1, region.id);
            ps.setString(2, region.worldName);
            ps.setString(3, region.shape);
            ps.setInt(4, region.priority);
            ps.setString(5, region.id);
            ps.setLong(6, System.currentTimeMillis());
        });
    }

    private void persistGeometry(ManagedRegion region) {
        region.shape = region.geometry.toString();
        region.worldName = region.geometry.getWorld().getName();
        api.database().update("UPDATE player_regions SET world_name=?,shape=? WHERE id=?", ps -> {
            ps.setString(1, region.worldName);
            ps.setString(2, region.shape);
            ps.setString(3, region.id);
        });
    }

    private void persistFlag(String regionId, String flag, String value) {
        setStoredFlag("player_region_flags", "region_id", regionId, flag, value);
    }

    private ResolvedTarget resolveTarget(CommandContext ctx, String requested, boolean allowCurrent) {
        String token = requested == null ? "" : requested.trim();
        if (token.isEmpty() || token.equals("~")) {
            if (!allowCurrent) return null;
            requirePlayer(ctx);
            Location location = ctx.asPlayer().getLocation();
            ManagedRegion region = bestManualRegion(location);
            if (region != null) return new ResolvedTarget(region, null, null, region.id);
            NamedRegions.Area area = currentArea(location);
            return area == null ? null : new ResolvedTarget(null, area.id(), null, area.name());
        }

        String lower = token.toLowerCase(Locale.ROOT);
        ManagedRegion manual = regions.get(lower);
        if (manual != null) return new ResolvedTarget(manual, null, null, manual.id);

        if (!lower.startsWith("area:")) return null;
        String selector = token.substring(5);
        if (selector.isBlank()) return null;
        NamedRegions feature = namedAreas();
        if (feature == null) return null;

        if (selector.regionMatches(true, 0, "type:", 0, 5)) {
            String type = feature.normalizeAreaType(selector.substring(5));
            return AREA_TYPE_PATTERN.matcher(type).matches()
                ? new ResolvedTarget(null, null, type, "area type " + type) : null;
        }
        if (selector.regionMatches(true, 0, "id:", 0, 3)) {
            NamedRegions.Area area = feature.findAreaById(selector.substring(3));
            return area == null ? null : new ResolvedTarget(null, area.id(), null, area.name());
        }
        if (selector.regionMatches(true, 0, "name:", 0, 5)) {
            NamedRegions.Area area = feature.findAreaBySlug(selector.substring(5));
            return area == null ? null : new ResolvedTarget(null, area.id(), null, area.name());
        }
        NamedRegions.Area area = feature.findAreaReference(selector);
        if (area != null) return new ResolvedTarget(null, area.id(), null, area.name());
        String type = feature.normalizeAreaType(selector);
        return feature.hasAreaType(type) ? new ResolvedTarget(null, null, type, "area type " + type) : null;
    }

    private ManagedRegion bestManualRegion(Location location) {
        return regions.values().stream().filter(region -> region.contains(location))
            .max(Comparator.comparingInt((ManagedRegion region) -> region.priority)
                .thenComparingLong(region -> -region.geometry.getRegion().getVolume())
                .thenComparing(region -> region.id, Comparator.reverseOrder()))
            .orElse(null);
    }

    private NamedRegions.Area currentArea(Location location) {
        NamedRegions feature = namedAreas();
        return feature == null ? null : feature.areaAt(location);
    }

    private List<NamedRegions.Area> areasAt(Location location) {
        NamedRegions feature = namedAreas();
        return feature == null ? List.of() : feature.areasAt(location);
    }

    private NamedRegions namedAreas() {
        return namedRegionSource.get();
    }

    private String areaWorld(String id) {
        NamedRegions.Area area = namedAreas() == null ? null : namedAreas().findAreaById(id);
        return area == null ? null : area.world();
    }

    private String areaBounds(String id) {
        NamedRegions.Area area = namedAreas() == null ? null : namedAreas().findAreaById(id);
        if (area == null) return null;
        return area.minX() + "," + area.minY() + "," + area.minZ()
            + " to " + area.maxX() + "," + area.maxY() + "," + area.maxZ();
    }

    private String targetLabelForCommand(ResolvedTarget target) {
        if (target.region != null) return target.region.id;
        if (target.areaId != null) return "area:id:" + target.areaId;
        return "area:type:" + target.areaType;
    }

    private String normalizeValue(String flag, String raw) {
        String value = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
        if (STATE_FLAGS.contains(flag)) {
            return switch (value) {
                case "allow", "true", "yes" -> "allow";
                case "deny", "false", "no" -> "deny";
                case "unset", "none" -> "unset";
                default -> null;
            };
        }
        if (flag.equals("game-mode")) {
            return switch (value) {
                case "survival", "creative", "adventure", "spectator", "unset", "none" -> value.equals("none") ? "unset" : value;
                default -> null;
            };
        }
        if (flag.equals("time-lock")) {
            if (value.equals("unset") || value.equals("none")) return "unset";
            Long ticks = RegionTimeLock.parse(value);
            return ticks == null ? null : Long.toString(ticks);
        }
        if (flag.equals("weather-lock")) {
            return switch (value) {
                case "clear", "rain", "snow" -> value;
                case "unset", "none" -> "unset";
                default -> null;
            };
        }
        return null;
    }

    private String acceptedValues(String flag) {
        if (STATE_FLAGS.contains(flag)) return "allow, deny, or unset";
        if (flag.equals("game-mode")) return "survival, creative, adventure, spectator, or unset";
        if (flag.equals("weather-lock")) return "clear, rain, snow, or unset";
        if (flag.equals("time-lock")) return "day, noon, night, midnight, 0–23999, or unset";
        return "a valid value";
    }

    private static String normalizeFlag(String flag) {
        return flag == null ? "" : flag.toLowerCase(Locale.ROOT).replace('_', '-');
    }

    void registerCreativeEntityExemption() {
        api.protections().registerCreativeEntityInteractionExemption(CREATIVE_ENTITY_EXEMPTION, (player, entity) -> {
            Location origin = player.getLocation();
            Location target = entity.getLocation();
            return origin.getWorld() != null && origin.getWorld().equals(target.getWorld())
                && "allow".equals(effectiveValue(origin, ENTITY_USE))
                && "allow".equals(effectiveValue(target, ENTITY_USE));
        });
    }

    void registerProtectionEvents() {
        listen(BlockBreakEvent.class, event -> {
            Location target = event.getBlock().getLocation();
            if (crossesEditBoundary(event.getPlayer(), target) || denied(target, event.getPlayer(), "block-break", "build"))
                event.setCancelled(true);
        }, EventPriority.HIGH, true);
        listen(BlockPlaceEvent.class, event -> {
            Player player = event.getPlayer();
            Location target = event.getBlockPlaced().getLocation();
            if (crossesEditBoundary(player, target) || denied(target, player, "block-place", "build")
                || (event instanceof BlockMultiPlaceEvent multi && multi.getReplacedBlockStates().stream()
                    .map(org.bukkit.block.BlockState::getLocation)
                    .anyMatch(location -> crossesEditBoundary(player, location)))) {
                event.setCancelled(true);
            }
        }, EventPriority.HIGH, true);
        listen(PlayerInteractEvent.class, event -> {
            var block = event.getClickedBlock();
            Location location = block == null ? event.getPlayer().getLocation() : block.getLocation();
            // Placement is checked against the actual placed block above. Only deny use of the
            // clicked block here so a player may place on their side against a block on the other.
            if (block != null && crossesEditBoundary(event.getPlayer(), location)) {
                event.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
                // Axes, hoes and shovels act on the clicked block through item use.
                // Keep actual block placement (including against a face across the border)
                // for BlockPlaceEvent to decide.
                if (event.getItem() == null || !event.getItem().getType().isBlock()) {
                    event.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
                }
            }
            if (denied(location, event.getPlayer(), "use", "build")) event.setCancelled(true);
        }, EventPriority.HIGH, true);
        listen(PlayerInteractEntityEvent.class, event -> {
            Location location = event.getRightClicked().getLocation();
            if (crossesEditBoundary(event.getPlayer(), location)
                || denied(location, event.getPlayer(), "use", "build")
                || denied(location, event.getPlayer(), ENTITY_USE, null))
                event.setCancelled(true);
        }, EventPriority.HIGH, true);
        listen(PlayerBucketFillEvent.class, event -> {
            if (crossesEditBoundary(event.getPlayer(), event.getBlock().getLocation())) event.setCancelled(true);
        }, EventPriority.HIGH, true);
        listen(PlayerBucketEmptyEvent.class, event -> {
            if (crossesEditBoundary(event.getPlayer(), event.getBlock().getLocation())) event.setCancelled(true);
        }, EventPriority.HIGH, true);
        listen(InventoryOpenEvent.class, event -> {
            if (!(event.getPlayer() instanceof Player player)) return;
            if (inventoryDenied(player, event.getInventory())) event.setCancelled(true);
        }, EventPriority.HIGH, true);
        listen(InventoryClickEvent.class, event -> {
            if (event.getWhoClicked() instanceof Player player && inventoryDenied(player, event.getView().getTopInventory()))
                event.setCancelled(true);
        }, EventPriority.HIGH, true);
        listen(InventoryDragEvent.class, event -> {
            if (event.getWhoClicked() instanceof Player player && inventoryDenied(player, event.getView().getTopInventory()))
                event.setCancelled(true);
        }, EventPriority.HIGH, true);
        listen(PlayerDropItemEvent.class, event -> {
            if (denied(event.getPlayer().getLocation(), event.getPlayer(), "item-drop", null)) event.setCancelled(true);
        }, EventPriority.HIGH, true);
        listen(EntityPickupItemEvent.class, event -> {
            if (event.getEntity() instanceof Player player && denied(player.getLocation(), player, "item-pickup", null))
                event.setCancelled(true);
        }, EventPriority.HIGH, true);
        listen(EntityDamageByEntityEvent.class, this::onDamage, EventPriority.HIGH, true);
        listen(EntityDamageEvent.class, event -> {
            if (event.getCause() == EntityDamageEvent.DamageCause.FALL
                && event.getEntity() instanceof Player player
                && denied(player.getLocation(), player, "fall-damage", null)) event.setCancelled(true);
        }, EventPriority.HIGH, true);
        listen(CreatureSpawnEvent.class, event -> {
            String flag = spawnFlag(event.getSpawnReason());
            String fallback = flag.equals("mob-spawning") ? null : "mob-spawning";
            if (denied(event.getLocation(), null, flag, fallback)) event.setCancelled(true);
        }, EventPriority.HIGH, true);
        listen(BlockSpreadEvent.class, event -> {
            if (event.getNewState().getType().name().equals("FIRE")
                && denied(event.getBlock().getLocation(), null, "fire-spread", null)) event.setCancelled(true);
        }, EventPriority.HIGH, true);
        listen(EntityExplodeEvent.class, event -> {
            String flag = switch (event.getEntity().getType()) {
                case CREEPER -> "creeper-explosion";
                case TNT -> "tnt";
                default -> "other-explosion";
            };
            if (denied(event.getLocation(), null, flag, null)) event.setCancelled(true);
        }, EventPriority.HIGH, true);
        listen(BlockExplodeEvent.class, event -> {
            if (denied(event.getBlock().getLocation(), null, "other-explosion", null)) event.setCancelled(true);
        }, EventPriority.HIGH, true);
        listen(PlayerMoveEvent.class, this::onMoveProtection, EventPriority.HIGH, true);
        listen(PlayerMoveEvent.class, this::onMoveContext, EventPriority.MONITOR, true);
        listen(PlayerTeleportEvent.class, this::onMoveContext, EventPriority.MONITOR, true);
        listen(PlayerRespawnEvent.class, event -> api.tasks().runLater(1L, () -> updatePlayerContext(event.getPlayer())),
            EventPriority.MONITOR, true);
    }

    private void onDamage(EntityDamageByEntityEvent event) {
        Player attacker = playerDamager(event.getDamager());
        if (attacker == null) return;
        Entity victim = event.getEntity();
        if (victim instanceof Player && denied(victim.getLocation(), attacker, "pvp", null))
            event.setCancelled(true);
        else if (victim instanceof Animals && denied(victim.getLocation(), attacker, "damage-animals", null))
            event.setCancelled(true);
    }

    private Player playerDamager(Entity entity) {
        if (entity instanceof Player player) return player;
        if (!(entity instanceof Projectile projectile)) return null;
        ProjectileSource shooter = projectile.getShooter();
        return shooter instanceof Player player ? player : null;
    }

    private void onMoveProtection(PlayerMoveEvent event) {
        Location to = event.getTo();
        if (to == null || sameBlock(event.getFrom(), to)) return;
        if (denied(to, event.getPlayer(), "entry", null)) event.setCancelled(true);
    }

    private void onMoveContext(PlayerMoveEvent event) {
        Location to = event.getTo();
        if (to == null || sameBlock(event.getFrom(), to)) return;
        api.tasks().runLater(1L, () -> updatePlayerContext(event.getPlayer()));
    }

    static String spawnFlag(CreatureSpawnEvent.SpawnReason reason) {
        if (reason == CreatureSpawnEvent.SpawnReason.COMMAND) return "command-spawning";
        // Handle legacy chunk-generation events while Paper still reports them.
        if (reason == CreatureSpawnEvent.SpawnReason.NATURAL || reason.name().equals("CHUNK_GEN"))
            return "natural-spawning";
        return "mob-spawning";
    }

    private boolean sameBlock(Location from, Location to) {
        return from.getWorld() != null && from.getWorld().equals(to.getWorld())
            && from.getBlockX() == to.getBlockX() && from.getBlockY() == to.getBlockY() && from.getBlockZ() == to.getBlockZ();
    }

    private boolean denied(Location location, Player player, String flag, String fallback) {
        FlagRule winner = effectiveRule(location, flag, fallback);
        return winner != null && winner.value.equals("deny");
    }

    private FlagRule effectiveRule(Location location, String flag, String fallback) {
        List<FlagRule> rules = new ArrayList<>();
        for (ManagedRegion region : regions.values()) {
            if (!region.contains(location)) continue;
            String value = region.flags.get(flag);
            int specificity = value == null ? 0 : 1;
            String sourceFlag = flag;
            if (value == null && fallback != null) {
                value = region.flags.get(fallback);
                sourceFlag = fallback;
            }
            if (value != null) rules.add(new FlagRule(3, region.priority, specificity,
                region.geometry.getRegion().getVolume(), region.id, sourceFlag, value));
        }

        for (NamedRegions.Area area : areasAt(location)) {
            int areaPriority = area.kind().equals("structure") ? 1 : 0;
            String specific = readAreaValue(area.id(), flag);
            int specificRank = specific == null ? 0 : 1;
            String specificSourceFlag = flag;
            if (specific == null && fallback != null) {
                specific = readAreaValue(area.id(), fallback);
                specificSourceFlag = fallback;
            }
            if (specific != null) rules.add(new FlagRule(2, areaPriority, specificRank,
                Long.MAX_VALUE, area.id(), specificSourceFlag, specific));
            String generic = readAreaTypeValue(area.type(), flag);
            int genericRank = generic == null ? 0 : 1;
            String genericSourceFlag = flag;
            if (generic == null && fallback != null) {
                generic = readAreaTypeValue(area.type(), fallback);
                genericSourceFlag = fallback;
            }
            if (generic != null) rules.add(new FlagRule(1, areaPriority, genericRank,
                Long.MAX_VALUE, area.type(), genericSourceFlag, generic));
        }
        return bestRule(rules);
    }

    private String readAreaValue(String areaId, String flag) {
        return areaFlags.getOrDefault(areaId, Map.of()).get(flag);
    }

    private String readAreaTypeValue(String areaType, String flag) {
        return areaTypeFlags.getOrDefault(areaType, Map.of()).get(flag);
    }

    private FlagRule bestRule(List<FlagRule> rules) {
        if (rules.isEmpty()) return null;
        int source = rules.stream().mapToInt(FlagRule::sourceRank).max().orElse(Integer.MIN_VALUE);
        int priority = rules.stream().filter(rule -> rule.sourceRank == source)
            .mapToInt(FlagRule::priority).max().orElse(Integer.MIN_VALUE);
        List<FlagRule> tied = rules.stream()
            .filter(rule -> rule.sourceRank == source && rule.priority == priority).toList();
        int specificity = tied.stream().mapToInt(FlagRule::specificity).max().orElse(Integer.MIN_VALUE);
        tied = tied.stream().filter(rule -> rule.specificity == specificity).toList();
        boolean stateValues = tied.stream().allMatch(rule -> rule.value.equals("allow") || rule.value.equals("deny"));
        if (stateValues) {
            FlagRule deny = tied.stream().filter(rule -> rule.value.equals("deny")).findFirst().orElse(null);
            if (deny != null) return deny;
        }
        return tied.stream().min(Comparator.comparingLong(FlagRule::volume).thenComparing(FlagRule::targetId)).orElse(null);
    }

    /** Whether the region at this location controls the player's visible clock. */
    public boolean locksPlayerTime(Location location) {
        return RegionTimeLock.parse(effectiveValue(location, "time-lock")) != null;
    }

    private void updatePlayerContext(Player player) {
        if (!player.isOnline()) return;
        Location location = player.getLocation();
        applyGameModeRule(player, effectiveValue(location, "game-mode"));
        applyWeatherRule(player, effectiveValue(location, "weather-lock"));
        regionTime.apply(player, RegionTimeLock.parse(effectiveValue(location, "time-lock")));
        if (inventoryDenied(player, player.getOpenInventory().getTopInventory()))
            player.closeInventory();
    }

    private boolean inventoryDenied(Player player, Inventory inventory) {
        Location location = protectedContainerLocation(player, inventory);
        return location != null && (crossesEditBoundary(player, location) || denied(location, player, "chest-access", "build"));
    }

    static Location protectedContainerLocation(Player player, Inventory inventory) {
        InventoryType type = inventory.getType();
        // Paper reports the player's location for the personal 2x2 crafting inventory,
        // including the top inventory of Java Creative slot events. It is not a container.
        if (type == InventoryType.CRAFTING || type == InventoryType.CREATIVE
                || (inventory instanceof PlayerInventory personal && player.equals(personal.getHolder()))) {
            return null;
        }
        return inventory.getLocation();
    }

    private static final String GAME_MODE_FLAG = "game-mode";

    /** Whether the world currently has a region game-mode rule. Call on the server thread. */
    public boolean hasEditBoundary(World world) {
        if (world == null) return false;
        String worldName = world.getName();
        return regions.values().stream().anyMatch(region -> region.geometry != null
            && region.worldName.equals(worldName) && region.flags.containsKey(GAME_MODE_FLAG))
            || hasAutomaticModeBoundary(world);
    }

    private boolean hasAutomaticModeBoundary(World world) {
        if (areaFlags.values().stream().noneMatch(flags -> flags.containsKey(GAME_MODE_FLAG))
                && areaTypeFlags.values().stream().noneMatch(flags -> flags.containsKey(GAME_MODE_FLAG))) return false;
        NamedRegions feature = namedAreas();
        if (feature == null) return false;
        // A type-wide rule can also affect areas discovered after this snapshot.
        if (feature.enabled(world) && areaTypeFlags.values().stream().anyMatch(flags -> flags.containsKey(GAME_MODE_FLAG)))
            return true;
        for (var entry : areaFlags.entrySet()) {
            if (!entry.getValue().containsKey(GAME_MODE_FLAG)) continue;
            NamedRegions.Area area = feature.findAreaById(entry.getKey());
            if (area != null && area.world().equals(world.getName())) return true;
        }
        return false;
    }

    private boolean crossesEditBoundary(Player player, Location target) {
        Location source = player.getLocation();
        World world = source.getWorld();
        RegionSession session = playerSessions.get(player.getUniqueId());
        if (world == null || (!hasEditBoundary(world) && session == null)) return false;
        return !liveEditAllowed(editContext(player, source, session), target);
    }

    private record EditContext(World world, GameMode baseline, GameMode sourceMode, boolean transitioning) { }
    private record ManualMode(Region geometry, GameMode mode, int priority, long volume, String id) { }
    private record StructureMode(NamedRegions.Area area, GameMode mode, boolean specific, String targetId) {
        boolean contains(int x, int y, int z) {
            return x >= area.minX() && x <= area.maxX()
                && y >= area.minY() && y <= area.maxY()
                && z >= area.minZ() && z <= area.maxZ();
        }
    }

    private EditContext editContext(Player player, Location source, RegionSession session) {
        World world = source.getWorld();
        GameMode actual = player.getGameMode();
        GameMode configured = world == null ? null : parseGameMode(api.worlds().getSetting(world, "gamemode"));
        GameMode baseline = session != null ? session.previousGameMode : configured != null ? configured : actual;
        GameMode regionMode = parseGameMode(effectiveValue(source, GAME_MODE_FLAG));
        GameMode effective = regionMode == null ? baseline : regionMode;
        // A move restores/applies game mode next tick. Don't let the old inventory or Creative
        // reach edit blocks during that window, even on the player's new side of the boundary.
        boolean transitioning = (session != null || regionMode != null) && actual != effective;
        return new EditContext(world, baseline, effective, transitioning);
    }

    private boolean liveEditAllowed(EditContext context, Location target) {
        if (context.transitioning || target == null || !java.util.Objects.equals(context.world, target.getWorld()))
            return false;
        GameMode local = parseGameMode(effectiveValue(target, GAME_MODE_FLAG));
        return context.sourceMode == (local == null ? context.baseline : local);
    }

    private static GameMode parseGameMode(String value) {
        if (value == null) return null;
        try {
            return GameMode.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    /** Capture an edit's source mode and detached manual geometry. Call on the server thread. */
    public EditBoundary captureEditBoundary(Player player) {
        Location source = player.getLocation();
        World world = source.getWorld();
        RegionSession session = playerSessions.get(player.getUniqueId());
        boolean automatic = world != null && hasAutomaticModeBoundary(world);
        List<ManualMode> manual = new ArrayList<>();
        if (world != null) for (ManagedRegion region : regions.values()) {
            if (region.geometry == null || !region.worldName.equals(world.getName())) continue;
            GameMode mode = parseGameMode(region.flags.get(GAME_MODE_FLAG));
            if (mode == null) continue;
            // Serialize/copy rather than sharing WorldEdit's live selection with async workers.
            Region geometry = region.geometry.copy().getRegion();
            manual.add(new ManualMode(geometry, mode, region.priority, geometry.getVolume(), region.id));
        }
        manual.sort(Comparator.comparingInt(ManualMode::priority).reversed()
            .thenComparingLong(ManualMode::volume).thenComparing(ManualMode::id));
        boolean biomeLookup = false;
        List<StructureMode> structures = new ArrayList<>();
        if (automatic) {
            NamedRegions feature = namedAreas();
            if (feature != null) {
                biomeLookup = feature.enabled(world) && areaTypeFlags.entrySet().stream().anyMatch(entry ->
                    NamedRegions.isBiomeAreaType(entry.getKey()) && entry.getValue().containsKey(GAME_MODE_FLAG));
                for (NamedRegions.Area area : feature.editBoundaryAreas(world)) {
                    GameMode specific = parseGameMode(readAreaValue(area.id(), GAME_MODE_FLAG));
                    GameMode generic = parseGameMode(readAreaTypeValue(area.type(), GAME_MODE_FLAG));
                    if (!area.kind().equals("structure")) {
                        biomeLookup |= specific != null || generic != null;
                    } else if (specific != null) {
                        structures.add(new StructureMode(area, specific, true, area.id()));
                    } else if (generic != null) {
                        structures.add(new StructureMode(area, generic, false, area.type()));
                    }
                }
            }
        }
        structures.sort(Comparator.comparing(StructureMode::specific).reversed().thenComparing(StructureMode::targetId));
        boolean active = automatic || !manual.isEmpty() || session != null;
        EditContext context = active ? editContext(player, source, session) : null;
        return new EditBoundary(context, automatic, biomeLookup, List.copyOf(manual), List.copyOf(structures));
    }

    public final class EditBoundary {
        private final EditContext context;
        private final boolean automatic;
        private final boolean biomeLookup;
        private final List<ManualMode> manual;
        private final List<StructureMode> structures;

        private EditBoundary(EditContext context, boolean automatic, boolean biomeLookup,
                             List<ManualMode> manual, List<StructureMode> structures) {
            this.context = context;
            this.automatic = automatic;
            this.biomeLookup = biomeLookup;
            this.manual = manual;
            this.structures = structures;
        }

        public boolean active() { return context != null; }
        public boolean hasAutomaticBoundaries() { return automatic; }
        public boolean supportsAsync() { return !biomeLookup; }

        /** Evaluate a live target using all current flag types. Call on the server thread. */
        public boolean allows(Location target) {
            return !active() || liveEditAllowed(context, target);
        }

        /** Evaluate detached manual and structure regions without Bukkit or storage calls. */
        public boolean allows(int x, int y, int z) {
            if (!active()) return true;
            if (biomeLookup || context.transitioning) return false;
            BlockVector3 target = BlockVector3.at(x, y, z);
            for (ManualMode boundary : manual) {
                if (boundary.geometry.contains(target)) return context.sourceMode == boundary.mode;
            }
            for (StructureMode boundary : structures) {
                if (boundary.contains(x, y, z)) return context.sourceMode == boundary.mode;
            }
            return context.sourceMode == context.baseline;
        }
    }

    private String effectiveValue(Location location, String flag) {
        FlagRule winner = effectiveRule(location, flag, null);
        return winner == null ? null : winner.value;
    }

    private void applyGameModeRule(Player player, String value) {
        UUID id = player.getUniqueId();
        if (value == null) {
            restorePlayerGameMode(player);
            return;
        }
        GameMode target;
        try {
            target = GameMode.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return;
        }
        RegionSession session = playerSessions.get(id);
        if (session == null) {
            session = new RegionSession(player.getGameMode());
            playerSessions.put(id, session);
            final GameMode previous = session.previousGameMode;
            api.database().update("INSERT OR REPLACE INTO player_region_sessions(player_uuid,previous_game_mode) VALUES(?,?)",
                ps -> {
                    ps.setString(1, id.toString());
                    ps.setString(2, previous.name());
                });
        }
        if (player.getGameMode() != target) {
            applyingGameMode.add(id);
            try {
                player.closeInventory();
                player.setGameMode(target);
            } finally {
                applyingGameMode.remove(id);
            }
        }
    }

    private void restorePlayerGameMode(Player player) {
        UUID id = player.getUniqueId();
        RegionSession session = playerSessions.get(id);
        if (session == null) return;
        if (player.getGameMode() != session.previousGameMode) {
            applyingGameMode.add(id);
            try {
                player.closeInventory();
                player.setGameMode(session.previousGameMode);
            } finally {
                applyingGameMode.remove(id);
            }
        }
        if (player.getGameMode() != session.previousGameMode) return;
        playerSessions.remove(id);
        api.database().update("DELETE FROM player_region_sessions WHERE player_uuid=?", ps -> ps.setString(1, id.toString()));
    }

    private void applyWeatherRule(Player player, String value) {
        UUID id = player.getUniqueId();
        if (value == null) {
            clearPlayerWeather(player);
            return;
        }
        WeatherType target = value.equals("clear") ? WeatherType.CLEAR : WeatherType.DOWNFALL;
        if (appliedWeather.get(id) != target) player.setPlayerWeather(target);
        appliedWeather.put(id, target);
        weatherLockedPlayers.add(id);
    }

    private void clearPlayerWeather(Player player) {
        UUID id = player.getUniqueId();
        if (weatherLockedPlayers.remove(id)) player.resetPlayerWeather();
        appliedWeather.remove(id);
    }

    private void refreshAllPlayers() {
        for (Player player : Bukkit.getOnlinePlayers())
            api.tasks().runLater(1L, () -> updatePlayerContext(player));
    }

    void refreshOnlineContexts() {
        refreshAllPlayers();
    }

    private String bounds(SCRegion region) {
        if (region == null) return "world unavailable";
        Location min = region.getMinimumLocation();
        Location max = region.getMaximumLocation();
        return min.getBlockX() + "," + min.getBlockY() + "," + min.getBlockZ()
            + " to " + max.getBlockX() + "," + max.getBlockY() + "," + max.getBlockZ();
    }

    private Component link(String label, ClickEvent<?> click, String hover) {
        return Component.text(label, NamedTextColor.GOLD).clickEvent(click)
            .hoverEvent(HoverEvent.showText(Component.text(hover)));
    }

    private void showHelp(CommandContext ctx) {
        boolean player = ctx.isPlayer();
        List<Component> rows = new ArrayList<>();
        rows.add(helpRow(player, "List", "Browse saved regions", "list", false));
        if (player) rows.add(helpRow(true, "Here", "See regions and active flags here", "here", false));
        rows.add(helpRow(player, "Info", "Inspect a region or area", "info ", true));
        rows.add(helpRow(player, "Flags", "View flags on a target", "flags ", true));
        if (player && (isAdmin(ctx.getSender()) || ctx.getSender().hasPermission(CREATE_PERMISSION))) {
            rows.add(helpRow(true, "Create", "Protect your WorldEdit selection", "create ", true));
        }
        if (isAdmin(ctx.getSender())) {
            rows.add(helpRow(player, "Flag", "Change a setting", "flag ", true));
            rows.add(helpRow(player, "Priority", "Set overlap priority", "priority ", true));
            if (player) rows.add(helpRow(true, "Select", "Select a region in WorldEdit", "select ", true));
            if (player) rows.add(helpRow(true, "Update", "Replace a region’s bounds", "update ", true));
            rows.add(helpRow(player, "Remove", "Delete a saved region", "remove ", true));
        }
        int page = ctx.getArg(0, "").equalsIgnoreCase("help") ? ChatMenuUtil.getPageFromArgs(ctx.args(), 1, 1) : 1;
        renderMenu(ctx, "Regions", "region help", page, rows);
    }

    private Component helpRow(boolean interactive, String label, String description, String command, boolean suggest) {
        String target = "/region " + command;
        Component action = interactive ? link("[" + label + "]", suggest ? ClickEvent.suggestCommand(target)
            : ClickEvent.runCommand(target), description) : Component.text(target.trim(), NamedTextColor.GOLD);
        return action.append(Component.text(" " + description, NamedTextColor.GRAY));
    }

    private String normalizeId(String id) {
        return id == null ? "" : id.toLowerCase(Locale.ROOT);
    }
}

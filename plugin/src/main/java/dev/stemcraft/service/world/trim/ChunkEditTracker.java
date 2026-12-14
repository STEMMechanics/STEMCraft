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

package dev.stemcraft.service.world.trim;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigSectionView;
import dev.stemcraft.api.database.DatabaseTransaction;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/** Persistent trim evidence; independent of the world rollback recorder. */
public final class ChunkEditTracker {
    public static final String CONFIG_PATH = "world-trim.tracking";
    private static final String FLUSH_TASK = "world-trim-tracking-flush";
    private static final long FLUSH_TICKS = 20L * 30;
    private static final int PENDING_BATCH_SIZE = 1024;
    private static final String OVERRIDE_TABLE = "world_chunk_tracking_overrides";
    private static final String TABLE = "world_chunk_edits";
    private static final String KEY_COLUMNS = "world_uuid, chunk_x, chunk_z";
    private static final String KEY_WHERE = "world_uuid = ? AND chunk_x = ? AND chunk_z = ?";
    private static final String CREATE_TABLE = "CREATE TABLE IF NOT EXISTS " + TABLE + " ("
        + "world_uuid TEXT NOT NULL, chunk_x INTEGER NOT NULL, chunk_z INTEGER NOT NULL,"
        + "last_edit_millis INTEGER NOT NULL CHECK (last_edit_millis >= 0),"
        + "last_seen_millis INTEGER NOT NULL DEFAULT 0 CHECK (last_seen_millis >= 0),"
        + "keep INTEGER NOT NULL CHECK (keep IN (0, 1)), PRIMARY KEY (" + KEY_COLUMNS + "))";

    private final STEMCraftAPI api;
    private final Clock clock;
    private final Map<Key, Pending> pending = new LinkedHashMap<>();
    private final List<Listener> listeners = new ArrayList<>();
    private volatile Map<String, Boolean> worldOverrides;
    private volatile Settings settings = Settings.DISABLED;
    private boolean started;
    private boolean tableReady;
    private boolean flushFailureReported;

    public record Entry(int chunkX, int chunkZ, long lastEditMillis, long lastSeenMillis, boolean keep) {
        public Entry {
            lastSeenMillis = Math.max(lastEditMillis, lastSeenMillis);
        }

        public Entry(int chunkX, int chunkZ, long lastEditMillis, boolean keep) {
            this(chunkX, chunkZ, lastEditMillis, lastEditMillis, keep);
        }
    }
    public record Chunk(int x, int z) { }
    private record Key(UUID world, int x, int z) { }
    private record Pending(long strong, long weak, long seen) {
        Pending merge(Pending other) {
            return new Pending(Math.max(strong, other.strong), Math.max(weak, other.weak), Math.max(seen, other.seen));
        }
    }

    enum Edit { PLACE, BREAK, BUCKET, FURNITURE, SIGN_TEXT }

    public ChunkEditTracker(STEMCraftAPI api) { this(api, Clock.systemUTC()); }

    ChunkEditTracker(STEMCraftAPI api, Clock clock) {
        this.api = Objects.requireNonNull(api, "api");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Register after the database, events, config and task services are enabled. */
    public synchronized void start() {
        if (started) return;
        started = true;
        reloadSettings();
        try {
            loadWorldOverrides();
        } catch (IllegalStateException error) {
            api.messages().error("Could not read chunk tracking switches. Tracking is paused until storage is available.", error);
        }
        var events = api.events();
        listeners.add(events.register(BlockPlaceEvent.class, this::placed, EventPriority.MONITOR, true));
        listeners.add(events.register(BlockBreakEvent.class, event -> {
            if (!event.isCancelled()) record(event.getPlayer(), event.getBlock(), Edit.BREAK);
        }, EventPriority.MONITOR, true));
        listeners.add(events.register(PlayerBucketEmptyEvent.class, event -> {
            if (!event.isCancelled()) record(event.getPlayer(), event.getBlock(), Edit.BUCKET);
        }, EventPriority.MONITOR, true));
        listeners.add(events.register(PlayerBucketFillEvent.class, event -> {
            if (!event.isCancelled()) record(event.getPlayer(), event.getBlock(), Edit.BUCKET);
        }, EventPriority.MONITOR, true));
        listeners.add(events.register(HangingPlaceEvent.class, event -> {
            if (!event.isCancelled()) record(event.getPlayer(), event.getEntity().getLocation().getBlock(), Edit.FURNITURE);
        }, EventPriority.MONITOR, true));
        listeners.add(events.register(HangingBreakByEntityEvent.class, event -> {
            if (!event.isCancelled() && event.getRemover() instanceof Player player)
                record(player, event.getEntity().getLocation().getBlock(), Edit.FURNITURE);
        }, EventPriority.MONITOR, true));
        listeners.add(events.register(EntityPlaceEvent.class, event -> {
            if (!event.isCancelled() && event.getEntity() instanceof ArmorStand)
                record(event.getPlayer(), event.getEntity().getLocation().getBlock(), Edit.FURNITURE);
        }, EventPriority.MONITOR, true));
        listeners.add(events.register(SignChangeEvent.class, event -> {
            if (!event.isCancelled()) record(event.getPlayer(),event.getBlock(),Edit.SIGN_TEXT);
        }, EventPriority.MONITOR,true));
        listeners.add(events.register(EntityDeathEvent.class, event -> {
            if (event.getEntity() instanceof ArmorStand stand && !event.isCancelled())
                record(stand.getKiller(), stand.getLocation().getBlock(), Edit.FURNITURE);
        }, EventPriority.MONITOR, true));
        listeners.add(events.register(PlayerMoveEvent.class, event -> {
            if (!event.isCancelled() && !sameChunk(event.getFrom(), event.getTo()))
                visit(event.getPlayer(), event.getTo());
        }, EventPriority.MONITOR, true));
        listeners.add(events.register(PlayerTeleportEvent.class, event -> {
            if (!event.isCancelled()) visit(event.getPlayer(), event.getTo());
        }, EventPriority.MONITOR, true));
        listeners.add(events.register(PlayerJoinEvent.class, event -> visit(event.getPlayer(), event.getPlayer().getLocation()),
            EventPriority.MONITOR, true));
        listeners.add(events.register(PlayerQuitEvent.class, event -> visit(event.getPlayer(), event.getPlayer().getLocation()),
            EventPriority.MONITOR, true));
        listeners.add(events.register(PlayerRespawnEvent.class,
            event -> visit(event.getPlayer(), event.getRespawnLocation()), EventPriority.MONITOR, true));
        api.tasks().repeating(FLUSH_TASK, FLUSH_TICKS, () -> {
            for (Player player : Bukkit.getOnlinePlayers()) visit(player, player.getLocation());
            flushOnServerThread();
        });
    }

    private static boolean sameChunk(Location from, Location to) {
        return to == null || (Objects.equals(from.getWorld(), to.getWorld())
            && (from.getBlockX() >> 4) == (to.getBlockX() >> 4)
            && (from.getBlockZ() >> 4) == (to.getBlockZ() >> 4));
    }

    private void visit(Player player, Location destination) {
        if (destination == null || player.hasMetadata("NPC")) return;
        World world = destination.getWorld();
        if (world == null || !isEnabled(settings, world.getName())) return;
        noteVisit(world.getUID(), destination.getBlockX(), destination.getBlockZ(), clock.millis());
    }

    private void placed(BlockPlaceEvent event) {
        if (event.isCancelled() || !event.canBuild()) return;
        if (event instanceof BlockMultiPlaceEvent multi) {
            for (var state : multi.getReplacedBlockStates()) {
                record(event.getPlayer(), state.getWorld(), state.getX(), state.getZ(), Edit.PLACE);
            }
        } else {
            record(event.getPlayer(), event.getBlockPlaced(), Edit.PLACE);
        }
    }

    private void reloadSettings() {
        try {
            settings = Settings.read(api.config().load("config.yml"));
        } catch (IllegalArgumentException error) {
            settings = Settings.DISABLED;
            api.messages().warn("World-trim edit tracking is off: " + error.getMessage());
        }
    }

    private void record(Player player, Block block, Edit edit) {
        record(player, block.getWorld(), block.getX(), block.getZ(), edit);
    }

    private void record(Player player, World world, int blockX, int blockZ, Edit edit) {
        var config = settings;
        if (player == null || player.hasMetadata("NPC") || !isEnabled(config, world.getName())) return;
        boolean strong = config.strong().contains(edit);
        if (strong || config.weak().contains(edit)) {
            note(world.getUID(), blockX, blockZ, clock.millis(), strong);
        }
    }

    synchronized void note(UUID world, int blockX, int blockZ, long millis, boolean strong) {
        note(world, blockX, blockZ, new Pending(strong ? millis : 0, strong ? 0 : millis, millis));
    }

    synchronized void noteVisit(UUID world, int blockX, int blockZ, long millis) {
        note(world, blockX, blockZ, new Pending(0, 0, millis));
    }

    private void note(UUID world, int blockX, int blockZ, Pending change) {
        if (!started || change.seen() <= 0) return;
        pending.merge(new Key(world, blockX >> 4, blockZ >> 4), change, Pending::merge);
        if (pending.size() == PENDING_BATCH_SIZE) flushOnServerThread();
    }

    private synchronized void flushOnServerThread() {
        try {
            if (worldOverrides == null) loadWorldOverrides();
            flush();
            flushFailureReported = false;
        } catch (IllegalStateException error) {
            if (!flushFailureReported) {
                api.messages().error("Chunk-edit tracking could not save. Pending edits will be retried.", error);
                flushFailureReported = true;
            }
        }
    }

    /** Flush pending events atomically; throws if evidence cannot be persisted. */
    public synchronized void flush() {
        if (!started) throw new IllegalStateException("Chunk-edit tracking has not started.");
        if (pending.isEmpty()) return;
        requireTable();
        run(connection -> {
            String upsert = "INSERT INTO " + TABLE + " (" + KEY_COLUMNS
                + ", last_edit_millis, last_seen_millis, keep) VALUES (?, ?, ?, ?, ?, 0)"
                + " ON CONFLICT(" + KEY_COLUMNS + ") DO UPDATE SET last_edit_millis = CASE"
                + " WHEN last_edit_millis > 0 THEN MAX(last_edit_millis, excluded.last_edit_millis, ?)"
                + " ELSE excluded.last_edit_millis END, last_seen_millis = MAX(last_seen_millis, excluded.last_seen_millis)";
            try (var statement = connection.prepareStatement(upsert)) {
                for (var entry : pending.entrySet()) {
                    var key = entry.getKey();
                    var change = entry.getValue();
                    statement.setString(1, key.world().toString());
                    statement.setInt(2, key.x());
                    statement.setInt(3, key.z());
                    statement.setLong(4, change.strong() == 0 ? 0 : Math.max(change.strong(), change.weak()));
                    statement.setLong(5, change.seen());
                    statement.setLong(6, change.weak());
                    statement.addBatch();
                }
                statement.executeBatch();
            }
        }, "Could not save the chunk-edit records.");
        pending.clear();
    }

    /** Flush pending evidence before reading; an unavailable database is not an empty result. */
    public synchronized List<Entry> entries(UUID world) {
        flush();
        requireTable();
        var result = new ArrayList<Entry>();
        run(connection -> {
            try (var statement = connection.prepareStatement(
                "SELECT chunk_x, chunk_z, last_edit_millis, last_seen_millis, keep FROM " + TABLE + " WHERE world_uuid = ?")) {
                statement.setString(1, world.toString());
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        result.add(new Entry(rows.getInt(1), rows.getInt(2), rows.getLong(3), rows.getLong(4), rows.getBoolean(5)));
                    }
                }
            }
        }, "Could not read the chunk-edit records.");
        return List.copyOf(result);
    }

    /** Add or remove permanent protection without inventing a player-edit timestamp. */
    public synchronized void protect(UUID world, int chunkX, int chunkZ, boolean keep) {
        flush();
        requireTable();
        run(connection -> {
            String upsert = "INSERT INTO " + TABLE + " (" + KEY_COLUMNS + ", last_edit_millis, keep) VALUES (?, ?, ?, 0, 1)"
                + " ON CONFLICT(" + KEY_COLUMNS + ") DO UPDATE SET keep = 1";
            String remove = "UPDATE " + TABLE + " SET keep = 0 WHERE " + KEY_WHERE;
            try (var statement = connection.prepareStatement(keep ? upsert : remove)) {
                statement.setString(1, world.toString());
                statement.setInt(2, chunkX);
                statement.setInt(3, chunkZ);
                statement.executeUpdate();
            }
            if (!keep) {
                try (var statement = connection.prepareStatement(
                    "DELETE FROM " + TABLE + " WHERE " + KEY_WHERE + " AND last_edit_millis = 0 AND last_seen_millis = 0")) {
                    statement.setString(1, world.toString());
                    statement.setInt(2, chunkX);
                    statement.setInt(3, chunkZ);
                    statement.executeUpdate();
                }
            }
        }, "Could not save chunk protection.");
    }

    /** Remove evidence only after successful deletion of the corresponding offline chunks. */
    public synchronized void forgetTrimmed(UUID world, Collection<Chunk> chunks) {
        if (chunks.isEmpty()) return;
        flush();
        requireTable();
        run(connection -> {
            try (var statement = connection.prepareStatement(
                "DELETE FROM " + TABLE + " WHERE " + KEY_WHERE + " AND keep = 0")) {
                for (var chunk : chunks) {
                    statement.setString(1, world.toString());
                    statement.setInt(2, chunk.x());
                    statement.setInt(3, chunk.z());
                    statement.addBatch();
                }
                statement.executeBatch();
            }
        }, "Could not clear chunk-edit records for the trimmed chunks.");
    }

    /** Is this world explicitly covered by the running tracker? */
    public synchronized boolean tracks(String world) {
        return started && isEnabled(settings, world);
    }

    private boolean isEnabled(Settings config, String world) {
        var overrides = worldOverrides;
        return config.enabled() && overrides != null
            && overrides.getOrDefault(world, config.tracks(world));
    }

    public synchronized String status(String world) {
        if (!started) return "unavailable";
        if (worldOverrides == null) return "paused (storage unavailable)";
        if (!settings.enabled()) return "off (globally disabled)";
        boolean enabled = tracks(world);
        return (enabled ? "on" : "off") + (worldOverrides.containsKey(world) ? " (override)" : " (default)");
    }

    /** Persist the exact world switch before applying it. Null restores the configured pattern. */
    public synchronized void setWorldOverride(String world, Boolean enabled) {
        if (!started) throw new IllegalStateException("Chunk-edit tracking has not started.");
        if (worldOverrides == null) loadWorldOverrides();
        run(connection -> {
            String sql = enabled == null
                ? "DELETE FROM " + OVERRIDE_TABLE + " WHERE world_name = ?"
                : "INSERT INTO " + OVERRIDE_TABLE + " (world_name, enabled) VALUES (?, ?)"
                    + " ON CONFLICT(world_name) DO UPDATE SET enabled = excluded.enabled";
            try (var statement = connection.prepareStatement(sql)) {
                statement.setString(1, world);
                if (enabled != null) statement.setBoolean(2, enabled);
                statement.executeUpdate();
            }
        }, "Could not save the world tracking switch.");
        var updated = new LinkedHashMap<>(worldOverrides);
        if (enabled == null) updated.remove(world);
        else updated.put(world, enabled);
        worldOverrides = Map.copyOf(updated);
    }

    private void loadWorldOverrides() {
        var loaded = new LinkedHashMap<String, Boolean>();
        run(connection -> {
            try (var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE IF NOT EXISTS " + OVERRIDE_TABLE
                    + " (world_name TEXT PRIMARY KEY, enabled INTEGER NOT NULL CHECK (enabled IN (0, 1)))");
                try (var rows = statement.executeQuery("SELECT world_name, enabled FROM " + OVERRIDE_TABLE)) {
                    while (rows.next()) loaded.put(rows.getString(1), rows.getBoolean(2));
                }
            }
        }, "Could not load the world tracking switches.");
        worldOverrides = Map.copyOf(loaded);
    }

    public synchronized void stop() {
        if (!started) return;
        try {
            flush(); // report any unsaved evidence to the lifecycle caller
        } finally {
            started = false;
            worldOverrides = null;
            api.tasks().cancel(FLUSH_TASK);
            listeners.forEach(HandlerList::unregisterAll);
            listeners.clear();
        }
    }

    private void requireTable() {
        if (tableReady) return;
        run(connection -> {
            try (var statement = connection.createStatement()) {
                statement.execute(CREATE_TABLE);
                boolean hasSeen = false;
                try (var columns = statement.executeQuery("PRAGMA table_info(" + TABLE + ")")) {
                    while (columns.next()) {
                        if ("last_seen_millis".equals(columns.getString("name"))) hasSeen = true;
                    }
                }
                if (!hasSeen) {
                    statement.execute("ALTER TABLE " + TABLE
                        + " ADD COLUMN last_seen_millis INTEGER NOT NULL DEFAULT 0 CHECK (last_seen_millis >= 0)");
                    statement.execute("UPDATE " + TABLE + " SET last_seen_millis = last_edit_millis WHERE last_edit_millis > 0");
                }
            }
        }, "Could not initialise chunk-edit storage.");
        tableReady = true;
    }

    private void run(DatabaseTransaction transaction, String failure) {
        if (!api.database().transaction(transaction)) throw new IllegalStateException(failure);
    }

    record Settings(boolean enabled, List<Pattern> worlds, EnumSet<Edit> strong, EnumSet<Edit> weak) {
        private static final Settings DISABLED = new Settings(false, List.of(), EnumSet.noneOf(Edit.class), EnumSet.noneOf(Edit.class));

        boolean tracks(String world) {
            return enabled && worlds.stream().anyMatch(pattern -> pattern.matcher(world).matches());
        }

        static Settings read(ConfigSectionView config) {
            if (config == null) return DISABLED;
            String prefix = CONFIG_PATH + ".";
            Object rawEnabled = config.get(prefix + "enabled");
            if (rawEnabled != null && !(rawEnabled instanceof Boolean))
                throw new IllegalArgumentException(prefix + "enabled must be true or false.");
            boolean enabled = rawEnabled == null || (boolean) rawEnabled;
            var worlds = values(config.get(prefix + "worlds"), List.of("survival", "survival_*"), "worlds")
                .stream().map(Settings::glob).toList();
            var strong = edits(values(config.get(prefix + "strong-edits"), List.of("place", "break", "bucket", "furniture"), "strong-edits"));
            var weak = edits(values(config.get(prefix + "weak-edits"), List.of("sign-text"), "weak-edits"));
            if (!java.util.Collections.disjoint(strong, weak)) {
                throw new IllegalArgumentException("An edit type cannot be both strong and weak.");
            }
            return new Settings(enabled, worlds, strong, weak);
        }

        private static List<String> values(Object raw, List<String> fallback, String key) {
            if (raw == null) return fallback;
            if (!(raw instanceof List<?> list) || list.size() > 64 || list.stream().anyMatch(v -> !(v instanceof String))) {
                throw new IllegalArgumentException(CONFIG_PATH + "." + key + " must be a list of up to 64 text values.");
            }
            return list.stream().map(String.class::cast).toList();
        }

        private static EnumSet<Edit> edits(List<String> names) {
            var values = EnumSet.noneOf(Edit.class);
            for (String name : names) {
                try {
                    values.add(Edit.valueOf(name.replace('-','_').toUpperCase(Locale.ROOT)));
                } catch (IllegalArgumentException error) {
                    throw new IllegalArgumentException("Unknown tracked edit type: " + name);
                }
            }
            return values;
        }

        private static Pattern glob(String value) {
            if (value.isBlank() || value.length() > 100) throw new IllegalArgumentException("Invalid tracked world pattern.");
            var literalParts = value.split("[*]+", -1);
            return Pattern.compile(String.join(".*", java.util.Arrays.stream(literalParts).map(Pattern::quote).toList()));
        }
    }
}

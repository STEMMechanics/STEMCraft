package dev.stemcraft.service.rules;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

/**
 * A floor tile can be temporarily removed only on an explicitly configured workshop coordinate.
 * The original block is written to disk before removing it. Recovery never overwrites a new block.
 */
public final class WorkshopFloor {
    static final String ACTION = "hide-floor-tile";
    static final String PERMISSION = "stemcraft.scriptblocks.floor";
    private static final int LIMIT = 16;

    private WorkshopFloor() { }

    static void hide(Player player,Block target,int seconds) {
        if (!player.hasPermission(PERMISSION) || !target.getType().name().endsWith("_WOOL")) return;
        Plugin plugin = Bukkit.getPluginManager().getPlugin("STEMCraft");
        if (plugin == null || !plugin.isEnabled()) return;
        String coordinate = target.getWorld().getName()+","+target.getX()+","+target.getY()+","+target.getZ();
        if (!plugin.getConfig().getStringList("scriptblocks.workshop-floor-tiles").contains(coordinate)) return;
        Material material = target.getType();
        var probe = new BreakCheck(target,player);
        probe.setDropItems(false);
        probe.setExpToDrop(0);
        Bukkit.getPluginManager().callEvent(probe);
        if (probe.isCancelled() || target.getType() != material) return;
        var directory = journal(plugin);
        var record = directory.resolve(target.getWorld().getUID()+","+target.getX()+","+target.getY()+","+target.getZ());
        try {
            Files.createDirectories(directory);
            try (var entries = Files.list(directory)) {
                if (entries.limit(LIMIT).count() >= LIMIT || Files.exists(record)) return;
            }
            var temporary = Files.createTempFile(directory,"staged-",".tmp");
            try {
                Files.writeString(temporary,material.name());
                try (var channel = FileChannel.open(temporary,StandardOpenOption.WRITE)) { channel.force(true); }
                Files.move(temporary,record,StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temporary);
            }
            var worldId = target.getWorld().getUID();
            Bukkit.getScheduler().runTaskLater(plugin,() -> {
                World world = Bukkit.getWorld(worldId);
                if (world != null) restore(plugin,world,record);
            },seconds*20L);
            target.setType(Material.AIR,false);
        } catch (IOException error) {
            plugin.getLogger().warning("A workshop floor tile was not removed: could not save its restoration record.");
        }
    }

    /** Ignore this non-gameplay protection check in scripts that listen for actual mining. */
    public static boolean isBreakCheck(BlockBreakEvent event) { return event instanceof BreakCheck; }

    private static final class BreakCheck extends BlockBreakEvent {
        BreakCheck(Block block,Player player) { super(block,player); }
    }

    /** Recover when the server or a world starts, without loading chunks. */
    public static void recover(Plugin plugin,World world) {
        recover(plugin,world,null,null);
    }

    /** Recover a tile that was unloaded while its removal timer finished. */
    public static void recoverChunk(Plugin plugin,World world,int x,int z) {
        recover(plugin,world,x,z);
    }

    private static void recover(Plugin plugin,World world,Integer x,Integer z) {
        Path directory = journal(plugin);
        if (!Files.isDirectory(directory)) return;
        String prefix = world.getUID()+",";
        try (var files = Files.list(directory)) {
            for (var record : files.filter(p -> p.getFileName().toString().startsWith(prefix)).limit(LIMIT).toList()) {
                var tile = position(record);
                if (tile != null && (x == null || ((tile.x() >> 4) == x && (tile.z() >> 4) == z)))
                    restore(plugin,world,record);
            }
        } catch (IOException error) {
            plugin.getLogger().warning("Could not read workshop floor restoration records.");
        }
    }

    private static Path journal(Plugin plugin) {
        return plugin.getDataFolder().toPath().resolve("scriptblocks-floor");
    }

    private record Tile(UUID world,int x,int y,int z) { }

    private static Tile position(Path record) {
        String[] parts = record.getFileName().toString().split(",");
        if (parts.length != 4) return null;
        try {
            return new Tile(UUID.fromString(parts[0]),Integer.parseInt(parts[1]),Integer.parseInt(parts[2]),Integer.parseInt(parts[3]));
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    private static void restore(Plugin plugin,World world,Path record) {
        var tile = position(record);
        if (tile == null || !tile.world().equals(world.getUID()) || !world.isChunkLoaded(tile.x() >> 4,tile.z() >> 4)
            || tile.y() < world.getMinHeight() || tile.y() >= world.getMaxHeight()) return;
        try {
            if (!Files.isRegularFile(record) || Files.size(record) > 30) return;
            Material material = Material.matchMaterial(Files.readString(record));
            if (material == null || !material.name().endsWith("_WOOL")) return;
            var block = world.getBlockAt(tile.x(),tile.y(),tile.z());
            if (block.getType().isAir()) block.setType(material,false);
            Files.deleteIfExists(record);
        } catch (IOException error) {
            plugin.getLogger().warning("A workshop floor tile restoration record could not be processed; it was not discarded.");
        }
    }
}

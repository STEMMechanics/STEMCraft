package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.util.BoundingBox;

import java.util.Set;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;

/** Deliberately limited to isolated, plain, full blocks originally placed into air. */
final class JournalPlacementRollback implements JournalRollbackExecutor.WorldAccess {
    private static final Set<Material> PLAIN = Set.of(Material.STONE, Material.COBBLESTONE, Material.DEEPSLATE,
        Material.COBBLED_DEEPSLATE, Material.GRANITE, Material.DIORITE, Material.ANDESITE, Material.BRICKS,
        Material.STONE_BRICKS, Material.DEEPSLATE_BRICKS, Material.OBSIDIAN);
    private static final Set<Material> EMPTY = Set.of(Material.AIR, Material.CAVE_AIR, Material.VOID_AIR);
    private static final int[][] NEIGHBORS = {{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};
    private final World world;

    JournalPlacementRollback(World world) {
        this.world = world;
    }

    static boolean plainPlacement(JournalStore.Entry entry) {
        var change = entry.change();
        if (!change.reversible() || !"place".equals(entry.action()) || !"minecraft:air".equals(change.before())
            || change.beforeItems() != null || change.afterItems() != null) return false;
        Material after = Material.matchMaterial(change.after());
        return after != null && PLAIN.contains(after) && change.after().equals(after.getKey().toString());
    }

    @Override public String read(Cell cell) {
        Block block = existing(cell);
        if (block == null || block.getState() instanceof TileState) return null;
        return block.getBlockData().getAsString();
    }

    @Override public boolean canWrite(Change change) {
        var cell = change.cell();
        Block block = existing(cell);
        if (block == null || !PLAIN.contains(block.getType()) || !"minecraft:air".equals(change.replacement())) return false;
        for (int[] offset : NEIGHBORS) {
            Block neighbor = existing(new Cell(cell.world(), cell.x()+offset[0], cell.y()+offset[1], cell.z()+offset[2]));
            if (neighbor == null || !(EMPTY.contains(neighbor.getType()) || PLAIN.contains(neighbor.getType()))) return false;
        }
        // Leave blocks next to decorations, entities, mechanisms, support-dependent blocks and fluids alone.
        return world.getNearbyEntities(new BoundingBox(cell.x()-1,cell.y()-1,cell.z()-1,
            cell.x()+2,cell.y()+2,cell.z()+2)).isEmpty();
    }

    @Override public void write(Cell cell, String value) {
        Block block = existing(cell);
        if (block == null || !"minecraft:air".equals(value)) throw new IllegalStateException("Block can no longer be changed safely.");
        block.setType(Material.AIR, false);
    }

    private Block existing(Cell cell) {
        if (!cell.world().equals(world.getUID()) || cell.y() < world.getMinHeight() || cell.y() >= world.getMaxHeight()
            || !world.isChunkLoaded(cell.x()>>4,cell.z()>>4)) return null;
        return world.getBlockAt(cell.x(),cell.y(),cell.z());
    }

    static void apply(STEMCraftAPI api, JournalStore store, World world, Plan plan,
                      String actor, UUID playerId, String gameMode) {
        if (!Bukkit.isPrimaryThread() || Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording())
            throw new IllegalArgumentException("Rollback must run on the server thread with no active legacy world recording.");
        var access = new JournalPlacementRollback(world);
        var persistence = new JournalRollbackIntents(api, world.getUID(), (connection, committed) -> {
            var changes = committed.changes().stream().map(change -> {
                var cell = change.cell();
                return new JournalStore.Change(cell.x(),cell.y(),cell.z(),change.expected(),change.replacement(),
                    null,null,false);
            }).toList();
            store.append(connection, world.getUID(), System.currentTimeMillis(), actor, playerId, gameMode,
                "journal-rollback", changes);
        });
        JournalRollbackExecutor.apply(UUID.randomUUID(), plan, access, persistence);
    }
}

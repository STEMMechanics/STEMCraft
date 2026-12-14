package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.block.TileState;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;

import java.util.Set;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;

/** Applies a narrow set of journal states without physics or generated item drops. */
final class JournalPlacementRollback implements JournalRollbackExecutor.WorldAccess {
    private static final Set<Material> PLAIN = Set.of(Material.STONE, Material.COBBLESTONE, Material.DEEPSLATE,
        Material.COBBLED_DEEPSLATE, Material.GRANITE, Material.DIORITE, Material.ANDESITE, Material.BRICKS,
        Material.STONE_BRICKS, Material.DEEPSLATE_BRICKS, Material.OBSIDIAN, Material.GLASS, Material.DIRT,
        Material.OAK_PLANKS, Material.SPRUCE_PLANKS, Material.BIRCH_PLANKS, Material.JUNGLE_PLANKS,
        Material.ACACIA_PLANKS, Material.DARK_OAK_PLANKS, Material.MANGROVE_PLANKS, Material.CHERRY_PLANKS);
    private static final Set<Material> EMPTY = Set.of(Material.AIR, Material.CAVE_AIR, Material.VOID_AIR);
    private static final Set<Material> TRANSIENT = Set.of(Material.WATER, Material.FIRE, Material.SOUL_FIRE);
    private static final Set<Material> CONTAINERS = Set.of(Material.CHEST,Material.TRAPPED_CHEST,Material.BARREL,
        Material.HOPPER,Material.DISPENSER,Material.DROPPER);
    private static final Set<String> NATURAL = Set.of("burn","ignite","flow","fluid-level","spread","fade");
    private static final int[][] NEIGHBORS = {{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};
    private final World world;

    JournalPlacementRollback(World world) { this.world = world; }

    static boolean observedBlockAction(String action) {
        return action.equals("place") || action.equals("break") || NATURAL.contains(action);
    }

    static boolean plainPlacement(JournalStore.Entry entry) {
        var change = entry.change();
        return change.reversible() && "place".equals(entry.action()) && isPlain(change.after())
            && EMPTY.contains(material(change.before())) && change.beforeItems()==null && change.afterItems()==null;
    }

    static boolean reversible(JournalStore.Entry entry) {
        if (plainPlacement(entry)) return true;
        var change = entry.change();
        if (!change.reversible()) return false;
        if ("container-transfer".equals(entry.action()))
            return change.beforeItems()!=null && change.afterItems()!=null && change.before().equals(change.after())
                && CONTAINERS.contains(material(change.before()));
        if (change.beforeItems()!=null || change.afterItems()!=null) return false;
        if ("break".equals(entry.action()))
            return "CREATIVE".equals(entry.mode()) && isPlain(change.before()) && EMPTY.contains(material(change.after()));
        if (!NATURAL.contains(entry.action())) return false;
        var before=material(change.before());
        var after=material(change.after());
        return (EMPTY.contains(before) || isPlain(change.before())) && (EMPTY.contains(after) || TRANSIENT.contains(after));
    }

    private static boolean isPlain(String blockData) {
        var type=material(blockData);
        return PLAIN.contains(type) && blockData.equals(type.getKey().toString());
    }

    private static Material material(String blockData) {
        int startProperties=blockData.indexOf('[');
        var material=Material.matchMaterial(startProperties<0 ? blockData : blockData.substring(0,startProperties));
        // Immutable enum sets reject null; a non-supported sentinel also prevents accidental undo.
        return material==null ? Material.BEDROCK : material;
    }

    @Override public String read(Cell cell) {
        Block block = existing(cell);
        if (block == null) return null;
        var state=block.getState();
        if (state instanceof Container container && CONTAINERS.contains(block.getType())) {
            var bytes=ItemStack.serializeItemsAsBytes(container.getSnapshotInventory().getContents());
            return JournalInventoryState.encode(state.getBlockData().getAsString(),bytes);
        }
        return state instanceof TileState ? null : state.getBlockData().getAsString();
    }

    @Override public boolean canWrite(Change change) {
        var cell = change.cell();
        Block block = existing(cell);
        if (block == null) return false;
        var replacement=JournalInventoryState.decode(change.replacement());
        if (replacement.items()!=null)
            return CONTAINERS.contains(block.getType()) && block.getState() instanceof Container container
                && container.getInventory().getViewers().isEmpty()
                && block.getBlockData().getAsString().equals(replacement.block());
        Material current=block.getType();
        if (!(PLAIN.contains(current) || EMPTY.contains(current) || TRANSIENT.contains(current))
            || !(EMPTY.contains(material(replacement.block())) || isPlain(replacement.block()))) return false;
        for (int[] offset : NEIGHBORS) {
            Block neighbor = existing(new Cell(cell.world(), cell.x()+offset[0], cell.y()+offset[1], cell.z()+offset[2]));
            if (neighbor == null || !(EMPTY.contains(neighbor.getType()) || PLAIN.contains(neighbor.getType()))) return false;
        }
        return world.getNearbyEntities(new BoundingBox(cell.x()-1,cell.y()-1,cell.z()-1,
            cell.x()+2,cell.y()+2,cell.z()+2)).isEmpty();
    }

    @Override public void write(Cell cell, String value) {
        Block block = existing(cell);
        if (block == null) throw new IllegalStateException("Block can no longer be changed safely.");
        var writable=JournalInventoryState.decode(value);
        if (writable.items()!=null) {
            if (!(block.getState() instanceof Container container) || !CONTAINERS.contains(block.getType())
                || !container.getInventory().getViewers().isEmpty()
                || !block.getBlockData().getAsString().equals(writable.block()))
                throw new IllegalStateException("Container is open or has changed.");
            ItemStack[] contents=ItemStack.deserializeItemsFromBytes(writable.items());
            var snapshot=container.getSnapshotInventory();
            if (contents.length!=snapshot.getSize()) throw new IllegalStateException("Container size changed.");
            snapshot.setContents(contents);
            if (!container.update(false,false)) throw new IllegalStateException("Could not apply container snapshot.");
        } else {
            var type=material(writable.block());
            if (!(EMPTY.contains(type) || isPlain(writable.block()))) throw new IllegalStateException("Unsupported rollback block.");
            block.setType(type,false);
        }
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
                var before=JournalInventoryState.decode(change.expected());
                var after=JournalInventoryState.decode(change.replacement());
                return new JournalStore.Change(cell.x(),cell.y(),cell.z(),before.block(),after.block(),
                    before.items(),after.items(),false);
            }).toList();
            store.append(connection, world.getUID(), System.currentTimeMillis(), actor, playerId, gameMode,
                "journal-rollback", changes);
        });
        JournalRollbackExecutor.apply(UUID.randomUUID(), plan, access, persistence);
    }
}

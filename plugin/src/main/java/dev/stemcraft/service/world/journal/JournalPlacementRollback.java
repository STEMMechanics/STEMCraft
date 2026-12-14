package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.integration.worldedit.WorldEditTileSnapshot;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.block.TileState;
import org.bukkit.block.Sign;
import org.bukkit.block.Banner;
import org.bukkit.block.Skull;
import org.bukkit.inventory.ItemStack;
import org.bukkit.entity.Item;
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
    private static final Set<Material> TRANSIENT = Set.of(Material.WATER, Material.FIRE, Material.SOUL_FIRE, Material.VINE);
    private static final Set<Material> CONTAINERS = Set.of(Material.CHEST,Material.TRAPPED_CHEST,Material.BARREL,
        Material.HOPPER,Material.DISPENSER,Material.DROPPER);
    private static final Set<String> NATURAL = Set.of("burn","ignite","flow","fluid-level","spread","fade");
    private static final int[][] NEIGHBORS = {{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};
    private final World world;

    private final boolean keepDrops;

    JournalPlacementRollback(World world) { this(world,false); }
    JournalPlacementRollback(World world,boolean keepDrops) {
        this.world=world;
        this.keepDrops=keepDrops;
    }

    static boolean observedBlockAction(String action) {
        return explosion(action) || action.equals("place") || action.equals("break") || action.equals("bucket-empty")
            || action.equals("grow") || NATURAL.contains(action);
    }

    static boolean plainPlacement(JournalStore.Entry entry) {
        var change = entry.change();
        return change.reversible() && "place".equals(entry.action()) && JournalBuildingBlocks.supported(change.after())
            && JournalWaterRollback.air(change.before()) && change.beforeItems()==null && change.afterItems()==null;
    }

    static boolean chestShell(JournalStore.Entry entry) {
        var c=entry.change();
        return c.reversible() && entry.action().equals(JournalEmptyChest.NO_DROPS_EXPLOSION) && c.beforeItems()!=null && c.afterItems()==null
            && JournalEmptyChest.removed(c.before(),c.after());
    }

    static final String APPLIED_ACTION="journal-rollback";

    static final String BLOCK_ONLY_ACTION="journal-blocks-only";

    static boolean explosion(String action) {
        return "explosion".equals(action) || JournalEmptyChest.NO_DROPS_EXPLOSION.equals(action);
    }

    static boolean applied(String action) {
        return APPLIED_ACTION.equals(action) || BLOCK_ONLY_ACTION.equals(action);
    }

    /** Explicit block-only mode never reclaims an item or changes a container, even in a mixed selection. */
    static boolean blocksOnly(JournalStore.Entry row) {
        var c=row.change();
        if (!c.reversible() || c.beforeItems()!=null || c.afterItems()!=null
            || !buildingOrAir(c.before()) || !buildingOrAir(c.after()) || c.before().equals(c.after())) return false;
        boolean broken=JournalBuildingBlocks.supported(c.before()) && JournalWaterRollback.air(c.after());
        if (JournalSurvivalBreak.ACTION.equals(row.action()))
            return broken && "SURVIVAL".equals(row.mode()) && row.incidentId()!=null;
        if (row.incidentId()!=null) return false;
        if (explosion(row.action()) || "break".equals(row.action()) && "SURVIVAL".equals(row.mode())) return broken;
        return reversible(row);
    }

    /** Only explicitly selected block-only inverses; never undo or recreate an inventory or item entity. */
    static boolean undoable(JournalStore.Entry row) {
        var change=row.change();
        return applied(row.action()) && row.incidentId()==null
            && change.beforeItems()==null && change.afterItems()==null
            && !change.before().equals(change.after())
            && buildingOrAir(change.before()) && buildingOrAir(change.after());
    }

    static boolean buildingOrAir(String state) {
        return JournalWaterRollback.air(state) || JournalBuildingBlocks.supported(state);
    }

    static boolean reversible(JournalStore.Entry entry) {
        if (chestShell(entry)) return true;
        if (plainPlacement(entry)) return true;
        var change = entry.change();
        if (!change.reversible()) return false;
        if (("worldedit".equals(entry.action()) || "fawe".equals(entry.action())) && change.before().equals(change.after())
            && WorldEditTileSnapshot.sameSupportedTile(change.before(),change.beforeItems(),change.afterItems())) return true;
        if ("container-transfer".equals(entry.action()))
            return change.beforeItems()!=null && change.afterItems()!=null && change.before().equals(change.after())
                && CONTAINERS.contains(material(change.before()));
        if (change.beforeItems()!=null || change.afterItems()!=null) return false;
        if ("worldedit".equals(entry.action()) || "fawe".equals(entry.action()))
            return !change.before().equals(change.after()) && buildingOrAir(change.before()) && buildingOrAir(change.after());
        if (JournalFallingBlocks.ACTION.equals(entry.action()))
            return JournalFallingBlocks.transition(change.before(),change.after());
        if ("place".equals(entry.action()) && JournalBlockPair.shape(change.after())!=null)
            return EMPTY.contains(material(change.before()));
        if ("break".equals(entry.action()))
            return "CREATIVE".equals(entry.mode()) && (JournalBuildingBlocks.supported(change.before()) || JournalBlockPair.shape(change.before())!=null)
                && JournalWaterRollback.air(change.after());
        var before=material(change.before());
        var after=material(change.after());
        if ("bucket-empty".equals(entry.action()))
            return EMPTY.contains(before) && after==Material.WATER;
        if (after==Material.VINE)
            return EMPTY.contains(before) && (entry.action().equals("spread") || entry.action().equals("grow"));
        return NATURAL.contains(entry.action()) && (EMPTY.contains(before) || isPlain(change.before()))
            && (EMPTY.contains(after) || TRANSIENT.contains(after));
    }

    static boolean isPlain(String blockData) {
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
        if (state instanceof Sign || state instanceof Banner || state instanceof Skull || state instanceof org.bukkit.block.DecoratedPot)
            return WorldEditTileSnapshot.typedTileState(state).map(bytes -> JournalInventoryState.encode(
                state.getBlockData().getAsString(),bytes)).orElse(null);
        if (state instanceof Container container && CONTAINERS.contains(block.getType())) {
            var bytes=ItemStack.serializeItemsAsBytes(container.getSnapshotInventory().getContents());
            return JournalInventoryState.encode(state.getBlockData().getAsString(),bytes);
        }
        return state instanceof TileState ? null : state.getBlockData().getAsString();
    }

    @Override public boolean canWrite(Change change) {
        return canWriteIgnoring(change,Set.of());
    }

    boolean canWriteIgnoring(Change change,Set<UUID> exactItems) {
        var cell = change.cell();
        Block block = existing(cell);
        if (block == null) return false;
        if (keepDrops && (!buildingOrAir(change.expected()) || !buildingOrAir(change.replacement()))) return false;
        var replacement=JournalInventoryState.decode(change.replacement());
        if (JournalEmptyChest.restoration(change)) return canRestoreEmptyChest(change,block);
        if (WorldEditTileSnapshot.isTypedTile(replacement.items())) {
            var expected=JournalInventoryState.decode(change.expected());
            return block.getBlockData().getAsString().equals(replacement.block()) && replacement.block().equals(expected.block())
                && WorldEditTileSnapshot.sameSupportedTile(expected.block(),expected.items(),replacement.items())
                && WorldEditTileSnapshot.typedTileState(block.getState()).isPresent();
        }
        if (replacement.items()!=null)
            return CONTAINERS.contains(block.getType()) && block.getState() instanceof Container container
                && container.getInventory().getViewers().isEmpty()
                && block.getBlockData().getAsString().equals(replacement.block());
        var pairBefore=JournalBlockPair.shape(change.expected());
        var pairAfter=JournalBlockPair.shape(change.replacement());
        if (pairBefore!=null || pairAfter!=null) {
            if (pairBefore!=null ? !EMPTY.contains(material(replacement.block())) : !EMPTY.contains(block.getType()))
                return false;
            if (pairAfter!=null && pairAfter.needsFloor()) {
                Block floor=existing(new Cell(cell.world(),cell.x(),cell.y()-1,cell.z()));
                if (floor==null || !PLAIN.contains(floor.getType())) return false;
            }
            return noEntities(cell,exactItems);
        }
        Material current=block.getType();
        boolean gravity=JournalFallingBlocks.supported(change.expected()) || JournalFallingBlocks.supported(replacement.block());
        if (gravity) {
            if (!JournalFallingBlocks.transition(change.expected(),replacement.block())
                || !block.getBlockData().getAsString().equals(change.expected())) return false;
            Block support=existing(new Cell(cell.world(),cell.x(),cell.y()-1,cell.z()));
            if (support==null || !PLAIN.contains(support.getType()) || !support.getType().isSolid()) return false;
        } else if (!(EMPTY.contains(current) || TRANSIENT.contains(current) || building(block))
            || !(EMPTY.contains(material(replacement.block())) || JournalBuildingBlocks.supported(replacement.block()))) return false;
        for (int[] offset : NEIGHBORS) {
            Block neighbor = existing(new Cell(cell.world(), cell.x()+offset[0], cell.y()+offset[1], cell.z()+offset[2]));
            if (neighbor==null) return false;
            if (EMPTY.contains(neighbor.getType()) || PLAIN.contains(neighbor.getType())) continue;
            if (gravity || !buildingOrAir(change.expected()) || !building(neighbor)) return false;
        }
        return noEntities(cell,exactItems);
    }

    private static boolean building(Block block) {
        if (PLAIN.contains(block.getType())) return true;
        var data=block.getBlockData();
        return data!=null && JournalBuildingBlocks.supported(data.getAsString());
    }

    private boolean canRestoreEmptyChest(Change change, Block block) {
        Cell cell=change.cell();
        if (!block.getBlockData().getAsString().equals(change.expected())) return false;
        for (int[] offset : NEIGHBORS) {
            Block neighbor=existing(new Cell(cell.world(),cell.x()+offset[0],cell.y()+offset[1],cell.z()+offset[2]));
            if (neighbor==null || !(EMPTY.contains(neighbor.getType()) || PLAIN.contains(neighbor.getType()))) return false;
        }
        // Existing item drops are left exactly where they are. Players, mobs, minecarts,
        // and other entities can interact with the chest and make this position unsafe.
        return world.getNearbyEntities(new BoundingBox(cell.x()-1,cell.y()-1,cell.z()-1,
            cell.x()+2,cell.y()+2,cell.z()+2), entity -> !(entity instanceof Item)).isEmpty();
    }

    private boolean noEntities(Cell cell,Set<UUID> exactItems) {
        return world.getNearbyEntities(new BoundingBox(cell.x()-1,cell.y()-1,cell.z()-1,
            cell.x()+2,cell.y()+2,cell.z()+2)).stream()
            .noneMatch(entity -> !(entity instanceof Item) || !keepDrops && !exactItems.contains(entity.getUniqueId()));
    }

    @Override public void write(Cell cell, String value) {
        Block block = existing(cell);
        if (block == null) throw new IllegalStateException("Block can no longer be changed safely.");
        var writable=JournalInventoryState.decode(value);
        if (writable.items()!=null && JournalEmptyChest.shell(writable.block()) && EMPTY.contains(block.getType())) {
            String current=block.getBlockData().getAsString();
            var change=new Change(cell,current,value);
            if (!JournalEmptyChest.restoration(change) || !canRestoreEmptyChest(change,block))
                throw new IllegalStateException("Cannot restore the empty chest safely.");
            block.setBlockData(Bukkit.createBlockData(writable.block()),false);
            return;
        }
        if (WorldEditTileSnapshot.isTypedTile(writable.items())) {
            if (!block.getBlockData().getAsString().equals(writable.block()))
                throw new IllegalStateException("The tile changed.");
            WorldEditTileSnapshot.restoreTypedTile(block.getState(),writable.items());
        } else if (writable.items()!=null) {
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
            if (JournalBlockPair.shape(writable.block())!=null || JournalBuildingBlocks.supported(writable.block())) {
                block.setBlockData(Bukkit.createBlockData(writable.block()),false);
            } else {
                if (!(EMPTY.contains(type) || JournalFallingBlocks.supported(writable.block()))) throw new IllegalStateException("Unsupported rollback block.");
                block.setType(type,false);
            }
        }
    }

    private Block existing(Cell cell) {
        if (!cell.world().equals(world.getUID()) || cell.y() < world.getMinHeight() || cell.y() >= world.getMaxHeight()
            || !world.isChunkLoaded(cell.x()>>4,cell.z()>>4)) return null;
        return world.getBlockAt(cell.x(),cell.y(),cell.z());
    }

    static void apply(STEMCraftAPI api, JournalStore store, World world, Plan plan,
                      String actor, UUID playerId, String gameMode, boolean keepDrops) {
        if (keepDrops && !JournalPlainRecovery.ordinary(plan))
            throw new IllegalArgumentException("Block-only rollback requires ordinary building blocks.");
        if (!Bukkit.isPrimaryThread() || Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording())
            throw new IllegalArgumentException("Rollback must run on the server thread with no active legacy world recording.");
        if (JournalFallingBlocks.order(plan.changes()).filter(plan.changes()::equals).isEmpty())
            throw new IllegalArgumentException("Falling block moves require the complete conserved pair, with the landed block removed first.");
        if (plan.changes().stream().anyMatch(JournalEmptyChest::restoration)
            && JournalEmptyChest.order(plan.changes()).isEmpty())
            throw new IllegalArgumentException("Empty chest restoration cannot be mixed with inventory writes.");
        if (!JournalBlockPair.complete(plan.changes()))
            throw new IllegalArgumentException("Both matching halves of a door or bed must be present in the same rollback.");
        var access = new JournalPlacementRollback(world,keepDrops);
        JournalRollbackExecutor.Journal persistence = JournalTileSettlement.supported(plan)
            ? new JournalTileSettlement(api,store,world,actor,playerId,gameMode)
            : new JournalRollbackIntents(api, world.getUID(), (connection, committed) -> {
            var changes = committed.changes().stream().map(change -> {
                var cell = change.cell();
                var before=JournalInventoryState.decode(change.expected());
                var after=JournalInventoryState.decode(change.replacement());
                return new JournalStore.Change(cell.x(),cell.y(),cell.z(),before.block(),after.block(),
                    before.items(),after.items(),false);
            }).toList();
            store.append(connection, world.getUID(), System.currentTimeMillis(), actor, playerId, gameMode,
                keepDrops ? BLOCK_ONLY_ACTION : APPLIED_ACTION, changes);
        },JournalPlainRecovery.ordinary(plan));
        JournalRollbackExecutor.apply(UUID.randomUUID(), plan, access, persistence, JournalPlainRecovery.limit(plan));
    }
}

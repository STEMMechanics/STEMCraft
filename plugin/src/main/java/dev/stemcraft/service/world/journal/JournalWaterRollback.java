package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Waterlogged;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;

/** Restore one observed spill into empty positions, never a connected pre-existing water body. */
final class JournalWaterRollback implements JournalRollbackExecutor.WorldAccess {
    static final int MAX_CELLS = 256;
    static final String WASHOUT="flow-washout";
    static final String WASHOUT_DROP="flow-washout-drop";

    static boolean wasWashed(String action) { return WASHOUT.equals(action) || WASHOUT_DROP.equals(action); }
    record Candidate(Plan plan,List<JournalWaterDrops.Proof> drops) {
        Candidate { drops=List.copyOf(drops); }
    }
    // Only stateless blocks with one identical vanilla drop and predictable support.
    private static final java.util.Set<String> WASHABLE=java.util.Set.of("minecraft:torch","minecraft:soul_torch","minecraft:dandelion",
        "minecraft:poppy","minecraft:blue_orchid","minecraft:allium","minecraft:azure_bluet","minecraft:red_tulip",
        "minecraft:orange_tulip","minecraft:white_tulip","minecraft:pink_tulip","minecraft:oxeye_daisy",
        "minecraft:cornflower","minecraft:lily_of_the_valley");
    private static final Pattern WALL_TORCH=Pattern.compile(
        "minecraft:(wall_torch|soul_wall_torch)\\[facing=(north|east|south|west)\\]");
    private static final Pattern WATER = Pattern.compile("minecraft:water\\[level=([0-9]|1[0-5])\\]");
    private static final Pattern SLAB=Pattern.compile("minecraft:[a-z0-9_]+_slab\\[type=(top|bottom),waterlogged=(true|false)\\]");
    private static final Pattern STAIRS=Pattern.compile(
        "minecraft:[a-z0-9_]+_stairs\\[facing=(north|east|south|west),half=(top|bottom),shape=straight,waterlogged=(true|false)\\]");
    private static final int[][] NEIGHBORS={{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};
    private final World world;

    JournalWaterRollback(World world) { this.world=world; }

    static Plan plan(List<JournalStore.Entry> chain,List<JournalStore.Entry> newer,UUID id,
                     Function<Cell,String> live) {
        if (chain.isEmpty() || chain.stream().anyMatch(row -> !id.equals(row.incidentId())))
            throw new IllegalArgumentException("The journal has no complete history for this spill.");
        long buckets=chain.stream().filter(JournalWaterRollback::bucketRoot).count();
        if (buckets!=1) throw new IllegalArgumentException("Expected one directly observed bucket source.");
        var ids=new java.util.HashSet<Long>();
        var cells=new java.util.HashMap<Cell,String>();
        for (var row:chain) {
            var change=row.change();
            boolean washout=wasWashed(row.action());
            boolean waterloggedFixture="bucket-empty".equals(row.action()) && drainedFixture(change.after(),change.before());
            if ((!waterloggedFixture && ((washout ? !row.change().reversible() || !washable(change.before()) || level(change.after())<0
                : !(air(change.before()) || level(change.before())>=0))
                || !(air(change.after()) || level(change.after())>=0)))
                || change.beforeItems()!=null || change.afterItems()!=null)
                throw new IllegalArgumentException("This spill includes changes other than water and empty space.");
            ids.add(row.id());
            var cell=new Cell(row.world(),change.x(),change.y(),change.z());
            cells.computeIfAbsent(cell,live);
        }
        if (chain.stream().map(row -> List.of(row.world(),row.change().x(),row.change().y(),row.change().z()))
            .distinct().count()>MAX_CELLS)
            throw new IllegalArgumentException("This spill is larger than the 256-block rollback limit.");
        var history=newer.stream().map(row -> {
            var c=row.change();
            return new Edit(row.id(),row.operation(),new Cell(row.world(),c.x(),c.y(),c.z()),c.before(),c.after(),
                ids.contains(row.id()));
        }).toList();
        var result=JournalRollbackPlanner.plan(history,ids,cells);
        if (!result.skippedOperations().isEmpty() || result.changes().stream()
            .anyMatch(change -> !drainedFixture(change.expected(),change.replacement())
                && ((!air(change.replacement()) && !washable(change.replacement())) || level(change.expected())<0)))
            throw new IllegalArgumentException("The spill overlaps older water, later edits, or an unverified position.");
        return new Plan(result.changes().stream().sorted(Comparator.comparingInt((Change c) -> washable(c.replacement()) ? 16 : level(c.expected()))).toList(),
            result.appliedEditIds(),result.skippedOperations());
    }

    private static boolean bucketRoot(JournalStore.Entry row) {
        var c=row.change();
        return "bucket-empty".equals(row.action()) &&
            (air(c.before()) && level(c.after())==0 || drainedFixture(c.after(),c.before()));
    }

    static boolean dryFixture(String data) {
        return data!=null && data.endsWith("waterlogged=false]") && (SLAB.matcher(data).matches() || STAIRS.matcher(data).matches());
    }
    static boolean wetFixture(String data) {
        return data!=null && data.endsWith("waterlogged=true]") && (SLAB.matcher(data).matches() || STAIRS.matcher(data).matches());
    }
    static boolean drainedFixture(String wet,String dry) {
        return wetFixture(wet) && wet.replace("waterlogged=true","waterlogged=false").equals(dry);
    }

    static boolean air(String data) {
        return "minecraft:air".equals(data) || "minecraft:cave_air".equals(data) || "minecraft:void_air".equals(data);
    }

    static boolean washable(String state) { return washoutDrop(state)!=null; }

    static Material washoutDrop(String state) {
        if (state==null) return null;
        if (WASHABLE.contains(state)) return Material.matchMaterial(state);
        var wall=WALL_TORCH.matcher(state);
        if (!wall.matches()) return null;
        return "wall_torch".equals(wall.group(1)) ? Material.TORCH : Material.SOUL_TORCH;
    }

    static int level(String data) {
        if ("minecraft:water".equals(data)) return 0;
        if (data==null) return -1;
        var matcher=WATER.matcher(data);
        return matcher.matches() ? Integer.parseInt(matcher.group(1)) : -1;
    }

    /** Reject connected water, bubble columns, waterlogged neighbors, and unloaded edges. */
    boolean closedBoundary(Plan plan) {
        return closedBoundary(plan,cell -> {
            Block block=block(cell);
            if (block==null) return null;
            return carriesWater(block);
        });
    }

    static boolean carriesWater(Block block) {
        var data=block.getBlockData();
        var material=data.getMaterial();
        return material==Material.WATER || material==Material.BUBBLE_COLUMN
            || data instanceof Waterlogged wet && wet.isWaterlogged()
            || material==Material.KELP || material==Material.KELP_PLANT
            || material==Material.SEAGRASS || material==Material.TALL_SEAGRASS;
    }

    static boolean closedBoundary(Plan plan,Function<Cell,Boolean> wet) {
        var own=plan.changes().stream().map(Change::cell).collect(java.util.stream.Collectors.toUnmodifiableSet());
        for (var cell:own) for (var offset:NEIGHBORS) {
            var other=new Cell(cell.world(),cell.x()+offset[0],cell.y()+offset[1],cell.z()+offset[2]);
            if (!own.contains(other) && !Boolean.FALSE.equals(wet.apply(other))) return false;
        }
        return true;
    }

    @Override public String read(Cell cell) {
        Block block=block(cell);
        return block==null ? null : block.getBlockData().getAsString();
    }

    @Override public boolean canWrite(Change change) {
        Block target=block(change.cell());
        if (target==null) return false;
        if (drainedFixture(change.expected(),change.replacement())) return target.getBlockData().getAsString().equals(change.expected());
        if (level(change.expected())<0) return false;
        if (air(change.replacement())) return true;
        return washable(change.replacement()) && supportedWashout(target,change.replacement());
    }

    @Override public void write(Cell cell,String replacement) {
        Block block=block(cell);
        if (block==null || !(air(replacement) || washable(replacement) && supportedWashout(block,replacement)
            || drainedFixture(block.getBlockData().getAsString(),replacement)))
            throw new IllegalStateException("Water rollback position became unsafe.");
        block.setBlockData(Bukkit.createBlockData(replacement),false);
    }

    private boolean supportedWashout(Block target,String replacement) {
        return target.getY()>world.getMinHeight() && Bukkit.createBlockData(replacement).isSupported(target);
    }

    private Block block(Cell cell) {
        if (!cell.world().equals(world.getUID()) || cell.y()<world.getMinHeight() || cell.y()>=world.getMaxHeight()
            || !world.isChunkLoaded(cell.x()>>4,cell.z()>>4)) return null;
        return world.getBlockAt(cell.x(),cell.y(),cell.z());
    }

    void apply(STEMCraftAPI api,JournalStore store,Plan plan,String actor,UUID player,String mode) {
        apply(api,store,new Candidate(plan,List.of()),actor,player,mode);
    }

    void apply(STEMCraftAPI api,JournalStore store,Candidate candidate,String actor,UUID player,String mode) {
        var plan=candidate.plan();
        if (!Bukkit.isPrimaryThread() || Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording()
            || !closedBoundary(plan))
            throw new IllegalArgumentException("Water rollback requires one verified spill and no active world recording.");
        var drops=candidate.drops().stream().map(proof -> {
            var live=JournalWaterDrops.live(proof,world);
            if (live==null) throw new IllegalArgumentException("A washed-away drop is no longer available. No blocks changed.");
            return new JournalRollbackIntents.Drop(proof.entity(),proof.cell().x(),proof.cell().y(),proof.cell().z(),
                live.getItemStack().serializeAsBytes());
        }).toList();
        var durable=new JournalEnvironmentSettlement(api,store,world,this,
            JournalEnvironmentSettlement.Kind.WATER,actor,player,mode,drops);
        JournalRollbackExecutor.apply(UUID.randomUUID(),plan,this,durable,MAX_CELLS,() -> {
            var entities=candidate.drops().stream().map(proof -> JournalWaterDrops.live(proof,world)).toList();
            if (entities.stream().anyMatch(java.util.Objects::isNull))
                throw new IllegalStateException("A verified drop changed after the recovery record was saved.");
            // Remove originals before restoring blocks; the intent retains evidence if this batch is interrupted.
            for (var entity:entities) {
                entity.remove();
                if (entity.isValid() && !entity.isDead())
                    throw new IllegalStateException("The server did not remove the verified washout drop.");
            }
        });
    }
}

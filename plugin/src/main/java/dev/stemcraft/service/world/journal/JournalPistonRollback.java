package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.util.BoundingBox;

import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;

/** Reverses a proved straight piston push after the actuator has returned to a safe resting state. */
final class JournalPistonRollback implements JournalRollbackExecutor.WorldAccess {
    static final String ACTION="piston-extend";
    static final String PULL="piston-retract";
    static final int MAX_PAYLOAD=12;
    static final int MAX_WRITES=MAX_PAYLOAD+1;
    private static final Pattern BASE=Pattern.compile("minecraft:piston\\[extended=false,facing=(up|down|north|south|east|west)\\]");
    private static final Pattern STICKY_REST=Pattern.compile(
        "minecraft:sticky_piston\\[extended=false,facing=(up|down|north|south|east|west)\\]");
    private static final Set<String> EXTRA=Set.of("minecraft:gold_block","minecraft:iron_block","minecraft:diamond_block",
        "minecraft:emerald_block","minecraft:copper_block","minecraft:coal_block","minecraft:lapis_block","minecraft:quartz_block");
    private final World world;
    private final Geometry geometry;
    private record Geometry(Cell base,String rest,String extended,BlockFace direction,List<JournalStore.Change> path,boolean push) {}
    record Candidate(Cell base,String rest,Plan plan) {}

    private JournalPistonRollback(World world,Geometry geometry) { this.world=world; this.geometry=geometry; }

    static boolean supportedAction(String action) { return ACTION.equals(action) || PULL.equals(action); }

    static boolean canCapture(UUID world,List<JournalStore.Change> changes,int moved,boolean extending) {
        try { return geometry(world,changes,extending).path().size()==moved+1; }
        catch (IllegalArgumentException denied) { return false; }
    }

    private static Geometry geometry(UUID world,List<JournalStore.Change> rows,boolean extending) {
        if (!extending) return stickyGeometry(world,rows);
        var bases=rows.stream().filter(c -> BASE.matcher(c.before()).matches()
            && c.after().equals(c.before().replace("extended=false","extended=true"))).toList();
        if (bases.size()!=1 || rows.size()<3 || rows.size()>MAX_PAYLOAD+2
            || rows.stream().anyMatch(c -> c.beforeItems()!=null || c.afterItems()!=null)) throw unsupported();
        var base=bases.getFirst();
        Cell origin=cell(world,base);
        var match=BASE.matcher(base.before());
        if (!match.matches()) throw unsupported();
        String facing=match.group(1);
        var direction=BlockFace.valueOf(facing.toUpperCase(Locale.ROOT));
        var cells=new HashMap<Cell,JournalStore.Change>();
        for (var row:rows) if (cells.put(cell(world,row),row)!=null) throw unsupported();
        var path=new ArrayList<JournalStore.Change>();
        String head="minecraft:piston_head[facing="+facing+",short=false,type=normal]";
        for (int i=1;i<rows.size();i++) {
            var row=cells.get(step(origin,direction,i));
            if (row==null) throw unsupported();
            if (i==1 ? !row.after().equals(head) : !row.after().equals(path.getLast().before())) throw unsupported();
            if (i==rows.size()-1 ? !JournalWaterRollback.air(row.before()) : !payload(row.before())) throw unsupported();
            path.add(row);
        }
        return new Geometry(origin,base.before(),base.after(),direction,List.copyOf(path),true);
    }

    private static Geometry stickyGeometry(UUID world,List<JournalStore.Change> rows) {
        if (rows.size()!=3 || rows.stream().anyMatch(c -> c.beforeItems()!=null || c.afterItems()!=null))
            throw unsupported();
        var bases=rows.stream().filter(c -> STICKY_REST.matcher(c.after()).matches()).toList();
        if (bases.size()!=1) throw unsupported();
        var base=bases.getFirst();
        var actuator=STICKY_REST.matcher(base.after());
        if (!actuator.matches()) throw unsupported();
        String facing=actuator.group(1);
        var direction=BlockFace.valueOf(facing.toUpperCase(Locale.ROOT));
        String extended=base.after().replace("extended=false","extended=true");
        String moving="minecraft:moving_piston[facing="+facing+",type=sticky]";
        if (!base.before().equals(extended) && !base.before().equals(moving)) throw unsupported();
        Cell origin=cell(world,base);
        var head=step(origin,direction,1);
        var source=step(origin,direction,2);
        var headRow=rows.stream().filter(row -> cell(world,row).equals(head)).findFirst().orElseThrow(JournalPistonRollback::unsupported);
        var sourceRow=rows.stream().filter(row -> cell(world,row).equals(source)).findFirst().orElseThrow(JournalPistonRollback::unsupported);
        String headState="minecraft:piston_head[facing="+facing+",short=false,type=sticky]";
        if (!JournalWaterRollback.air(headRow.before()) && !headRow.before().equals(headState)
            && !headRow.before().equals(moving)) throw unsupported();
        if (!payload(sourceRow.before()) || !headRow.after().equals(sourceRow.before())
            || !JournalWaterRollback.air(sourceRow.after())) throw unsupported();
        return new Geometry(origin,base.after(),extended,direction,List.of(headRow,sourceRow),false);
    }

    // Plain stable blocks only; no fallable stacks, redstone, block entities or arbitrary block data.
    private static boolean payload(String value) {
        return EXTRA.contains(value) || JournalPlacementRollback.isPlain(value) && !"minecraft:obsidian".equals(value);
    }

    private static Cell step(Cell c,BlockFace face,int distance) {
        return new Cell(c.world(),c.x()+face.getModX()*distance,c.y()+face.getModY()*distance,c.z()+face.getModZ()*distance);
    }
    private static Cell cell(UUID world,JournalStore.Change c) { return new Cell(world,c.x(),c.y(),c.z()); }

    static Candidate plan(UUID world,List<JournalStore.Entry> rows,List<JournalStore.Entry> newer,Function<Cell,String> live) {
        if (rows.isEmpty()) throw unsupported();
        long operation=rows.getFirst().operation();
        String action=rows.getFirst().action();
        if (!supportedAction(action) || rows.stream().anyMatch(row -> !world.equals(row.world()) || row.operation()!=operation
            || !action.equals(row.action()) || !row.change().reversible())) throw unsupported();
        var geometry=geometry(world,rows.stream().map(JournalStore.Entry::change).toList(),ACTION.equals(action));
        var head=step(geometry.base(),geometry.direction(),1);
        var affected=new HashSet<Cell>();
        affected.add(geometry.base());
        geometry.path().forEach(change -> affected.add(cell(world,change)));
        for (var row:newer) {
            if (row.operation()<=operation || !world.equals(row.world())) continue;
            var position=cell(world,row.change());
            if (!affected.contains(position)) continue;
            var change=row.change();
            // A normal retraction with no moved payload may clear the actuator/head.
            if (geometry.push() && row.action().equals(PULL) && change.beforeItems()==null && change.afterItems()==null
                && (position.equals(geometry.base()) && change.before().equals(geometry.extended()) && change.after().equals(geometry.rest())
                    || position.equals(head) && change.before().equals(geometry.path().getFirst().after())
                        && JournalWaterRollback.air(change.after()))) continue;
            throw new IllegalArgumentException("A newer change touches this piston move.");
        }
        if (!geometry.rest().equals(live.apply(geometry.base())))
            throw new IllegalArgumentException("Depower the piston and let it retract before rollback.");
        var changes=new ArrayList<Change>();
        // Remove the moved copy first: far to near for pushes, near to far for pulls.
        for (int n=0;n<geometry.path().size();n++) {
            int i=geometry.push() ? geometry.path().size()-1-n : n;
            var row=geometry.path().get(i);
            var position=cell(world,row);
            String actual=live.apply(position);
            boolean matches=geometry.push() && i==0 ? JournalWaterRollback.air(actual) : row.after().equals(actual);
            if (!matches) throw new IllegalArgumentException("A piston block no longer matches the recorded position.");
            String replacement=!geometry.push() && i==0 && !JournalWaterRollback.air(row.before()) ? "minecraft:air" : row.before();
            if (!replacement.equals(actual)) changes.add(new Change(position,actual,replacement));
        }
        return new Candidate(geometry.base(),geometry.rest(),new Plan(changes,
            rows.stream().map(JournalStore.Entry::id).sorted().toList(),Map.of()));
    }

    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("That operation is not a verified straight push of supported blocks.");
    }

    private Block block(Cell c) {
        if (!c.world().equals(world.getUID()) || c.y()<world.getMinHeight() || c.y()>=world.getMaxHeight()
            || !world.isChunkLoaded(c.x()>>4,c.z()>>4)) return null;
        return world.getBlockAt(c.x(),c.y(),c.z());
    }
    @Override public String read(Cell c) { return read(world,c); }
    static String read(World world,Cell c) {
        if (!c.world().equals(world.getUID()) || c.y()<world.getMinHeight() || c.y()>=world.getMaxHeight()
            || !world.isChunkLoaded(c.x()>>4,c.z()>>4)) return null;
        return world.getBlockAt(c.x(),c.y(),c.z()).getBlockData().getAsString();
    }

    private boolean atRest() {
        Block actuator=block(geometry.base());
        Block above=block(step(geometry.base(),BlockFace.UP,1));
        return actuator!=null && above!=null && geometry.rest().equals(actuator.getBlockData().getAsString())
            && !actuator.isBlockPowered() && !actuator.isBlockIndirectlyPowered()
            && !above.isBlockPowered() && !above.isBlockIndirectlyPowered();
    }

    @Override public boolean canWrite(Change change) {
        Cell c=change.cell();
        if (block(c)==null || !atRest()) return false;
        if (JournalWaterRollback.air(change.replacement())) return true;
        return payload(change.replacement())
            && world.getNearbyEntities(new BoundingBox(c.x(),c.y(),c.z(),c.x()+1,c.y()+1,c.z()+1)).isEmpty();
    }

    @Override public void write(Cell c,String state) {
        Block block=block(c);
        if (block==null || !atRest() || !(JournalWaterRollback.air(state) || payload(state))) throw unsupported();
        block.setBlockData(Bukkit.createBlockData(state),false);
    }

    static void apply(STEMCraftAPI api,JournalStore store,World world,Candidate candidate,
                      List<JournalStore.Entry> rows,String actor,UUID player,String mode) {
        if (!Bukkit.isPrimaryThread() || Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording())
            throw new IllegalArgumentException("Piston rollback needs the main server thread and no active world recording.");
        var access=new JournalPistonRollback(world,geometry(world.getUID(),rows.stream().map(JournalStore.Entry::change).toList(),ACTION.equals(rows.getFirst().action())));
        if (!access.atRest()) throw new IllegalArgumentException("Depower the piston before confirming.");
        var durable=new JournalRollbackIntents(api,world.getUID(),(connection,committed) -> store.append(connection,
            world.getUID(),System.currentTimeMillis(),actor,player,mode,"journal-piston-rollback",
            committed.changes().stream().map(change -> new JournalStore.Change(change.cell().x(),change.cell().y(),
                change.cell().z(),change.expected(),change.replacement(),null,null,false)).toList()));
        JournalRollbackExecutor.apply(UUID.randomUUID(),candidate.plan(),access,durable,MAX_WRITES);
    }
}

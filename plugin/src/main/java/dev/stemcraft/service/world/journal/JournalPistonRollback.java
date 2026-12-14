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

/** Reverses a proved piston move after the actuator has returned to a safe resting state. */
final class JournalPistonRollback implements JournalRollbackExecutor.WorldAccess {
    static final String ACTION="piston-extend";
    static final String PULL="piston-retract";
    static final int MAX_PAYLOAD=12;
    static final int MAX_WRITES=MAX_PAYLOAD*2;
    static final int MAX_FOOTPRINT_ROWS=MAX_WRITES+1;
    private static final Pattern BASE=Pattern.compile("minecraft:piston\\[extended=false,facing=(up|down|north|south|east|west)\\]");
    private static final Pattern STICKY_REST=Pattern.compile(
        "minecraft:sticky_piston\\[extended=false,facing=(up|down|north|south|east|west)\\]");
    private static final Set<String> EXTRA=Set.of("minecraft:gold_block","minecraft:iron_block","minecraft:diamond_block",
        "minecraft:emerald_block","minecraft:copper_block","minecraft:coal_block","minecraft:lapis_block","minecraft:quartz_block",
        "minecraft:slime_block","minecraft:honey_block");
    private final World world;
    private final Geometry geometry;
    private record Geometry(Cell base,String rest,String extended,BlockFace direction,List<JournalStore.Change> path,boolean push,int moved) {}
    record Candidate(Cell base,String rest,Plan plan) {}

    private JournalPistonRollback(World world,Geometry geometry) { this.world=world; this.geometry=geometry; }

    static boolean supportedAction(String action) { return ACTION.equals(action) || PULL.equals(action); }

    static boolean canCapture(UUID world,List<JournalStore.Change> changes,int moved,boolean extending) {
        try { return geometry(world,changes,extending).moved()==moved; }
        catch (IllegalArgumentException denied) { return false; }
    }

    private static Geometry geometry(UUID world,List<JournalStore.Change> rows,boolean extending) {
        if (!extending) return stickyGeometry(world,rows);
        var bases=rows.stream().filter(c -> BASE.matcher(c.before()).matches()
            && c.after().equals(c.before().replace("extended=false","extended=true"))).toList();
        if (bases.size()!=1 || rows.size()<3 || rows.size()>MAX_FOOTPRINT_ROWS
            || rows.stream().anyMatch(c -> c.beforeItems()!=null || c.afterItems()!=null)) throw unsupported();
        var base=bases.getFirst();
        Cell origin=cell(world,base);
        var match=BASE.matcher(base.before());
        if (!match.matches()) throw unsupported();
        String facing=match.group(1);
        var direction=BlockFace.valueOf(facing.toUpperCase(Locale.ROOT));
        var cells=new HashMap<Cell,JournalStore.Change>();
        for (var row:rows) if (cells.put(cell(world,row),row)!=null) throw unsupported();
        Cell head=step(origin,direction,1);
        String headState="minecraft:piston_head[facing="+facing+",short=false,type=normal]";
        var sources=new HashSet<Cell>();
        var targets=new HashMap<Cell,String>();
        for (var row:rows) {
            var position=cell(world,row);
            if (position.equals(origin) || !payload(row.before())) continue;
            sources.add(position);
            var destination=step(position,direction,1);
            if (destination.equals(origin) || destination.equals(head) || targets.put(destination,row.before())!=null)
                throw unsupported();
        }
        if (!sources.contains(head) || sources.size()>MAX_PAYLOAD) throw unsupported();
        var expectedCells=new HashSet<>(sources);
        expectedCells.addAll(targets.keySet());
        expectedCells.add(origin);
        if (!cells.keySet().equals(expectedCells)) throw unsupported();
        // Every payload in the native move has one exact shifted counterpart. No collateral destruction.
        for (var position:expectedCells) {
            if (position.equals(origin)) continue;
            var row=cells.get(position);
            if (position.equals(head)) {
                if (!row.after().equals(headState)) throw unsupported();
            } else if (targets.containsKey(position)) {
                if (!row.after().equals(targets.get(position))) throw unsupported();
            } else if (!JournalWaterRollback.air(row.after())) throw unsupported();
            if (!sources.contains(position) && !JournalWaterRollback.air(row.before())) throw unsupported();
        }
        var path=expectedCells.stream().filter(position -> !position.equals(origin))
            .sorted(Comparator.comparingInt((Cell pos) -> projection(pos,direction)).reversed()
                .thenComparingInt(Cell::x).thenComparingInt(Cell::y).thenComparingInt(Cell::z))
            .map(cells::get).toList();
        return new Geometry(origin,base.before(),base.after(),direction,path,true,sources.size());
    }

    private static int projection(Cell c,BlockFace direction) {
        return c.x()*direction.getModX()+c.y()*direction.getModY()+c.z()*direction.getModZ();
    }

    private static Geometry stickyGeometry(UUID world,List<JournalStore.Change> rows) {
        if (rows.size()<3 || rows.size()>MAX_FOOTPRINT_ROWS
            || rows.stream().anyMatch(c -> c.beforeItems()!=null || c.afterItems()!=null)) throw unsupported();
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
        var axial=step(origin,direction,2);
        var cells=new HashMap<Cell,JournalStore.Change>();
        for (var row:rows) if (cells.put(cell(world,row),row)!=null) throw unsupported();
        var headRow=cells.get(head);
        String headState="minecraft:piston_head[facing="+facing+",short=false,type=sticky]";
        if (headRow==null || !JournalWaterRollback.air(headRow.before()) && !headRow.before().equals(headState)
            && !headRow.before().equals(moving)) throw unsupported();
        var sources=new HashSet<Cell>();
        var destinations=new HashMap<Cell,String>();
        for (var row:rows) {
            var position=cell(world,row);
            if (position.equals(origin) || position.equals(head) || !payload(row.before())) continue;
            sources.add(position);
            var destination=step(position,direction,-1);
            if (destination.equals(origin) || destinations.put(destination,row.before())!=null) throw unsupported();
        }
        if (!sources.contains(axial) || !destinations.containsKey(head) || sources.size()>MAX_PAYLOAD) throw unsupported();
        var positions=new HashSet<>(sources);
        positions.addAll(destinations.keySet());
        positions.add(origin);
        if (!positions.equals(cells.keySet())) throw unsupported();
        for (var position:positions) {
            if (position.equals(origin)) continue;
            var row=cells.get(position);
            if (destinations.containsKey(position)) {
                if (!row.after().equals(destinations.get(position))) throw unsupported();
            } else if (!JournalWaterRollback.air(row.after())) throw unsupported();
            if (!position.equals(head) && !sources.contains(position) && !JournalWaterRollback.air(row.before()))
                throw unsupported();
        }
        // A pull moves inward. Undo the inner copies before restoring any outer original.
        var path=positions.stream().filter(position -> !position.equals(origin))
            .sorted(Comparator.comparingInt((Cell position) -> projection(position,direction))
                .thenComparingInt(Cell::x).thenComparingInt(Cell::y).thenComparingInt(Cell::z))
            .map(cells::get).toList();
        return new Geometry(origin,base.after(),extended,direction,path,false,sources.size());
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
        var headRow=geometry.path().stream().filter(row -> cell(world,row).equals(head)).findFirst().orElseThrow();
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
                    || position.equals(head) && change.before().equals(headRow.after())
                        && JournalWaterRollback.air(change.after()))) continue;
            throw new IllegalArgumentException("A newer change touches this piston move.");
        }
        if (!geometry.rest().equals(live.apply(geometry.base())))
            throw new IllegalArgumentException("Depower the piston and let it retract before rollback.");
        var changes=new ArrayList<Change>();
        // Remove the moved copy first: far to near for pushes, near to far for pulls.
        for (var row:geometry.path()) {
            var position=cell(world,row);
            String actual=live.apply(position);
            boolean matches=geometry.push() && position.equals(head) ? JournalWaterRollback.air(actual) : row.after().equals(actual);
            if (!matches) throw new IllegalArgumentException("A piston block no longer matches the recorded position.");
            String replacement=!geometry.push() && position.equals(head) && !JournalWaterRollback.air(row.before()) ? "minecraft:air" : row.before();
            if (!replacement.equals(actual)) changes.add(new Change(position,actual,replacement));
        }
        return new Candidate(geometry.base(),geometry.rest(),new Plan(changes,
            rows.stream().map(JournalStore.Entry::id).sorted().toList(),Map.of()));
    }

    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("That operation is not a verified move of supported piston blocks.");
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

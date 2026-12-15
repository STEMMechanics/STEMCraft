package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;

/** Rebuilds the measured steady-state field of a small enclosed pool or a channel with up to four consecutive falls. */
final class JournalWaterBasin implements JournalRollbackExecutor.WorldAccess {
    private static final int MAX_LEVEL=7, MAX_CELLS=32, MAX_ROOTS=4, MAX_HOPS=128;
    private static final long MAX_AGE=120_000;
    private static final int[][] DIRECTIONS={{1,0},{-1,0},{0,1},{0,-1}};
    record Source(long operation,Cell cell) {}
    record Candidate(long removed,List<Source> preserved,Plan plan) {
        Candidate { preserved=List.copyOf(preserved); }
    }
    private record Footprint(LinkedHashMap<Cell,String> inside,Set<Cell> boundary) {}
    private final World world;

    JournalWaterBasin(World world) { this.world=world; }

    Candidate plan(JournalStore store,long operation,long captureSince,long now) {
        long recent=Math.max(captureSince,now-MAX_AGE);
        var seed=store.find(new JournalStore.Filter(world.getUID(),recent,now,null,null,null,null,null,
            "bucket-empty",operation),0,2);
        if (seed.size()!=1 || !root(seed.getFirst())) throw unsupported();
        var removed=seed.getFirst();
        var footprint=discover(cell(removed),this::read);
        var scope=new LinkedHashSet<>(footprint.inside().keySet());
        scope.addAll(footprint.boundary());
        var history=store.poolHistory(world.getUID(),recent,scope);
        var roots=new ArrayList<JournalStore.Entry>();
        for (var point:footprint.inside().keySet()) {
            if (JournalWaterRollback.level(footprint.inside().get(point))!=0) continue;
            var found=history.getOrDefault(point,List.of()).stream().filter(JournalWaterBasin::root).toList();
            if (found.size()!=1) throw unsupported();
            roots.add(found.getFirst());
        }
        if (roots.size()<2 || roots.size()>MAX_ROOTS || roots.stream().noneMatch(row -> row.id()==removed.id())
            || roots.stream().map(JournalStore.Entry::incidentId).distinct().count()!=roots.size()) throw unsupported();
        var preserved=roots.stream().filter(row -> row.id()!=removed.id()).map(JournalWaterBasin::cell).toList();
        if (regenerates(cell(removed),preserved,world.getGameRuleValue(org.bukkit.GameRules.WATER_SOURCE_CONVERSION)))
            throw new IllegalArgumentException("Two remaining sources can recreate that source. No basin changes applied.");
        long first=roots.stream().mapToLong(JournalStore.Entry::time).min().orElseThrow();
        if (roots.stream().anyMatch(row -> row.time()>now)) throw unsupported();
        if (footprint.boundary().stream().anyMatch(c ->
            history.getOrDefault(c,List.of()).stream().anyMatch(row -> row.time()>=first))) throw unsupported();
        var candidate=provePool(footprint.inside().keySet(),removed,roots,c -> history.getOrDefault(c,List.of()).stream()
            .filter(row -> row.time()>=first).toList(),footprint.inside()::get);
        return new Candidate(operation,roots.stream().filter(row -> row.id()!=removed.id())
            .map(row -> new Source(row.operation(),cell(row))).sorted(Comparator.comparingLong(Source::operation)).toList(),candidate);
    }

    static boolean regenerates(Cell selected,List<Cell> preserved,Boolean conversion) {
        return !Boolean.FALSE.equals(conversion) && preserved.stream().distinct()
            .filter(source -> source.world().equals(selected.world()) && source.y()==selected.y()
                && Math.abs((long)source.x()-selected.x())+Math.abs((long)source.z()-selected.z())==1)
            .limit(2).count()==2;
    }

    private static Footprint discover(Cell origin,Function<Cell,String> read) {
        var inside=new LinkedHashMap<Cell,String>();
        var boundary=new LinkedHashSet<Cell>();
        var queue=new ArrayDeque<Cell>();
        String initial=read.apply(origin);
        if (JournalWaterRollback.level(initial)!=0) throw unsupported();
        inside.put(origin,initial);
        queue.add(origin);
        while (!queue.isEmpty()) {
            Cell point=queue.removeFirst();
            var floor=offset(point,0,-1,0);
            var ceiling=offset(point,0,1,0);
            String roof=read.apply(ceiling);
            // Discover the same fall from either bucket. Only level 8 with a flowing
            // cell directly above it can join the two layers. Check the full shape below.
            var below=read.apply(floor);
            int levelHere=JournalWaterRollback.level(inside.get(point));
            if (wall(below)) boundary.add(floor);
            else if (levelHere>0 && levelHere<=MAX_LEVEL && JournalWaterRollback.level(below)==8) {
                if (!inside.containsKey(floor)) {
                    if (inside.size()>=MAX_CELLS || boundary.contains(floor)) throw unsupported();
                    inside.put(floor,below);
                    queue.add(floor);
                }
            } else throw unsupported();
            if (levelHere==8) {
                int above=JournalWaterRollback.level(roof);
                if (above<=0 || above>MAX_LEVEL) throw unsupported();
                if (!inside.containsKey(ceiling)) {
                    if (inside.size()>=MAX_CELLS || boundary.contains(ceiling)) throw unsupported();
                    inside.put(ceiling,roof);
                    queue.add(ceiling);
                }
            } else {
                if (!(JournalWaterRollback.air(roof) || wall(roof))) throw unsupported();
                boundary.add(ceiling);
            }
            for (var dir:DIRECTIONS) {
                var neighbor=offset(point,dir[0],0,dir[1]);
                if (inside.containsKey(neighbor) || boundary.contains(neighbor)) continue;
                String state=read.apply(neighbor);
                if (wall(state)) { boundary.add(neighbor); continue; }
                int level=JournalWaterRollback.level(state);
                if ((!JournalWaterRollback.air(state) && (level<0 || level>8)) || inside.size()>=MAX_CELLS)
                    throw unsupported();
                inside.put(neighbor,state);
                queue.add(neighbor);
            }
        }
        return new Footprint(inside,boundary);
    }

    /** Retained for the straight-channel tests; production also uses the pool solver for branched shapes. */
    static Plan prove(List<Cell> channel,JournalStore.Entry a,JournalStore.Entry b,
                      Function<Cell,List<JournalStore.Entry>> history,Function<Cell,String> read) {
        if (channel.isEmpty() || !channel.getFirst().equals(cell(a)) || !channel.getLast().equals(cell(b)))
            throw unsupported();
        return provePool(new LinkedHashSet<>(channel),a,List.of(a,b),history,read);
    }

    static Plan provePool(Set<Cell> inside,JournalStore.Entry removed,List<JournalStore.Entry> roots,
                          Function<Cell,List<JournalStore.Entry>> history,Function<Cell,String> read) {
        var byCell=new HashMap<Cell,JournalStore.Entry>();
        if (inside.isEmpty() || inside.size()>MAX_CELLS || roots.size()<2 || roots.size()>MAX_ROOTS
            || roots.stream().map(JournalStore.Entry::incidentId).distinct().count()!=roots.size()
            || roots.stream().noneMatch(r -> r.id()==removed.id())) throw unsupported();
        Cell anchor=cell(removed);
        if (inside.stream().anyMatch(c -> !c.world().equals(anchor.world()))) throw unsupported();
        boolean stepped=inside.stream().anyMatch(c -> c.y()!=anchor.y());
        for (var entry:roots) {
            if (!root(entry) || !inside.contains(cell(entry)) || byCell.put(cell(entry),entry)!=null) throw unsupported();
        }
        var highest=byCell.keySet().stream().max(Comparator.comparingInt(Cell::y)).orElseThrow();
        var before=stepped ? steppedField(inside,highest,byCell.keySet(),true) : field(inside,byCell.keySet());
        var otherRoots=new LinkedHashSet<>(byCell.keySet());
        otherRoots.remove(cell(removed));
        var after=stepped && !anchor.equals(highest)
            ? steppedField(inside,highest,byCell.keySet(),false) : field(inside,otherRoots);
        var changes=new ArrayList<Change>();
        var evidence=new ArrayList<Long>();
        for (var point:inside) {
            var rows=history.apply(point).stream().sorted(Comparator.comparingLong(JournalStore.Entry::id)).toList();
            String actual=read.apply(point);
            Integer beforeLevel=before.get(point), afterLevel=after.get(point);
            if (beforeLevel==null) {
                if (!rows.isEmpty() || !JournalWaterRollback.air(actual)) throw unsupported();
                continue;
            }
            if (JournalWaterRollback.level(actual)!=beforeLevel) throw unsupported();
            requireCellHistory(point,byCell.get(point),rows,actual,evidence);
            if (!beforeLevel.equals(afterLevel))
                changes.add(new Change(point,actual,afterLevel==null ? "minecraft:air" : "minecraft:water[level="+afterLevel+"]"));
        }
        if (changes.isEmpty()) throw unsupported();
        return new Plan(changes,evidence.stream().sorted().toList(),Map.of());
    }

    private static void requireCellHistory(Cell point,JournalStore.Entry source,List<JournalStore.Entry> rows,
                                           String actual,List<Long> evidence) {
        if (rows.isEmpty() || rows.size()>MAX_HOPS || !JournalWaterRollback.air(rows.getFirst().change().before()))
            throw unsupported();
        String previous=rows.getFirst().change().before();
        JournalStore.Change last=null;
        boolean rootFound=source==null;
        for (var row:rows) {
            var change=row.change();
            int after=JournalWaterRollback.level(change.after());
            if (!cell(row).equals(point) || change.beforeItems()!=null || change.afterItems()!=null || after<0 || after>(JournalWaterRollback.level(actual)==8 ? 8 : MAX_LEVEL))
                throw unsupported();
            if (source!=null && source.id()==row.id()) {
                if (!root(row) || !JournalWaterRollback.air(previous)) throw unsupported();
                rootFound=true;
            } else if (after==0 || !List.of("flow","fluid-level").contains(row.action())) throw unsupported();
            // Paper sometimes sends equivalent flow and level notifications in the same tick.
            if (!previous.equals(change.before()) && (last==null || !last.before().equals(change.before())
                || !last.after().equals(change.after()))) throw unsupported();
            previous=change.after();
            last=change;
            evidence.add(row.id());
        }
        if (!rootFound || !previous.equals(actual)) throw unsupported();
    }

    // Each run above the bottom pool has one inlet, a straight floor and one outlet at its far end.
    // A fall resets the horizontal distance. It is level 8, never another source.
    private static Map<Cell,Integer> steppedField(Set<Cell> inside,Cell source,Set<Cell> roots,boolean keepLower) {
        if (roots.size()!=2) throw unsupported();
        var bottom=roots.stream().filter(c -> !c.equals(source)).findFirst().orElseThrow(JournalWaterBasin::unsupported);
        int depth=source.y()-bottom.y();
        if (depth<1 || depth>4) throw unsupported();
        var layers=new HashMap<Integer,Set<Cell>>();
        for (var c:inside) {
            if (c.y()>source.y() || c.y()<bottom.y()) throw unsupported();
            layers.computeIfAbsent(c.y(),ignored -> new LinkedHashSet<>()).add(c);
        }
        var levels=new HashMap<Cell,Integer>();
        var inlet=source;
        for (int y=source.y();y>bottom.y();y--) {
            var run=layers.get(y);
            var below=layers.get(y-1);
            if (run==null || below==null || !run.contains(inlet)) throw unsupported();
            var outlets=run.stream().map(c->offset(c,0,-1,0)).filter(below::contains).toList();
            if (outlets.size()!=1) throw unsupported();
            var drop=outlets.getFirst();
            int dx=drop.x()-inlet.x(), dz=drop.z()-inlet.z();
            int length=Math.abs(dx)+Math.abs(dz);
            if (length<1 || length>MAX_LEVEL || length+1!=run.size() || dx!=0 && dz!=0 || bottom.equals(drop))
                throw unsupported();
            for (int i=0;i<=length;i++) {
                var point=offset(inlet,i*Integer.signum(dx),0,i*Integer.signum(dz));
                if (!run.contains(point)) throw unsupported();
                levels.put(point,i==0 && !inlet.equals(source) ? 8 : i);
            }
            inlet=drop;
        }
        levels.putAll(field(layers.get(bottom.y()),keepLower ? Set.of(bottom,inlet) : Set.of(inlet)));
        levels.put(inlet,8);
        return levels;
    }

    private static Map<Cell,Integer> field(Set<Cell> inside,Set<Cell> sources) {
        var level=new HashMap<Cell,Integer>();
        var queue=new ArrayDeque<Cell>();
        for (var source:sources) { level.put(source,0); queue.add(source); }
        while (!queue.isEmpty()) {
            var cell=queue.removeFirst();
            int next=level.get(cell)+1;
            if (next>MAX_LEVEL) continue;
            for (var dir:DIRECTIONS) {
                var neighbor=offset(cell,dir[0],0,dir[1]);
                if (inside.contains(neighbor) && level.putIfAbsent(neighbor,next)==null) queue.add(neighbor);
            }
        }
        return level;
    }

    private static boolean root(JournalStore.Entry row) {
        var c=row.change();
        return "bucket-empty".equals(row.action()) && row.incidentId()!=null
            && c.beforeItems()==null && c.afterItems()==null && JournalWaterRollback.air(c.before())
            && JournalWaterRollback.level(c.after())==0;
    }

    private static boolean wall(String data) { return data!=null && JournalPlacementRollback.isPlain(data); }
    private static Cell cell(JournalStore.Entry row) {
        var c=row.change();
        return new Cell(row.world(),c.x(),c.y(),c.z());
    }
    private static Cell offset(Cell cell,int x,int y,int z) {
        return new Cell(cell.world(),cell.x()+x,cell.y()+y,cell.z()+z);
    }
    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("Cannot prove a dry, unchanged enclosed pool with recorded bucket sources.");
    }

    private Block block(Cell cell) {
        if (!world.getUID().equals(cell.world()) || cell.y()<world.getMinHeight() || cell.y()>=world.getMaxHeight()
            || !world.isChunkLoaded(cell.x()>>4,cell.z()>>4)) return null;
        return world.getBlockAt(cell.x(),cell.y(),cell.z());
    }
    @Override public String read(Cell cell) {
        var block=block(cell);
        return block==null ? null : block.getBlockData().getAsString();
    }
    @Override public boolean canWrite(Change change) {
        int from=JournalWaterRollback.level(change.expected()), to=JournalWaterRollback.level(change.replacement());
        return block(change.cell())!=null && from>=0
            && (JournalWaterRollback.air(change.replacement()) || (from<to || from==8 && to>0) && to<=MAX_LEVEL);
    }
    @Override public void write(Cell cell,String replacement) {
        var block=block(cell);
        int level=JournalWaterRollback.level(replacement);
        if (block==null || !JournalWaterRollback.air(replacement) && (level<1 || level>MAX_LEVEL)) throw unsupported();
        block.setBlockData(Bukkit.createBlockData(replacement),false);
    }
    void apply(STEMCraftAPI api,JournalStore store,Candidate candidate,String actor,UUID player,String mode) {
        if (!Bukkit.isPrimaryThread() || Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording())
            throw new IllegalArgumentException("Basin rollback requires no active world recording.");
        var durable=new JournalEnvironmentSettlement(api,store,world,this,
            JournalEnvironmentSettlement.Kind.BASIN,actor,player,mode,List.of());
        JournalRollbackExecutor.apply(UUID.randomUUID(),candidate.plan(),this,durable,MAX_CELLS);
    }
}

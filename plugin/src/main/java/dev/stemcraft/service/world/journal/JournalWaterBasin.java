package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;

/** A bounded two-source case: one straight, closed, non-waterlogged channel with no vertical flow. */
final class JournalWaterBasin implements JournalRollbackExecutor.WorldAccess {
    private static final int MIN_SPAN=3, MAX_SPAN=7, MAX_HOPS=128;
    private static final long MAX_AGE=120_000;
    private static final int[][] DIRECTIONS={{1,0},{-1,0},{0,1},{0,-1}};
    record Candidate(long removed,long preserved,Cell other,Plan plan) {}
    private final World world;

    JournalWaterBasin(World world) { this.world=world; }

    Candidate plan(JournalStore store,long operation,long captureSince,long now) {
        var seed=store.find(new JournalStore.Filter(world.getUID(),captureSince,null,null,null,null,null,null,
            "bucket-empty",operation),0,2);
        if (seed.size()!=1 || !root(seed.getFirst()) || now-seed.getFirst().time()>MAX_AGE)
            throw unsupported();
        var a=seed.getFirst();
        Cell first=cell(a);
        for (var dir:DIRECTIONS) {
            int dx=dir[0],dz=dir[1];
            if (!wall(read(offset(first,-dx,0,-dz)))) continue;
            for (int span=MIN_SPAN;span<=MAX_SPAN;span++) {
                Cell last=offset(first,span*dx,0,span*dz);
                if (JournalWaterRollback.level(read(last))!=0 || !wall(read(offset(last,dx,0,dz)))) continue;
                var others=history(store,last,captureSince).stream().filter(JournalWaterBasin::root).toList();
                if (others.size()!=1 || others.getFirst().incidentId().equals(a.incidentId())) continue;
                var b=others.getFirst();
                long start=Math.min(a.time(),b.time());
                if (now<start || now-start>MAX_AGE) continue;
                var channel=new ArrayList<Cell>();
                var boundary=new ArrayList<Cell>();
                boundary.add(offset(first,-dx,0,-dz));
                boundary.add(offset(last,dx,0,dz));
                for (int distance=0;distance<=span;distance++) {
                    Cell point=offset(first,distance*dx,0,distance*dz);
                    channel.add(point);
                    boundary.add(offset(point,0,-1,0));
                    boundary.add(offset(point,-dz,0,dx));
                    boundary.add(offset(point,dz,0,-dx));
                }
                if (boundary.stream().anyMatch(c -> !wall(read(c)) || !history(store,c,start).isEmpty())) continue;
                if (channel.stream().map(c -> offset(c,0,1,0))
                    .anyMatch(c -> !JournalWaterRollback.air(read(c)) || !history(store,c,start).isEmpty())) continue;
                var plan=prove(channel,a,b,c -> history(store,c,start),this::read);
                return new Candidate(operation,b.operation(),last,plan);
            }
        }
        throw unsupported();
    }

    /** Reconstruct only the states implied by the complete dry-to-wet audit history and measured channel. */
    static Plan prove(List<Cell> channel,JournalStore.Entry a,JournalStore.Entry b,
                      Function<Cell,List<JournalStore.Entry>> history,Function<Cell,String> read) {
        int span=channel.size()-1;
        if (span<MIN_SPAN || span>MAX_SPAN || !root(a) || !root(b)
            || a.incidentId().equals(b.incidentId()) || !channel.getFirst().equals(cell(a))
            || !channel.getLast().equals(cell(b))) throw unsupported();
        var changes=new ArrayList<Change>();
        var evidence=new ArrayList<Long>();
        for (int i=0;i<=span;i++) {
            Cell point=channel.get(i);
            var rows=history.apply(point).stream().sorted(Comparator.comparingLong(JournalStore.Entry::id)).toList();
            if (rows.isEmpty() || rows.size()>MAX_HOPS || !JournalWaterRollback.air(rows.getFirst().change().before()))
                throw unsupported();
            long rootId=i==0 ? a.id() : i==span ? b.id() : -1;
            String previous=rows.getFirst().change().before();
            JournalStore.Change last=null;
            for (var row:rows) {
                var change=row.change();
                if (!cell(row).equals(point) || change.beforeItems()!=null || change.afterItems()!=null) throw unsupported();
                int after=JournalWaterRollback.level(change.after());
                if (after<0 || after>7) throw unsupported();
                if (rootId==row.id()) {
                    if (!root(row) || !JournalWaterRollback.air(previous)) throw unsupported();
                } else if (after==0 || !List.of("flow","fluid-level").contains(row.action())) throw unsupported();
                // Two Paper notifications can describe the same transition. Anything other than
                // the exact preceding transition or a contiguous transition leaves a capture gap.
                if (!previous.equals(change.before()) && (last==null || !last.before().equals(change.before())
                    || !last.after().equals(change.after()))) throw unsupported();
                previous=change.after();
                last=change;
                evidence.add(row.id());
            }
            if (rootId>0 && rows.stream().noneMatch(row -> row.id()==rootId)) throw unsupported();
            var actual=read.apply(point);
            int before=Math.min(i,span-i);
            int after=span-i;
            if (!previous.equals(actual) || JournalWaterRollback.level(actual)!=before) throw unsupported();
            if (before!=after) changes.add(new Change(point,actual,"minecraft:water[level="+after+"]"));
        }
        if (changes.isEmpty()) throw unsupported();
        return new Plan(List.copyOf(changes),evidence.stream().sorted().toList(),Map.of());
    }

    private List<JournalStore.Entry> history(JournalStore store,Cell c,long start) {
        return store.find(new JournalStore.Filter(c.world(),start,null,null,null,c.x(),c.y(),c.z()),0,MAX_HOPS+1);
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
        return new IllegalArgumentException("Cannot prove a dry, unchanged straight basin with two observed bucket sources.");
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
        return block(change.cell())!=null && from>=0 && from<to && to<=MAX_SPAN;
    }
    @Override public void write(Cell cell,String replacement) {
        var block=block(cell);
        int level=JournalWaterRollback.level(replacement);
        if (block==null || level<1 || level>MAX_SPAN) throw unsupported();
        block.setBlockData(Bukkit.createBlockData(replacement),false);
    }
    void apply(STEMCraftAPI api,JournalStore store,Candidate candidate,String actor,UUID player,String mode) {
        if (!Bukkit.isPrimaryThread() || Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording())
            throw new IllegalArgumentException("Basin rollback requires no active world recording.");
        var durable=new JournalRollbackIntents(api,world.getUID(),(connection,plan) -> store.append(connection,
            world.getUID(),System.currentTimeMillis(),actor,player,mode,"journal-water-basin-rollback",plan.changes().stream()
                .map(c -> new JournalStore.Change(c.cell().x(),c.cell().y(),c.cell().z(),c.expected(),c.replacement(),null,null,false))
                .toList()));
        JournalRollbackExecutor.apply(UUID.randomUUID(),candidate.plan(),this,durable,MAX_SPAN);
    }
}

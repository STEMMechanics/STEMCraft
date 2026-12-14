package dev.stemcraft.service.world.journal;

import java.util.*;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Cell;

/** In-memory proof that we continuously observed a bounded fire or vine incident. */
final class JournalIncidentOrigins {
    enum Kind {
        FIRE("fire", "fire-root", 900_000), VINES("vines", "vine-root", 86_400_000);
        final String command;
        final String root;
        final long ttl;
        Kind(String command, String root, long ttl) {
            this.command=command; this.root=root; this.ttl=ttl;
        }
    }
    record Cause(UUID id, Kind kind, JournalWaterOrigins.Actor actor) {}
    private record Trace(Cause cause, long expiry, Set<Cell> cells) {}
    private static final int MAX_TRACES=256;
    static final int MAX_CELLS=256;
    private final Map<UUID,Trace> traces=new HashMap<>();
    private final Map<Cell,Trace> owners=new HashMap<>();

    Cause start(Kind kind, Cell cell, JournalWaterOrigins.Actor actor, long now) {
        prune(now);
        var previous=owners.get(cell);
        if (previous!=null) {
            discard(previous);
            return null;
        }
        if (traces.size()>=MAX_TRACES) return null;
        var trace=new Trace(new Cause(UUID.randomUUID(),kind,actor),now+kind.ttl,new HashSet<>());
        traces.put(trace.cause().id(),trace);
        add(trace,cell);
        return trace.cause();
    }

    Cause spread(Kind kind, Cell source, Cell destination, long now) {
        var from=trace(source,now);
        var to=trace(destination,now);
        if (from==null || from.cause().kind()!=kind) {
            if (to!=null) discard(to);
            return null;
        }
        if (to==from) return from.cause();
        if (to!=null || source.equals(destination) || from.cells().size()>=MAX_CELLS) {
            discard(from);
            if (to!=null) discard(to);
            return null;
        }
        add(from,destination);
        return from.cause();
    }

    Cause at(Kind kind, Cell cell, long now) {
        var found=trace(cell,now);
        return found!=null && found.cause().kind()==kind ? found.cause() : null;
    }

    Set<Cell> footprint(UUID id,Kind kind,long now) {
        prune(now);
        var found=traces.get(id);
        return found==null || found.cause().kind()!=kind ? Set.of() : Set.copyOf(found.cells());
    }

    void invalidate(Cell cell,UUID cause) {
        var found=owners.get(cell);
        if (found!=null && !found.cause().id().equals(cause)) discard(found);
    }

    void forget(UUID cause) {
        var trace=traces.get(cause);
        if (trace!=null) discard(trace);
    }

    void unload(UUID world,int x,int z) {
        for (var trace:List.copyOf(traces.values())) {
            if (trace.cells().stream().anyMatch(c -> c.world().equals(world)
                && (c.x()>>4)==x && (c.z()>>4)==z)) discard(trace);
        }
    }

    void forgetWorld(UUID world) {
        for (var trace:List.copyOf(traces.values()))
            if (trace.cells().stream().anyMatch(cell -> cell.world().equals(world))) discard(trace);
    }

    void clear() { traces.clear(); owners.clear(); }

    private void add(Trace trace,Cell cell) { trace.cells().add(cell); owners.put(cell,trace); }
    private Trace trace(Cell cell,long now) {
        var found=owners.get(cell);
        if (found!=null && found.expiry()<now) { discard(found); return null; }
        return found;
    }
    private void prune(long now) {
        for (var trace:List.copyOf(traces.values())) if (trace.expiry()<now) discard(trace);
    }
    private void discard(Trace trace) {
        traces.remove(trace.cause().id());
        for (var cell:trace.cells()) owners.remove(cell,trace);
    }
}

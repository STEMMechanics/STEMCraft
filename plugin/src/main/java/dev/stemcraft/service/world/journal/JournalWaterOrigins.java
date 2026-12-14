package dev.stemcraft.service.world.journal;

import java.util.LinkedHashMap;
import java.util.UUID;

/** Bounded, in-memory provenance for directly observed water placement and flow. */
final class JournalWaterOrigins {
    private static final long TTL_MS = 120_000;
    private static final int MAX_CELLS = 8192;
    record Cell(UUID world,int x,int y,int z) {}
    record Actor(UUID id,String name,String gameMode) {}
    private record Origin(Actor actor,long placedAt) { }
    private final LinkedHashMap<Cell,Origin> origins=new LinkedHashMap<>();

    void bucket(Cell target,Actor actor,long now) {
        put(target,new Origin(actor,now));
    }

    /** Caller verifies actual source water and a fresh destination before propagating. */
    Actor flow(Cell source,Cell target,long now) {
        var origin=origins.get(source);
        if (origin==null || !source.world().equals(target.world()) || now<origin.placedAt()
            || now-origin.placedAt()>TTL_MS) {
            put(target,new Origin(null,now));
            return null;
        }
        var previous=origins.get(target);
        if (previous!=null && now>=previous.placedAt() && now-previous.placedAt()<=TTL_MS
            && !java.util.Objects.equals(previous.actor(),origin.actor())) {
            // Mixed source: retain an ambiguity marker rather than attributing a later retry.
            put(target,new Origin(null,Math.min(previous.placedAt(),origin.placedAt())));
            return null;
        }
        put(target,origin);
        return origin.actor();
    }

    void forget(Cell cell) { origins.remove(cell); }
    void clear() { origins.clear(); }

    private void put(Cell cell,Origin origin) {
        origins.remove(cell);
        origins.put(cell,origin);
        if (origins.size()>MAX_CELLS) origins.pollFirstEntry();
    }
}

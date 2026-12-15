package dev.stemcraft.service.world.journal;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Bounded, in-memory provenance for directly observed water placement and flow. */
final class JournalWaterOrigins {
    private static final long TTL_MS = 120_000;
    private static final int MAX_CELLS = 8192;
    record Cell(UUID world,int x,int y,int z) {}
    record Actor(UUID id,String name,String gameMode) {}
    record Origin(UUID chain,Actor actor,long placedAt) {}
    private final LinkedHashMap<Cell,Origin> origins=new LinkedHashMap<>();
    private final Set<UUID> gaps=new HashSet<>();
    private final Set<UUID> issued=new HashSet<>();
    private boolean gapsOverflow;

    Origin bucket(Cell target,Actor actor,long now) {
        forget(target);
        var origin=new Origin(UUID.randomUUID(),actor,now);
        if (issued.size()>=MAX_CELLS) gapsOverflow=true;
        else issued.add(origin.chain());
        put(target,origin);
        return origin;
    }

    /** Caller verifies actual source water and a fresh destination before propagating. */
    Actor flow(Cell source,Cell target,long now) {
        var origin=flowOrigin(source,target,now);
        return origin==null ? null : origin.actor();
    }

    Origin flowOrigin(Cell source,Cell target,long now) {
        var origin=at(source,now);
        var previous=origins.get(target);
        if (origin==null || !complete(origin.chain()) || !source.world().equals(target.world())) {
            markGap(origins.get(source));
            markGap(previous);
            put(target,new Origin(null,null,now));
            return null;
        }
        if (previous!=null && !Objects.equals(previous.chain(),origin.chain())) {
            // Mixed sources: retain an ambiguity marker rather than attributing a later retry.
            markGap(origin);
            markGap(previous);
            put(target,new Origin(null,null,Math.min(previous.placedAt(),origin.placedAt())));
            return null;
        }
        put(target,origin);
        return origin.chain()==null ? null : origin;
    }

    Origin at(Cell cell,long now) {
        var value=origins.get(cell);
        return value!=null && now>=value.placedAt() && now-value.placedAt()<=TTL_MS ? value : null;
    }

    void boundary(Cell source,Cell target,long now) {
        var from=origins.get(source);
        var to=origins.get(target);
        if (!Objects.equals(from==null ? null : from.chain(),to==null ? null : to.chain())) {
            markGap(from);
            markGap(to);
            if (to!=null) put(target,new Origin(null,null,now));
        }
    }

    /** Prove that every water-bearing face neighbor belongs to this one observed source. */
    boolean provesWetNeighborhood(Cell target,Origin origin,Iterable<Cell> wet,boolean loaded,long now) {
        if (origin==null || origin.chain()==null) return false;
        boolean unique=loaded && complete(origin.chain());
        for (var cell:wet) {
            var neighbor=origins.get(cell);
            if (neighbor==null || !Objects.equals(neighbor.chain(),origin.chain())) {
                unique=false;
                markGap(neighbor);
            }
        }
        if (!unique) {
            markGap(origin);
            put(target,new Origin(null,null,now));
        }
        return unique;
    }

    void forget(Cell cell) { markGap(origins.remove(cell)); }
    void forgetWorld(UUID world) {
        origins.entrySet().removeIf(entry -> {
            if (!entry.getKey().world().equals(world)) return false;
            markGap(entry.getValue());
            return true;
        });
    }
    void clear() { origins.clear(); gaps.clear(); issued.clear(); gapsOverflow=false; }
    boolean complete(UUID chain) { return chain!=null && !gapsOverflow && issued.contains(chain) && !gaps.contains(chain); }

    private void markGap(Origin origin) {
        if (origin==null || origin.chain()==null) return;
        if (gaps.size()>=MAX_CELLS) gapsOverflow=true;
        else gaps.add(origin.chain());
    }

    private void put(Cell cell,Origin origin) {
        origins.remove(cell);
        origins.put(cell,origin);
        if (origins.size()>MAX_CELLS) markGap(origins.pollFirstEntry().getValue());
    }
}

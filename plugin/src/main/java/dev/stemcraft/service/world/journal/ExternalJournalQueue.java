package dev.stemcraft.service.world.journal;

import dev.stemcraft.integration.worldedit.WorldEditJournalBridge;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Bounded handoff from editor workers to the journal's ordinary database writer. */
final class ExternalJournalQueue implements WorldEditJournalBridge.Sink {
    private static final int MAX_PENDING_CELLS=32_768;
    private final ArrayDeque<WorldEditJournalBridge.Batch> queue=new ArrayDeque<>();
    private final Map<UUID,String> gaps=new LinkedHashMap<>();
    private static final long MAX_PENDING_METADATA=16L*1024*1024;
    private int cells;
    private long metadata;
    private final ExternalEditFence fence=new ExternalEditFence();

    @Override public Runnable beginFaweWrite(UUID world) { return fence.beginChunk(world)::close; }
    ExternalEditFence.Permit tryRollback(UUID world) { return fence.tryRollback(world); }
    boolean hasFaweWrites(UUID world) { return fence.hasWrites(world); }

    @Override public synchronized void batch(WorldEditJournalBridge.Batch batch) {
        if (batch.cells().isEmpty()) return;
        long bytes=batch.cells().stream().mapToLong(WorldEditJournalBridge.Cell::metadataBytes).sum();
        if (batch.cells().size()>MAX_PENDING_CELLS-cells || bytes>MAX_PENDING_METADATA-metadata) {
            gap(batch.world(),"External audit queue capacity exceeded; operation was not partially retained.");
            return;
        }
        queue.add(batch);
        cells+=batch.cells().size();
        metadata+=bytes;
    }
    @Override public synchronized void gap(UUID world,String reason) {
        if (gaps.size()<64) gaps.putIfAbsent(world,reason);
    }
    synchronized boolean hasPending(UUID world) {
        return gaps.containsKey(world) || queue.stream().anyMatch(batch -> batch.world().equals(world));
    }

    synchronized List<WorldEditJournalBridge.Batch> drain() {
        var result=new ArrayList<>(queue);
        queue.clear(); cells=0; metadata=0;
        return result;
    }
    synchronized Map<UUID,String> drainGaps() {
        var result=Map.copyOf(gaps);
        gaps.clear();
        return result;
    }
}

package dev.stemcraft.service.world.trim;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Chooses candidates using known edit records only. An absent record is never eligible. */
final class ChunkTrimPolicy {
    static final int DEFAULT_AGE_MONTHS = 12;
    static final int DEFAULT_BUFFER_CHUNKS = 3;
    static final int DEFAULT_MAX_CHUNKS = 64;

    record Key(int x, int z) {}
    record Mark(Key chunk, long lastEditMillis, boolean keep) {}
    record Selection(List<Key> chunks, int eligible, int protectedMarks, int withinBuffer) {}

    private final int ageMonths;
    private final int bufferChunks;
    private final int maxChunks;

    ChunkTrimPolicy(int ageMonths, int bufferChunks, int maxChunks) {
        if (ageMonths < 1 || ageMonths > 120 || bufferChunks < 0 || bufferChunks > 16
            || maxChunks < 1 || maxChunks > 256) {
            throw new IllegalArgumentException("World trim settings must use 1–120 months, 0–16 buffer chunks and 1–256 chunks per trim.");
        }
        this.ageMonths = ageMonths;
        this.bufferChunks = bufferChunks;
        this.maxChunks = maxChunks;
    }

    Selection select(List<Mark> marks, Instant at) {
        long cutoff = at.atOffset(ZoneOffset.UTC).minusMonths(ageMonths).toInstant().toEpochMilli();
        Map<Key, Mark> keep = new HashMap<>();
        List<Mark> considered = new ArrayList<>();
        for (Mark mark : marks) {
            if (mark.keep() || mark.lastEditMillis() > cutoff) keep.put(mark.chunk(), mark);
            else if (mark.lastEditMillis() > 0) considered.add(mark);
        }
        considered.sort(Comparator.comparingLong(Mark::lastEditMillis)
            .thenComparingInt(mark -> mark.chunk().x()).thenComparingInt(mark -> mark.chunk().z()));
        int eligible = 0;
        List<Key> chunks = new ArrayList<>(Math.min(maxChunks, considered.size()));
        for (Mark mark : considered) {
            if (nearKeep(mark.chunk(),keep)) continue;
            eligible++;
            if (chunks.size() < maxChunks) chunks.add(mark.chunk());
        }
        return new Selection(List.copyOf(chunks), eligible, keep.size(), considered.size()-eligible);
    }

    /** Square buffer: includes diagonals, and protects all three complete rings by default. */
    private boolean nearKeep(Key chunk, Map<Key, Mark> keep) {
        if (keep.isEmpty()) return false;
        for (int x = -bufferChunks; x <= bufferChunks; x++) {
            for (int z = -bufferChunks; z <= bufferChunks; z++) {
                long nx = (long) chunk.x()+x, nz = (long) chunk.z()+z;
                if (nx >= Integer.MIN_VALUE && nx <= Integer.MAX_VALUE
                    && nz >= Integer.MIN_VALUE && nz <= Integer.MAX_VALUE
                    && keep.containsKey(new Key((int) nx,(int) nz))) return true;
            }
        }
        return false;
    }
}

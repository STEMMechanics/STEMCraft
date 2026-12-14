package dev.stemcraft.service.world.trim;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** Retention selection for generated terrain. Does not write or load chunks. */
final class GeneratedChunkTrimPolicy {
    enum Mode {
        MODIFIED, SEEN;

        String label() { return name().toLowerCase(Locale.ROOT); }
    }

    record Retention(int amount, Unit unit) {
        enum Unit { MONTHS, DAYS, FOREVER }
        private static final Pattern SYNTAX = Pattern.compile("([1-9][0-9]{0,3})(mo|d)");

        Retention {
            int limit = unit == Unit.FOREVER ? 0 : unit == Unit.MONTHS ? 120 : 3650;
            if (unit == Unit.FOREVER ? amount != 0 : amount < 1 || amount > limit) throw invalid();
        }

        static Retention parse(String value) {
            if (value.equalsIgnoreCase("forever")) return new Retention(0, Unit.FOREVER);
            var parts = SYNTAX.matcher(value.toLowerCase(Locale.ROOT));
            if (!parts.matches()) throw invalid();
            return new Retention(Integer.parseInt(parts.group(1)), parts.group(2).equals("mo") ? Unit.MONTHS : Unit.DAYS);
        }

        private static IllegalArgumentException invalid() {
            return new IllegalArgumentException("Use 1–120mo, 1–3650d, or forever for trim retention.");
        }

        long cutoff(Instant now) {
            return switch (unit) {
                case FOREVER -> Long.MIN_VALUE;
                case MONTHS -> now.atOffset(ZoneOffset.UTC).minusMonths(amount).toInstant().toEpochMilli();
                case DAYS -> now.minus(amount, ChronoUnit.DAYS).toEpochMilli();
            };
        }

        String arg() {
            return switch (unit) {
                case FOREVER -> "forever";
                case MONTHS -> amount + "mo";
                case DAYS -> amount + "d";
            };
        }
    }

    record Options(Mode mode, Retention retention) { }
    record Selection(Set<AnvilChunkTrimmer.Chunk> chunks, int generated, int eligible, int protectedChunks,
                     int withinBuffer, int unrecorded, int inBatchUnrecorded) { }

    private final Options options;
    private final int radius;
    private final int cap;

    GeneratedChunkTrimPolicy(Options options, int radius, int cap) {
        if (radius < 0 || radius > 16 || cap < 1 || cap > 256)
            throw new IllegalArgumentException("Use 0–16 buffer chunks and 1–256 chunks per trim.");
        this.options = options;
        this.radius = radius;
        this.cap = cap;
    }

    Selection select(Map<AnvilChunkTrimmer.Chunk, ChunkEditTracker.Entry> marks,
                     AnvilChunkTrimmer.GeneratedTerrain terrain, Instant now) throws IOException {
        return select(marks, terrain, now, System.nanoTime() + java.time.Duration.ofSeconds(2).toNanos());
    }

    Selection select(Map<AnvilChunkTrimmer.Chunk, ChunkEditTracker.Entry> marks,
                     AnvilChunkTrimmer.GeneratedTerrain terrain, Instant now, long deadline) throws IOException {
        long cutoff = options.retention().cutoff(now);
        var protectedRows = new HashMap<Integer, TreeSet<Integer>>();
        marks.forEach((chunk, mark) -> {
            long timestamp = options.mode() == Mode.MODIFIED ? mark.lastEditMillis() : mark.lastSeenMillis();
            if (mark.keep() || (timestamp > 0 && timestamp >= cutoff)) {
                protectedRows.computeIfAbsent(chunk.x(), unused -> new TreeSet<>()).add(chunk.z());
            }
        });

        int generated = 0, eligible = 0, protectedChunks = 0, withinBuffer = 0, unrecorded = 0, inBatchUnrecorded = 0;
        var batch = new HashSet<AnvilChunkTrimmer.Chunk>();
        for (var region : terrain.regions()) {
            AnvilChunkTrimmer.verifyInventoryDeadline(deadline);
            var inRegion = new ArrayList<AnvilChunkTrimmer.Chunk>();
            for (int slot = region.slots().nextSetBit(0); slot >= 0; slot = region.slots().nextSetBit(slot + 1)) {
                var chunk = new AnvilChunkTrimmer.Chunk(region.x() * 32 + slot % 32, region.z() * 32 + slot / 32);
                generated++;
                var mark = marks.get(chunk);
                boolean unknown = mark == null || (mark.lastSeenMillis() == 0 && !mark.keep());
                if (unknown) unrecorded++;
                Set<Integer> column = protectedRows.get(chunk.x());
                if (column != null && column.contains(chunk.z())) { protectedChunks++; continue; }
                if (nearKeep(chunk, protectedRows)) { withinBuffer++; continue; }
                eligible++;
                if (batch.isEmpty()) inRegion.add(chunk);
            }
            if (!inRegion.isEmpty()) {
                inRegion.sort(Comparator.comparingLong((AnvilChunkTrimmer.Chunk chunk) -> {
                    var mark = marks.get(chunk);
                    if (mark == null) return 0L;
                    return options.mode() == Mode.MODIFIED ? mark.lastEditMillis() : mark.lastSeenMillis();
                }).thenComparingInt(AnvilChunkTrimmer.Chunk::x).thenComparingInt(AnvilChunkTrimmer.Chunk::z));
                for (int i = 0; i < Math.min(cap, inRegion.size()); i++) {
                    var chunk = inRegion.get(i);
                    var mark = marks.get(chunk);
                    if (mark == null || (mark.lastSeenMillis() == 0 && !mark.keep())) inBatchUnrecorded++;
                    batch.add(chunk);
                }
            }
        }
        AnvilChunkTrimmer.verifyInventoryDeadline(deadline);
        return new Selection(Set.copyOf(batch), generated, eligible, protectedChunks, withinBuffer, unrecorded, inBatchUnrecorded);
    }

    private boolean nearKeep(AnvilChunkTrimmer.Chunk chunk, Map<Integer, TreeSet<Integer>> protectedRows) {
        // Coordinates from Anvil headers have already been bounded, so addition cannot overflow.
        for (int x = chunk.x() - radius; x <= chunk.x() + radius; x++) {
            var column = protectedRows.get(x);
            if (column == null) continue;
            Integer z = column.ceiling(chunk.z() - radius);
            if (z != null && z <= chunk.z() + radius) return true;
        }
        return false;
    }
}

package dev.stemcraft.service.world.trim;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class GeneratedChunkTrimPolicyTest {
    private final Instant now = Instant.parse("2026-12-14T19:00:00Z");
    private final long recent = now.minusSeconds(3600).toEpochMilli();
    private final long old = Instant.parse("2025-02-01T00:00:00Z").toEpochMilli();

    @Test
    void seenIncludesModifiedAndUnrecordedIsConsideredInBothModes() throws Exception {
        var edited = new AnvilChunkTrimmer.Chunk(0,0);
        var walked = new AnvilChunkTrimmer.Chunk(4,0);
        var unknown = new AnvilChunkTrimmer.Chunk(8,0);
        var legacy = new AnvilChunkTrimmer.Chunk(12,0);
        var revisited = new AnvilChunkTrimmer.Chunk(16,0);
        var marks = Map.of(edited, new ChunkEditTracker.Entry(0,0,recent,0,false),
            walked, new ChunkEditTracker.Entry(4,0,0,recent,false),
            legacy, new ChunkEditTracker.Entry(12,0,old,old,false),
            revisited, new ChunkEditTracker.Entry(16,0,old,recent,false));
        var terrain = terrain(0,0,0,4,8,12,16);
        var modified = policy(GeneratedChunkTrimPolicy.Mode.MODIFIED,"12mo",0,64).select(marks,terrain,now);
        assertEquals(Set.of(walked,unknown,legacy,revisited),modified.chunks());
        var seen = policy(GeneratedChunkTrimPolicy.Mode.SEEN,"12mo",0,64).select(marks,terrain,now);
        assertEquals(Set.of(unknown,legacy),seen.chunks());
        assertEquals(1,seen.unrecorded());
        assertEquals(1,seen.inBatchUnrecorded());
        var forever = policy(GeneratedChunkTrimPolicy.Mode.SEEN,"forever",0,64).select(marks,terrain,now);
        assertEquals(Set.of(unknown),forever.chunks());
    }

    @Test
    void keepProtectsItsSquareBufferAcrossNegativeRegionEdgeAndBatchIsCappedAndLocal() throws Exception {
        var manual = new AnvilChunkTrimmer.Chunk(-1,-1);
        var marks = Map.of(manual,new ChunkEditTracker.Entry(-1,-1,0,true));
        var generated = new AnvilChunkTrimmer.GeneratedTerrain(List.of(
            region(0,0,0,4,8),region(1,0,0,4)));
        var selection = policy(GeneratedChunkTrimPolicy.Mode.MODIFIED,"30d",3,1).select(marks,generated,now);
        assertEquals(5,selection.generated());
        assertEquals(1,selection.withinBuffer());
        assertEquals(4,selection.eligible());
        assertEquals(Set.of(new AnvilChunkTrimmer.Chunk(4,0)),selection.chunks());
    }

    @Test
    void calendarMonthsAreNotThirtyDayUnitsAndInvalidDurationsAreRejected() {
        var month = GeneratedChunkTrimPolicy.Retention.parse("1mo");
        var days = GeneratedChunkTrimPolicy.Retention.parse("30d");
        var march = Instant.parse("2026-03-31T12:00:00Z");
        assertEquals(Instant.parse("2026-02-28T12:00:00Z").toEpochMilli(),month.cutoff(march));
        assertEquals(Instant.parse("2026-03-01T12:00:00Z").toEpochMilli(),days.cutoff(march));
        for (String bad : List.of("0d","121mo","3651d","-1d","12m","12mo --unknown","never"))
            assertThrows(IllegalArgumentException.class, () -> GeneratedChunkTrimPolicy.Retention.parse(bad));
    }

    @Test
    void inventoriesOnlyTerrainHeadersAndRefusesMalformedFiles(@TempDir Path world) throws Exception {
        Path directory = Files.createDirectories(world.resolve("region"));
        Path entities = Files.createDirectories(world.resolve("entities"));
        Files.write(entities.resolve("r.1.1.mca"),new byte[8192]);
        byte[] bytes = new byte[4096*3];
        ByteBuffer.wrap(bytes).putInt(1023 * 4,(2 << 8) | 1);
        Files.write(directory.resolve("r.-1.-1.mca"),bytes);
        var terrain = AnvilChunkTrimmer.inventory(world);
        assertEquals(1, terrain.regions().size());
        var result = policy(GeneratedChunkTrimPolicy.Mode.SEEN,"12mo",0,64).select(Map.of(),terrain,now);
        assertEquals(Set.of(new AnvilChunkTrimmer.Chunk(-1,-1)),result.chunks());
        assertThrows(java.io.IOException.class, () -> AnvilChunkTrimmer.inventory(world, System.nanoTime() - 1));
        Files.write(directory.resolve("r.2.2.mca"),new byte[6]);
        assertThrows(java.io.IOException.class,() -> AnvilChunkTrimmer.inventory(world));
    }

    private static GeneratedChunkTrimPolicy policy(GeneratedChunkTrimPolicy.Mode mode, String retention, int radius, int cap) {
        return new GeneratedChunkTrimPolicy(new GeneratedChunkTrimPolicy.Options(mode,
            GeneratedChunkTrimPolicy.Retention.parse(retention)),radius,cap);
    }

    private static AnvilChunkTrimmer.GeneratedTerrain terrain(int x,int z,int... slots) {
        return new AnvilChunkTrimmer.GeneratedTerrain(List.of(region(x,z,slots)));
    }

    private static AnvilChunkTrimmer.GeneratedRegion region(int x,int z,int... slots) {
        var set = new BitSet(1024);
        for (int slot : slots) set.set(slot);
        return new AnvilChunkTrimmer.GeneratedRegion(x,z,set);
    }
}

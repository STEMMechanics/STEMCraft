package dev.stemcraft.service.world.trim;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChunkTrimPolicyTest {
    private final Instant now = Instant.parse("2027-03-31T03:00:00Z");
    private final long old = millis("2025-01-01T00:00:00Z");

    @Test void ageAndBufferBothHaveToQualifyAndUnknownNeverQualifies() {
        var policy = new ChunkTrimPolicy(12,3,64);
        var selection = policy.select(List.of(mark(-2,-2,old,true), mark(1,1,old,false),
            mark(2,1,old,false),mark(20,20,millis("2027-01-01T00:00:00Z"),false),
            mark(17,23,old,false),mark(5,5,0,false)),now);
        assertEquals(List.of(new ChunkTrimPolicy.Key(2,1)),selection.chunks());
        assertEquals(2,selection.protectedMarks());
        assertEquals(2,selection.withinBuffer());
        assertEquals(1,selection.eligible());
    }

    @Test void permanentKeepWithoutAnyEditSuppliesBufferAndAgeBoundaryIsInclusive() {
        var policy = new ChunkTrimPolicy(12,3,2);
        long cutoff = millis("2026-03-31T03:00:00Z");
        var selection = policy.select(List.of(mark(0,0,0,true),mark(-3,0,old,false),
            mark(-4,0,old,false),mark(4,0,cutoff,false),mark(8,0,cutoff+1,false),
            mark(30,1,cutoff,false)),now);
        assertEquals(List.of(new ChunkTrimPolicy.Key(-4,0),new ChunkTrimPolicy.Key(4,0)),selection.chunks());
        assertEquals(3,selection.eligible());
    }

    @Test void invalidSafetySettingsFailClosed() {
        assertThrows(IllegalArgumentException.class,() -> new ChunkTrimPolicy(0,3,64));
        assertThrows(IllegalArgumentException.class,() -> new ChunkTrimPolicy(12,-1,64));
        assertThrows(IllegalArgumentException.class,() -> new ChunkTrimPolicy(12,3,257));
    }

    private static long millis(String iso) { return Instant.parse(iso).toEpochMilli(); }

    private static ChunkTrimPolicy.Mark mark(int x,int z,long edited,boolean keep) {
        return new ChunkTrimPolicy.Mark(new ChunkTrimPolicy.Key(x,z),edited,keep);
    }
}

package dev.stemcraft.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.stemcraft.service.ScriptWorldClock.Crossing.DAWN;
import static dev.stemcraft.service.ScriptWorldClock.Crossing.DUSK;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ScriptWorldClockTest {
    @Test
    void crossesEachWatchedBoundaryOncePerDayWithoutTouchingOtherWorlds() {
        var first = new ScriptWorldClock();
        var other = new ScriptWorldClock();
        assertEquals(List.of(),first.advance(11_995));
        assertEquals(List.of(),other.advance(11_988));
        assertEquals(List.of(DUSK),first.advance(12_005));
        assertEquals(List.of(),other.advance(11_998));
        assertEquals(List.of(DUSK),other.advance(12_008));
        assertEquals(List.of(),first.advance(12_005));
        assertEquals(List.of(),first.advance(11_995));
        assertEquals(List.of(),first.advance(12_005));
        assertEquals(List.of(),first.advance(23_995));
        assertEquals(List.of(DAWN),first.advance(24_005));
        assertEquals(List.of(),first.advance(35_995));
        assertEquals(List.of(DUSK),first.advance(36_005));
    }

    @Test
    void neverFiresForInitialSamplesOrLargeTimeJumps() {
        var clock = new ScriptWorldClock();
        assertEquals(List.of(),clock.advance(12_004));
        assertEquals(List.of(),clock.advance(34_000));
        assertEquals(List.of(),clock.advance(36_003));
        assertEquals(List.of(),clock.advance(47_999));
        assertEquals(List.of(DAWN),clock.advance(48_000));
    }
}

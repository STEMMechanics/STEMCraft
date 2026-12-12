package dev.stemcraft.service;

import java.util.ArrayList;
import java.util.List;

/** Counts daylight boundaries once per observed game day, not on editor load or large /time jumps. */
final class ScriptWorldClock {
    enum Crossing { DAWN, DUSK }

    private static final int DAY = 24_000;
    static final int SUNSET = 12_000;
    private static final int MAX_NATURAL_ADVANCE = 20;
    private long previous = Long.MIN_VALUE;
    private long lastDawn = Long.MIN_VALUE;
    private long lastDusk = Long.MIN_VALUE;

    List<Crossing> advance(long fullTime) {
        long from = previous;
        previous = fullTime;
        // Starting, rewinding, or changing the time by command isn't a normal crossing.
        if (from == Long.MIN_VALUE || fullTime <= from || fullTime - from > MAX_NATURAL_ADVANCE) return List.of();

        List<Crossing> events = new ArrayList<>(1);
        long day = Math.floorDiv(fullTime, DAY);
        if (Math.floorDiv(from, DAY) < day && day > lastDawn) {
            lastDawn = day;
            events.add(Crossing.DAWN);
        }
        long dusk = Math.floorDiv(fullTime - SUNSET, DAY);
        if (Math.floorDiv(from - SUNSET, DAY) < dusk && dusk > lastDusk) {
            lastDusk = dusk;
            events.add(Crossing.DUSK);
        }
        return List.copyOf(events);
    }
}

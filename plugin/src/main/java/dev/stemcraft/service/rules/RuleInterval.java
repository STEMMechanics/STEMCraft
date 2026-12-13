package dev.stemcraft.service.rules;

import java.util.List;
import java.util.Map;

/** Tick conversion for repeat hats. Older scripts without a unit keep their original cadence. */
public final class RuleInterval {
    private RuleInterval() { }

    public static List<Map<String,Object>> fields(String amountKey, int initial, String initialUnit) {
        return List.of(Map.of("id",amountKey,"kind","number","initial",initial,"min",1,"max",1200),
            Map.of("id","unit","kind","choice","initial",initialUnit,"choices",
                "ticks".equals(initialUnit) ? List.of("ticks","seconds") : List.of("seconds","ticks")));
    }

    public static int ticks(Object amount,Object unit) {
        int multiplier = "seconds".equals(unit) ? 20 : "ticks".equals(unit) ? 1 : 0;
        double value = amount instanceof Number number ? number.doubleValue() : Double.NaN;
        if (multiplier == 0 || !(value >= 1 && value <= 1200.0 / multiplier) || value < Math.ceil(value))
            throw new IllegalArgumentException("Choose 1–60 whole seconds or 1–1200 whole ticks.");
        return (int) value * multiplier;
    }
}

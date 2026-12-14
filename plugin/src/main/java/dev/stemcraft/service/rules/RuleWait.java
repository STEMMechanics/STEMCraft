package dev.stemcraft.service.rules;

/** Converts ScriptBlocks Wait durations to the server scheduler's tick units. */
public final class RuleWait {
    public static final String ACTION = "wait";

    /** Schedules a continuation on the Minecraft thread, not a blocking sleep. */
    @FunctionalInterface
    public interface Delay {
        void schedule(int ticks, Runnable resume);
    }

    private RuleWait() { }

    public static String unit(Object value) {
        if ("seconds".equals(value) || "ticks".equals(value)) return (String) value;
        throw new IllegalArgumentException("Choose seconds or ticks for Wait.");
    }

    public static int delay(double amount, String unit) {
        double ticks = amount * ("seconds".equals(unit(unit)) ? 20 : 1);
        if (!Double.isFinite(ticks) || ticks <= 0 || ticks > 1200)
            throw new IllegalArgumentException("Wait needs a positive duration of at most 60 seconds or 1200 ticks.");
        return (int) Math.ceil(ticks);
    }
}

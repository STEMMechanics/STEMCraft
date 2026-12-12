package dev.stemcraft.service.rules;

/** A repeat count is evaluated once when the loop begins and never exceeds twelve. */
public final class RuleLoopCount {
    public static final String ACTION = "repeat-times";
    public static final int MAX = 12;

    private RuleLoopCount() {}

    public static Object source(Object input, boolean ordinaryItem) {
        if (input instanceof Number number) {
            int count = iterations(number.doubleValue());
            if (count > 0) return count;
            throw new IllegalArgumentException("Repeat needs a whole number from 1 to " + MAX + ".");
        }
        return ordinaryItem ? RuleExpressions.basicNumber(input)
            : RuleExpressions.numberOperand(input,(op,reporter,value) -> reporter);
    }

    public static int iterations(double value) {
        return Double.isFinite(value) && value == Math.rint(value) && value >= 1 && value <= MAX ? (int)value : 0;
    }
}

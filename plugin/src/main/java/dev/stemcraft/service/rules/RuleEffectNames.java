package dev.stemcraft.service.rules;

import org.bukkit.NamespacedKey;

import java.util.Locale;
import java.util.Set;

/** Stored effect names and computed text share the same Minecraft name checks. */
public final class RuleEffectNames {
    private static final Set<String> SHARED = Set.of("speed","jump_boost","night_vision",
        "slow_falling","water_breathing","fire_resistance","wither","weakness","slowness");

    private RuleEffectNames() {}

    public static Object source(Object raw, boolean ordinaryItem) {
        if (raw instanceof String text) {
            var name = ordinaryItem ? itemKey(text) : sharedName(text);
            if (name == null)
                throw new IllegalArgumentException(ordinaryItem ? "Enter a Minecraft status effect."
                    : "Choose an effect from the dropdown or enter its Minecraft ID.");
            return name.toString();
        }
        return ordinaryItem ? RuleExpressions.basicTextOperand(raw) : RuleExpressions.textOperand(raw);
    }

    /** Preserve old integer literals while also accepting computed Number blocks. */
    public static Object numberSource(Object value, boolean ordinaryItem, int min, int max) {
        if (value instanceof Number number) {
            if (validNumber(number.doubleValue(),min,max)) return number.intValue();
            throw new IllegalArgumentException("Use a whole number from " + min + " to " + max + ".");
        }
        return ordinaryItem ? RuleExpressions.basicNumber(value)
            : RuleExpressions.numberOperand(value,(op,reporter,input) -> reporter);
    }

    public static boolean validNumber(double value,int min,int max) {
        return Double.isFinite(value) && value == Math.rint(value) && value >= min && value <= max;
    }

    public static NamespacedKey itemKey(String text) {
        if (text == null || text.length() > 100) return null;
        return NamespacedKey.fromString(text.strip().toLowerCase(Locale.ROOT).replace(' ','_'));
    }

    static org.bukkit.potion.PotionEffectType sharedType(String effect) {
        String name = sharedName(effect);
        return name == null ? null : org.bukkit.Registry.MOB_EFFECT.get(NamespacedKey.minecraft(name));
    }

    static String sharedName(String text) {
        var key = itemKey(text);
        return key != null && NamespacedKey.MINECRAFT.equals(key.getNamespace()) && SHARED.contains(key.getKey())
            ? key.getKey() : null;
    }
}

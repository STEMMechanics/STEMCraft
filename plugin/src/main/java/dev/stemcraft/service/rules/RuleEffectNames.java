package dev.stemcraft.service.rules;

import org.bukkit.NamespacedKey;

import java.util.Locale;
import java.util.Set;

/** Stored effect names and computed text share the same Minecraft name checks. */
public final class RuleEffectNames {
    private static final Set<String> SHARED = Set.of("speed","jump_boost","night_vision",
        "slow_falling","water_breathing","fire_resistance");

    private RuleEffectNames() {}

    public static Object source(Object raw, boolean ordinaryItem) {
        if (raw instanceof String text) {
            var name = ordinaryItem ? itemKey(text) : sharedName(text);
            if (name == null)
                throw new IllegalArgumentException(ordinaryItem ? "Enter a Minecraft status effect."
                    : "Use speed, jump boost, night vision, slow falling, water breathing or fire resistance.");
            return name.toString();
        }
        return ordinaryItem ? RuleExpressions.basicTextOperand(raw) : RuleExpressions.textOperand(raw);
    }

    public static NamespacedKey itemKey(String text) {
        if (text == null || text.length() > 100) return null;
        return NamespacedKey.fromString(text.strip().toLowerCase(Locale.ROOT).replace(' ','_'));
    }

    static String sharedName(String text) {
        var key = itemKey(text);
        return key != null && NamespacedKey.MINECRAFT.equals(key.getNamespace()) && SHARED.contains(key.getKey())
            ? key.getKey() : null;
    }
}

package dev.stemcraft.service.rules;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.potion.PotionEffectType;

import java.util.Locale;
import java.util.List;

/** Stored effect names and computed text share the same Minecraft name checks. */
public final class RuleEffectNames {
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

    static PotionEffectType sharedType(String effect) {
        var key = itemKey(effect);
        return key == null ? null : Registry.MOB_EFFECT.get(key);
    }

    /** The running server, not a fixed editor allowlist, defines the effect choices. */
    static List<String> choices() {
        if (Bukkit.getServer() == null) return List.of();
        return Registry.MOB_EFFECT.stream().map(PotionEffectType::getKey)
            .map(RuleEffectNames::displayId).sorted().toList();
    }

    private static String displayId(NamespacedKey key) {
        return NamespacedKey.MINECRAFT.equals(key.getNamespace()) ? key.getKey() : key.toString();
    }

    static String sharedName(String text) {
        var key = itemKey(text);
        return key == null ? null : displayId(key);
    }
}

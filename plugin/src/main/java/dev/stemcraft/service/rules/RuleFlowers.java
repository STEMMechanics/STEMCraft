package dev.stemcraft.service.rules;

import java.util.Locale;
import java.util.Set;

/** Approved small flowers only. Dynamic text must pass the same check as a literal. */
final class RuleFlowers {
    private static final Set<String> SMALL = Set.of("dandelion","poppy","blue_orchid","allium","azure_bluet",
        "red_tulip","orange_tulip","white_tulip","pink_tulip","oxeye_daisy","cornflower","lily_of_the_valley","torchflower");
    private static final Set<String> GARDEN = Set.of("poppy","dandelion");

    private RuleFlowers() {}

    static Object source(Object raw,boolean ordinary,boolean garden) {
        if (raw instanceof String text) {
            String id = id(text,garden);
            if (id == null)
                throw new IllegalArgumentException(garden ? "Use poppy or dandelion for a garden plot." : "Use the name of a small Minecraft flower.");
            return id;
        }
        return ordinary ? RuleExpressions.basicTextOperand(raw) : RuleExpressions.textOperand(raw);
    }

    static String id(String text,boolean garden) {
        if (text == null || text.length() > 80) return null;
        String id = text.strip().toLowerCase(Locale.ROOT);
        if (id.startsWith("minecraft:")) id = id.substring("minecraft:".length());
        id = id.replace(' ','_');
        return (garden ? GARDEN : SMALL).contains(id) ? id : null;
    }
}

package dev.stemcraft.service.rules;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Typed list and position values shared by visual rules. Only bounded queries are allowed. */
final class RuleListValues {
    private RuleListValues() { }

    static String name(Object raw) {
        if (raw instanceof String text && text.strip().matches("[a-zA-Z][a-zA-Z0-9_]{0,23}"))
            return text.strip().toLowerCase(Locale.ROOT);
        throw new IllegalArgumentException("Use a list name like nearby or team_1 (up to 24 letters, numbers or underscores).");
    }

    static Map<String,Object> normalize(Object raw) {
        if (!(raw instanceof Map<?,?> value)) throw new IllegalArgumentException("Connect a list.");
        if ("list".equals(value.get("kind"))) return Map.of("kind","list","name",name(value.get("name")));
        if ("event-list".equals(value.get("kind"))) {
            if (!java.util.Set.of("blocks","items").contains(String.valueOf(value.get("name"))))
                throw new IllegalArgumentException("Choose a list from the event.");
            return Map.of("kind","event-list","name",value.get("name"));
        }
        if (!"players-in-range".equals(value.get("kind"))) throw new IllegalArgumentException("Choose a list.");
        if (!(value.get("radius") instanceof Number n) || n.doubleValue() != n.intValue() || n.intValue() < 1 || n.intValue() > 12)
            throw new IllegalArgumentException("Choose a range between 1 and 12 blocks.");
        if (!(value.get("exclude-owner") instanceof Boolean exclude))
            throw new IllegalArgumentException("Choose whether to include the player who started the script.");
        return Map.of("kind","players-in-range","radius",n.intValue(),"exclude-owner",exclude,"position", RulePositions.normalize(value.get("position")));
    }

    static <E> List<E> resolve(Map<?,?> value, Map<String,List<E>> locals, Map<String,List<E>> event,
                              Function<Map<?,?>,Iterable<E>> query) {
        if ("list".equals(value.get("kind"))) return locals.getOrDefault(value.get("name"),List.of());
        if ("event-list".equals(value.get("kind"))) return event.getOrDefault(value.get("name"),List.of());
        return java.util.stream.StreamSupport.stream(query.apply(value).spliterator(),false).limit(24).toList();
    }
}

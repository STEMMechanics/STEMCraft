package dev.stemcraft.api.service.rules;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Describes an event block supplied by a workspace host. An empty allowedKinds
 * set means any kind; it does not make the event available in other hosts.
 */
public record ScriptHat(String id, String label, String suffix, String bodyContext,
                        Map<String, String> eventValues, Set<String> allowedKinds) {
    public ScriptHat {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(bodyContext, "bodyContext");
        eventValues = Map.copyOf(eventValues);
        allowedKinds = Set.copyOf(allowedKinds);
    }

    public boolean supports(ScriptContext context) {
        return allowedKinds.isEmpty() || allowedKinds.contains(context.targetKind());
    }

    public Map<String, Object> descriptor(String rootContext) {
        Map<String, Object> block = new LinkedHashMap<>(Map.of("id", id, "label", label,
            "category", "event", "contexts", List.of(rootContext), "children", bodyContext,
            "fields", List.of(), "event-values", eventValues));
        if (suffix != null && !suffix.isBlank()) block.put("event-suffix", suffix);
        return Map.copyOf(block);
    }
}

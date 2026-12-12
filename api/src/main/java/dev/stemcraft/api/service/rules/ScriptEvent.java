package dev.stemcraft.api.service.rules;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Runtime event supplied by the host domain, not by Blockly or saved YAML.
 * The values map is structurally immutable; values can be live domain objects.
 */
public record ScriptEvent(ScriptContext context, String eventId, Map<String, Object> values) {
    public ScriptEvent {
        Objects.requireNonNull(context, "context");
        if (eventId == null || eventId.isBlank()) throw new IllegalArgumentException("Script event requires an ID.");
        values = Map.copyOf(values);
    }

    /** Resolve a host value without assuming a particular domain or addon class. */
    public <T> Optional<T> value(String name, Class<T> type) {
        Object value = values.get(name);
        return type.isInstance(value) ? Optional.of(type.cast(value)) : Optional.empty();
    }
}

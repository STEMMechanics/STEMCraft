package dev.stemcraft.api.service.rules;

import java.util.List;
import java.util.Map;

/** An addon-owned Blockly statement; the descriptor is captured on registration. */
public interface ScriptAction {
    /** Stable namespaced ID, for example `example:wave`. */
    String id();

    /** Plain text label shown in the toolbox and on the block. */
    String label();

    /** Validated literal inputs in display order. */
    List<ScriptInput> inputs();

    /** Whether this action is available for this trusted target and event; do not mutate state here. */
    boolean supports(ScriptContext context, String eventId);

    /** Called with validated immutable arguments on the host event's server thread. */
    void run(ScriptEvent event, Map<String, Object> args);
}

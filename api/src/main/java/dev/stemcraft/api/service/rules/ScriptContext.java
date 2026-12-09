package dev.stemcraft.api.service.rules;

import java.util.Set;

/**
 * Identifies the object a workspace edits or a script runs on. The host owns
 * the kind, ID and capability strings; they are not taken from Blockly input.
 */
public record ScriptContext(String targetKind, String targetId, Set<String> capabilities) {
    public static final String ITEM = "minecraft:item";

    public ScriptContext {
        if (targetKind == null || targetKind.isBlank() || targetId == null || targetId.isBlank()) {
            throw new IllegalArgumentException("Script context requires a target kind and ID.");
        }
        capabilities = Set.copyOf(capabilities);
    }
}

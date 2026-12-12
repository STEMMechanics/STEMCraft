package dev.stemcraft.api.service.rules;

/** A typed, bounded input to a registered ScriptBlocks action. */
public record ScriptInput(String id, String label, boolean required, int maxLength, Kind kind) {
    public enum Kind { LITERAL, NPC, PLAYER, MESSAGE }

    public ScriptInput(String id, String label, boolean required, int maxLength) {
        this(id,label,required,maxLength,Kind.LITERAL);
    }
    public ScriptInput {
        java.util.Objects.requireNonNull(kind);
        if (id == null || !id.matches("[a-z][a-z0-9_-]{0,39}")
                || "type".equals(id) || "children".equals(id) || "otherwise".equals(id) || "legacy-cap".equals(id)) {
            throw new IllegalArgumentException("Script input IDs must be unreserved lowercase names.");
        }
        if (label == null || label.isBlank() || label.length() > 80)
            throw new IllegalArgumentException("Script input labels must contain 1 to 80 characters.");
        if (maxLength < 1 || maxLength > 4096)
            throw new IllegalArgumentException("Script input maximum length must be between 1 and 4096.");
    }

    public static ScriptInput npc(String id, String label) { return new ScriptInput(id,label,true,1,Kind.NPC); }
    public static ScriptInput player(String id, String label) { return new ScriptInput(id,label,true,1,Kind.PLAYER); }
    public static ScriptInput message(String id, String label, int maxLength) { return new ScriptInput(id,label,true,maxLength,Kind.MESSAGE); }

    /** Required non-blank text, at most 512 characters. */
    public static ScriptInput text(String id, String label) {
        return new ScriptInput(id, label, true, 512);
    }
}

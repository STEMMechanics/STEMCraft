package dev.stemcraft.api.service.rules;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Bounded, plain-text Blockly note metadata, not part of a running script. */
public final class ScriptWorkspaceNotes {
    public static final String KEY = "notes";
    private static final int MAX_NOTES = 12;
    private static final int MAX_TEXT = 1000;
    private static final int MAX_POSITION = 100_000;
    private static final int MAX_SIZE = 4000;

    private ScriptWorkspaceNotes() { }

    /** Read and validate notes from a single authoring workspace, ignoring executable blocks. */
    public static List<Map<String, Object>> fromWorkspace(Object raw) {
        if (raw instanceof List<?> roots && roots.size() == 1 && roots.getFirst() instanceof Map<?, ?> root
            && root.containsKey(KEY)) return normalize(root.get(KEY));
        return List.of();
    }

    /** Validate untrusted note content and geometry before storing it. */
    public static List<Map<String, Object>> normalize(Object raw) {
        if (!(raw instanceof List<?> rows) || rows.size() > MAX_NOTES)
            throw new IllegalArgumentException("Add at most " + MAX_NOTES + " sticky notes.");
        var notes = new ArrayList<Map<String, Object>>();
        for (Object row : rows) {
            if (!(row instanceof Map<?, ?> note)
                || !(note.get("text") instanceof String text) || text.length() > MAX_TEXT
                || !(note.get("collapsed") instanceof Boolean collapsed))
                throw new IllegalArgumentException("Sticky notes must be plain text, up to " + MAX_TEXT + " characters each.");
            notes.add(Map.of("text", text, "collapsed", collapsed,
                "x", number(note.get("x"), -MAX_POSITION, MAX_POSITION),
                "y", number(note.get("y"), -MAX_POSITION, MAX_POSITION),
                "width", number(note.get("width"), 1, MAX_SIZE),
                "height", number(note.get("height"), 1, MAX_SIZE)));
        }
        return List.copyOf(notes);
    }

    private static double number(Object value, int min, int max) {
        if (value instanceof Number number && Double.isFinite(number.doubleValue())
            && number.doubleValue() >= min && number.doubleValue() <= max) return number.doubleValue();
        throw new IllegalArgumentException("A sticky note has an invalid position or size.");
    }
}

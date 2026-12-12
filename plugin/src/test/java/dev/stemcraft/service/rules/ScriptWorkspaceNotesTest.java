package dev.stemcraft.service.rules;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ScriptWorkspaceNotesTest {
    @Test
    void authoredNotesReopenAndDoNotEnterRuntime() {
        var note = Map.of("text", "Remind players about the second step.\n<Example>",
            "x", 310.5, "y", -12.25, "width", 220.0, "height", 140.0, "collapsed", true);
        var authored = List.of(Map.of("type", "active-for", "seconds", 30, "children", List.of(), "notes", List.of(note)));
        var clean = List.of(Map.of("type", "active-for", "seconds", 30, "children", List.of()));
        assertEquals(ConsumableScriptBlocks.validate(clean), ConsumableScriptBlocks.validate(authored));
        var item = new LinkedHashMap<String, Object>();
        ConsumableScriptBlocks.saveEditor(item, authored, 30);
        var editor = ConsumableScriptBlocks.editor(item.get("abilities"));
        var root = com.google.gson.JsonParser.parseString(editor.value()).getAsJsonArray().get(0).getAsJsonObject();
        var loaded = root.getAsJsonArray("notes").get(0).getAsJsonObject();
        assertEquals(note.get("text"), loaded.get("text").getAsString());
        assertTrue(loaded.get("collapsed").getAsBoolean());
        assertEquals(310.5, loaded.get("x").getAsDouble());
        assertEquals(-12.25, loaded.get("y").getAsDouble());
        assertEquals(220.0, loaded.get("width").getAsDouble());
        assertEquals(140.0, loaded.get("height").getAsDouble());

        ConsumableScriptBlocks.saveEditor(item, clean, 30);
        assertFalse(ConsumableScriptBlocks.editor(item.get("abilities")).value().contains("\"notes\""));
    }

    @Test
    void rejectsInvalidNoteStateAndBoundsStoredText() {
        var point = Map.of("text", "note", "x", 5, "y", 5, "width", 210, "height", 130, "collapsed", false);
        assertThrows(IllegalArgumentException.class,
            () -> ScriptWorkspaceNotes.normalize(java.util.Collections.nCopies(13, point)));
        var malicious = new LinkedHashMap<String, Object>(point);
        malicious.put("x", Double.POSITIVE_INFINITY);
        assertThrows(IllegalArgumentException.class, () -> ScriptWorkspaceNotes.normalize(List.of(malicious)));
        malicious.put("x", 0);
        malicious.put("text", "x".repeat(1001));
        assertThrows(IllegalArgumentException.class, () -> ScriptWorkspaceNotes.normalize(List.of(malicious)));
    }
}

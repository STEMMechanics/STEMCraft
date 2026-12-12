package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.rules.RuleBlock;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConsumableProceduresTest {
    @Test
    void expandsTwoCallsAndPreservesTheDefinitionAndCallIdsForReopening() {
        var raw = program(List.of(definition("greet", "Say hello", say("Hello"))), call("greet"), say("Then"), call("greet"));
        var compiled = ConsumableScriptBlocks.validate(raw).getFirst().children().getFirst().children();
        assertEquals(List.of("say", "say", "say"), compiled.stream().map(RuleBlock::type).toList());
        assertEquals(List.of("Hello", "Then", "Hello"), compiled.stream().map(block -> block.text("message")).toList());

        var item = new LinkedHashMap<String, Object>();
        ConsumableScriptBlocks.saveEditor(item, raw, 13);
        var editor = ConsumableScriptBlocks.editor(item.get("abilities"));
        assertTrue(editor.value().contains("Say hello"));
        assertTrue(editor.value().contains("call-procedure"));
        assertTrue(editor.value().contains("greet"));
        assertEquals("13", ConsumableScriptBlocks.duration(item.get("abilities")));
    }

    @Test
    void callsCannotCrossItemBoundariesOrRunWithMissingEventValues() {
        assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.validate(program(List.of(), call("greet"))));
        var scoped = definition("c", "Cancel", Map.of("type", "cancel-hit"));
        assertThrows(ConsumableScriptBlocks.InvalidContext.class,
            () -> ConsumableScriptBlocks.validate(program(List.of(scoped), call("c"))));
    }

    @Test
    void rejectsUnusedCyclesAndOversizedUnrolledPrograms() {
        var cycle = List.of(definition("a", "First", call("b")), definition("b", "Second", call("a")));
        var e = assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.validate(program(cycle, say("Hello"))));
        assertTrue(e.getMessage().contains("cannot call themselves"));
        var lots = List.of(definition("a", "First", call("b"), call("b"), call("b"), call("b"), call("b")),
            definition("b", "Second", say("1"), say("2"), say("3"), say("4"), say("5")));
        assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.validate(program(lots, call("a"))));
    }

    private static List<Map<String, Object>> program(List<Map<String, Object>> procedures, Map<?, ?>... body) {
        return List.of(Map.of("type", "active-for", "seconds", 10, "procedures", procedures, "children",
            List.of(Map.of("type", "when-started", "children", List.of(body)))));
    }

    private static Map<String, Object> definition(String id, String name, Map<?, ?>... body) {
        return Map.of("id", id, "name", name, "children", List.of(body));
    }

    private static Map<String, Object> call(String id) { return Map.of("type", "call-procedure", "procedure", id); }

    private static Map<String, Object> say(String message) { return Map.of("type", "say", "message", message); }
}

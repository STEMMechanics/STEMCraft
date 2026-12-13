package dev.stemcraft.feature;

import com.google.gson.Gson;
import dev.stemcraft.service.rules.ItemUseScriptEditor;
import dev.stemcraft.service.rules.RuleWait;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItemScriptWaitTest {
    @Test
    void waitsInALoopWithoutSkippingItsParentOrLosingVariables() throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString("""
            scriptblocks:
              - event: item-use
                do:
                  - set-variable: {name: pulse, value: {kind: text, value: ready}}
                  - repeat-times:
                      times: 2
                      do:
                        - if: {boolean: true}
                          then:
                            - tell: {player: event.player, message: before}
                            - wait:
                                amount: {reporter: arithmetic, operator: add, left: 2, right: 3}
                                unit: ticks
                            - tell: {player: event.player, message: {kind: variable, name: pulse}}
                  - wait: {amount: 0.25, unit: seconds}
                  - tell: {player: event.player, message: done}
            """);
        var field = ItemUseScriptEditor.editor(yaml.get("scriptblocks"), null);
        assertEquals("rule-list", field.type());
        var roundTrip = ItemUseScriptEditor.toNative(new Gson().fromJson(field.value(), List.class));
        var program = ItemScriptProgram.compileEvents(roundTrip, "item").get(ItemScriptProgram.Trigger.USE).program();
        var context = mock(ItemScriptProgram.Context.class);
        var resumes = new ArrayDeque<Runnable>();
        doAnswer(call -> {
            assertEquals(5, call.getArgument(0, Integer.class));
            resumes.add(call.getArgument(1));
            return null;
        }).when(context).defer(anyInt(), any());
        var level = ItemScriptProgram.MessageType.INFO;

        program.run(context);
        verify(context).tell(level, "before");
        verify(context, never()).tell(level, "ready");
        assertEquals(1, resumes.size());
        resumes.removeFirst().run();
        verify(context).tell(level, "ready");
        verify(context, times(2)).tell(level, "before");
        assertEquals(1, resumes.size());
        resumes.removeFirst().run();
        verify(context, times(2)).tell(level, "ready");
        verify(context, never()).tell(level, "done");
        assertEquals(1, resumes.size());
        resumes.removeFirst().run();
        verify(context).tell(level, "done");
        assertTrue(resumes.isEmpty());
    }

    @Test
    void rejectsWaitInEventsThatCannotOutliveTheirCallbackAndEnforcesBounds() {
        Object wait = Map.of("wait", Map.of("unit", "ticks", "amount", 1));
        var blocks = List.of(Map.of("event", "item-block-drops", "do", List.of(wait)));
        assertThrows(IllegalArgumentException.class, () -> ItemScriptProgram.compileEvents(blocks, "item"));
        assertEquals(20, RuleWait.delay(1, "seconds"));
        assertEquals(2, RuleWait.delay(1.1, "ticks"));
        for (double invalid : new double[] {0, -1, Double.NaN, Double.POSITIVE_INFINITY, 1201}) {
            assertThrows(IllegalArgumentException.class, () -> RuleWait.delay(invalid, "ticks"));
        }
    }
}

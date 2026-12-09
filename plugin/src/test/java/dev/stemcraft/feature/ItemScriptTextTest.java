package dev.stemcraft.feature;

import com.google.gson.Gson;
import dev.stemcraft.service.rules.ItemUseScriptEditor;
import dev.stemcraft.service.rules.RuleExpressions;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItemScriptTextTest {
    @Test
    void itemEditorRoundTripRunsComposedTextInTellVariableAndCondition() throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString("""
            scriptblocks:
              - event: item-use
                do:
                  - set-variable:
                      name: target
                      value:
                        kind: text
                        value: {text-op: title-case, text: aLEX}
                  - if:
                      is-player-online: {text-op: lowercase, text: {property: variable, kind: target}}
                    then:
                      - tell:
                          player: event.player
                          message:
                            kind: text
                            value:
                              text-op: join
                              text: 'Hello '
                              other: {property: variable, kind: target}
                  - if:
                      text-equals:
                        op: text-equals
                        relation: eq
                        left: {text-op: substring, text: hiAlex, start: 3, end: 6}
                        right: {property: variable, kind: target}
                    then:
                      - tell: {player: event.player, message: Match}
                  - tell:
                      player: event.player
                      message:
                        kind: number
                        value:
                          reporter: text-length
                          text: {text-op: join, text: '😀', other: {property: variable, kind: target}}
                  - tell:
                      player: event.player
                      message:
                        kind: text
                        value:
                          text-op: character-at
                          text: '😀x'
                          index: {reporter: find-text, search: x, text: '😀x'}
            """);
        var field = ItemUseScriptEditor.editor(yaml.get("scriptblocks"),null);
        assertEquals("rule-list",field.type());
        var saved = ItemUseScriptEditor.toNative(new Gson().fromJson(field.value(), List.class));
        var program = ItemScriptProgram.compileEvents(saved,"item")
            .get(ItemScriptProgram.Trigger.USE).program();
        var context = mock(ItemScriptProgram.Context.class);
        when(context.onlinePlayers()).thenReturn(List.of("Alex"));
        program.run(context);
        var ordered = inOrder(context);
        ordered.verify(context).tell(ItemScriptProgram.MessageType.INFO,"Hello Alex");
        ordered.verify(context).tell(ItemScriptProgram.MessageType.INFO,"Match");
        ordered.verify(context).tell(ItemScriptProgram.MessageType.INFO,"5");
        ordered.verify(context).tell(ItemScriptProgram.MessageType.INFO,"x");
    }

    @Test
    void itemTextMixesWithMathButRetainsTheNestingLimit() {
        Object text = "hello";
        for (int i = 0; i < 4; ++i)
            text = Map.of("text-op","character-at","text","hello","index",Map.of("reporter","text-length","text",text));
        Object tooDeep = text;
        assertThrows(IllegalArgumentException.class, () -> RuleExpressions.basicTextOperand(tooDeep));
    }
}

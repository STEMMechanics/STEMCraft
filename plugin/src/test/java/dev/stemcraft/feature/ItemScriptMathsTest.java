package dev.stemcraft.feature;

import com.google.gson.Gson;
import dev.stemcraft.service.rules.ItemUseScriptEditor;
import dev.stemcraft.service.rules.RuleExpressions;
import dev.stemcraft.service.rules.RuleVariables;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItemScriptMathsTest {
    @Test void mathOperatorsRoundtripAndRunInsideVariablesAndIf() throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString("""
            scriptblocks:
              - event: item-use
                do:
                  - set-variable:
                      name: score
                      value:
                        kind: number
                        value:
                          reporter: round
                          mode: up
                          value: {reporter: arithmetic, operator: divide, left: 7, right: 2}
                  - set-variable:
                      name: result
                      value:
                        kind: number
                        value:
                          reporter: arithmetic
                          operator: add
                          left:
                            reporter: arithmetic
                            operator: remainder
                            left: {reporter: variable, name: score}
                            right: 3
                          right: {reporter: sqrt, value: 9}
                  - if:
                      number-compare:
                        op: number-compare
                        relation: eq
                        left: {reporter: variable, name: result}
                        right: 4
                    then:
                      - tell: {player: event.player, message: {kind: variable, name: result}}
                    else:
                      - tell: {player: event.player, message: wrong}
            """);
        var field = ItemUseScriptEditor.editor(yaml.get("scriptblocks"), null);
        assertEquals("rule-list",field.type());
        var saved = ItemUseScriptEditor.toNative(new Gson().fromJson(field.value(),List.class));
        var context = mock(ItemScriptProgram.Context.class);
        ItemScriptProgram.compileEvents(saved,"item").get(ItemScriptProgram.Trigger.USE)
            .program().run(context);
        verify(context).tell(ItemScriptProgram.MessageType.INFO,"4");
        verify(context, never()).tell(ItemScriptProgram.MessageType.INFO,"wrong");
    }

    @Test void undefinedMathDoesNotBecomeAComparableNumber() {
        var vars=new RuleVariables();
        var squareRoot=RuleExpressions.basicNumber(Map.of("reporter","sqrt","value",-1));
        var division=RuleExpressions.basicNumber(Map.of("reporter","arithmetic","operator","divide","left",5,"right",0));
        var comparison=RuleExpressions.basicNumberCompare(Map.of("op","number-compare","relation","ne","left",squareRoot,"right",0));
        assertTrue(Double.isNaN(RuleExpressions.basicNumberValue(squareRoot,vars,location -> null)));
        assertTrue(Double.isNaN(RuleExpressions.basicNumberValue(division,vars,location -> null)));
        assertFalse(RuleExpressions.testBasicNumberCompare(comparison,vars,location -> null));
    }
}

package dev.stemcraft.feature;

import com.google.gson.Gson;
import dev.stemcraft.service.rules.ItemUseScriptEditor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItemScriptVariableTest {
    @Test
    void itemVariablesRoundtripAndShareValuesOnlyInsideOneEventRun() throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString("""
            scriptblocks:
              - event: item-use
                do:
                  - tell: {player: event.player, message: {kind: variable-type, name: current}}
                  - set-variable:
                      name: current
                      value: {kind: object, value: {kind: player}}
                  - set-variable:
                      name: available
                      value: {kind: condition, value: {op: is-player-online, name: Alex}}
                  - if: {variable: available}
                    then:
                      - tell: {player: event.player, message: {kind: variable, name: current}}
                  - tell: {player: event.player, message: {kind: variable-type, name: current}}
                  - tell: {player: event.player, message: {kind: text, value: {property: player-name, kind: owner}}}
            """);
        var field = ItemUseScriptEditor.editor(yaml.get("scriptblocks"),null);
        assertEquals("rule-list",field.type());
        var saved = ItemUseScriptEditor.toNative(new Gson().fromJson(field.value(), List.class));
        var program = ItemScriptProgram.compileEvents(saved,"item")
            .get(ItemScriptProgram.Trigger.USE).program();
        var context = mock(ItemScriptProgram.Context.class);
        when(context.playerName()).thenReturn("Alex");
        when(context.onlinePlayers()).thenReturn(List.of("Alex"));
        program.run(context);
        when(context.onlinePlayers()).thenReturn(List.of());
        program.run(context);
        var ordered = inOrder(context);
        ordered.verify(context).tell(ItemScriptProgram.MessageType.INFO,"unset");
        ordered.verify(context).tell(ItemScriptProgram.MessageType.INFO,"Alex");
        ordered.verify(context).tell(ItemScriptProgram.MessageType.INFO,"player");
        ordered.verify(context).tell(ItemScriptProgram.MessageType.INFO,"Alex");
        ordered.verify(context).tell(ItemScriptProgram.MessageType.INFO,"unset");
        ordered.verify(context).tell(ItemScriptProgram.MessageType.INFO,"player");
        ordered.verify(context).tell(ItemScriptProgram.MessageType.INFO,"Alex");
    }
    @Test
    void unsetBlocksRoundTripAndRunInAnOrdinaryItemScript() throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString("""
            scriptblocks:
              - event: item-use
                do:
                  - if: {variable-is-unset: cloud-spot}
                    then:
                      - tell: {player: event.player, message: before}
                  - set-variable: {name: cloud-spot, value: {kind: condition, value: {op: boolean, value: false}}}
                  - if: {variable-is-unset: cloud-spot}
                    then:
                      - tell: {player: event.player, message: 'wrong: false was treated as unset'}
                  - unset-variable: cloud-spot
                  - if: {variable-is-unset: cloud-spot}
                    then:
                      - tell: {player: event.player, message: after}
            """);
        var field = ItemUseScriptEditor.editor(yaml.get("scriptblocks"),null);
        assertEquals("rule-list",field.type());
        assertTrue(field.value().contains("unset-variable"));
        assertTrue(field.value().contains("variable-is-unset"));
        var saved = ItemUseScriptEditor.toNative(new Gson().fromJson(field.value(), List.class));
        var program = ItemScriptProgram.compileEvents(saved,"item").get(ItemScriptProgram.Trigger.USE).program();
        var context = mock(ItemScriptProgram.Context.class);
        program.run(context);
        var ordered = inOrder(context);
        ordered.verify(context).tell(ItemScriptProgram.MessageType.INFO,"before");
        ordered.verify(context).tell(ItemScriptProgram.MessageType.INFO,"after");
        verify(context,never()).tell(eq(ItemScriptProgram.MessageType.INFO),startsWith("wrong:"));
    }
}

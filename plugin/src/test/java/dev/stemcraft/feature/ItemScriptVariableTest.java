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
        ordered.verify(context).tell(ItemScriptProgram.MessageType.INFO,"unset");
        ordered.verify(context).tell(ItemScriptProgram.MessageType.INFO,"player");
    }
}

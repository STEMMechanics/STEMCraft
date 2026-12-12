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

    @Test void randomChanceRoundTripsAndUsesTheCurrentPercentage() {
        var percent = Map.of("reporter","variable","name","odds");
        var chance = Map.of("op","random-chance","percent",percent);
        var raw = List.of(Map.of("type","item-events","children",List.of(
            Map.of("type","item-use","children",List.of(
                Map.of("type","set-variable","variable-name","odds","variable-value",Map.of("kind","number","value",0)),
                Map.of("type","if-expression","test",chance,"children",List.of(Map.of("type","tell","message-type","info","message","wrong"))),
                Map.of("type","set-variable","variable-name","odds","variable-value",Map.of("kind","number","value",100)),
                Map.of("type","set-variable","variable-name","won","variable-value",Map.of("kind","condition","value",chance)),
                Map.of("type","if-expression","test",Map.of("op","variable-truth","name","won"),
                    "children",List.of(Map.of("type","tell","message-type","info","message","won"))))))));
        var saved = ItemUseScriptEditor.toNative(raw);
        var field = ItemUseScriptEditor.editor(saved,null);
        assertEquals("rule-list",field.type());
        assertTrue(field.value().contains("random-chance"));
        var reopened = ItemUseScriptEditor.toNative(new Gson().fromJson(field.value(),List.class));
        assertEquals(saved,reopened);
        var context = mock(ItemScriptProgram.Context.class);
        ItemScriptProgram.compileEvents(reopened,"item").get(ItemScriptProgram.Trigger.USE).program().run(context);
        verify(context).tell(ItemScriptProgram.MessageType.INFO,"won");
        verify(context,never()).tell(ItemScriptProgram.MessageType.INFO,"wrong");
    }

    @Test void itemPlayerLevelsRoundTripAndExecute() {
        var visual = List.of(Map.of("type","item-events","children",List.of(Map.of("type","item-use",
            "children",List.of(Map.of("type","set-player-air","who","owner",
                "amount",Map.of("reporter","player-max-air","player","owner")),
                Map.of("type","set-player-food","who","owner","amount",30))))));
        var saved = ItemUseScriptEditor.toNative(visual);
        var field = ItemUseScriptEditor.editor(saved,null);
        assertEquals("rule-list",field.type());
        var reopened = ItemUseScriptEditor.toNative(new Gson().fromJson(field.value(),List.class));
        var context = mock(ItemScriptProgram.Context.class);
        var player = mock(org.bukkit.entity.Player.class);
        when(context.player()).thenReturn(player);
        when(player.isOnline()).thenReturn(true);
        when(player.getMaximumAir()).thenReturn(240);
        ItemScriptProgram.compileEvents(reopened,"item").get(ItemScriptProgram.Trigger.USE).program().run(context);
        verify(player).setRemainingAir(240);
        verify(player).setFoodLevel(20);
    }

    @Test void heldItemCanThrottleHalfHeartHealingForNearbyPlayers() {
        var heal = Map.of("heal",Map.of("player","current","hearts",0.5));
        var nearby = Map.of("kind","players-in-range","radius",5,"exclude-owner",true,
            "position",Map.of("kind","owner"));
        var loop = Map.of("for-each-world",Map.of("list",nearby,"do",List.of(heal)));
        var nativeScript = List.of(Map.of("event","item-while-held","do",
            List.of(Map.of("throttle",Map.of("ticks",20,"do",List.of(loop))))));
        var field = ItemUseScriptEditor.editor(nativeScript,null);
        assertEquals("rule-list",field.type());
        var reopened = ItemUseScriptEditor.toNative(new Gson().fromJson(field.value(),List.class));
        var program = ItemScriptProgram.compileEvents(reopened,"lantern").get(ItemScriptProgram.Trigger.WHILE_HELD).program();
        var context = mock(ItemScriptProgram.Context.class);
        var wearer = mock(org.bukkit.entity.Player.class);
        var nearbyPlayer = mock(org.bukkit.entity.Player.class);
        var health = mock(org.bukkit.attribute.AttributeInstance.class);
        when(context.player()).thenReturn(wearer);
        when(context.nearbyPlayers(isNull(),eq(5),eq(true))).thenReturn(List.of(nearbyPlayer));
        when(nearbyPlayer.isOnline()).thenReturn(true);
        when(nearbyPlayer.getHealth()).thenReturn(18D);
        when(nearbyPlayer.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH)).thenReturn(health);
        when(health.getValue()).thenReturn(20D);
        var guard = new ItemScriptProgram.GuardState();
        program.run(context,guard,0);
        program.run(context,guard,5);
        program.run(context,guard,20);
        verify(nearbyPlayer,times(2)).setHealth(19D);
        verify(wearer,never()).setHealth(anyDouble());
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

package dev.stemcraft.feature;

import com.google.gson.Gson;
import dev.stemcraft.service.rules.ItemUseScriptEditor;
import dev.stemcraft.service.rules.RuleExpressions;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.ScoreboardManager;
import org.bukkit.scoreboard.Team;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItemScriptTextTest {
    @Test
    void ordinaryItemRepeatRestoresLiteralAndComputedCountAndKeepsItsBound() {
        var action = Map.of("tell",Map.of("player","event.player","message","Loop"));
        var computed = Map.of("reporter","arithmetic","operator","add","left",2,"right",1);
        var over = Map.of("reporter","arithmetic","operator","add","left",12,"right",1);
        var script = List.of(Map.of("event","item-use","do",List.of(
            Map.of("repeat-times",Map.of("times",2,"do",List.of(action))),
            Map.of("repeat-times",Map.of("times",computed,"do",List.of(action))),
            Map.of("repeat-times",Map.of("times",over,"do",List.of(action))))));
        var field = ItemUseScriptEditor.editor(script,null);
        assertEquals("rule-list",field.type());
        assertTrue(field.value().contains("repeat-times"));
        var saved = ItemUseScriptEditor.toNative(new Gson().fromJson(field.value(),List.class));
        var program = ItemScriptProgram.compileEvents(saved,"sample").get(ItemScriptProgram.Trigger.USE).program();
        var context = mock(ItemScriptProgram.Context.class);
        program.run(context);
        verify(context,times(5)).tell(ItemScriptProgram.MessageType.INFO,"Loop");
    }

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
    void heldItemRoundTripHealsOnlyNearbyScoreboardTeammates() throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString("""
            scriptblocks:
              - event: item-while-held
                do:
                  - for-each-world:
                      list: {kind: players-in-range, radius: 5, position: {kind: owner}, exclude-owner: true}
                      do:
                        - if:
                            text-equals:
                              op: text-equals
                              left: {property: player-team, kind: player}
                              right: {property: player-team, kind: owner}
                          then:
                            - heal: {player: current, hearts: 2}
            """);
        var nativeScript = yaml.get("scriptblocks");
        ItemScriptBlocksFeature.validateScriptBlocks(nativeScript, "lantern");
        var field = ItemUseScriptEditor.editor(nativeScript,null);
        assertEquals("rule-list",field.type());
        var saved = ItemUseScriptEditor.toNative(new Gson().fromJson(field.value(),List.class));
        var program = ItemScriptProgram.compileEvents(saved,"lantern")
            .get(ItemScriptProgram.Trigger.WHILE_HELD).program();
        var context = mock(ItemScriptProgram.Context.class);
        Player holder = injuredPlayer("Holder"), ally = injuredPlayer("Ally");
        Player rival = injuredPlayer("Rival"), unteamed = injuredPlayer("NoTeam");
        when(context.player()).thenReturn(holder);
        when(context.nearbyPlayers(null,5,true)).thenReturn(List.of(ally,rival,unteamed));
        var manager = mock(ScoreboardManager.class);
        var board = mock(Scoreboard.class);
        var red = mock(Team.class);
        var blue = mock(Team.class);
        when(manager.getMainScoreboard()).thenReturn(board);
        when(red.getName()).thenReturn("red");
        when(blue.getName()).thenReturn("blue");
        when(board.getEntryTeam("Holder")).thenReturn(red);
        when(board.getEntryTeam("Ally")).thenReturn(red);
        when(board.getEntryTeam("Rival")).thenReturn(blue);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScoreboardManager).thenReturn(manager);
            program.run(context);
        }
        verify(ally).setHealth(14);
        verify(holder,never()).setHealth(anyDouble());
        verify(rival,never()).setHealth(anyDouble());
        verify(unteamed,never()).setHealth(anyDouble());
    }

    @Test
    void itemEditorRoundTripChecksTheCrouchingLoopPlayerNotTheHolder() {
        var script = List.of(Map.of("event","item-while-held","do",List.of(Map.of("for-each-world",Map.of(
            "list",Map.of("kind","players-in-range","radius",5,"position",Map.of("kind","owner"),"exclude-owner",true),
            "do",List.of(Map.of("if",Map.of("is-player-crouching","player"),
                "then",List.of(Map.of("heal",Map.of("player","current","hearts",2))))))))));
        var field = ItemUseScriptEditor.editor(script,null);
        assertEquals("rule-list",field.type());
        assertTrue(field.value().contains("is-player-crouching"));
        var saved = ItemUseScriptEditor.toNative(new Gson().fromJson(field.value(),List.class));
        var program = ItemScriptProgram.compileEvents(saved,"boots").get(ItemScriptProgram.Trigger.WHILE_HELD).program();
        var context = mock(ItemScriptProgram.Context.class);
        var holder = injuredPlayer("Holder");
        var crouching = injuredPlayer("Crouching");
        var standing = injuredPlayer("Standing");
        when(crouching.isSneaking()).thenReturn(true);
        when(context.player()).thenReturn(holder);
        when(context.nearbyPlayers(null,5,true)).thenReturn(List.of(crouching,standing));
        program.run(context);
        verify(crouching).setHealth(14);
        verify(standing,never()).setHealth(anyDouble());
        verify(holder,never()).setHealth(anyDouble());
    }

    @Test
    void itemTeamReportersRequireAPlayerAndValidateRoundKeys() {
        var round = Map.of("property","round-team:lab:arena","kind","owner");
        assertEquals(round,RuleExpressions.basicTextOperand(round));
        assertThrows(IllegalArgumentException.class,() -> RuleExpressions.basicTextOperand(
            Map.of("property","round-team:invalid","kind","owner")));
        assertThrows(IllegalArgumentException.class,() -> RuleExpressions.basicTextOperand(
            Map.of("property","player-team","kind","tool")));
    }

    private static Player injuredPlayer(String name) {
        var player = mock(Player.class);
        var health = mock(AttributeInstance.class);
        when(player.getName()).thenReturn(name);
        when(player.isOnline()).thenReturn(true);
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(player.getHealth()).thenReturn(10.0);
        when(player.getAttribute(Attribute.MAX_HEALTH)).thenReturn(health);
        when(health.getValue()).thenReturn(20.0);
        return player;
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

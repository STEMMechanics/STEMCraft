package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.rules.RuleBlock;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RuleVariablesTest {
    @Test
    void actionReadsPreviousValuesAndResetsForEachAttachedEvent() {
        var observed = new ArrayList<String>();
        var host = new ConsumableScriptInterpreter.Host<String>() {
            @Override public void timer(String owner, int seconds, int every, List<RuleBlock> children) { }
            @Override public void mining(String owner, int seconds, List<RuleBlock> children) { }
            @Override public Iterable<String> nearby(String owner, int radius) { return List.of(); }
            @Override public Iterable<String> onlinePlayers() { return List.of("Alex"); }
            @Override public boolean hurt(String player) { return false; }
            @Override public void heal(String player, int hearts) { }
            @Override public String playerName(String player) { return player; }
            @Override public void message(String player, String text) { observed.add(player + ": " + text); }
        };
        var interpreter = new ConsumableScriptInterpreter<>(host);
        var event = new ConsumableScriptInterpreter.EventValues<String>(Map.of(),null,null,null);
        var score = Map.of("reporter","variable","name","score");
        var compare = Map.of("op","number-compare","relation","eq","left",score,"right",5);
        var alexRecipients = Map.of("kind","variable","name","recipient");
        var said = new RuleBlock("tell",Map.of("recipients",alexRecipients,"message",Map.of("kind","variable","name","flag")),List.of());
        var program = List.of(
            new RuleBlock("say",Map.of("message",Map.of("kind","variable-type","name","score")),List.of()),
            set("score",Map.of("kind","number","value",5)),
            set("flag",Map.of("kind","condition","value",compare)),
            set("recipient",Map.of("kind","object","value",Map.of("kind","player","property","name"))),
            new RuleBlock("if-expression",Map.of("test",Map.of("op","variable-truth","name","flag")),List.of(said)),
            set("score",Map.of("kind","list-value","value",Map.of("kind","online-players"))),
            new RuleBlock("say",Map.of("message",Map.of("kind","variable-type","name","score")),List.of()),
            new RuleBlock(RuleVariables.UNSET,Map.of("variable-name","score"),List.of()),
            new RuleBlock("if-expression",Map.of("test",Map.of("op",RuleVariables.IS_UNSET,"name","score")),
                List.of(new RuleBlock("say",Map.of("message","score removed"),List.of()))));
        interpreter.runEvent(program,"Alex",event);
        interpreter.runEvent(program,"Bea",event);
        assertEquals(List.of("Alex: unset","Alex: true","Alex: list","Alex: score removed","Bea: unset","Bea: true","Bea: list","Bea: score removed"),observed);
    }

    @Test
    void unsetIsDistinctFromEmptyTextZeroAndFalse() {
        var vars = new RuleVariables();
        String variable = "cloud-spot";
        assertTrue(vars.isUnset(variable));
        for (var value : List.of(RuleVariables.text(""), RuleVariables.number(0), RuleVariables.bool(false))) {
            vars.set(variable,value);
            assertFalse(vars.isUnset(variable));
            vars.unset(variable);
            assertTrue(vars.isUnset(variable));
            assertEquals("unset",vars.type(variable));
        }
    }

    private static RuleBlock set(String name, Object value) {
        return new RuleBlock(RuleVariables.SET, Map.of("variable-name",name,"variable-value",value),List.of());
    }
}

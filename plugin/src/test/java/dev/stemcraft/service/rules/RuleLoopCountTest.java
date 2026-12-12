package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.rules.RuleBlock;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RuleLoopCountTest {
    @Test
    void sharedLoopSupportsOldCountsAndComputesNumbersOnceBeforeItsBody() {
        var messages = new ArrayList<String>();
        var interpreter = new ConsumableScriptInterpreter<String>(new ConsumableScriptInterpreter.Host<>() {
            public void timer(String owner, int seconds, int every, List<RuleBlock> rules) { fail(); }
            public void mining(String owner, int seconds, List<RuleBlock> rules) { fail(); }
            public Iterable<String> nearby(String owner, int radius) { return List.of(); }
            public boolean hurt(String player) { return false; }
            public void heal(String player, int hearts) { fail(); }
            public void message(String player, String message) { messages.add(message); }
        });
        var say = Map.of("type","say","message","loop");
        var count = Map.of("reporter","variable","name","count");
        var body = ConsumableScriptBlocks.sharedBody(List.of(
            Map.of("type",RuleVariables.SET,"variable-name","count","variable-value",Map.of("kind","number","value",3)),
            Map.of("type",RuleLoopCount.ACTION,"times",count,"children",List.of(say,
                Map.of("type",RuleVariables.SET,"variable-name","count","variable-value",Map.of("kind","number","value",1)))),
            Map.of("type",RuleLoopCount.ACTION,"times",2,"children",List.of(say)),
            Map.of("type",RuleLoopCount.ACTION,"times",Map.of("reporter","arithmetic","operator","add",
                "left",12,"right",1),"children",List.of(say))),Map.of("player","player"),null);
        interpreter.runEvent(body,"owner",Map.of());
        assertEquals(List.of("loop","loop","loop","loop","loop"),messages);
    }

    @Test
    void repeatCountKeepsItsExistingBoundsForLiteralsAndConnectedNumbers() {
        assertEquals(12,RuleLoopCount.iterations(12));
        assertEquals(0,RuleLoopCount.iterations(Double.NaN));
        assertEquals(0,RuleLoopCount.iterations(-1));
        assertEquals(0,RuleLoopCount.iterations(2.5));
        assertEquals(0,RuleLoopCount.iterations(13));
        assertThrows(IllegalArgumentException.class,() -> RuleLoopCount.source(13,false));
        assertThrows(IllegalArgumentException.class,() -> RuleLoopCount.source("3",true));
    }
}

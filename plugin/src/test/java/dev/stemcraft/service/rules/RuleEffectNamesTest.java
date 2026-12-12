package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.rules.RuleBlock;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RuleEffectNamesTest {
    @Test void sharedEffectUsesExistingAllowlistForLiteralAndComputedNames() {
        var effects = new ArrayList<String>();
        var engine = new ConsumableScriptInterpreter<>(new ConsumableScriptInterpreter.Host<String>() {
            public boolean hurt(String target) { return false; }
            public Iterable<String> nearby(String owner,int radius) { return List.of(); }
            public void mining(String owner,int seconds,List<RuleBlock> blocks) { fail(); }
            public void timer(String owner,int seconds,int every,List<RuleBlock> blocks) { fail(); }
            public void heal(String target,int hearts) { fail(); }
            public void message(String target,String message) { fail(message); }
            public void giveEffect(String target,String effect,int level,int duration) {
                assertEquals("player",target);
                effects.add(effect+":"+level+":"+duration);
            }
        });
        var rules = start(List.of(
            effect("Water Breathing"),effect(join("night ", "vision")),
            effect(join("minecraft:", "instant_health")),effect(join("wrong:", "speed"))));
        engine.run(ConsumableScriptBlocks.validate(rules),"player","player",false,n -> fail());
        assertEquals(List.of("water_breathing:1:10","night_vision:1:10"),effects);
        assertThrows(IllegalArgumentException.class,() -> ConsumableScriptBlocks.validate(start(List.of(effect("instant health")))));
    }

    private static Map<String,Object> effect(Object name) {
        return Map.of("type","give-effect","effect",name,"level",1,"duration",10);
    }

    private static Map<String,Object> join(String left,String right) {
        return Map.of("text-op","join","text",left,"other",right);
    }

    private static List<?> start(List<Map<String,Object>> children) {
        return List.of(Map.of("type","active-for","seconds",30,"children",
            List.of(Map.of("type","when-started","children",children))));
    }
}

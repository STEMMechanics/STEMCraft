package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.rules.RuleBlock;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class LoadedWorldListTest {
    private static final Map<String,Object> WORLDS = Map.of("kind","world-list");
    private static final Map<String,Object> TIME = Map.of("reporter","world-time","world-entry",true);
    private static final Map<String,Object> NAME = Map.of("property","entry-world:name","kind","world");

    @Test void usesWorldListInNamedLoopAndReadsEachWorld() {
        List<String> messages = new ArrayList<>();
        var runner = new ConsumableScriptInterpreter<>(new ConsumableScriptInterpreter.Host<String>() {
            @Override public Iterable<String> loadedWorldNames() { return List.of("Creative","Survival"); }
            @Override public double namedWorldTime(String name) { return "Creative".equals(name) ? 6000 : 18000; }
            @Override public void message(String player,String output) { messages.add(output); }
            @Override public Iterable<String> nearby(String player,int radius) { return List.of(); }
            @Override public boolean hurt(String player) { return false; }
            @Override public void heal(String player,int hearts) {}
            @Override public void timer(String player,int seconds,int every,List<RuleBlock> children) {}
            @Override public void mining(String player,int seconds,List<RuleBlock> children) {}
        });
        Map<String,Object> name = Map.of("type","say","message",Map.of("kind","text","value",NAME));
        Map<String,Object> time = Map.of("type","say","message",Map.of("kind","number","value",TIME));
        var set = Map.of("type","set-player-list","name","loaded","list",WORLDS);
        var loop = Map.of("type","for-each-player","list",Map.of("kind","list","name","loaded"),"children",List.of(name,time));
        var program = ConsumableScriptBlocks.validate(start(List.of(set,loop)));
        runner.run(program,"player","player",false,value -> fail());
        assertEquals(List.of("Creative","6000","Survival","18000"),messages);
    }

    @Test void rejectsUsingLoopWorldOutsideWorldLoop() {
        var say = Map.of("type","say","message",Map.of("kind","text","value",NAME));
        assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.validate(start(List.of(say))));
    }

    private static List<Map<String,Object>> start(List<?> blocks) {
        return List.of(Map.of("type","active-for","seconds",30,"children",
            List.of(Map.of("type","when-started","children",blocks))));
    }
}

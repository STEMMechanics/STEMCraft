package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.rules.RuleBlock;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MakeCodeWorkshopTest {
    private static final RulePositions.Point PLAYER = new RulePositions.Point(12,64,20);
    private final List<String> actions = new ArrayList<>();
    private List<RuleBlock> walk;
    private final ConsumableScriptInterpreter<String> engine = new ConsumableScriptInterpreter<>(
        new ConsumableScriptInterpreter.Host<>() {
            public RulePositions.Point position(String player) { return PLAYER; }
            public void spawnMob(String player,String mob,RulePositions.Point point) {
                assertEquals("host",player);
                assertEquals(new RulePositions.Point(12,68,20),point);
                actions.add(mob);
            }
            public void giveEffect(String target,String effect,int level,int seconds) {
                actions.add(target+":"+effect+":"+level+":"+seconds);
            }
            public void bindEvent(String owner,String event,int seconds,List<RuleBlock> children) {
                assertEquals("on-walk",event);
                assertEquals(30,seconds);
                walk=children;
            }
            public void plant(String player,String flower,RulePositions.Point point) {
                assertEquals(PLAYER,point);
                actions.add(flower);
            }
            public boolean hurt(String player) { return false; }
            public Iterable<String> nearby(String owner,int radius) { return List.of(); }
            public void mining(String owner,int seconds,List<RuleBlock> blocks) { fail(); }
            public void timer(String owner,int seconds,int every,List<RuleBlock> blocks) { fail(); }
            public void heal(String player,int hearts) { fail(); }
            public void message(String player,String message) { actions.add(message); }
        });

    @Test void rehearsalItemsCompileAndDispatch() {
        var file = Path.of("..","docs","examples","workshop-rule-lab","configs","custom-items.yml").toFile();
        assertTrue(file.isFile());
        var yaml = YamlConfiguration.loadConfiguration(file);
        var items = yaml.getConfigurationSection("custom-items");
        assertNotNull(items);
        var trail = program(items,"lab-flower-trail");
        var chicken = program(items,"lab-chicken-rain");
        var powers = program(items,"lab-super-powers");
        engine.run(chicken,"host","host",false,n -> fail());
        assertEquals(java.util.Collections.nCopies(6,"chicken"),actions);
        actions.clear();
        engine.run(powers,"host","host",false,n -> fail());
        assertEquals(List.of("host:speed:1:20","host:jump_boost:1:20"),actions);
        actions.clear();
        engine.run(trail,"host","host",false,n -> fail());
        assertNotNull(walk);
        engine.runEvent(walk,"host",new ConsumableScriptInterpreter.EventValues<>(Map.of(),PLAYER,
            new RulePositions.Point(13,64,20),null));
        assertEquals(List.of("poppy"),actions);
    }

    @Test void rejectsUnknownOrExcessiveValues() {
        assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.validate(
            start(Map.of("type","give-effect","effect","speed","level",1,"duration",300))));
        assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.validate(
            start(Map.of("type","spawn-mob","mob","wither","position",Map.of("kind","owner")))));
        assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.validate(
            start(Map.of("type","repeat-times","times",13,"children",List.of(Map.of("type","say","message","Hello"))))));
    }

    @Test void deeplyNestedRepeatsStopAtOneSharedEventLimit() {
        Map<String,Object> action = Map.of("type","say","message","Hello");
        for (int i = 0; i < 3; i++) action=Map.of("type","repeat-times","times",12,"children",List.of(action));
        engine.run(ConsumableScriptBlocks.validate(start(action)),"host","host",false,n -> fail());
        assertTrue(actions.size() < 1024);
        assertEquals(1,actions.stream().filter(s -> s.contains("too many steps")).count());
    }

    private static List<RuleBlock> program(ConfigurationSection items,String name) {
        var saved = items.getMapList(name+".abilities.on-consume");
        assertEquals(1,saved.size());
        var actions = (List<?>) saved.getFirst().get("actions");
        return ConsumableScriptBlocks.validate(((Map<?,?>) actions.getFirst()).get("blocks"));
    }

    private static Object start(Map<String,Object> action) {
        return List.of(Map.of("type","active-for","seconds",30,"children",
            List.of(Map.of("type","when-started","children",List.of(action)))));
    }
}

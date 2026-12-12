package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.rules.RuleBlock;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RuleEffectNamesTest {
    @Test void sharedEffectsAcceptLiteralAndComputedRegistryKeys() {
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
            Map.of("type","give-effect","effect",Map.of("text-op","random-text-from-list",
                    "list",Map.of("kind","split-text","text","wither","separator","|")),
                "level",Map.of("reporter","arithmetic","operator","add","left",1,"right",1),
                "duration",Map.of("reporter","arithmetic","operator","multiply","left",2,"right",3)),
            effect("Poison"),effect(join("minecraft:", "instant_health")),effect(join("example:", "custom"))));
        engine.run(ConsumableScriptBlocks.validate(rules),"player","player",false,n -> fail());
        assertEquals(List.of("water_breathing:1:10","night_vision:1:10","wither:2:6","poison:1:10","instant_health:1:10","example:custom:1:10"),effects);
        assertThrows(IllegalArgumentException.class,() -> ConsumableScriptBlocks.validate(start(List.of(effect("not?an?effect")))));
    }

    @Test void serverRegistrySuppliesChoicesAndRejectsUnknownEffects() {
        org.mockbukkit.mockbukkit.MockBukkit.mock();
        try {
            assertTrue(RuleEffectNames.choices().containsAll(List.of("speed","poison","instant_health","nausea")));
            assertEquals(org.bukkit.potion.PotionEffectType.POISON,RuleEffectNames.sharedType("Minecraft:Poison"));
            assertNull(RuleEffectNames.sharedType("example:unknown_effect"));
        } finally {
            org.mockbukkit.mockbukkit.MockBukkit.unmock();
        }
    }

    @Test void splitUsesLiteralSeparatorsAndBoundsTheList() {
        assertEquals(List.of("wither","weakness","slowness"),RuleListValues.split("wither|weakness|slowness","|"));
        assertEquals(List.of("a","","b"),RuleListValues.split("a..b","."));
        assertEquals(List.of(),RuleListValues.split("abc",""));
        assertEquals(24,RuleListValues.split("a|".repeat(35),"|").size());
        assertEquals("weakness",RuleListValues.randomText(List.of("weakness")));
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

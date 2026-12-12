package dev.stemcraft.service.rules;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ScriptBlocksToolboxTest {
    @BeforeEach void startServer() { MockBukkit.mock(); }
    @AfterEach void stopServer() { MockBukkit.unmock(); }

    @Test
    void stopwatchIsAContextFreeMonotonicNumericReporterInSharedAndItemBodies() {
        var stopwatch = Map.of("reporter","stopwatch-seconds");
        var full = RuleExpressions.numberOperand(stopwatch,(op,id,value) -> fail("Unexpected context lookup"));
        var item = RuleExpressions.basicNumber(stopwatch);
        assertEquals(stopwatch,full);
        assertEquals(stopwatch,item);
        double first = RuleExpressions.numberValue(full,reporter -> fail("Unexpected context lookup"));
        double second = RuleExpressions.basicNumberValue(item,new RuleVariables(),point -> fail("Unexpected location lookup"));
        assertTrue(first >= 0 && second >= first);
        assertTrue(ConsumableScriptBlocks.reporters().stream().anyMatch(row ->
            "stopwatch-seconds".equals(row.get("id")) && "math".equals(row.get("category"))));
    }

    @Test
    void mathsCanComposeInventoryAndRounding() {
        var count = Map.of("reporter","item-count","material","minecraft:apple");
        var arithmetic = Map.of("reporter","arithmetic","operator","divide","left",count,"right",2);
        var round = Map.of("reporter","round","mode","nearest","value",arithmetic);
        var expression = RuleExpressions.numberOperand(round, (op,id,value) -> fail("Invalid reporter: " + id));
        assertEquals(2,RuleExpressions.numberValue(expression, reporter -> {
            assertEquals(Map.of("reporter","item-count","material","apple","player","player"),reporter);
            return 3;
        }));
        var impossible = Map.of("reporter","arithmetic","operator","divide","left",5,"right",0);
        assertTrue(Double.isNaN(RuleExpressions.numberValue(impossible,ignored -> fail())));
    }

    @Test
    void inventoryChecksAndTextReportersStayTyped() {
        var hasItem = RuleExpressions.normalize(Map.of("op","has-item","material","stemcraft:apple_pie"),
            (op,id,value) -> fail());
        assertTrue(RuleExpressions.test(hasItem,(op,id,value) -> fail(),reporter -> {
            assertEquals(Map.of("reporter","item-count","material","stemcraft:apple_pie","player","player"),reporter);
            return 1;
        }));
        assertFalse(RuleExpressions.test(hasItem,(op,id,value) -> fail(),reporter -> 0));
        var held = Map.of("property","held-item","kind","off");
        assertEquals(held,RuleExpressions.textOperand(held));
        var biome = Map.of("property","world","kind","biome");
        assertEquals(biome,RuleExpressions.textOperand(biome));
    }

    @Test
    void invalidIdsAndHiddenEntryValuesAreRejected() {
        assertThrows(IllegalArgumentException.class,() -> RuleExpressions.itemId("minecraft:missing_material"));
        assertThrows(IllegalArgumentException.class,() -> RuleExpressions.itemId("apple; say broken"));
        Object tree = 42;
        for (int i=0; i<8; i++) tree = Map.of("reporter","round","mode","down","value",tree);
        var deep = tree;
        assertThrows(IllegalArgumentException.class,() -> RuleExpressions.numberOperand(deep,(op,id,value) -> id));
        var message = Map.of("kind","number","value",Map.of("reporter","round","mode","down",
            "value",Map.of("reporter","entry-count")));
        var program = List.of(Map.of("type","active-for","seconds",3,"children",List.of(
            Map.of("type","when-ended","children",List.of(Map.of("type","say","message",message))))));
        assertThrows(ConsumableScriptBlocks.InvalidContext.class,() -> ConsumableScriptBlocks.validate(program));
    }
}

package dev.stemcraft.service.rules;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RuleTextOperationsTest {
    private static final RuleExpressions.NumberLookup NUMBERS = v -> "damage".equals(v.get("reporter")) ? 2 : Double.NaN;
    private static final RuleExpressions.ObjectTextLookup OBJECTS = (property,object) -> "player".equals(object) ? "a🧱c" : null;

    @Test void stringOperationsUseOneBasedUnicodeCharacterPositions() {
        assertEquals("🧱", text(Map.of("text-op","character-at","text","a🧱c","index",2)));
        assertEquals("🧱c", text(Map.of("text-op","substring","text","a🧱c","start",2,"end",3)));
        assertEquals("", text(Map.of("text-op","character-at","text","a🧱c","index",4)));
        assertEquals("", text(Map.of("text-op","substring","text","a🧱c","start",3,"end",2)));
        assertEquals(3, number(Map.of("reporter","text-length","text","a🧱c")));
        assertEquals(2, number(Map.of("reporter","find-text","text","a🧱ca","search","🧱c")));
        assertEquals(1, number(Map.of("reporter","find-text","text","a🧱ca","search","a")));
        assertEquals(0, number(Map.of("reporter","find-text","text","a🧱c","search","A")));
        assertEquals(0, number(Map.of("reporter","find-text","text","abc","search","")));
    }

    @Test void normalizesNestedTextAndNumberOperationsWithRuntimeLookups() {
        Map<String,String> playerName=Map.of("property","name","kind","player");
        var nested=Map.of("text-op","join","text",Map.of("text-op","uppercase","text","hi, "),
            "other",Map.of("text-op","character-at","text",playerName,"index",Map.of("reporter","damage")));
        assertEquals("HI, 🧱",text(nested));
        var finalLetter=Map.of("text-op","character-at","text",playerName,
            "index",Map.of("reporter","text-length","text",playerName));
        assertEquals("c",text(finalLetter));

        var test = RuleExpressions.normalize(Map.of("op","number-compare","relation","eq","left",3,"right",
            Map.of("reporter","text-length","text",playerName)), (op,reporter,value) -> reporter);
        assertTrue(RuleExpressions.test(test,(op,reporter,value) -> false,NUMBERS,OBJECTS));
        assertEquals("Hello O’Neil-Test",text(Map.of("text-op","title-case","text","hELLo o’NEIL-TEST")));
        assertEquals("stone",text(Map.of("text-op","lowercase","text","STONE")));
    }

    @Test void invalidOrUnresolvedInputsDoNotGrowOrBecomeLiteralNullText() {
        Object nested = "abc";
        for (int i=0; i<7; i++) nested=Map.of("text-op","uppercase","text",nested);
        Object tooDeep=nested;
        assertThrows(IllegalArgumentException.class, () -> RuleExpressions.textOperand(tooDeep));
        assertThrows(IllegalArgumentException.class, () -> RuleExpressions.textOperand(Map.of("text-op","substring","text","abc")));
        assertNull(text(Map.of("text-op","uppercase","text",Map.of("property","name","kind","block"))));
        assertTrue(Double.isNaN(number(Map.of("reporter","text-length","text",Map.of("property","name","kind","block")))));
    }

    private static String text(Object raw) {
        return RuleExpressions.textValue(RuleExpressions.textOperand(raw),OBJECTS,NUMBERS);
    }

    private static double number(Object raw) {
        return RuleExpressions.numberValue(RuleExpressions.numberOperand(raw,(op,reporter,value) -> reporter),NUMBERS,OBJECTS);
    }
    @Test void numberToTextComposesWithJoinWithoutAddingTrailingZeros() {
        var formatted = Map.of("text-op", "number-as-text", "number", Map.of("reporter", "damage"));
        assertEquals("Damage: 2", text(Map.of("text-op", "join", "text", "Damage: ", "other", formatted)));
        assertEquals("-0.25", text(Map.of("text-op", "number-as-text", "number", -0.25)));
        assertNull(text(Map.of("text-op", "number-as-text", "number", Map.of("reporter","entry-count"))));
    }
}

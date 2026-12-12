package dev.stemcraft.service.rules;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RuleExpressionsTest {
    @Test
    void supportsReportersSuppliedByOtherDomainsAndShortCircuits() {
        var condition = Map.of("op", "or",
            "left", Map.of("op", "is", "source", "mob-kind", "value", "zombie"),
            "right", Map.of("op", "is", "source", "arena-state", "value", "playing"));
        var normalized = RuleExpressions.normalize(condition, (op, source, value) -> {
            assertEquals("is", op);
            assertTrue(source.equals("mob-kind") || source.equals("arena-state"));
            return value;
        });
        assertTrue(RuleExpressions.test(normalized, (op, source, value) -> {
            assertEquals("mob-kind", source);
            return "zombie".equals(value);
        }));
    }
    @Test
    void comparesPositionsAndNegatesConditions() {
        var diff = Map.of("op","position-compare","relation","ne","left",Map.of("kind","from"),
            "right",Map.of("kind","to"));
        var condition = RuleExpressions.normalize(diff,(op,source,value) -> {fail(); return null;});
        var inverse = RuleExpressions.normalize(Map.of("op","not","left",diff),(op,source,value) -> {fail(); return null;});
        assertTrue(at(condition,7));
        assertFalse(at(condition,6));
        assertFalse(at(inverse,7));
        assertTrue(at(inverse,6));
        assertFalse(RuleExpressions.test(condition,(op,src,value) -> false,r -> Double.NaN,(property,obj) -> null,pos -> null));
        var numeric = RuleExpressions.normalize(Map.of("op","number-compare","relation","ne","left",4,"right",5),
            (op,source,value) -> value);
        assertTrue(RuleExpressions.test(numeric,(op,src,value) -> false));
        var text = RuleExpressions.normalize(Map.of("op","text-equals","relation","ne","left","a","right","b"),
            (op,source,value) -> value);
        assertTrue(RuleExpressions.test(text,(op,src,value) -> false));
    }

    private boolean at(Map<String,Object> condition, double toZ) {
        return RuleExpressions.test(condition,(op,source,value) -> false,r -> Double.NaN,(property,obj) -> null,
            pos -> new RulePositions.Point(4,64,"from".equals(pos.get("kind")) ? 6 : toZ));
    }

    @Test
    void randomWholeNumberAcceptsExpressionsAndChecksEvaluatedBounds() {
        var reporter = Map.of("reporter","random-integer","left",Map.of("reporter","arithmetic",
            "operator","add","left",2,"right",2),"right",4);
        assertEquals(4, RuleExpressions.numberValue(RuleExpressions.basicNumber(reporter), x -> Double.NaN));
        var reversed = Map.of("reporter","random-integer","left",4,"right",1);
        for (int sample = 0; sample < 40; sample++) {
            double value = RuleExpressions.numberValue(RuleExpressions.basicNumber(reversed), x -> Double.NaN);
            assertTrue(value >= 1 && value <= 4 && value == Math.rint(value));
        }
        var fractional = Map.of("reporter","random-integer","left",1.5,"right",4);
        assertTrue(Double.isNaN(RuleExpressions.numberValue(RuleExpressions.basicNumber(fractional), x -> Double.NaN)));
    }
}

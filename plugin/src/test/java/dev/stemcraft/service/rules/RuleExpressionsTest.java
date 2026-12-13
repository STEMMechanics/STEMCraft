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

    @Test
    void coordinatesAcceptNumericBlocksButRejectOutOfRangeResults() {
        var sum = Map.of("reporter","arithmetic","operator","add","left",10,"right",2);
        var source = RulePositions.normalize(Map.of("kind","coordinates","x",sum,"y",64,"z",-3));
        var point = RulePositions.locate(source,ignored -> null,(player,steps) -> null,
            value -> RuleExpressions.numberValue(value,ignored -> Double.NaN));
        assertEquals(new RulePositions.Point(12,64,-3),point);
        assertEquals(new RulePositions.Point(12,64,-3),
            RulePositions.locate(Map.of("kind","coordinates","x",12,"y",64,"z",-3),ignored -> null));
        assertNull(RulePositions.locate(source,ignored -> null,(player,steps) -> null,ignored -> 30_000_001));
        assertThrows(IllegalArgumentException.class,
            () -> RulePositions.normalize(Map.of("kind","coordinates","x",0,"y",3000,"z",0)));
    }

    @Test
    void worldNamesCanBeBuiltWithTextBlocks() {
        var join = Map.of("text-op","join","text","survival_","other","nether");
        var operand = Map.of("text",join);
        var property = RuleExpressions.basicTextOperand(Map.of("property","named-world:name","kind",operand));
        assertEquals("survival_nether",RuleExpressions.basicTextValue(property,new RuleVariables(),ignored -> Double.NaN,
            (kind,world) -> world));
        assertEquals("survival_nether",RuleExpressions.textValue(property,(kind,world) -> world));
        assertEquals("world", RuleExpressions.worldValue("world",ignored -> fail()));
        assertNull(RuleExpressions.worldValue(operand,ignored -> "not a world id"));
    }
    @Test
    void mobScaleAcceptsNumberBlocksAndKeepsRangeLimits() {
        var half = Map.of("reporter","arithmetic","operator","divide","left",1,"right",2);
        for (boolean item : new boolean[]{false,true}) {
            var arguments = RuleMobActions.validate("scale-mob",Map.of("subject","mob","scale",half),item);
            assertEquals(.5,RuleExpressions.numberValue(arguments.get("scale"),ignored -> Double.NaN));
            assertEquals(2.0,RuleMobActions.validate("scale-mob",Map.of("subject","mob","scale",2),item).get("scale"));
            assertThrows(IllegalArgumentException.class,
                () -> RuleMobActions.validate("scale-mob",Map.of("subject","mob","scale",2.1),item));
        }
        assertTrue(RuleMobActions.validScale(2));
        assertFalse(RuleMobActions.validScale(2.01));
        assertFalse(RuleMobActions.validScale(.49));
        assertFalse(RuleMobActions.validScale(Double.NaN));
    }
}

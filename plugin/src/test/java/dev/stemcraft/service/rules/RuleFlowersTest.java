package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.rules.RuleBlock;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RuleFlowersTest {
    @Test
    void plantFlowerAcceptsLegacyTextAndEvaluatesConnectedTextBeforeChangingWorld() {
        var flowers = new ArrayList<String>();
        var interpreter = new ConsumableScriptInterpreter<String>(new ConsumableScriptInterpreter.Host<>() {
            public void timer(String owner, int seconds, int every, List<RuleBlock> rules) { fail(); }
            public void mining(String owner, int seconds, List<RuleBlock> rules) { fail(); }
            public Iterable<String> nearby(String owner, int radius) { return List.of(); }
            public boolean hurt(String player) { return false; }
            public void heal(String player, int hearts) { fail(); }
            public void message(String player, String message) { fail(); }
            public void plant(String owner, String flower, RulePositions.Point point) { flowers.add(flower); }
        });
        var point = new RulePositions.Point(2,64,3);
        var template = Map.of("kind","from");
        var joined = Map.of("text-op","join","text","minecraft:blue_","other","orchid");
        var invalid = Map.of("text-op","join","text","minecraft:","other","diamond_block");
        var body = ConsumableScriptBlocks.checkAttachmentBody(List.of(
            Map.of("type","plant-flower","flower","POPPY","position",template),
            Map.of("type","plant-flower","flower",joined,"position",template),
            Map.of("type","plant-flower","flower",invalid,"position",template)),false,true,new int[1]);
        interpreter.runEvent(body,"owner",new ConsumableScriptInterpreter.EventValues<>(Map.of(),point,null,null));
        assertEquals(List.of("poppy","blue_orchid"),flowers);
    }

    @Test
    void gardenPlotRetainsItsExistingFlowerLimitForBothLiteralAndComputedText() {
        var where = Map.of("kind","coordinates","x",0,"y",64,"z",0);
        var expression = Map.of("text-op","join","text","dande","other","lion");
        var fields = RuleWorldActions.validate("plant-workshop-plot",Map.of("flower",expression,"position",where),true);
        assertEquals("dandelion",RuleFlowers.id(RuleExpressions.textValue(fields.get("flower"),(kind,id)->null),true));
        assertEquals("poppy",RuleFlowers.source("Minecraft:Poppy",false,true));
        assertThrows(IllegalArgumentException.class,() -> RuleFlowers.source("cornflower",false,true));
        assertNull(RuleFlowers.id("cornflower",true));
        assertNull(RuleFlowers.id("stemcraft:poppy",false));
    }
}

package dev.stemcraft.service.rules;

import com.google.gson.Gson;
import org.bukkit.Location;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WorkshopWorldActionsTest {
    private static final Map<String,Object> AHEAD = Map.of("kind","in-front","player","owner","steps",5);

    @Test
    void safeWorldActionsAndForwardLocationsRoundTripThroughTheItemEditor() {
        var place = Map.of("type","place-workshop-block","material","blue_wool",
            "position",Map.of("kind","offset","base",AHEAD,"x",0,"y",-1,"z",0));
        var flash = Map.of("type","flash-lamp","position",AHEAD);
        var stage = Map.of("type","switch-stage-lamp-on","position",Map.of("kind","coordinates","x",10,"y",65,"z",25));
        var bounce = Map.of("type","bounce-player","who","owner","height",2);
        var spawn = Map.of("type","spawn-mob","mob","frog","result","frog","position",AHEAD);
        var scale = Map.of("type","scale-mob","subject","spawn:frog","scale",1.75);
        var root = List.of(Map.of("type","item-events","children",List.of(
            Map.of("type","item-use","children",List.of(spawn,scale,place,flash,stage,bounce)))));
        var compiled = ItemUseScriptEditor.toNative(root);
        var visual = ItemUseScriptEditor.editor(compiled,null);
        assertEquals("rule-list",visual.type());
        assertEquals(compiled,ItemUseScriptEditor.toNative(new Gson().fromJson(visual.value(),List.class)));
    }

    @Test
    void suppliedHeadingUsesTheNamedPlayersCardinalDirectionAndIgnoresPitch() {
        var at = new Location(null,1,65,2,90,45);
        assertEquals(new RulePositions.Point(-4,65,2,null),RulePositions.inFront(at,5));
        assertEquals(new RulePositions.Point(5,65,2,null),RulePositions.inFront(at,-4));
    }

    @Test
    void validationRejectsHazardsAndExcessiveValues() {
        assertThrows(IllegalArgumentException.class,() -> RuleWorldActions.validate("place-workshop-block",
            Map.of("position",AHEAD,"material","tnt"),true));
        assertThrows(IllegalArgumentException.class,() -> RuleWorldActions.validate("bounce-player",
            Map.of("who","owner","height",400),true));
        assertThrows(IllegalArgumentException.class,() -> RuleMobActions.validate("scale-mob",
            Map.of("subject","mob","scale",5),false));
    }
}

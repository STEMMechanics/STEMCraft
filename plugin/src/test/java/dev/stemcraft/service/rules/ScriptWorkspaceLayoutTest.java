package dev.stemcraft.service.rules;

import com.google.gson.JsonParser;
import dev.stemcraft.api.service.rules.ScriptBlocks;
import dev.stemcraft.api.service.rules.ScriptWorkspaceLayout;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ScriptWorkspaceLayoutTest {
    private static final Map<String,Object> DRAFT = Map.of("x",330,"y",206,"block",
        Map.of("type","tell","inputs",Map.of("MESSAGE",Map.of("block",Map.of("type","text","fields",Map.of("TEXT","Still building")))),
            "next",Map.of("block",Map.of("type","set-variable"))));
    private static final Map<String,Object> LAYOUT = Map.of(
        "stacks",Map.of("event:when-started:0", Map.of("x",80,"y",70)),
        "drafts",List.of(DRAFT));

    @Test
    void consumableKeepsDraftsOutOfRuntimeAndPreservesOptionalPositions() {
        var body = List.of(Map.of("type","when-started","children",List.of(Map.of("type","heal","hearts",1))));
        var plain = new LinkedHashMap<String,Object>(Map.of("type","active-for","seconds",30,"children",body));
        var authored = new LinkedHashMap<>(plain);
        authored.put(ScriptWorkspaceLayout.KEY, LAYOUT);
        assertEquals(ConsumableScriptBlocks.validate(List.of(plain)), ConsumableScriptBlocks.validate(List.of(authored)));

        var item = new LinkedHashMap<String,Object>();
        ConsumableScriptBlocks.saveEditor(item,List.of(authored),30);
        var root = JsonParser.parseString(ConsumableScriptBlocks.editor(item.get("abilities")).value())
            .getAsJsonArray().get(0).getAsJsonObject();
        var layout = root.getAsJsonObject(ScriptWorkspaceLayout.KEY);
        assertEquals(80,layout.getAsJsonObject("stacks").getAsJsonObject("event:when-started:0").get("x").getAsInt());
        assertTrue(layout.toString().contains("Still building"));
        ConsumableScriptBlocks.saveEditor(item,List.of(plain),30);
        assertFalse(ConsumableScriptBlocks.editor(item.get("abilities")).value().contains(ScriptWorkspaceLayout.KEY));
    }

    @Test
    void ordinaryItemCanHaveOnlyDraftBlocksWithoutCreatingANativeProgram() {
        var item = new LinkedHashMap<String,Object>();
        var draftOnly = List.of(Map.of("type","item-events","children",List.of(),ScriptWorkspaceLayout.KEY,Map.of("drafts",List.of(DRAFT))));
        ItemUseScriptEditor.save(item,draftOnly,"test");
        assertFalse(item.containsKey("scriptblocks"));
        assertTrue(ItemUseScriptEditor.editor(null,null,"test",ScriptBlocks.UNAVAILABLE,
            null,item.get(ItemUseScriptEditor.LAYOUT)).value().contains("Still building"));
        ItemUseScriptEditor.save(item,List.of(Map.of("type","item-events","children",List.of())),"test");
        assertFalse(item.containsKey(ItemUseScriptEditor.LAYOUT));
    }

    @Test
    void attachedItemRetainsDraftOnlyWorkspace() {
        var draftOnly = List.of(Map.of("type","attached-events","children",List.of(),ScriptWorkspaceLayout.KEY,Map.of("drafts",List.of(DRAFT))));
        var item = new LinkedHashMap<String,Object>();
        var profile = AttachedScripts.Profile.SWORD;
        AttachedScripts.saveGear(item,null,profile,draftOnly);
        assertEquals(draftOnly,AttachedScripts.gearBlocks(item.get("abilities"),profile));
    }

    @Test
    void unusedVariableNamesRoundTripAsEditorMetadataOnly() {
        var item = new LinkedHashMap<String,Object>();
        var names = List.of("cloud-spot", "score", "cloud-spot");
        var authored = List.of(Map.of("type","item-events","children",List.of(),
            ScriptWorkspaceLayout.KEY,Map.of("variables",names)));
        ItemUseScriptEditor.save(item,authored,"test");
        assertFalse(item.containsKey("scriptblocks"));
        var reopened = ItemUseScriptEditor.editor(null,null,"test",ScriptBlocks.UNAVAILABLE,
            null,item.get(ItemUseScriptEditor.LAYOUT));
        var layout = JsonParser.parseString(reopened.value()).getAsJsonArray().get(0).getAsJsonObject()
            .getAsJsonObject(ScriptWorkspaceLayout.KEY);
        assertEquals("[\"cloud-spot\",\"score\"]",layout.get("variables").toString());
        assertThrows(IllegalArgumentException.class,
            () -> ScriptWorkspaceLayout.normalize(Map.of("variables",List.of("bad name"))));
        assertEquals("cloud-spot",RuleVariables.name("Cloud-Spot"));
        var vars = new RuleVariables();
        vars.set("cloud-spot",RuleVariables.number(4));
        assertEquals(4,MobProgramVariables.decode(MobProgramVariables.encode(vars)).number("cloud-spot"));
    }

    @Test
    void resultLabelsRoundTripWithoutChangingRuntimeRules() {
        var item = new LinkedHashMap<String,Object>();
        var labels = Map.of("spawn:spawn-id", "village guard", "event:on-use:0:player", "visitor");
        var layout = Map.of("result-labels", labels);
        ItemUseScriptEditor.save(item,List.of(Map.of("type","item-events","children",List.of(),
            ScriptWorkspaceLayout.KEY,layout)),"test");
        assertFalse(item.containsKey("scriptblocks"));
        assertEquals(layout,item.get(ItemUseScriptEditor.LAYOUT));
        assertThrows(IllegalArgumentException.class,() -> ScriptWorkspaceLayout.normalize(
            Map.of("result-labels",Map.of("spawn:spawn-id","a\nb"))));
    }

    @Test
    void rejectsInvalidCoordinatesAndUnrecognisedMetadataRatherThanRunningIt() {
        assertThrows(IllegalArgumentException.class,() -> ScriptWorkspaceLayout.normalize(
            Map.of("stacks",Map.of("event:1",Map.of("x",Double.NaN,"y",0)))));
        assertThrows(IllegalArgumentException.class,() -> ScriptWorkspaceLayout.normalize(Map.of("children",List.of())));
        assertThrows(IllegalArgumentException.class,() -> ScriptWorkspaceLayout.normalize(
            Map.of("drafts",List.of(Map.of("x",1,"y",1,"block",Map.of("type","text",
                "fields",Map.of("__proto__","unsupported")))))));
        assertThrows(IllegalArgumentException.class,() -> ScriptWorkspaceLayout.normalize(
            Map.of("drafts",List.of(Map.of("x",1,"y",1,"block",Map.of("type","text","x",101))))));
        assertTrue(ScriptWorkspaceLayout.fromWorkspace(List.of(Map.of("type","item-events"))).isEmpty());
    }
}

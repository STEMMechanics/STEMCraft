package dev.stemcraft.service.rules;

import com.google.gson.Gson;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ItemUseScriptEditorTest {
    @Test
    void bundledHomeboundCharmRoundTripsBothBranchesWithoutChangingUseSettings() throws Exception {
        var yaml = new YamlConfiguration();
        try (var stream = Objects.requireNonNull(getClass().getResourceAsStream("/data-packs/stemcraft-homebound/config.yml"));
             var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            yaml.load(reader);
        }
        String key = "custom-items.homebound-charm";
        List<?> nativeRules = yaml.getList(key + ".scriptblocks");
        var useSettings = yaml.getConfigurationSection(key + ".item-use");
        var item = new LinkedHashMap<String, Object>();
        item.put("scriptblocks", nativeRules);
        item.put("item-use", useSettings);
        item.put("death-drop", false);
        var visual = ItemUseScriptEditor.editor(nativeRules, null);
        assertEquals("rule-list", visual.type());
        assertTrue(visual.value().contains("respawn-point"));
        assertTrue(visual.value().contains("otherwise"));
        assertTrue(visual.value().contains("error"));
        ItemUseScriptEditor.save(item, new Gson().fromJson(visual.value(), List.class), "homebound-charm");
        assertEquals(nativeRules, item.get("scriptblocks"));
        assertSame(useSettings, item.get("item-use"));
        assertEquals(3, useSettings.getInt("warm-up-seconds"));
        assertEquals(60, useSettings.getInt("cooldown-seconds"));
        assertEquals(List.of("move", "damage"), useSettings.getStringList("cancel-on"));
        assertEquals(false, item.get("death-drop"));
    }

    @Test
    void heldAndCarriedEventsRoundTripAsIndependentNativeEvents() {
        var give = Map.of("type", "effect", "effect", "minecraft:speed", "duration-ticks", 24, "amplifier", 0);
        var held = Map.of("type", "item-while-held", "children", List.of(give));
        var timer = Map.of("type", "run-after-cooldown", "seconds", 1.25, "children", List.of(give));
        var carried = Map.of("type", "item-while-carried", "children", List.of(timer));
        var root = Map.of("type", "item-events", "children", List.of(held, carried));
        var nativeRules = ItemUseScriptEditor.toNative(List.of(root));
        assertEquals("item-while-held", nativeRules.getFirst().get("event"));
        assertEquals("item-while-carried", nativeRules.getLast().get("event"));
        assertEquals(5, nativeRules.getLast().get("interval-ticks"));
        var guard = (Map<?,?>) ((Map<?,?>) ((List<?>) nativeRules.getLast().get("do")).getFirst()).get("throttle");
        assertEquals(25, guard.get("ticks"));
    }

    @Test
    void intervalUnitsPersistAsNativeTicks() {
        var action = Map.of("type","effect","effect","minecraft:speed","duration-ticks",24,"amplifier",0);
        var held = Map.of("type","item-while-held","interval",1,"unit","ticks","children",List.of(action));
        var carried = Map.of("type","item-while-carried","interval",2,"unit","seconds","children",List.of(action));
        var raw = List.of(Map.of("type","item-events","children",List.of(held,carried)));
        var nativeRules = ItemUseScriptEditor.toNative(raw);
        assertEquals(1,nativeRules.getFirst().get("interval-ticks"));
        assertEquals(40,nativeRules.getLast().get("interval-ticks"));
        var reopened = ItemUseScriptEditor.editor(nativeRules,null);
        assertEquals(nativeRules,ItemUseScriptEditor.toNative(new Gson().fromJson(reopened.value(),List.class)));
    }

    @Test
    void passiveTeleportIsRejectedBeforeSaving() {
        var teleport = Map.of("type", "teleport", "position", Map.of("kind", "respawn-point"));
        var held = Map.of("type", "item-while-held", "children", List.of(teleport));
        assertThrows(IllegalArgumentException.class, () -> ItemUseScriptEditor.toNative(
            List.of(Map.of("type", "item-events", "children", List.of(held)))));
    }
    @Test
    void legacyStartMigratesIntoRunOnceWithoutDuplicatingTheHoldingHat() {
        var message = Map.of("tell",Map.of("player","event.player","message","Held now"));
        var branch = Map.of("if",Map.of("has-respawn-point",Map.of("player","event.player")), "then",List.of());
        var nativeRules = List.of(
            Map.of("event","item-hold-start","do",List.of(message)),
            Map.of("event","item-while-held","interval-ticks",10,"do",List.of(branch)));
        var scope = Map.of("scope","carried");
        var visual = ItemUseScriptEditor.editor(nativeRules,scope);
        assertEquals("rule-list",visual.type());
        assertTrue(visual.value().contains("run-once"));
        assertFalse(visual.value().contains("run-after-cooldown"));
        var item = new LinkedHashMap<String,Object>(Map.of("item-hold",scope,"scriptblocks",nativeRules));
        ItemUseScriptEditor.save(item,new Gson().fromJson(visual.value(),List.class),"legacy");
        var saved = (List<?>) item.get("scriptblocks");
        assertEquals(1,saved.size());
        var hat = (Map<?,?>) saved.getFirst();
        assertEquals("item-while-carried",hat.get("event"));
        assertEquals(10,hat.get("interval-ticks"));
        assertEquals(List.of(Map.of("once",List.of(message)),branch),hat.get("do"));
        assertEquals(null,item.get("item-hold"));
    }

    @Test
    void addonActionKeepsItsExactIdAndIsCheckedAgainstTheEventBeforeSave() {
        var extensions = org.mockito.Mockito.mock(dev.stemcraft.api.service.rules.ScriptBlocks.class);
        var action = Map.of("type","example:nearby_npc", "message","Hello");
        var event = Map.of("type","item-use","children",List.of(action));
        var root = Map.of("type","item-events","children",List.of(event));
        var item = new LinkedHashMap<String,Object>();
        ItemUseScriptEditor.save(item,List.of(root),"charm",extensions);
        org.mockito.Mockito.verify(extensions).validate("example:nearby_npc",
            ItemUseScriptEditor.context("charm"),"item-use",Map.of("message","Hello"));
        assertEquals(List.of(Map.of("event","item-use","do",List.of(Map.of("extension",
            Map.of("id","example:nearby_npc","args",Map.of("message","Hello")))))),item.get("scriptblocks"));
        var carried = Map.of("type","item-while-carried","children",List.of(action));
        var anotherRoot = Map.of("type","item-events","children",List.of(carried));
        org.mockito.Mockito.doThrow(new IllegalArgumentException("Unavailable here")).when(extensions)
            .validate("example:nearby_npc",ItemUseScriptEditor.context("charm"),"item-while-carried",Map.of("message","Hello"));
        var unchanged = new LinkedHashMap<>(item);
        assertThrows(IllegalArgumentException.class,()->ItemUseScriptEditor.save(item,List.of(anotherRoot),"charm",extensions));
        assertEquals(unchanged,item);
    }


    @Test
    void itemSignalsAndRandomRoundTripThroughValidatedEditorSave() {
        var here = Map.of("kind","location-of","object","owner");
        var random = Map.of("reporter","random-integer","left",1,"right",4);
        var tell = Map.of("type","tell","message-type","info","message",Map.of("kind","number","value",random));
        var sound = Map.of("type","play-sound","sound","bell","position",here);
        var particles = Map.of("type","show-particles","particle","sparkles","position",here);
        var use = Map.of("type","item-use","children",List.of(sound,particles,tell));
        var visual = List.of(Map.of("type","item-events","children",List.of(use)));
        var item = new LinkedHashMap<String,Object>();
        ItemUseScriptEditor.save(item,visual,"party-wand");
        var saved = (List<?>)item.get("scriptblocks");
        var reopened = ItemUseScriptEditor.editor(saved,null);
        assertEquals("rule-list",reopened.type());
        assertTrue(reopened.value().contains("play-sound"));
        assertTrue(reopened.value().contains("show-particles"));
        assertTrue(reopened.value().contains("random-integer"));
        ItemUseScriptEditor.save(item,new Gson().fromJson(reopened.value(),List.class),"party-wand");
        assertEquals(saved,item.get("scriptblocks"));
        assertThrows(IllegalArgumentException.class, () -> RuleSignals.validate("play-sound",
            Map.of("sound","minecraft:entity.ender_dragon.death","position",here),true));
    }
}

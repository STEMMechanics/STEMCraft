package dev.stemcraft.feature;

import com.google.gson.Gson;
import dev.stemcraft.service.rules.ItemUseScriptEditor;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItemScriptEffectTextTest {
    @Test void oldAndComputedEffectsRoundTripWhileHeldAndSkipInvalidOrInstantEffects() {
        MockBukkit.mock();
        try {
            var rules = events("item-while-held", List.of(
                effect("minecraft:speed"), effect(join("minecraft:", "Night Vision")),
                effect(join("minecraft:", "instant_health")), effect(join("not_an_", "effect"))));
            var field = ItemUseScriptEditor.editor(rules,null);
            assertEquals("rule-list",field.type());
            var nativeRules = ItemUseScriptEditor.toNative(new Gson().fromJson(field.value(),List.class));
            var program = ItemScriptProgram.compileEvents(nativeRules,"item")
                .get(ItemScriptProgram.Trigger.WHILE_HELD).program();
            var context = mock(ItemScriptProgram.Context.class);
            program.run(context);
            verify(context).effect(PotionEffectType.SPEED,30,0);
            verify(context).effect(PotionEffectType.NIGHT_VISION,30,0);
            verifyNoMoreInteractions(context);
        } finally {
            MockBukkit.unmock();
        }
    }

    @Test void useCanApplyComputedInstantEffectsButHeldCannotCompileOneAsALiteral() {
        MockBukkit.mock();
        try {
            var program = ItemScriptProgram.compileEvents(
                events("item-use",List.of(effect(join("instant ", "health")))),"item")
                .get(ItemScriptProgram.Trigger.USE).program();
            var context = mock(ItemScriptProgram.Context.class);
            program.run(context);
            verify(context).effect(PotionEffectType.INSTANT_HEALTH,30,0);
            assertThrows(IllegalArgumentException.class,() -> ItemScriptProgram.compileEvents(
                events("item-while-held",List.of(effect("instant health"))),"item"));
        } finally {
            MockBukkit.unmock();
        }
    }

    @Test void computedDurationAndAmplifierCanApplyWitherButOutOfRangeIsSkipped() {
        MockBukkit.mock();
        try {
            var duration = Map.of("reporter","arithmetic","operator","multiply","left",20,"right",5);
            var amp = Map.of("reporter","arithmetic","operator","subtract","left",1,"right",1);
            var randomFromList = Map.of("text-op","random-text-from-list",
                "list",Map.of("kind","split-text","text","wither","separator","|"));
            var rules = events("item-use",List.of(
                Map.of("effect",Map.of("player","event.player","id",randomFromList,"duration-ticks",duration,"amplifier",amp)),
                Map.of("effect",Map.of("player","event.player","id","minecraft:weakness","duration-ticks",duration,"amplifier",
                    Map.of("reporter","arithmetic","operator","add","left",3,"right",3)))));
            var view = ItemUseScriptEditor.editor(rules,null);
            assertEquals("rule-list",view.type());
            var nativeRules = ItemUseScriptEditor.toNative(new Gson().fromJson(view.value(),List.class));
            var program = ItemScriptProgram.compileEvents(nativeRules,"item").get(ItemScriptProgram.Trigger.USE).program();
            var context = mock(ItemScriptProgram.Context.class);
            program.run(context);
            verify(context).effect(PotionEffectType.WITHER,100,0);
            verifyNoMoreInteractions(context);
        } finally {
            MockBukkit.unmock();
        }
    }

    private static List<?> events(String event,List<Map<String,Object>> children) {
        return List.of(Map.of("event",event,"do",children));
    }

    private static Map<String,Object> effect(Object name) {
        return Map.of("effect",Map.of("player","event.player","id",name,"duration-ticks",30,"amplifier",0));
    }

    private static Map<String,Object> join(String left,String right) {
        return Map.of("text-op","join","text",left,"other",right);
    }
}

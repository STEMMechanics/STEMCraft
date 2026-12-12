package dev.stemcraft.feature;

import com.google.gson.Gson;
import dev.stemcraft.service.rules.ItemUseScriptEditor;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class ItemScriptHasEffectTest {
    @Test void itemConditionRoundTripsAndReadsTheSelectedPlayersActiveEffect() {
        MockBukkit.mock();
        try {
            var name = Map.of("text-op","join","text","jump ","other","boost");
            var says = Map.of("tell",Map.of("player","event.player","message","Jumping"));
            var nativeRules = List.of(Map.of("event","item-use","do",List.of(
                Map.of("if",Map.of("has-effect",Map.of("player","owner","effect",name)),"then",List.of(says)),
                Map.of("if",Map.of("has-effect",Map.of("player","owner","effect","made_up")),"then",List.of(says)))));
            var field = ItemUseScriptEditor.editor(nativeRules,null);
            assertEquals("rule-list",field.type());
            var saved = ItemUseScriptEditor.toNative(new Gson().fromJson(field.value(),List.class));
            assertEquals(nativeRules,saved);
            var program = ItemScriptProgram.compileEvents(saved,"item")
                .get(ItemScriptProgram.Trigger.USE).program();
            var context = mock(ItemScriptProgram.Context.class);
            var player = mock(Player.class);
            when(context.player()).thenReturn(player);
            when(player.isOnline()).thenReturn(true);
            program.run(context);
            verify(context,never()).tell(any(),anyString());
            when(player.hasPotionEffect(PotionEffectType.JUMP_BOOST)).thenReturn(true);
            program.run(context);
            verify(context).tell(ItemScriptProgram.MessageType.INFO,"Jumping");
        } finally {
            MockBukkit.unmock();
        }
    }
}

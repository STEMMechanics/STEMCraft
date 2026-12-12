package dev.stemcraft.feature;

import com.google.gson.Gson;
import dev.stemcraft.service.rules.ItemUseScriptEditor;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItemScriptMobCountsTest {
    @Test void editorRoundTripsCountsAndRunsThemInAnItemHat() {
        var at = Map.of("kind","coordinates","x",0,"y",64,"z",0);
        var nearby = Map.of("kind","mobs-in-range","radius",6,"position",at);
        var count = Map.of("reporter","mob-type-count-in-list","mob-type","turtle","list",Map.of("kind","list","name","nearby"));
        var range = Map.of("reporter","mob-type-count-in-range","mob-type","turtle","radius",6,"position",at);
        var script = List.of(Map.of("event","item-use","do",List.of(
            Map.of("set-player-list",Map.of("name","nearby","list",nearby)),
            Map.of("if",Map.of("number-compare",Map.of("op","number-compare","relation","eq","left",count,"right",range)),
                "then",List.of(Map.of("tell",Map.of("player","event.player","message","counts match")))))));
        var editor = ItemUseScriptEditor.editor(script,null);
        assertEquals("rule-list",editor.type());
        var saved = ItemUseScriptEditor.toNative(new Gson().fromJson(editor.value(),List.class));

        var ctx = mock(ItemScriptProgram.Context.class);
        var actor = mock(Player.class);
        var world = mock(World.class);
        var turtle = mock(Mob.class);
        when(ctx.player()).thenReturn(actor);
        when(actor.getWorld()).thenReturn(world);
        when(world.getMaxHeight()).thenReturn(256);
        when(world.isChunkLoaded(0,0)).thenReturn(true);
        when(turtle.getLocation()).thenReturn(new Location(world,1,64,1));
        when(turtle.getType()).thenReturn(EntityType.TURTLE);
        when(turtle.isValid()).thenReturn(true);
        when(world.getNearbyEntities(any(Location.class),eq(6d),eq(6d),eq(6d),any())).thenReturn(List.of(turtle));

        ItemScriptProgram.compileEvents(saved,"item").get(ItemScriptProgram.Trigger.USE).program().run(ctx);
        verify(ctx).tell(ItemScriptProgram.MessageType.INFO,"counts match");
        verify(world,times(2)).getNearbyEntities(any(Location.class),eq(6d),eq(6d),eq(6d),any());
    }
    @Test void countTypesAcceptComposedTextAndUnknownTypesCountZero() {
        var at = Map.of("kind","coordinates","x",0,"y",64,"z",0);
        var valid = Map.of("text-op","join","text","minecraft:","other","Turtle");
        var unknown = Map.of("text-op","join","text","bad:","other","turtle");
        var source = Map.of("kind","mobs-in-range","radius",6,"position",at);
        var listCount = Map.of("reporter","mob-type-count-in-list","mob-type",valid,"list",source);
        var rangeCount = Map.of("reporter","mob-type-count-in-range","mob-type",valid,"radius",6,"position",at);
        var invalidCount = Map.of("reporter","mob-type-count-in-range","mob-type",unknown,"radius",6,"position",at);
        var script = List.of(Map.of("event","item-use","do",List.of(listCount,rangeCount,invalidCount).stream().map(count ->
            Map.of("tell",Map.of("player","event.player","message",Map.of("kind","number","value",count)))).toList()));
        var editor = ItemUseScriptEditor.editor(script,null);
        assertEquals("rule-list",editor.type());
        var saved = ItemUseScriptEditor.toNative(new Gson().fromJson(editor.value(),List.class));

        var ctx = mock(ItemScriptProgram.Context.class);
        var actor = mock(Player.class);
        var world = mock(World.class);
        var turtle = mock(Mob.class);
        when(ctx.player()).thenReturn(actor);
        when(actor.getWorld()).thenReturn(world);
        when(world.getMaxHeight()).thenReturn(256);
        when(world.isChunkLoaded(0,0)).thenReturn(true);
        when(turtle.getLocation()).thenReturn(new Location(world,1,64,1));
        when(turtle.getType()).thenReturn(EntityType.TURTLE);
        when(turtle.isValid()).thenReturn(true);
        when(world.getNearbyEntities(any(Location.class),eq(6d),eq(6d),eq(6d),any())).thenReturn(List.of(turtle));

        ItemScriptProgram.compileEvents(saved,"item").get(ItemScriptProgram.Trigger.USE).program().run(ctx);
        var ordered = inOrder(ctx);
        ordered.verify(ctx,times(2)).tell(ItemScriptProgram.MessageType.INFO,"1");
        ordered.verify(ctx).tell(ItemScriptProgram.MessageType.INFO,"0");
        verify(world,times(2)).getNearbyEntities(any(Location.class),eq(6d),eq(6d),eq(6d),any());
    }
}

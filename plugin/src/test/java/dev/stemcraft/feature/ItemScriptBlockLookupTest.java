package dev.stemcraft.feature;

import com.google.gson.Gson;
import dev.stemcraft.service.rules.ItemUseScriptEditor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class ItemScriptBlockLookupTest {
    @Test
    void itemRoundTripUsesExplicitBlockLocationAndNeverLoadsAChunk() throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString("""
            scriptblocks:
              - event: item-use
                do:
                  - if:
                      text-equals:
                        op: text-equals
                        left:
                          property: material-of
                          kind: block-at
                          position: {kind: coordinates, x: -1, y: 67, z: 2}
                        right: 'minecraft:air'
                    then:
                      - tell: {player: event.player, message: Air}
                  - tell:
                      player: event.player
                      message:
                        kind: text
                        value:
                          property: block-value
                          kind: block-at
                          position: {kind: coordinates, x: 17, y: 67, z: 2}
            """);
        var field = ItemUseScriptEditor.editor(yaml.get("scriptblocks"),null);
        assertEquals("rule-list",field.type());
        var nativeScript = ItemUseScriptEditor.toNative(new Gson().fromJson(field.value(),List.class));
        var program = ItemScriptProgram.compileEvents(nativeScript,"test")
            .get(ItemScriptProgram.Trigger.USE).program();

        var world = mock(World.class);
        var player = mock(Player.class);
        var context = mock(ItemScriptProgram.Context.class);
        var air = mock(Block.class);
        when(context.player()).thenReturn(player);
        when(player.getWorld()).thenReturn(world);
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.isChunkLoaded(-1,0)).thenReturn(true);
        when(air.getType()).thenReturn(Material.AIR);
        when(world.getBlockAt(-1,67,2)).thenReturn(air);
        when(world.getBlockAt(new Location(world,-1,67,2))).thenReturn(air);

        program.run(context);

        verify(context).tell(ItemScriptProgram.MessageType.INFO,"Air");
        verify(context).tell(ItemScriptProgram.MessageType.INFO,"(no value)");
        verify(world).isChunkLoaded(1,0);
        verify(world,never()).getBlockAt(17,67,2);
        verify(world,never()).getBlockAt(new Location(world,17,67,2));
    }
    @Test
    void solidityDistinguishesStoneAirAndUnloadedWithoutLoadingChunks() {
        MockBukkit.mock();
        try {
            var checks = List.of(-1, 0, 17).stream().map(x -> Map.of(
                "type","if-expression","test",Map.of("op","location-is-solid","position",
                    Map.of("kind","coordinates","x",x,"y",67,"z",2)),
                "children",List.of(Map.of("type","tell","message","solid " + x,"message-type","info")))).toList();
            var visual = List.of(Map.of("type","item-events","children",List.of(Map.of("type","item-use","children",checks))));
            var nativeScript = ItemUseScriptEditor.toNative(visual);
            var reopened = ItemUseScriptEditor.editor(nativeScript,null);
            assertEquals(nativeScript, ItemUseScriptEditor.toNative(new Gson().fromJson(reopened.value(),List.class)));
            var program = ItemScriptProgram.compileEvents(nativeScript,"test").get(ItemScriptProgram.Trigger.USE).program();
            var world = mock(World.class);
            var player = mock(Player.class);
            var context = mock(ItemScriptProgram.Context.class);
            when(context.player()).thenReturn(player);
            when(player.getWorld()).thenReturn(world);
            when(world.getMinHeight()).thenReturn(-64);
            when(world.getMaxHeight()).thenReturn(320);
            when(world.isChunkLoaded(-1,0)).thenReturn(true);
            when(world.isChunkLoaded(0,0)).thenReturn(true);
            var stone = mock(Block.class);
            when(stone.getType()).thenReturn(Material.STONE);
            var air = mock(Block.class);
            when(air.getType()).thenReturn(Material.AIR);
            when(world.getBlockAt(new Location(world,-1,67,2))).thenReturn(stone);
            when(world.getBlockAt(new Location(world,0,67,2))).thenReturn(air);
            program.run(context);
            verify(context).tell(ItemScriptProgram.MessageType.INFO,"solid -1");
            verify(context,never()).tell(ItemScriptProgram.MessageType.INFO,"solid 0");
            verify(context,never()).tell(ItemScriptProgram.MessageType.INFO,"solid 17");
            verify(world).isChunkLoaded(1,0);
            verify(world,never()).getBlockAt(new Location(world,17,67,2));
        } finally {
            MockBukkit.unmock();
        }
    }
}

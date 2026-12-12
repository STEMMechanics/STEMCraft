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

import java.util.List;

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
}

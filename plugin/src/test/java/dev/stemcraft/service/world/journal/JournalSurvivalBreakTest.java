package dev.stemcraft.service.world.journal;

import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JournalSurvivalBreakTest {
    record Fixture(BlockBreakEvent breaking,BlockDropItemEvent drop,Item item,Player player,ItemStack stack) {}

    private static Fixture fixture() {
        var world=mock(World.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.isChunkLoaded(anyInt(),anyInt())).thenReturn(true);
        var player=mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        var block=mock(Block.class);
        var state=mock(BlockState.class);
        var data=mock(BlockData.class);
        when(data.getAsString()).thenReturn("minecraft:stone");
        when(block.getBlockData()).thenReturn(data);
        when(state.getBlockData()).thenReturn(data);
        when(block.getWorld()).thenReturn(world);
        when(state.getWorld()).thenReturn(world);
        var air=mock(Block.class);
        var airData=mock(BlockData.class);
        when(airData.getAsString()).thenReturn("minecraft:air");
        when(air.getBlockData()).thenReturn(airData);
        when(world.getBlockAt(anyInt(),anyInt(),anyInt())).thenReturn(air);
        var item=mock(Item.class);
        when(item.getUniqueId()).thenReturn(UUID.randomUUID());
        var stack=mock(ItemStack.class);
        when(stack.getAmount()).thenReturn(1);
        when(stack.getType()).thenReturn(Material.COBBLESTONE);
        when(stack.serializeAsBytes()).thenReturn(new byte[]{42});
        when(item.getItemStack()).thenReturn(stack);
        var breakEvent=mock(BlockBreakEvent.class);
        when(breakEvent.getBlock()).thenReturn(block);
        when(breakEvent.getPlayer()).thenReturn(player);
        when(breakEvent.isDropItems()).thenReturn(true);
        var dropEvent=mock(BlockDropItemEvent.class);
        when(dropEvent.getPlayer()).thenReturn(player);
        when(dropEvent.getBlockState()).thenReturn(state);
        when(dropEvent.getItems()).thenReturn(List.of(item));
        return new Fixture(breakEvent,dropEvent,item,player,stack);
    }

    @Test void linksSingleExactDropAndRevokesItWhenThatEntityIsTouched() {
        var witness=new JournalSurvivalBreak();
        var f=fixture();
        var id=witness.begin(f.breaking(),10);
        assertNotNull(id);
        witness.drops(f.drop(),10);
        assertTrue(witness.observed(id,11));
        witness.invalidate(UUID.randomUUID());
        assertTrue(witness.observed(id,11));
        witness.invalidate(f.item().getUniqueId());
        assertFalse(witness.observed(id,11));
    }

    @Test void mismatchedCollateralDropIsNeverAccepted() {
        var witness=new JournalSurvivalBreak();
        var f=fixture();
        when(f.stack().getType()).thenReturn(Material.TORCH);
        var id=witness.begin(f.breaking(),10);
        assertNotNull(id);
        witness.drops(f.drop(),10);
        assertFalse(witness.observed(id,11));
        assertTrue(JournalSurvivalBreak.expectedDrop("minecraft:stone","minecraft:stone"));
        assertTrue(JournalSurvivalBreak.expectedDrop("minecraft:deepslate","minecraft:cobbled_deepslate"));
    }

    @Test void orientedBlocksKeepTheirOriginalStateButDropsArePlainMaterials() {
        assertTrue(JournalSurvivalBreak.expectedDrop("minecraft:birch_log[axis=x]","minecraft:birch_log"));
        assertTrue(JournalSurvivalBreak.expectedDrop("minecraft:deepslate[axis=z]","minecraft:cobbled_deepslate"));
        assertTrue(JournalSurvivalBreak.expectedDrop("minecraft:light_blue_wool","minecraft:light_blue_wool"));
        assertFalse(JournalSurvivalBreak.expectedDrop("minecraft:oak_log[axis=bad]","minecraft:oak_log"));
        assertFalse(JournalSurvivalBreak.expectedDrop("minecraft:birch_log[axis=y]","minecraft:oak_log"));
        assertFalse(JournalSurvivalBreak.expectedDrop("minecraft:chest","minecraft:chest"));
    }

    @Test void rejectsExperienceLateOrMultipleDropsAndSameTickCompetingBreaks() {
        var witness=new JournalSurvivalBreak();
        var f=fixture();
        when(f.breaking().getExpToDrop()).thenReturn(1);
        assertNull(witness.begin(f.breaking(),10));
        when(f.breaking().getExpToDrop()).thenReturn(0);
        var late=witness.begin(f.breaking(),10);
        witness.drops(f.drop(),11);
        assertFalse(witness.observed(late,11));
        var ambiguous=witness.begin(f.breaking(),12);
        assertNull(witness.begin(f.breaking(),12));
        witness.drops(f.drop(),12);
        assertFalse(witness.observed(ambiguous,13));
        var doubled=witness.begin(f.breaking(),13);
        when(f.stack().getAmount()).thenReturn(2);
        witness.drops(f.drop(),13);
        assertFalse(witness.observed(doubled,14));
    }
}

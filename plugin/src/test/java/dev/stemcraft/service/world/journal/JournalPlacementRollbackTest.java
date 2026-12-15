package dev.stemcraft.service.world.journal;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.util.BoundingBox;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class JournalPlacementRollbackTest {
    private static final UUID ID = UUID.fromString("10000000-0000-0000-0000-000000000002");
    private static final Cell CELL = new Cell(ID, 4, 60, 4);
    private static final Change CHANGE = new Change(CELL, "minecraft:stone", "minecraft:air");

    @Test void onlyPlainPlacementsIntoAirCanBeSelected() {
        assertTrue(JournalPlacementRollback.plainPlacement(row("place", "minecraft:air", "minecraft:stone", true)));
        assertFalse(JournalPlacementRollback.plainPlacement(row("break", "minecraft:stone", "minecraft:air", true)));
        assertFalse(JournalPlacementRollback.plainPlacement(row("place", "minecraft:air", "minecraft:chest", true)));
        assertFalse(JournalPlacementRollback.plainPlacement(row("place", "minecraft:air", "minecraft:stone", false)));
        assertFalse(JournalPlacementRollback.plainPlacement(row("place", "minecraft:water", "minecraft:stone", true)));
    }

    @Test void creativeBreaksAndCertainNaturalChangesAreEligibleWithoutRestoringDropsOrLiquids() {
        var creativeBreak = new JournalStore.Entry(1,1,ID,1,"Alex","CREATIVE","break",
            new JournalStore.Change(4,60,4,"minecraft:stone","minecraft:air",null,null,true));
        assertTrue(JournalPlacementRollback.reversible(creativeBreak));
        assertFalse(JournalPlacementRollback.reversible(row("break","minecraft:stone","minecraft:air",true)));
        assertTrue(JournalPlacementRollback.reversible(row("burn","minecraft:oak_planks","minecraft:fire[age=1]",true)));
        assertTrue(JournalPlacementRollback.reversible(row("flow","minecraft:air","minecraft:water[level=3]",true)));
        assertFalse(JournalPlacementRollback.reversible(row("fluid-level","minecraft:water[level=1]","minecraft:air",true)));
        assertTrue(JournalPlacementRollback.reversible(row("bucket-empty","minecraft:air","minecraft:water[level=0]",true)));
        assertFalse(JournalPlacementRollback.reversible(row("bucket-empty","minecraft:air","minecraft:lava[level=0]",true)));
        assertTrue(JournalPlacementRollback.reversible(row("spread","minecraft:air","minecraft:vine[east=true]",true)));
        assertFalse(JournalPlacementRollback.reversible(row("burn","minecraft:chest","minecraft:air",true)));
    }

    @Test void mixedDamageRequiresCanonicalStatesAndKeepsDropRulesSeparate() {
        for (String state:List.of("minecraft:oxidized_copper","minecraft:waxed_cut_copper","minecraft:tuff_bricks",
            "minecraft:blue_glazed_terracotta[facing=north]","minecraft:basalt[axis=x]",
            "minecraft:bamboo_slab[type=top,waterlogged=false]","minecraft:oak_slab[type=double,waterlogged=false]")) {
            assertTrue(JournalPlacementRollback.blocksOnly(row("explosion",state,"minecraft:air",true)),state);
            assertTrue(JournalPlacementRollback.blocksOnly(row("break",state,"minecraft:air",true)),state);
        }
        for (String state:List.of("minecraft:blue_glazed_terracotta[facing=up]","minecraft:chest",
            "minecraft:oak_slab[type=top,waterlogged=true]","minecraft:stone_slab[type=bottom]",
            "minecraft:oak_stairs","minecraft:gravel","minecraft:sponge","minecraft:wet_sponge","minecraft:redstone_ore[lit=true]"))
            assertFalse(JournalPlacementRollback.blocksOnly(row("explosion",state,"minecraft:air",true)),state);
        assertFalse(JournalSurvivalBreak.expectedDrop("minecraft:oak_slab[type=double,waterlogged=false]","minecraft:oak_slab"));
    }

    @Test void buildingStatesAreExactAndDoNotEnableUnwitnessedOrInventoryEdits() {
        String log="minecraft:stripped_cherry_log[axis=z]", wool="minecraft:light_blue_wool";
        assertTrue(JournalPlacementRollback.plainPlacement(row("place","minecraft:air",log,true)));
        assertTrue(JournalPlacementRollback.undoable(row("journal-rollback",wool,log,false)));
        assertFalse(JournalPlacementRollback.isPlain(wool)); // No widening of piston, water or drop rules.
        assertFalse(JournalPlacementRollback.reversible(row("break",wool,"minecraft:air",true)));
        for (String action:List.of("worldedit","fawe")) {
            assertTrue(JournalPlacementRollback.reversible(row(action,wool,log,true)));
            assertFalse(JournalPlacementRollback.reversible(row(action,wool,log,false)));
            assertFalse(JournalPlacementRollback.reversible(new JournalStore.Entry(1,1,ID,1,"Alex","CREATIVE",action,
                new JournalStore.Change(4,60,4,wool,log,new byte[]{1},null,true))));
            for (String unsupported:List.of("minecraft:chest","minecraft:red_concrete_powder","minecraft:blue_bed",
                "custom:red_wool","minecraft:oak_log","minecraft:oak_log[axis=q]","minecraft:red_wool[extra=true]",
                "minecraft:oak_leaves","minecraft:water[level=1]","minecraft:redstone_block")) {
                assertFalse(JournalPlacementRollback.reversible(row(action,wool,unsupported,true)),unsupported);
                assertFalse(JournalPlacementRollback.reversible(row(action,unsupported,log,true)),unsupported);
            }
        }
    }

    @Test void explicitBlockRepairExcludesInventoriesAndNeverEnablesImplicitSurvivalRollback() {
        String log="minecraft:birch_log[axis=x]",air="minecraft:air";
        for (String action:List.of("break","explosion",JournalEmptyChest.NO_DROPS_EXPLOSION)) {
            var eligible=row(action,log,air,true);
            assertTrue(JournalPlacementRollback.blocksOnly(eligible));
            assertFalse(JournalPlacementRollback.reversible(eligible));
            assertFalse(JournalPlacementRollback.blocksOnly(row(action,log,air,false)));
            assertFalse(JournalPlacementRollback.blocksOnly(row(action,log,"minecraft:stone",true)));
            assertFalse(JournalPlacementRollback.blocksOnly(row(action,"minecraft:chest",air,true)));
            assertFalse(JournalPlacementRollback.blocksOnly(new JournalStore.Entry(1,1,ID,1,"Alex","SURVIVAL",action,
                new JournalStore.Change(4,60,4,log,air,new byte[]{42},null,true))));
        }
        var witness=new JournalStore.Entry(1,1,ID,1,"Alex","SURVIVAL",JournalSurvivalBreak.ACTION,
            new JournalStore.Change(4,60,4,log,air,null,null,true),UUID.randomUUID());
        assertTrue(JournalPlacementRollback.blocksOnly(witness));
        assertFalse(JournalPlacementRollback.blocksOnly(row(JournalSurvivalBreak.ACTION,log,air,true)));
        assertFalse(JournalPlacementRollback.blocksOnly(row("container-transfer",log,air,true)));
        assertTrue(JournalPlacementRollback.undoable(row(JournalPlacementRollback.BLOCK_ONLY_ACTION,log,air,false)));
        assertFalse(JournalPlacementRollback.undoable(row("journal-survival-break-rollback",log,air,false)));
    }

    @Test void explicitUndoOnlyAcceptsCompletedPlainBlockRollbacks() {
        assertTrue(JournalPlacementRollback.undoable(row("journal-rollback","minecraft:stone","minecraft:air",false)));
        assertFalse(JournalPlacementRollback.undoable(row("place","minecraft:stone","minecraft:air",true)));
        assertFalse(JournalPlacementRollback.undoable(row("journal-rollback","minecraft:water[level=0]","minecraft:air",false)));
        assertFalse(JournalPlacementRollback.undoable(row("journal-rollback","minecraft:chest","minecraft:air",false)));
    }

    @Test void plainPlacementRefusesUnloadedAndUnsafeNeighborsWithoutWorldWrites() {
        var world = mock(World.class);
        var air = mock(Block.class);
        var stone = mock(Block.class);
        var chest = mock(Block.class);
        when(world.getUID()).thenReturn(ID);
        when(world.getMaxHeight()).thenReturn(256);
        when(world.isChunkLoaded(0,0)).thenReturn(true);
        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenReturn(air);
        when(world.getBlockAt(4,60,4)).thenReturn(stone);
        when(world.getNearbyEntities(any(BoundingBox.class))).thenReturn(List.of());
        when(air.getType()).thenReturn(Material.AIR);
        when(stone.getType()).thenReturn(Material.STONE);
        when(chest.getType()).thenReturn(Material.CHEST);
        var access = new JournalPlacementRollback(world);
        assertTrue(access.canWrite(CHANGE));
        when(world.getBlockAt(5,60,4)).thenReturn(chest);
        assertFalse(access.canWrite(CHANGE));
        when(world.isChunkLoaded(0,0)).thenReturn(false);
        assertFalse(access.canWrite(CHANGE));
        verify(stone, never()).setType(any(Material.class), anyBoolean());
    }

    private static JournalStore.Entry row(String action, String before, String after, boolean reversible) {
        return new JournalStore.Entry(1,1,ID,1,"Alex","SURVIVAL",action,
            new JournalStore.Change(4,60,4,before,after,null,null,reversible));
    }
}

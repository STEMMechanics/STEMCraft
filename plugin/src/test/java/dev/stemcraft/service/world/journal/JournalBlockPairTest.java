package dev.stemcraft.service.world.journal;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Door;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Cell;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Change;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JournalBlockPairTest {
    @Test void eitherDoorHalfPointsToTheOtherAndChecksHingeAndFacing() {
        var bottom=door(Bisected.Half.BOTTOM);
        var top=door(Bisected.Half.TOP);
        assertEquals(BlockFace.UP,JournalBlockPair.offset(bottom));
        assertEquals(BlockFace.DOWN,JournalBlockPair.offset(top));
        assertTrue(JournalBlockPair.matches(bottom,top));
        assertTrue(JournalBlockPair.matches(top,bottom));
        assertFalse(JournalBlockPair.matches(top,top));
        when(top.getHinge()).thenReturn(Door.Hinge.RIGHT);
        assertFalse(JournalBlockPair.matches(bottom,top));
    }

    @Test void bedPartnerAcrossAChunkBoundaryIsOnlyReadWhenLoaded() {
        var foot=bed(Bed.Part.FOOT);
        var head=bed(Bed.Part.HEAD);
        assertEquals(BlockFace.EAST,JournalBlockPair.offset(foot));
        assertEquals(BlockFace.WEST,JournalBlockPair.offset(head));
        assertTrue(JournalBlockPair.matches(foot,head));
        var world=mock(World.class);
        var clicked=mock(Block.class);
        var first=mock(BlockState.class);
        when(clicked.getState()).thenReturn(first);
        when(first.getWorld()).thenReturn(world);
        when(first.getBlockData()).thenReturn(foot);
        when(first.getX()).thenReturn(15);
        when(first.getY()).thenReturn(70);
        when(world.getMaxHeight()).thenReturn(320);
        assertEquals(List.of(first),JournalBlockPair.snapshot(clicked));
        verify(world,never()).getBlockAt(anyInt(),anyInt(),anyInt());

        var next=mock(Block.class);
        var second=mock(BlockState.class);
        when(world.isChunkLoaded(1,0)).thenReturn(true);
        when(world.getBlockAt(16,70,0)).thenReturn(next);
        when(next.getState()).thenReturn(second);
        when(second.getBlockData()).thenReturn(head);
        assertEquals(List.of(first,second),JournalBlockPair.snapshot(clicked));
    }

    @Test void rollbackRequiresBothMatchingExpectedOrResultingHalves() {
        var world=UUID.randomUUID();
        var lower=new Cell(world,5,60,5);
        var upper=new Cell(world,5,61,5);
        String bottom="minecraft:oak_door[facing=north,half=lower,hinge=left,open=false,powered=false]";
        String top=bottom.replace("lower","upper");
        String air="minecraft:air";
        assertTrue(JournalBlockPair.complete(List.of(new Change(lower,bottom,air),new Change(upper,top,air))));
        assertTrue(JournalBlockPair.complete(List.of(new Change(lower,air,bottom),new Change(upper,air,top))));
        assertFalse(JournalBlockPair.complete(List.of(new Change(lower,bottom,air))));
        assertFalse(JournalBlockPair.complete(List.of(new Change(lower,air,bottom),new Change(upper,air,top.replace("open=false","open=true")))));
        var foot=new Cell(world,15,60,1);
        var head=new Cell(world,16,60,1);
        String first="minecraft:red_bed[facing=east,occupied=false,part=foot]";
        String other=first.replace("foot","head");
        assertTrue(JournalBlockPair.complete(List.of(new Change(foot,first,air),new Change(head,other,air))));
        assertFalse(JournalBlockPair.complete(List.of(new Change(foot,first,air),new Change(head,other.replace("red","blue"),air))));
        assertNull(JournalBlockPair.shape(first.replace("occupied=false","occupied=true")));
    }

    private static Door door(Bisected.Half half) {
        var door=mock(Door.class);
        when(door.getHalf()).thenReturn(half);
        when(door.getMaterial()).thenReturn(Material.OAK_DOOR);
        when(door.getFacing()).thenReturn(BlockFace.NORTH);
        when(door.getHinge()).thenReturn(Door.Hinge.LEFT);
        return door;
    }

    private static Bed bed(Bed.Part part) {
        var bed=mock(Bed.class);
        when(bed.getPart()).thenReturn(part);
        when(bed.getMaterial()).thenReturn(Material.RED_BED);
        when(bed.getFacing()).thenReturn(BlockFace.EAST);
        return bed;
    }
}

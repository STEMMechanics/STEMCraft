package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.UUID;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;
import static org.junit.jupiter.api.Assertions.*;

class JournalFallingBlocksTest {
    private static final UUID WORLD=UUID.randomUUID();
    private static final String AIR="minecraft:air", GRAVEL="minecraft:gravel", SAND="minecraft:sand";

    @Test void requiresConservationAndOrdersRemovalBeforeRestoration() {
        var restore=new Change(new Cell(WORLD,2,70,5),AIR,GRAVEL);
        var remove=new Change(new Cell(WORLD,2,63,5),GRAVEL,AIR);
        assertEquals(List.of(remove,restore),JournalFallingBlocks.order(List.of(restore,remove)).orElseThrow());
        assertTrue(JournalFallingBlocks.order(List.of(restore)).isEmpty());
        assertTrue(JournalFallingBlocks.order(List.of(remove)).isEmpty());
        assertTrue(JournalFallingBlocks.order(List.of(remove,new Change(restore.cell(),AIR,SAND))).isEmpty());
    }

    @Test void rejectsCrossColumnCrossWorldAmbiguousAndMixedPlans() {
        var restore=new Change(new Cell(WORLD,2,70,5),AIR,SAND);
        var remove=new Change(new Cell(WORLD,2,63,5),SAND,AIR);
        var second=new Change(new Cell(WORLD,2,58,5),SAND,AIR);
        var secondRestore=new Change(new Cell(WORLD,2,67,5),AIR,SAND);
        assertTrue(JournalFallingBlocks.order(List.of(restore,remove,second,secondRestore)).isEmpty());
        assertTrue(JournalFallingBlocks.order(List.of(restore,new Change(new Cell(WORLD,9,63,5),SAND,AIR))).isEmpty());
        assertTrue(JournalFallingBlocks.order(List.of(restore,new Change(new Cell(UUID.randomUUID(),2,63,5),SAND,AIR))).isEmpty());
        assertTrue(JournalFallingBlocks.order(List.of(restore,remove,new Change(new Cell(WORLD,9,70,5),"minecraft:stone",AIR))).isEmpty());
        assertTrue(JournalFallingBlocks.order(List.of(restore,new Change(new Cell(WORLD,2,71,5),SAND,AIR))).isEmpty());
        assertFalse(JournalFallingBlocks.transition("minecraft:water[level=0]",SAND));
    }
}

package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Cell;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Change;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Plan;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JournalTileSettlementTest {
    private static final UUID WORLD=UUID.randomUUID();
    private static final Cell LOWER=new Cell(WORLD,4,64,4), UPPER=new Cell(WORLD,4,65,4);
    private static final String AIR="minecraft:air";
    private static final String BOTTOM="minecraft:oak_door[facing=west,half=lower,hinge=right,open=false,powered=false]";
    private static final String TOP=BOTTOM.replace("half=lower","half=upper");

    @Test void acceptsWholeMatchingDoorInEitherDirectionNotPartialOrMixed() {
        var lower=new Change(LOWER,AIR,BOTTOM);
        var upper=new Change(UPPER,AIR,TOP);
        assertTrue(JournalTileSettlement.supported(plan(lower,upper)));
        assertTrue(JournalTileSettlement.supported(plan(new Change(LOWER,BOTTOM,AIR),new Change(UPPER,TOP,AIR))));
        assertFalse(JournalTileSettlement.supported(plan(lower)));
        assertFalse(JournalTileSettlement.supported(plan(lower,new Change(UPPER,AIR,TOP.replace("hinge=right","hinge=left")))));
        assertFalse(JournalTileSettlement.supported(plan(lower,new Change(UPPER,TOP,AIR))));
        assertFalse(JournalTileSettlement.supported(plan(lower,lower)));
        assertFalse(JournalTileSettlement.supported(plan(lower,upper,
            new Change(new Cell(WORLD,5,64,4),AIR,"minecraft:stone"))));
    }

    @Test void onlyExactTwoPositionFallingPairsCanBeReconciled() {
        var origin=new Cell(WORLD,4,68,4);
        var landed=new Change(LOWER,"minecraft:gravel",AIR);
        var restore=new Change(origin,AIR,"minecraft:gravel");
        assertTrue(JournalTileSettlement.supported(plan(landed,restore)));
        assertFalse(JournalTileSettlement.supported(plan(landed)));
        assertFalse(JournalTileSettlement.supported(plan(landed,new Change(origin,AIR,"minecraft:sand"))));
        assertFalse(JournalTileSettlement.supported(plan(landed,new Change(new Cell(WORLD,5,68,4),AIR,"minecraft:gravel"))));
        assertFalse(JournalTileSettlement.supported(plan(landed,restore,new Change(UPPER,AIR,"minecraft:stone"))));
    }

    @Test void onlyCompleteUnoccupiedColouredBedRestorationsHaveReceipts() {
        var foot="minecraft:red_bed[facing=west,occupied=false,part=foot]";
        var head=foot.replace("part=foot","part=head");
        var mate=new Cell(WORLD,3,64,4);
        var first=new Change(LOWER,AIR,foot);
        assertTrue(JournalTileSettlement.supported(plan(first,new Change(mate,AIR,head))));
        assertFalse(JournalTileSettlement.supported(plan(first)));
        assertFalse(JournalTileSettlement.supported(plan(first,new Change(UPPER,AIR,head))));
        assertFalse(JournalTileSettlement.supported(plan(first,new Change(mate,head,AIR))));
        for (var invalid:List.of(head.replace("false","true"),head.replace("west","east"),
            head.replace("red","blue"),head.replace("head","foot"),head.replace("]",",extra=true]")))
            assertFalse(JournalTileSettlement.supported(plan(first,new Change(mate,AIR,invalid))));
        assertFalse(JournalTileSettlement.supported(plan(new Change(LOWER,foot,AIR),new Change(mate,head,AIR))));
    }

    private static Plan plan(Change... changes) { return new Plan(List.of(changes),List.of(),Map.of()); }
}

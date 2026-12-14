package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;
import static org.junit.jupiter.api.Assertions.*;

class JournalWaterRollbackTest {
    private static final UUID WORLD=UUID.fromString("82473655-c8e8-4511-8a90-16c45997c14d");
    private static final UUID CAUSE=UUID.fromString("bd916954-553c-433d-acda-9d6482ec2b2a");
    private static final String AIR="minecraft:air",SOURCE="minecraft:water[level=0]",
        LEVEL2="minecraft:water[level=2]",LEVEL3="minecraft:water[level=3]";
    private static final Cell ROOT=new Cell(WORLD,5,65,6),FLOW=new Cell(WORLD,6,65,6);

    @Test void onlyTheSameSlabShapeCanBeDrained() {
        String dry="minecraft:oak_slab[type=top,waterlogged=false]";
        String wet="minecraft:oak_slab[type=top,waterlogged=true]";
        assertTrue(JournalWaterRollback.dryFixture(dry));
        assertTrue(JournalWaterRollback.wetFixture(wet));
        assertTrue(JournalWaterRollback.drainedFixture(wet,dry));
        assertFalse(JournalWaterRollback.drainedFixture(wet,dry.replace("top","bottom")));
        assertFalse(JournalWaterRollback.wetFixture(wet.replace("top","double")));
        assertFalse(JournalWaterRollback.wetFixture("minecraft:chest[facing=north,type=single,waterlogged=true]"));
    }

    @Test void onlyTheSameStraightStairCanBeDrainedWithItsRecordedFlow() {
        String dry="minecraft:oak_stairs[facing=north,half=bottom,shape=straight,waterlogged=false]";
        String wet=dry.replace("false","true");
        assertTrue(JournalWaterRollback.drainedFixture(wet,dry));
        assertFalse(JournalWaterRollback.drainedFixture(wet,dry.replace("north","south")));
        assertFalse(JournalWaterRollback.drainedFixture(wet,dry.replace("bottom","top")));
        assertFalse(JournalWaterRollback.wetFixture(wet.replace("straight","inner_left")));
        var rows=List.of(row(1,CAUSE,"bucket-empty",ROOT,dry,wet),row(2,CAUSE,"flow",FLOW,AIR,LEVEL2));
        var live=Map.of(ROOT,wet,FLOW,LEVEL2);
        assertEquals(List.of(new Change(ROOT,wet,dry),new Change(FLOW,LEVEL2,AIR)),
            JournalWaterRollback.plan(rows,rows,CAUSE,live::get).changes());
    }

    @Test void directionalWallTorchesRestoreExactFacingButReclaimTheirActualItem() {
        String wall="minecraft:wall_torch[facing=west]";
        assertEquals(org.bukkit.Material.TORCH,JournalWaterRollback.washoutDrop(wall));
        assertEquals(org.bukkit.Material.SOUL_TORCH,JournalWaterRollback.washoutDrop(
            "minecraft:soul_wall_torch[facing=north]"));
        assertNull(JournalWaterRollback.washoutDrop("minecraft:redstone_wall_torch[facing=west,lit=true]"));
        assertNull(JournalWaterRollback.washoutDrop("minecraft:wall_torch[facing=up]"));
        var proved=new JournalStore.Entry(2,2,WORLD,102,null,null,JournalWaterRollback.WASHOUT_DROP,
            new JournalStore.Change(FLOW.x(),FLOW.y(),FLOW.z(),wall,LEVEL3,null,null,true),CAUSE);
        var rows=List.of(row(1,CAUSE,"bucket-empty",ROOT,AIR,SOURCE),proved);
        assertEquals(List.of(new Change(ROOT,SOURCE,AIR),new Change(FLOW,LEVEL3,wall)),
            JournalWaterRollback.plan(rows,rows,CAUSE,Map.of(ROOT,SOURCE,FLOW,LEVEL3)::get).changes());
    }

    @Test void onlyStatelessSupportedWashoutsCanRecreateAOneItemBlock() {
        assertTrue(JournalWaterRollback.washable("minecraft:torch"));
        assertTrue(JournalWaterRollback.washable("minecraft:soul_torch"));
        assertTrue(JournalWaterRollback.washable("minecraft:poppy"));
        assertTrue(JournalWaterRollback.washable("minecraft:oxeye_daisy"));
        assertFalse(JournalWaterRollback.washable("minecraft:oak_sign[rotation=2,waterlogged=false]"));
        assertFalse(JournalWaterRollback.washable("minecraft:wheat[age=3]"));
        assertFalse(JournalWaterRollback.washable("minecraft:chest"));
    }

    @Test void rollsSourceSpreadAndIntermediateLevelsBackToSameOriginalDryState() {
        var rows=spill();
        var plan=JournalWaterRollback.plan(rows,rows,CAUSE,Map.of(ROOT,SOURCE,FLOW,LEVEL2)::get);
        assertEquals(List.of(new Change(ROOT,SOURCE,AIR),new Change(FLOW,LEVEL2,AIR)),plan.changes());
        assertEquals(3,plan.appliedEditIds().size());
        assertTrue(JournalWaterRollback.closedBoundary(plan,cell -> false));
        var adjacent=new Cell(WORLD,7,65,6);
        assertFalse(JournalWaterRollback.closedBoundary(plan,adjacent::equals));
        assertFalse(JournalWaterRollback.closedBoundary(plan,cell -> adjacent.equals(cell) ? null : false));
    }

    @Test void laterEditsAndUnloadedPositionsRefuseEvenIfSomeCellsCouldBeRestored() {
        var rows=spill();
        var later=new java.util.ArrayList<>(rows);
        later.add(row(4,null,"flow",FLOW,LEVEL2,LEVEL2));
        assertThrows(IllegalArgumentException.class,
            () -> JournalWaterRollback.plan(rows,later,CAUSE,Map.of(ROOT,SOURCE,FLOW,LEVEL2)::get));
        assertThrows(IllegalArgumentException.class,
            () -> JournalWaterRollback.plan(rows,rows,CAUSE,Map.of(ROOT,SOURCE)::get));
    }

    @Test void refusesPreExistingWaterAndDoesNotInventARecordedSource() {
        var existing=List.of(row(1,CAUSE,"bucket-empty",ROOT,AIR,SOURCE),
            row(2,CAUSE,"fluid-level",FLOW,LEVEL3,LEVEL2));
        assertThrows(IllegalArgumentException.class,
            () -> JournalWaterRollback.plan(existing,existing,CAUSE,Map.of(ROOT,SOURCE,FLOW,LEVEL2)::get));
        var orphan=List.of(row(2,CAUSE,"flow",FLOW,AIR,LEVEL2));
        assertThrows(IllegalArgumentException.class,
            () -> JournalWaterRollback.plan(orphan,orphan,CAUSE,Map.of(FLOW,LEVEL2)::get));
    }

    @Test void verifiedNoDropWashoutDrainsBeforeRestoringTheFloorTorch() {
        String torch="minecraft:torch";
        var proved=new JournalStore.Entry(2,2,WORLD,102,null,null,JournalWaterRollback.WASHOUT,
            new JournalStore.Change(FLOW.x(),FLOW.y(),FLOW.z(),torch,LEVEL3,null,null,true),CAUSE);
        var rows=List.of(row(1,CAUSE,"bucket-empty",ROOT,AIR,SOURCE),proved,row(3,CAUSE,"fluid-level",FLOW,LEVEL3,LEVEL2));
        var plan=JournalWaterRollback.plan(rows,rows,CAUSE,Map.of(ROOT,SOURCE,FLOW,LEVEL2)::get);
        assertEquals(List.of(new Change(ROOT,SOURCE,AIR),new Change(FLOW,LEVEL2,torch)),plan.changes());
        var unproved=List.of(rows.getFirst(),row(2,CAUSE,JournalWaterRollback.WASHOUT,FLOW,torch,LEVEL3),rows.getLast());
        assertThrows(IllegalArgumentException.class,
            () -> JournalWaterRollback.plan(unproved,unproved,CAUSE,Map.of(ROOT,SOURCE,FLOW,LEVEL2)::get));
    }

    private static List<JournalStore.Entry> spill() {
        return List.of(row(1,CAUSE,"bucket-empty",ROOT,AIR,SOURCE),
            row(2,CAUSE,"flow",FLOW,AIR,LEVEL3),
            row(3,CAUSE,"fluid-level",FLOW,LEVEL3,LEVEL2));
    }

    private static JournalStore.Entry row(long index,UUID cause,String action,Cell cell,String before,String after) {
        return new JournalStore.Entry(index,index,cell.world(),100+index,null,null,action,
            new JournalStore.Change(cell.x(),cell.y(),cell.z(),before,after,null,null,false),cause);
    }
}

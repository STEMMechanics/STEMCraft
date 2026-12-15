package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;

class JournalPistonRollbackTest {
    private static final UUID WORLD=UUID.randomUUID();
    private static final String AIR="minecraft:air", GOLD="minecraft:gold_block", STONE="minecraft:stone",
        REST="minecraft:piston[extended=false,facing=east]", ON="minecraft:piston[extended=true,facing=east]",
        HEAD="minecraft:piston_head[facing=east,short=false,type=normal]";
    private static final Cell BASE=at(4), FIRST=at(5), SECOND=at(6), FAR=at(7);

    @Test void straightPushAfterRetractionReversesFarEndFirst() {
        var rows=List.of(row(1,1,"piston-extend",4,REST,ON,true),row(2,1,"piston-extend",5,GOLD,HEAD,true),
            row(3,1,"piston-extend",6,STONE,GOLD,true),row(4,1,"piston-extend",7,AIR,STONE,true));
        assertTrue(JournalPistonRollback.canCapture(WORLD,rows.stream().map(JournalStore.Entry::change).toList(),2,true));
        var retract=List.of(row(5,2,"piston-retract",4,ON,REST,false),row(6,2,"piston-retract",5,HEAD,AIR,false));
        var live=Map.of(BASE,REST,FIRST,AIR,SECOND,GOLD,FAR,STONE);
        var plan=JournalPistonRollback.plan(WORLD,rows,retract,live::get);
        assertEquals(List.of(new Change(FAR,STONE,AIR),new Change(SECOND,GOLD,STONE),new Change(FIRST,AIR,GOLD)),plan.plan().changes());
    }

    @Test void refusesPoweredStateAnUnattestedOldOperationAndLaterEdits() {
        var rows=List.of(row(1,1,"piston-extend",4,REST,ON,true),row(2,1,"piston-extend",5,GOLD,HEAD,true),
            row(3,1,"piston-extend",6,AIR,GOLD,true));
        var retracted=Map.of(BASE,REST,FIRST,AIR,SECOND,GOLD);
        var powered=Map.of(BASE,ON,FIRST,HEAD,SECOND,GOLD);
        assertThrows(IllegalArgumentException.class,() -> JournalPistonRollback.plan(WORLD,rows,List.of(),powered::get));
        var old=List.of(rows.getFirst(),rows.get(1),row(3,1,"piston-extend",6,AIR,GOLD,false));
        assertThrows(IllegalArgumentException.class,() -> JournalPistonRollback.plan(WORLD,old,List.of(),retracted::get));
        var later=List.of(row(4,2,"place",6,AIR,GOLD,true));
        assertThrows(IllegalArgumentException.class,() -> JournalPistonRollback.plan(WORLD,rows,later,retracted::get));
    }

    @Test void trackedPayloadRequiresAnExactSafeDestination() {
        for (String source:List.of("minecraft:oak_log[axis=z]","minecraft:blue_wool","minecraft:crying_obsidian",
            "minecraft:barrel[facing=north,open=false]","minecraft:oak_slab[type=top,waterlogged=true]")) {
            var rows=List.of(row(1,1,"piston-extend",4,REST,ON,true),row(2,1,"piston-extend",5,source,HEAD,true),
                row(3,1,"piston-extend",6,AIR,source,true));
            boolean accepted=source.equals("minecraft:oak_log[axis=z]") || source.equals("minecraft:blue_wool");
            assertEquals(accepted,JournalPistonRollback.canCapture(WORLD,
                rows.stream().map(JournalStore.Entry::change).toList(),1,true),source);
        }
    }

    @Test void refusesMissingGeometryAndRejectsPayloadWithInventoriesOrUnsupportedPhysics() {
        var rows=List.of(row(1,1,"piston-extend",4,REST,ON,true),row(2,1,"piston-extend",5,"minecraft:gravel",HEAD,true),
            row(3,1,"piston-extend",6,AIR,"minecraft:gravel",true));
        assertFalse(JournalPistonRollback.canCapture(WORLD,rows.stream().map(JournalStore.Entry::change).toList(),1,true));
        var gap=List.of(row(1,1,"piston-extend",4,REST,ON,true),row(2,1,"piston-extend",5,GOLD,HEAD,true),
            row(3,1,"piston-extend",7,AIR,GOLD,true));
        assertFalse(JournalPistonRollback.canCapture(WORLD,gap.stream().map(JournalStore.Entry::change).toList(),1,true));
    }

    @Test void provesAndReversesLateralPayloadWithoutGuessingMissingDestinations() {
        String slime="minecraft:slime_block";
        var rows=List.of(row(1,1,"piston-extend",4,REST,ON,true),row(2,1,"piston-extend",5,slime,HEAD,true),
            row(3,1,"piston-extend",6,AIR,slime,true),lateral(4,5,GOLD,AIR),lateral(5,6,AIR,GOLD));
        var changes=rows.stream().map(JournalStore.Entry::change).toList();
        assertTrue(JournalPistonRollback.canCapture(WORLD,changes,2,true));
        assertFalse(JournalPistonRollback.canCapture(WORLD,changes.subList(0,4),2,true));
        assertFalse(JournalPistonRollback.canCapture(WORLD,changes,3,true));
        var sideSource=new Cell(WORLD,5,200,5);
        var sideDestination=new Cell(WORLD,6,200,5);
        var live=Map.of(BASE,REST,FIRST,AIR,SECOND,slime,sideSource,AIR,sideDestination,GOLD);
        var plan=JournalPistonRollback.plan(WORLD,rows,List.of(),live::get);
        assertEquals(List.of(new Change(SECOND,slime,AIR),new Change(sideDestination,GOLD,AIR),
            new Change(FIRST,AIR,slime),new Change(sideSource,AIR,GOLD)),plan.plan().changes());
    }

    private static JournalStore.Entry lateral(long id,int x,String before,String after) {
        return new JournalStore.Entry(id,1,WORLD,id,null,null,"piston-extend",
            new JournalStore.Change(x,200,5,before,after,null,null,true));
    }

    @Test void stickyRetractionRestoresPayloadWithoutResurrectingTheActuatorHead() {
        String resting="minecraft:sticky_piston[extended=false,facing=east]";
        String moving="minecraft:moving_piston[facing=east,type=sticky]";
        var rows=List.of(row(1,1,"piston-retract",4,moving,resting,true),row(2,1,"piston-retract",5,moving,GOLD,true),
            row(3,1,"piston-retract",6,GOLD,AIR,true));
        assertTrue(JournalPistonRollback.canCapture(WORLD,rows.stream().map(JournalStore.Entry::change).toList(),1,false));
        var plan=JournalPistonRollback.plan(WORLD,rows,List.of(),Map.of(BASE,resting,FIRST,GOLD,SECOND,AIR)::get);
        assertEquals(List.of(new Change(FIRST,GOLD,AIR),new Change(SECOND,AIR,GOLD)),plan.plan().changes());
    }

    @Test void verifiesLateralStickyRetractionAndClearsEveryMovedCopyFirst() {
        String resting="minecraft:sticky_piston[extended=false,facing=east]";
        String moving="minecraft:moving_piston[facing=east,type=sticky]";
        String slime="minecraft:slime_block";
        var rows=new ArrayList<>(List.of(row(1,1,"piston-retract",4,moving,resting,true),
            row(2,1,"piston-retract",5,moving,slime,true),row(3,1,"piston-retract",6,slime,AIR,true)));
        rows.add(new JournalStore.Entry(4,1,WORLD,4,null,null,"piston-retract",
            new JournalStore.Change(5,200,5,AIR,GOLD,null,null,true)));
        rows.add(new JournalStore.Entry(5,1,WORLD,5,null,null,"piston-retract",
            new JournalStore.Change(6,200,5,GOLD,AIR,null,null,true)));
        assertTrue(JournalPistonRollback.canCapture(WORLD,rows.stream().map(JournalStore.Entry::change).toList(),2,false));
        assertFalse(JournalPistonRollback.canCapture(WORLD,rows.subList(0,4).stream().map(JournalStore.Entry::change).toList(),2,false));
        var sideNear=new Cell(WORLD,5,200,5);
        var sideFar=new Cell(WORLD,6,200,5);
        var plan=JournalPistonRollback.plan(WORLD,rows,List.of(),
            Map.of(BASE,resting,FIRST,slime,SECOND,AIR,sideNear,GOLD,sideFar,AIR)::get);
        assertEquals(List.of(new Change(FIRST,slime,AIR),new Change(sideNear,GOLD,AIR),
            new Change(SECOND,AIR,slime),new Change(sideFar,AIR,GOLD)),plan.plan().changes());
    }

    private static Cell at(int x) { return new Cell(WORLD,x,200,4); }
    private static JournalStore.Entry row(long id,long operation,String action,int x,String before,String after,boolean reversible) {
        return new JournalStore.Entry(id,operation,WORLD,id,null,null,action,
            new JournalStore.Change(x,200,4,before,after,null,null,reversible));
    }
}

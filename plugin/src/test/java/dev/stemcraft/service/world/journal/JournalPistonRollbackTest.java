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
        assertTrue(JournalPistonRollback.canCapture(WORLD,rows.stream().map(JournalStore.Entry::change).toList(),2));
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

    @Test void refusesMissingGeometryAndRejectsPayloadWithInventoriesOrUnsupportedPhysics() {
        var rows=List.of(row(1,1,"piston-extend",4,REST,ON,true),row(2,1,"piston-extend",5,"minecraft:gravel",HEAD,true),
            row(3,1,"piston-extend",6,AIR,"minecraft:gravel",true));
        assertFalse(JournalPistonRollback.canCapture(WORLD,rows.stream().map(JournalStore.Entry::change).toList(),1));
        var gap=List.of(row(1,1,"piston-extend",4,REST,ON,true),row(2,1,"piston-extend",5,GOLD,HEAD,true),
            row(3,1,"piston-extend",7,AIR,GOLD,true));
        assertFalse(JournalPistonRollback.canCapture(WORLD,gap.stream().map(JournalStore.Entry::change).toList(),1));
    }

    private static Cell at(int x) { return new Cell(WORLD,x,200,4); }
    private static JournalStore.Entry row(long id,long operation,String action,int x,String before,String after,boolean reversible) {
        return new JournalStore.Entry(id,operation,WORLD,id,null,null,action,
            new JournalStore.Change(x,200,4,before,after,null,null,reversible));
    }
}

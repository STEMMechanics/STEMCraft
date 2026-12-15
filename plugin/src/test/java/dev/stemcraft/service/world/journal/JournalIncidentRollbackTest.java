package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static dev.stemcraft.service.world.journal.JournalIncidentOrigins.Kind.*;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;

class JournalIncidentRollbackTest {
    static final UUID WORLD=UUID.randomUUID(),CAUSE=UUID.randomUUID();
    static final Cell ROOT=new Cell(WORLD,2,70,2), CHILD=new Cell(WORLD,2,69,2);
    static final String AIR="minecraft:air", OAK="minecraft:oak_planks", VINE="minecraft:vine[north=true]";
    static final String FIRE0="minecraft:fire[age=0,north=false]", FIRE9="minecraft:fire[age=9,north=false]";

    @Test void restoresFireSourceAndPlainBurnedBlockAndAcceptsNaturalAgeing() {
        var rows=List.of(row(1,ROOT,"fire-root",AIR,FIRE0,CAUSE),row(2,CHILD,"fire-burn",OAK,AIR,CAUSE));
        var live=Map.of(ROOT,FIRE9,CHILD,AIR);
        var plan=JournalIncidentRollback.plan(FIRE,CAUSE,live.keySet(),rows,rows,live::get);
        assertEquals(List.of(new Change(ROOT,FIRE9,AIR),new Change(CHILD,AIR,OAK)),plan.changes());
        var earlier=JournalIncidentRollback.plan(FIRE,CAUSE,live.keySet(),rows,rows,Map.of(ROOT,FIRE0,CHILD,AIR)::get);
        assertTrue(JournalIncidentRollback.samePreview(earlier,plan));
    }

    @Test void restoresOnlyCanonicalBurnedLogAxisAfterSpreadAndFade() {
        String log="minecraft:oak_log[axis=z]";
        var rows=List.of(row(1,ROOT,"fire-root",AIR,FIRE0,CAUSE),row(2,CHILD,"fire-burn",log,FIRE0,CAUSE),
            row(3,CHILD,"fire-fade",FIRE9,AIR,CAUSE));
        var live=Map.of(ROOT,FIRE9,CHILD,AIR);
        var plan=JournalIncidentRollback.plan(FIRE,CAUSE,live.keySet(),rows,rows,live::get);
        assertEquals(List.of(new Change(ROOT,FIRE9,AIR),new Change(CHILD,AIR,log)),plan.changes());
        for (String invalid : List.of("minecraft:oak_log[axis=z,waterlogged=true]",
            "minecraft:crimson_stem[axis=z]","custom:oak_log[axis=z]")) {
            var bad=List.of(rows.getFirst(),row(2,CHILD,"fire-burn",invalid,AIR,CAUSE));
            assertThrows(IllegalArgumentException.class,() ->
                JournalIncidentRollback.plan(FIRE,CAUSE,live.keySet(),bad,bad,live::get));
        }
    }

    @Test void burnedColoursAndDryWoodSlabsRetainTheirState() {
        for (String fuel:List.of("minecraft:orange_wool","minecraft:bookshelf",
            "minecraft:oak_slab[type=top,waterlogged=false]")) {
            var rows=List.of(row(1,ROOT,"fire-root",AIR,FIRE0,CAUSE),row(2,CHILD,"fire-burn",fuel,AIR,CAUSE));
            var live=Map.of(ROOT,FIRE9,CHILD,AIR);
            var plan=JournalIncidentRollback.plan(FIRE,CAUSE,live.keySet(),rows,rows,live::get);
            assertEquals(new Change(CHILD,AIR,fuel),plan.changes().getLast());
        }
    }

    @Test void exactVineFacesAndNaturalGrowthUseOneTree() {
        var extra="minecraft:vine[east=true,north=true]";
        var rows=List.of(row(1,ROOT,"vine-root",AIR,VINE,CAUSE),row(2,CHILD,"vine-spread",AIR,VINE,CAUSE),
            row(3,CHILD,"vine-grow",VINE,extra,CAUSE));
        var plan=JournalIncidentRollback.plan(VINES,CAUSE,Set.of(ROOT,CHILD),rows,rows,Map.of(ROOT,VINE,CHILD,extra)::get);
        assertEquals(List.of(new Change(ROOT,VINE,AIR),new Change(CHILD,extra,AIR)),plan.changes());
        assertThrows(IllegalArgumentException.class,() -> JournalIncidentRollback.plan(VINES,CAUSE,Set.of(ROOT,CHILD),
            rows,rows,Map.of(ROOT,VINE,CHILD,VINE)::get));
    }

    @Test void rejectsMissingPositionsUntrackedBoundaryAndNewerEdits() {
        var rows=List.of(row(1,ROOT,"fire-root",AIR,FIRE0,CAUSE));
        assertThrows(IllegalArgumentException.class,() -> JournalIncidentRollback.plan(FIRE,CAUSE,Set.of(ROOT,CHILD),
            rows,rows,Map.of(ROOT,FIRE0,CHILD,AIR)::get));
        var history=List.of(rows.getFirst(), row(2,ROOT,"ignite",FIRE0,FIRE0,null));
        assertThrows(IllegalArgumentException.class,() -> JournalIncidentRollback.plan(FIRE,CAUSE,Set.of(ROOT),
            rows,history,Map.of(ROOT,FIRE0)::get));
        assertFalse(JournalIncidentRollback.closedBoundary(FIRE,Set.of(ROOT),cell -> cell.equals(CHILD) ? null : AIR));
        assertFalse(JournalIncidentRollback.closedBoundary(VINES,Set.of(ROOT),cell ->
            cell.equals(new Cell(WORLD,3,69,3)) ? VINE : AIR));
        assertFalse(JournalIncidentRollback.closedBoundary(FIRE,Set.of(ROOT),cell ->
            cell.equals(new Cell(WORLD,2,74,2)) ? FIRE0 : AIR));
    }

    @Test void rejectsInventoriesOrUnapprovedBurnsAndInvalidatesMixedOrigins() {
        var rows=List.of(row(1,ROOT,"fire-root",AIR,FIRE0,CAUSE),
            row(2,CHILD,"fire-burn","minecraft:chest[facing=north,type=single,waterlogged=false]",AIR,CAUSE));
        assertThrows(IllegalArgumentException.class,() -> JournalIncidentRollback.plan(FIRE,CAUSE,Set.of(ROOT,CHILD),
            rows,rows,Map.of(ROOT,FIRE0,CHILD,AIR)::get));
        var tracker=new JournalIncidentOrigins();
        var first=tracker.start(FIRE,ROOT,null,0);
        var second=tracker.start(FIRE,CHILD,null,1);
        assertNull(tracker.spread(FIRE,ROOT,CHILD,2));
        assertTrue(tracker.footprint(first.id(),FIRE,3).isEmpty());
        assertTrue(tracker.footprint(second.id(),FIRE,3).isEmpty());
        var vine=tracker.start(VINES,ROOT,null,4);
        assertEquals(vine,tracker.spread(VINES,ROOT,CHILD,10_000));
        assertEquals(Set.of(ROOT,CHILD),tracker.footprint(vine.id(),VINES,10_000));
        tracker.unload(WORLD,0,0);
        assertTrue(tracker.footprint(vine.id(),VINES,10_001).isEmpty());
    }

    private static JournalStore.Entry row(long id,Cell c,String action,String before,String after,UUID cause) {
        return new JournalStore.Entry(id,id,c.world(),id,null,null,action,
            new JournalStore.Change(c.x(),c.y(),c.z(),before,after,null,null,true),cause);
    }
}

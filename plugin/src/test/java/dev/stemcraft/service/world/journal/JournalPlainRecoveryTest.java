package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;

import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;
import static org.junit.jupiter.api.Assertions.*;

class JournalPlainRecoveryTest {
    private static final String STONE="minecraft:stone", AIR="minecraft:air", DIRT="minecraft:dirt";
    private static final UUID WORLD=UUID.randomUUID();
    private static final Cell FIRST=new Cell(WORLD,4,60,3), SECOND=new Cell(WORLD,5,60,3);
    private static final RecoveryPlan FIXTURE=new RecoveryPlan(UUID.randomUUID());
    private record RecoveryPlan(UUID id) {
        JournalStore.Recovery record(Long cutoff,int drops,UUID player) {
            return new JournalStore.Recovery(id,500,List.of(new JournalStore.RecoveryCell(4,60,3,STONE,AIR),
                new JournalStore.RecoveryCell(5,60,3,DIRT,AIR)),drops,player,cutoff);
        }
    }

    @Test void extendedLimitOnlyAppliesToOrdinaryBuildsWithExactRecoveryEvidence() {
        String log="minecraft:oak_log[axis=x]";
        var changes=new java.util.ArrayList<Change>();
        for (int i=0;i<256;i++) changes.add(new Change(new Cell(WORLD,i,60,3),AIR,log));
        var plan=new Plan(changes,List.of(),Map.of());
        assertTrue(JournalPlainRecovery.ordinary(plan));
        assertEquals(256,JournalPlainRecovery.limit(plan));
        var saved=new JournalStore.Recovery(FIXTURE.id(),500,changes.stream().map(c ->
            new JournalStore.RecoveryCell(c.cell().x(),60,3,AIR,log)).toList(),0,null,7L);
        assertEquals(128,JournalPlainRecovery.inspect(WORLD,saved,c -> c.x()<128 ? log : AIR,c -> false).writes());
        assertThrows(IllegalArgumentException.class,() -> JournalPlainRecovery.inspect(WORLD,saved,
            c -> c.x()==255 ? "minecraft:oak_log[axis=y]" : log,c -> false));
        changes.add(new Change(new Cell(WORLD,256,60,3),AIR,log));
        assertFalse(JournalPlainRecovery.ordinary(new Plan(changes,List.of(),Map.of())));
        changes.removeLast();
        changes.set(0,new Change(new Cell(WORLD,0,60,3),AIR,"minecraft:gravel"));
        assertEquals(12,JournalPlainRecovery.limit(new Plan(changes,List.of(),Map.of())));
    }

    @Test void partialWorldRevertsOnlyTheAppliedCell() {
        var candidate=JournalPlainRecovery.inspect(WORLD,FIXTURE.record(7L,0,null),
            Map.of(FIRST,AIR,SECOND,DIRT)::get,cell -> false);
        assertEquals(1,candidate.writes());
        assertEquals(List.of(new Change(FIRST,AIR,STONE),new Change(SECOND,DIRT,DIRT)),candidate.evidence());
    }

    @Test void rejectsUntypedDropPlayerAndUnexpectedStates() {
        assertThrows(IllegalArgumentException.class,() -> JournalPlainRecovery.inspect(WORLD,FIXTURE.record(null,0,null),
            Map.of(FIRST,AIR,SECOND,DIRT)::get,cell -> false));
        assertThrows(IllegalArgumentException.class,() -> JournalPlainRecovery.inspect(WORLD,FIXTURE.record(7L,1,null),
            Map.of(FIRST,AIR,SECOND,DIRT)::get,cell -> false));
        assertThrows(IllegalArgumentException.class,() -> JournalPlainRecovery.inspect(WORLD,FIXTURE.record(7L,0,UUID.randomUUID()),
            Map.of(FIRST,AIR,SECOND,DIRT)::get,cell -> false));
        assertThrows(IllegalArgumentException.class,() -> JournalPlainRecovery.inspect(WORLD,FIXTURE.record(7L,0,null),
            Map.of(FIRST,DIRT,SECOND,DIRT)::get,cell -> false));
        assertThrows(IllegalArgumentException.class,() -> JournalPlainRecovery.inspect(WORLD,FIXTURE.record(7L,0,null),
            Map.of(SECOND,DIRT)::get,cell -> false));
        assertThrows(IllegalArgumentException.class,() -> JournalPlainRecovery.inspect(WORLD,FIXTURE.record(7L,0,null),
            Map.of(FIRST,AIR,SECOND,DIRT)::get,FIRST::equals));
    }

    @Test void markedPlainRecordAndCompletionArePersistentSqliteOperations() throws Exception {
        try (var db=DriverManager.getConnection("jdbc:sqlite::memory:")) {
            var api=JournalPlayerTransferIntentsTest.api(db);
            var store=new JournalStore(api);
            store.start();
            var plan=new Plan(List.of(new Change(FIRST,STONE,AIR),new Change(SECOND,DIRT,AIR)),List.of(),Map.of());
            var intent=new JournalRollbackIntents(api,WORLD,(connection,saved)->{},true);
            intent.prepare(FIXTURE.id(),plan);
            var saved=store.recovery(WORLD);
            assertEquals(0L,saved.plainAfterOperation());
            assertThrows(IllegalStateException.class,() -> store.resolvePlainRecovery(WORLD,
                new JournalStore.Recovery(UUID.randomUUID(),saved.time(),saved.cells(),0,null,0L),"op",null,null,List.of()));
            assertEquals(FIXTURE.id(),store.recovery(WORLD).id());
            store.resolvePlainRecovery(WORLD,saved,"op",null,null,List.of(
                new JournalStore.Change(4,60,3,AIR,STONE,null,null,false)));
            assertNull(store.recovery(WORLD));
            assertEquals(1,store.find(new JournalStore.Filter(WORLD,null,null,null,null,null,null,null,
                "journal-recovery-cancel",null),0,10).size());
        }
    }
}

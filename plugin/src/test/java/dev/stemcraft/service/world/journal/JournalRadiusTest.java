package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.database.DatabaseTransaction;
import dev.stemcraft.api.service.database.DatabaseService;
import java.sql.DriverManager;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JournalRadiusTest {
    @Test void filtersSphereButExpandsTouchedOperationsForRollback() throws Exception {
        try (var db=DriverManager.getConnection("jdbc:sqlite::memory:")) {
            var api=mock(STEMCraftAPI.class);
            var database=mock(DatabaseService.class);
            when(api.database()).thenReturn(database);
            when(database.transaction(any())).thenAnswer(call -> {
                call.<DatabaseTransaction>getArgument(0).execute(db);
                return true;
            });
            var store=new JournalStore(api);
            store.start();
            UUID world=UUID.randomUUID();
            var scope=new JournalStore.Radius(-20,60,-20,5);
            store.appendBatch(List.of(
                record(world,10L,change(-17,64,-20),change(-14,60,-20)),
                record(world,11L,change(-17,63,-17)),
                record(world,12L,change(-20,65,-20)),
                record(world,13L,change(-20,66,-20)),
                record(world,14L,change(-18,60,-20)),
                record(UUID.randomUUID(),15L,change(-20,60,-20))));
            var filter=new JournalStore.Filter(world,10L,13L,"sam","CREATIVE",null,null,null).withRadius(scope);
            assertEquals(scope,filter.radius());
            var chosen=store.find(filter,0,20);
            assertEquals(Set.of(10L,12L),times(chosen));
            assertEquals(2,chosen.size());
            // A busy world must not hide the later edit on the same block, even
            // when that edit leaves the same block data and predates the time filter.
            store.appendBatch(List.of(record(world,8L,change(-20,65,-20)),
                record(UUID.randomUUID(),16L,change(-20,65,-20))));
            store.appendBatch(java.util.stream.IntStream.range(0,600)
                .mapToObj(i -> record(world,20L+i,change(0,64,i))).toList());
            var history=store.findRollbackHistory(world,chosen,20);
            assertEquals(Set.of(8L,10L,12L),times(history));
            assertEquals(4,history.size());
            assertTrue(history.stream().anyMatch(row -> row.change().x()==-14));
            assertEquals(Set.of(8L,12L),times(store.findRollbackHistory(world,List.of(chosen.getFirst()),20)));
            assertNull(filter.withRadius(null).radius());
            assertEquals(scope,filter.radius());
        }
    }

    @Test void rejectsUnboundedDistancesAndKeepsBoundaryInclusive() {
        assertThrows(IllegalArgumentException.class,() -> new JournalStore.Radius(0,0,0,0));
        assertThrows(IllegalArgumentException.class,() -> new JournalStore.Radius(0,0,0,129));
        assertEquals(1,new JournalStore.Radius(0,0,0,1).blocks());
        assertEquals(128,new JournalStore.Radius(0,0,0,128).blocks());
    }

    private static JournalStore.PendingOperation record(UUID world,long time,JournalStore.Change... changes) {
        return new JournalStore.PendingOperation(world,time,"Sam",null,"CREATIVE","place",List.of(changes));
    }
    private static JournalStore.Change change(int x,int y,int z) {
        return new JournalStore.Change(x,y,z,"minecraft:air","minecraft:stone",null,null,true);
    }
    private static Set<Long> times(List<JournalStore.Entry> rows) {
        return rows.stream().map(JournalStore.Entry::time).collect(Collectors.toSet());
    }
}

package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.database.DatabaseTransaction;
import dev.stemcraft.api.service.database.DatabaseService;
import org.junit.jupiter.api.Test;
import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JournalStoreTest {
    @Test void preservesWholeOperationsAndPinsOnlyTheCheckpointWorld() throws Exception {
        try (var connection=DriverManager.getConnection("jdbc:sqlite::memory:")) {
            var api=mock(STEMCraftAPI.class);
            var database=mock(DatabaseService.class);
            when(api.database()).thenReturn(database);
            when(database.transaction(any())).thenAnswer(call -> {
                connection.setAutoCommit(false);
                try {
                    call.<DatabaseTransaction>getArgument(0).execute(connection);
                    connection.commit();
                    return true;
                } catch (Exception failure) {
                    connection.rollback();
                    throw failure;
                } finally { connection.setAutoCommit(true); }
            });
            var store=new JournalStore(api);
            store.start();
            var survival=UUID.randomUUID();
            var hub=UUID.randomUUID();
            var player=UUID.randomUUID();
            var a=new JournalStore.Change(1,64,3,"minecraft:chest","minecraft:chest",new byte[]{1},new byte[]{2},false);
            var b=new JournalStore.Change(2,64,3,"minecraft:hopper","minecraft:hopper",new byte[]{2},new byte[]{1},false);
            store.appendBatch(List.of(new JournalStore.PendingOperation(survival,10,"Alex",player,"CREATIVE","container-transfer",List.of(a,b))));
            store.checkpoint(survival,"baseline",20);
            store.appendBatch(List.of(
                new JournalStore.PendingOperation(survival,30,"Alex",player,"SURVIVAL","container-transfer",List.of(a,b)),
                new JournalStore.PendingOperation(hub,30,null,null,null,"flow",List.of(b))));
            var matching=new JournalStore.Filter(survival,20L,55L,"alex","SURVIVAL",null,null,null);
            var rows=store.find(matching,0,20);
            assertEquals(2,rows.size());
            assertEquals(rows.getFirst().operation(),rows.getLast().operation());
            var operation=rows.getFirst().operation();
            assertEquals(2,store.find(new JournalStore.Filter(survival,null,null,null,null,null,null,null,
                "container-transfer",operation),0,20).size());
            assertTrue(store.find(new JournalStore.Filter(survival,null,null,null,null,null,null,null,
                "place",operation),0,20).isEmpty());
            assertArrayEquals(new byte[]{2},rows.getLast().change().afterItems());
            assertEquals(2,store.find(new JournalStore.Filter(survival,null,null,player.toString(),"SURVIVAL",null,null,null),0,20).size());
            var spill=UUID.randomUUID();
            store.appendBatch(List.of(new JournalStore.PendingOperation(hub,37,"Alex",player,"SURVIVAL","bucket-empty",
                List.of(new JournalStore.Change(9,64,3,"minecraft:air","minecraft:water[level=0]",null,null,false)),spill)));
            var water=new JournalStore.Filter(hub,null,null,null,null,null,null,null,null,null,spill);
            assertEquals(spill,store.find(water,0,10).getFirst().incidentId());
            store.prune(100);
            assertEquals(2,store.find(matching,0,20).size());
            assertEquals(0,store.find(new JournalStore.Filter(hub,null,null,null,null,null,null,null),0,20).size());
            assertTrue(store.find(water,0,10).isEmpty());
            assertEquals(2,store.find(new JournalStore.Filter(survival,null,null,null,null,null,null,null),0,20).size());
            assertTrue(store.release(survival,"baseline"));
            assertFalse(store.release(survival,"baseline"));
            store.prune(100);
            assertTrue(store.find(matching,0,20).isEmpty());
        }
    }
}

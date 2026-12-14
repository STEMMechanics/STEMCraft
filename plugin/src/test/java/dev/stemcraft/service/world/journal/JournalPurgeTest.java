package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.database.DatabaseTransaction;
import dev.stemcraft.api.service.database.DatabaseService;
import org.junit.jupiter.api.Test;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JournalPurgeTest {
    private static JournalStore fixture(Connection db) {
        var api=mock(STEMCraftAPI.class);
        var database=mock(DatabaseService.class);
        when(api.database()).thenReturn(database);
        when(database.transaction(any())).thenAnswer(call -> {
            db.setAutoCommit(false);
            try {
                call.<DatabaseTransaction>getArgument(0).execute(db);
                db.commit();
                return true;
            } catch (Exception failure) {
                db.rollback();
                throw failure;
            } finally { db.setAutoCommit(true); }
        });
        var store=new JournalStore(api);
        store.start();
        return store;
    }
    private static JournalStore.PendingOperation event(UUID world,long time,int dx) {
        return new JournalStore.PendingOperation(world,time,null,null,null,"flow",List.of(
            new JournalStore.Change(dx,64,0,"minecraft:air","minecraft:water[level=1]",null,null,false),
            new JournalStore.Change(dx+1,64,0,"minecraft:air","minecraft:water[level=2]",null,null,false)),UUID.randomUUID());
    }
    private static JournalStore.Filter all(UUID world) {
        return new JournalStore.Filter(world,null,null,null,null,null,null,null);
    }
    @Test void invalidatesOnlyCheckpointHistoryItDeletesAndAtomicallyDisables() throws Exception {
        try (var db=DriverManager.getConnection("jdbc:sqlite::memory:")) {
            var store=fixture(db);
            var world=UUID.randomUUID();
            var other=UUID.randomUUID();
            store.checkpoint(world,"early",1);
            store.appendBatch(List.of(event(world,10,1),event(other,10,1)));
            store.checkpoint(world,"late",11);
            store.appendBatch(List.of(event(world,20,5)));
            store.setWorldOverride("survival",true);
            var plan=store.previewPurge(world,20L);
            assertEquals(1,plan.operations());
            assertEquals(2,plan.rows());
            assertEquals(List.of("early"),plan.invalidatedCheckpoints().stream().map(JournalStore.Checkpoint::name).toList());
            assertThrows(IllegalArgumentException.class,() -> store.purge(other,plan,null));
            store.purge(world,plan,"survival");
            assertEquals(List.of(20L,20L),store.find(all(world),0,10).stream().map(JournalStore.Entry::time).toList());
            assertEquals(2,store.find(all(other),0,10).size());
            assertEquals(List.of("late"),store.checkpoints(world).stream().map(JournalStore.Checkpoint::name).toList());
            assertFalse(store.worldOverrides().get("survival"));
            try (var q=db.createStatement();var rows=q.executeQuery("SELECT COUNT(*) FROM world_journal_water_causes")) {
                assertTrue(rows.next());
                assertEquals(2,rows.getInt(1));
            }
        }
    }
    @Test void rejectsNewlyEligibleEditsAndUnfinishedRecoveryWithoutTouchingOverride() throws Exception {
        try (var db=DriverManager.getConnection("jdbc:sqlite::memory:")) {
            var store=fixture(db);
            var world=UUID.randomUUID();
            store.appendBatch(List.of(event(world,10,1)));
            store.setWorldOverride("survival",true);
            var stale=store.previewPurge(world,null);
            store.appendBatch(List.of(event(world,20,5)));
            assertThrows(IllegalStateException.class,() -> store.purge(world,stale,"survival"));
            assertTrue(store.worldOverrides().get("survival"));
            assertEquals(4,store.find(all(world),0,10).size());
            var plan=store.previewPurge(world,null);
            try (var q=db.prepareStatement("INSERT INTO world_journal_recovery(id,world,stamp) VALUES(?,?,?)")) {
                q.setString(1,UUID.randomUUID().toString());
                q.setString(2,world.toString());
                q.setLong(3,42);
                q.executeUpdate();
            }
            assertThrows(IllegalStateException.class,() -> store.previewPurge(world,null));
            assertThrows(IllegalStateException.class,() -> store.purge(world,plan,"survival"));
            assertTrue(store.worldOverrides().get("survival"));
            assertEquals(4,store.find(all(world),0,10).size());
        }
    }
    @Test void allIncludesEmptyCheckpointAnchorsInThisWorld() throws Exception {
        try (var db=DriverManager.getConnection("jdbc:sqlite::memory:")) {
            var store=fixture(db);
            var world=UUID.randomUUID();
            var other=UUID.randomUUID();
            store.checkpoint(world,"empty",10);
            store.checkpoint(other,"untouched",10);
            var plan=store.previewPurge(world,null);
            assertEquals(0,plan.operations());
            assertEquals(1,plan.checkpoints());
            store.purge(world,plan,null);
            assertTrue(store.checkpoints(world).isEmpty());
            assertEquals(1,store.checkpoints(other).size());
        }
    }

}

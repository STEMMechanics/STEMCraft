package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;
import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class JournalEntityAuditTest {
    @Test void entityHistoryHasExactIdentityAndDoesNotAffectBlockRollbackOrOutliveRetention() throws Exception {
        try (var connection=DriverManager.getConnection("jdbc:sqlite:memory:")) {
            var store=new JournalStore(JournalPlayerTransferIntentsTest.api(connection));
            store.start();
            UUID world=UUID.randomUUID(), entity=UUID.randomUUID(), player=UUID.randomUUID();
            store.appendEntities(List.of(new JournalEntityAudit.Entry(0,world,10,3,60,-4,entity,"minecraft:cow",
                "entity-death","player_attack","Alex",player,"SURVIVAL")));
            var matches=store.entities(world,"alex","minecraft:cow",1L,null,10);
            assertEquals(1,matches.size());
            var found=matches.getFirst();
            assertEquals(entity,found.entity());
            assertEquals(player,found.player());
            assertTrue(store.entities(UUID.randomUUID(),null,null,null,null,10).isEmpty());
            assertTrue(store.find(new JournalStore.Filter(world,null,null,null,null,3,60,-4),0,10).isEmpty());
            store.prune(100);
            assertTrue(store.entities(world,null,null,null,null,10).isEmpty());
            try (var q=connection.createStatement(); var rows=q.executeQuery("SELECT COUNT(*) FROM world_journal_entities")) {
                assertTrue(rows.next());
                assertEquals(0,rows.getInt(1));
            }
        }
    }

    @Test void deathInventoryIsScopedToExactOperationAndPrunedWithIt() throws Exception {
        try (var connection=DriverManager.getConnection("jdbc:sqlite::memory:")) {
            var store=new JournalStore(JournalPlayerTransferIntentsTest.api(connection));
            store.start();
            UUID world=UUID.randomUUID(), player=UUID.randomUUID();
            var inventory=new JournalEntityAudit.DeathInventory(43,"AQID");
            store.appendEntities(List.of(new JournalEntityAudit.Entry(0,world,10,3,60,-4,player,"minecraft:player",
                JournalPlayerDeath.ACTION,"four stacks","Alex",player,"SURVIVAL",inventory)));
            var row=store.entities(world,"alex","minecraft:player",null,null,10).getFirst();
            assertNull(row.inventory());
            assertTrue(store.entities(UUID.randomUUID(),null,null,null,row.operation(),1).isEmpty());
            assertEquals(inventory,store.entities(world,null,null,null,row.operation(),1).getFirst().inventory());
            store.prune(100);
            try (var q=connection.createStatement(); var result=q.executeQuery("SELECT COUNT(*) FROM world_journal_death_inventory")) {
                assertTrue(result.next());
                assertEquals(0,result.getInt(1));
            }
        }
    }
}

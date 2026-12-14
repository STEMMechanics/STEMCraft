package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;

import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class JournalDeathSettlementTest {
    @Test void receiptRejectsChangedEvidenceAndCannotClearAnotherAccountsLock() throws Exception {
        try (var db=DriverManager.getConnection("jdbc:sqlite::memory:"); var sql=db.createStatement()) {
            var api=JournalPlayerTransferIntentsTest.api(db);
            var store=new JournalStore(api);
            store.start();
            var world=UUID.randomUUID();
            var player=UUID.randomUUID();
            var id=UUID.randomUUID();
            var inventory=new JournalEntityAudit.DeathInventory(43,"AQID");
            store.appendEntities(List.of(new JournalEntityAudit.Entry(0,world,10,1,64,3,player,"minecraft:player",
                JournalPlayerDeath.ACTION,"one stack","Alex",player,"SURVIVAL",inventory)));
            var op=store.entities(world,null,null,null,null,1).getFirst().operation();
            var row=store.entities(world,null,null,null,op,1).getFirst();
            var drop=new JournalRollbackIntents.Drop(UUID.randomUUID(),17,63,2,new byte[]{1,2,3});
            var drops=List.of(drop);
            var plan=new JournalRollbackPlanner.Plan(List.of(),List.of(),Map.of());
            var receipt=new JournalDeathSettlement.Receipt[1];
            var durable=new JournalRollbackIntents(api,world,(c,ignored)->JournalDeathSettlement.complete(c,store,receipt[0]),
                drops,(c,ignored)->{
                    try (var ddl=c.createStatement()) {
                        ddl.execute("CREATE TABLE world_journal_recovery_players(intent TEXT PRIMARY KEY,player TEXT UNIQUE,expected TEXT,replacement TEXT)");
                    }
                    try (var q=c.prepareStatement("INSERT INTO world_journal_recovery_players VALUES(?,?,'',?)")) {
                        q.setString(1,id.toString()); q.setString(2,player.toString()); q.setString(3,inventory.contents());
                        q.executeUpdate();
                    }
                });
            durable.prepare(id,plan);
            assertThrows(IllegalStateException.class,()->JournalDeathSettlement.attest(api,id,row,"","ZmFrZQ==",drops,"Console",null,null));
            receipt[0]=JournalDeathSettlement.attest(api,id,row,"",inventory.contents(),drops,"Console",null,null);
            var lock=store.recovery(world);

            sql.executeUpdate("UPDATE world_journal_recovery_drops SET x=18");
            assertThrows(IllegalStateException.class,()->durable.finish(id,plan));
            assertEquals(lock,store.recovery(world));
            sql.executeUpdate("UPDATE world_journal_recovery_drops SET x=17,item=x'000000'");
            assertThrows(IllegalStateException.class,()->durable.finish(id,plan));
            sql.executeUpdate("UPDATE world_journal_recovery_drops SET item=x'010203'");
            try (var account=db.prepareStatement("UPDATE world_journal_recovery_players SET player=?")) {
                account.setString(1,UUID.randomUUID().toString()); account.executeUpdate();
                assertThrows(IllegalStateException.class,()->durable.finish(id,plan));
                account.setString(1,player.toString()); account.executeUpdate();
            }
            assertEquals(lock,store.recovery(world));
            assertEquals(1,store.entities(world,null,null,null,null,10).size());
            durable.finish(id,plan);
            assertNull(store.recovery(world));
            assertThrows(IllegalStateException.class,()->durable.finish(id,plan));
            assertEquals(2,store.entities(world,null,null,null,null,10).size());
        }
    }
}

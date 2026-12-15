package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;
import java.sql.DriverManager;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Cell;
import static dev.stemcraft.service.world.journal.JournalPlayerTransfer.*;
import static org.junit.jupiter.api.Assertions.*;

final class JournalInventoryTransferStoreTest {
    @Test void typedEndpointsUseActualCoordinatesAndExpireWithAuditOperation() throws Exception {
        try (var c=DriverManager.getConnection("jdbc:sqlite::memory:")) {
            var store=new JournalStore(JournalPlayerTransferIntentsTest.api(c));
            store.start();
            UUID world=UUID.randomUUID(),player=UUID.randomUUID();
            var cell=new Cell(world,12,75,-32);
            var before=new Snapshot("YQ==","Yg==");
            var after=new Snapshot("Yw==","ZA==");
            var transfer=new Transfer(player,cell,"minecraft:chest",Side.CHEST,3,before,after);
            long id=store.appendPlayerTransfer(50L,"Fixture", "SURVIVAL", transfer);
            assertTrue(id>0);
            assertEquals(transfer,store.playerTransfer(world,id));
            assertNull(store.playerTransfer(UUID.randomUUID(),id));
            var rows=store.find(new JournalStore.Filter(world,null,null,null,null,12,75,-32),0,20);
            assertEquals(1,rows.size());
            assertEquals("player-container-transfer",rows.getFirst().action());
            assertFalse(rows.getFirst().change().reversible(),"Generic block rollback must never restore just one endpoint.");
            store.prune(60L);
            assertNull(store.playerTransfer(world,id));
            try (var statement=c.createStatement(); var result=statement.executeQuery("SELECT count(*) FROM world_journal_player_transfers")) {
                assertTrue(result.next());
                assertEquals(0,result.getInt(1));
            }
        }
    }
}

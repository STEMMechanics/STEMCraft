package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;
import java.sql.DriverManager;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalPlayerTransfer.*;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Cell;
import static org.junit.jupiter.api.Assertions.*;

class JournalDoubleChestTransferTest {
    @Test void persistsCanonicalPairWithBothPhysicalCellSnapshotsAndRetainsAuditRows() throws Exception {
        try (var conn=DriverManager.getConnection("jdbc:sqlite::memory:")) {
            var store=new JournalStore(JournalPlayerTransferIntentsTest.api(conn));
            store.start();
            var world=UUID.randomUUID();
            var move=move(world);
            long operation=store.appendPlayerTransfer(50L,"Fixture","SURVIVAL",move);
            assertEquals(move,store.playerTransfer(world,operation));
            var rows=store.find(new JournalStore.Filter(world,null,null,null,null,null,null,null),0,8);
            assertEquals(2,rows.size());
            assertFalse(rows.getFirst().change().reversible());
            assertFalse(rows.getLast().change().reversible());
            assertTrue(move.touches(move.cell()) && move.touches(move.companion().cell()));
            assertFalse(move.touches(new Cell(world,9,9,9)));
            try(var s=conn.createStatement()) { s.execute("DELETE FROM world_journal_changes WHERE x=4"); }
            assertNull(store.playerTransfer(world,operation),"Missing half is never reconstructed as a single chest.");
        }
    }

    @Test void prepareIncludesBothPhysicalRecoveryCellsAndOnePlayer() throws Exception {
        try(var conn=DriverManager.getConnection("jdbc:sqlite::memory:")) {
            var api=JournalPlayerTransferIntentsTest.api(conn);
            var store=new JournalPlayerTransferIntents(api,(c,id,m)->{});
            var move=move(UUID.randomUUID());
            var id=UUID.randomUUID();
            store.prepare(id,move);
            assertEquals(2,count(conn,"world_journal_recovery_cells"));
            assertEquals(1,count(conn,"world_journal_recovery_players"));
            store.finish(id,move);
            assertEquals(0,count(conn,"world_journal_recovery_cells"));
            assertEquals(0,count(conn,"world_journal_recovery_players"));
        }
    }

    @Test void rejectsMalformedOrPartialPairedSnapshots() {
        assertThrows(IllegalArgumentException.class,()->JournalDoubleChest.split("single"));
        assertThrows(IllegalArgumentException.class,()->JournalDoubleChest.split("left::right"));
        assertThrows(IllegalArgumentException.class,()->JournalDoubleChest.split(":right"));
    }

    private static Transfer move(UUID world) {
        return new Transfer(UUID.randomUUID(),new Cell(world,3,200,1),"minecraft:chest[type=left]",
            Side.DOUBLE_PLAYER,15,new Snapshot("YQ==","Yg==:Yw=="),new Snapshot("ZA==","ZQ==:Zg=="),
            new ChestHalf(new Cell(world,4,200,1),"minecraft:chest[type=right]"));
    }

    private static int count(java.sql.Connection conn,String table) throws Exception {
        try (var s=conn.createStatement();var r=s.executeQuery("SELECT count(*) FROM "+table)) {
            assertTrue(r.next()); return r.getInt(1);
        }
    }
}

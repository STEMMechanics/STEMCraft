package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.database.DatabaseTransaction;
import dev.stemcraft.api.service.database.DatabaseService;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalPlayerTransfer.*;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Cell;
import static org.junit.jupiter.api.Assertions.*;

final class JournalPlayerTransferIntentsTest {
    @Test void prepareFencesAccountAcrossWorldsAndSharedWorldAcrossAccounts() throws SQLException {
        try (var db=DriverManager.getConnection("jdbc:sqlite::memory:")) {
            var store=new JournalPlayerTransferIntents(api(db),(c,id,t)->{});
            var a=transfer(UUID.randomUUID(),UUID.randomUUID());
            store.prepare(UUID.randomUUID(),a);
            assertThrows(IllegalStateException.class,()->store.prepare(UUID.randomUUID(),transfer(UUID.randomUUID(),a.cell().world())));
            assertThrows(IllegalStateException.class,()->store.prepare(UUID.randomUUID(),transfer(a.player(),UUID.randomUUID())));
            assertEquals(1,count(db,"world_journal_recovery"));
            assertEquals(1,count(db,"world_journal_recovery_cells"));
            assertEquals(1,count(db,"world_journal_recovery_players"));
        }
    }

    @Test void failedAuditLeavesBothSnapshotsAndSuccessfulAuditClearsTogether() throws SQLException {
        try (var db=DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (var s=db.createStatement()) { s.execute("CREATE TABLE fixture_audit(done INTEGER)"); }
            var api=api(db);
            var move=transfer(UUID.randomUUID(),UUID.randomUUID());
            var id=UUID.randomUUID();
            var fails=new JournalPlayerTransferIntents(api,(c,i,t)->{
                try(var s=c.createStatement()) { s.executeUpdate("INSERT INTO fixture_audit VALUES(1)"); }
                throw new SQLException("fixture interruption");
            });
            fails.prepare(id,move);
            assertThrows(IllegalStateException.class,()->fails.finish(id,move));
            assertEquals(0,count(db,"fixture_audit"));
            assertEquals(1,count(db,"world_journal_recovery"));
            assertEquals(1,count(db,"world_journal_recovery_cells"));
            assertEquals(1,count(db,"world_journal_recovery_players"));
            var works=new JournalPlayerTransferIntents(api,(c,i,t)->{
                try(var s=c.createStatement()) { s.executeUpdate("INSERT INTO fixture_audit VALUES(1)"); }
            });
            assertThrows(IllegalStateException.class,()->works.finish(UUID.randomUUID(),move));
            assertEquals(0,count(db,"fixture_audit"));
            works.finish(id,move);
            assertEquals(1,count(db,"fixture_audit"));
            assertEquals(0,count(db,"world_journal_recovery"));
            assertEquals(0,count(db,"world_journal_recovery_cells"));
            assertEquals(0,count(db,"world_journal_recovery_players"));
        }
    }

    private static Transfer transfer(UUID player,UUID world) {
        return new Transfer(player,new Cell(world,1,64,3),"minecraft:chest",Side.PLAYER,0,
            new Snapshot("cGxheWVyMQ==","Y2hlc3Qx"),new Snapshot("cGxheWVyMg==","Y2hlc3Qy"));
    }

    static STEMCraftAPI api(Connection db) {
        var database=(DatabaseService)Proxy.newProxyInstance(DatabaseService.class.getClassLoader(),new Class<?>[]{DatabaseService.class},
            (obj,method,args)-> {
                db.setAutoCommit(false);
                try {
                    ((DatabaseTransaction)args[0]).execute(db);
                    db.commit();
                    return true;
                } catch (SQLException failure) {
                    db.rollback();
                    return false;
                } finally { db.setAutoCommit(true); }
            });
        return (STEMCraftAPI)Proxy.newProxyInstance(STEMCraftAPI.class.getClassLoader(),new Class<?>[]{STEMCraftAPI.class},
            (obj,method,args)->database);
    }

    private static int count(Connection db,String table) throws SQLException {
        try (var q=db.createStatement();var rows=q.executeQuery("SELECT count(*) FROM "+table)) {
            assertTrue(rows.next()); return rows.getInt(1);
        }
    }
}

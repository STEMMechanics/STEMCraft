package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.database.DatabaseTransaction;
import dev.stemcraft.api.service.database.DatabaseService;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JournalRollbackIntentsTest {
    @Test void durableIntentGuardsItsWorldAndClearsOnlyWithTheAuditEntry() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            var world = UUID.randomUUID();
            var intent = UUID.randomUUID();
            var plan = new Plan(List.of(new Change(new Cell(world,1,64,8),"minecraft:stone","minecraft:air")),
                List.of(25L), Map.of());
            var api = mock(STEMCraftAPI.class);
            var db = mock(DatabaseService.class);
            when(api.database()).thenReturn(db);
            when(db.transaction(any())).thenAnswer(call -> {
                connection.setAutoCommit(false);
                try {
                    call.<DatabaseTransaction>getArgument(0).execute(connection);
                    connection.commit();
                    return true;
                } catch (SQLException e) {
                    connection.rollback();
                    return false;
                } finally { connection.setAutoCommit(true); }
            });
            try (var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE audit_test(n INTEGER NOT NULL)");
            }

            var drops=List.of(new JournalRollbackIntents.Drop(UUID.randomUUID(),1,64,8,new byte[]{1,2}));
            var failed = new JournalRollbackIntents(api,world,(c, recorded) -> {
                try (var statement = c.createStatement()) { statement.execute("INSERT INTO audit_test VALUES(1)"); }
                throw new SQLException("Simulated audit failure");
            },drops);
            var store=new JournalStore(api);
            store.start();
            assertNull(store.recovery(world));
            failed.prepare(intent,plan);
            var evidence=store.recovery(world);
            assertEquals(intent,evidence.id());
            assertEquals(List.of(new JournalStore.RecoveryCell(1,64,8,"minecraft:stone","minecraft:air")),evidence.cells());
            assertEquals(1,evidence.drops());
            assertNull(store.recovery(UUID.randomUUID()));
            assertEquals(1,count(connection,"world_journal_recovery"));
            assertEquals(1,count(connection,"world_journal_recovery_cells"));
            assertEquals(1,count(connection,"world_journal_recovery_drops"));
            assertThrows(IllegalStateException.class,() -> failed.prepare(UUID.randomUUID(),plan));
            assertThrows(IllegalStateException.class,() -> failed.finish(intent,plan));
            assertEquals(0,count(connection,"audit_test"));
            assertEquals(1,count(connection,"world_journal_recovery_cells"));

            assertEquals(1,count(connection,"world_journal_recovery_drops"));
            var completed = new JournalRollbackIntents(api,world,(c, recorded) -> {
                try (var statement = c.createStatement()) { statement.execute("INSERT INTO audit_test VALUES(2)"); }
            },drops);
            completed.finish(intent,plan);
            assertEquals(1,count(connection,"audit_test"));
            assertEquals(0,count(connection,"world_journal_recovery"));
            assertEquals(0,count(connection,"world_journal_recovery_cells"));
            assertEquals(0,count(connection,"world_journal_recovery_drops"));
            assertNull(store.recovery(world));
        }
    }

    private static int count(Connection connection,String table) throws SQLException {
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT count(*) FROM " + table)) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }
}

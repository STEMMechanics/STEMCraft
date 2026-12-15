package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.database.DatabaseTransaction;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Plan;

/** SQLite recovery intent, committed before any Minecraft block is altered. */
final class JournalRollbackIntents implements JournalRollbackExecutor.Journal {
    private final STEMCraftAPI api;
    private final UUID world;
    private final Finish audit;
    private final List<Drop> drops;
    private final boolean recoverablePlain;
    private final Finish extraEvidence;

    record Drop(UUID entity,int sourceX,int sourceY,int sourceZ,byte[] item) {}

    @FunctionalInterface
    interface Finish {
        void record(Connection connection, Plan plan) throws SQLException;
    }

    JournalRollbackIntents(STEMCraftAPI api, UUID world, Finish audit) {
        this(api,world,audit,List.of(),false,null);
    }

    JournalRollbackIntents(STEMCraftAPI api,UUID world,Finish audit,List<Drop> drops) {
        this(api,world,audit,drops,false,null);
    }

    JournalRollbackIntents(STEMCraftAPI api,UUID world,Finish audit,boolean recoverablePlain) {
        this(api,world,audit,List.of(),recoverablePlain,null);
    }

    JournalRollbackIntents(STEMCraftAPI api,UUID world,Finish audit,List<Drop> drops,Finish extraEvidence) {
        this(api,world,audit,drops,false,extraEvidence);
    }

    private JournalRollbackIntents(STEMCraftAPI api,UUID world,Finish audit,List<Drop> drops,boolean recoverablePlain,Finish extraEvidence) {
        this.api = api;
        this.world = world;
        this.audit = audit;
        this.drops=List.copyOf(drops);
        this.recoverablePlain=recoverablePlain;
        this.extraEvidence=extraEvidence;
    }

    @Override public void prepare(UUID intent, Plan plan) {
        transaction(connection -> {
            try (var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE IF NOT EXISTS world_journal_recovery(id TEXT PRIMARY KEY, world TEXT NOT NULL UNIQUE, stamp INTEGER NOT NULL)");
                statement.execute("CREATE TABLE IF NOT EXISTS world_journal_recovery_cells("
                    + "intent TEXT NOT NULL,x INTEGER NOT NULL,y INTEGER NOT NULL,z INTEGER NOT NULL,"
                    + "expected TEXT NOT NULL,replacement TEXT NOT NULL,PRIMARY KEY(intent,x,y,z))");
            }
            if (recoverablePlain && (!drops.isEmpty() || !JournalPlainRecovery.ordinary(plan)))
                throw new SQLException("Non-plain rollback cannot issue a plain recovery witness.");
            if (recoverablePlain) try (var statement=connection.createStatement()) {
                statement.execute("CREATE TABLE IF NOT EXISTS world_journal_recovery_plain("
                    +"intent TEXT PRIMARY KEY,last_operation INTEGER NOT NULL)");
            }
            if (!drops.isEmpty()) {
                try (var statement=connection.createStatement()) {
                    statement.execute("CREATE TABLE IF NOT EXISTS world_journal_recovery_drops("
                        + "intent TEXT NOT NULL,entity TEXT NOT NULL,x INTEGER NOT NULL,y INTEGER NOT NULL,z INTEGER NOT NULL,"
                        + "item BLOB NOT NULL,PRIMARY KEY(intent,entity))");
                }
            }
            // The unique world key prevents a second apply while any earlier attempt is unresolved.
            try (var header = connection.prepareStatement("INSERT INTO world_journal_recovery(id,world,stamp) VALUES(?,?,?)");
                 var cells = connection.prepareStatement(
                     "INSERT INTO world_journal_recovery_cells(intent,x,y,z,expected,replacement) VALUES(?,?,?,?,?,?)")) {
                header.setString(1, intent.toString());
                header.setString(2, world.toString());
                header.setLong(3, System.currentTimeMillis());
                header.executeUpdate();
                for (var change : plan.changes()) {
                    var cell = change.cell();
                    cells.setString(1, intent.toString());
                    cells.setInt(2, cell.x());
                    cells.setInt(3, cell.y());
                    cells.setInt(4, cell.z());
                    cells.setString(5, change.expected());
                    cells.setString(6, change.replacement());
                    cells.addBatch();
                }
                cells.executeBatch();
            }
            if (recoverablePlain) try (var marker=connection.prepareStatement(
                "INSERT INTO world_journal_recovery_plain(intent,last_operation) "
                    +"SELECT ?,COALESCE(MAX(id),0) FROM world_journal_operations WHERE world=?")) {
                marker.setString(1,intent.toString());
                marker.setString(2,world.toString());
                if (marker.executeUpdate()!=1) throw new SQLException("Could not store the plain recovery witness.");
            }
            if (!drops.isEmpty()) try (var row=connection.prepareStatement(
                "INSERT INTO world_journal_recovery_drops(intent,entity,x,y,z,item) VALUES(?,?,?,?,?,?)")) {
                for (var drop:drops) {
                    row.setString(1,intent.toString());
                    row.setString(2,drop.entity().toString());
                    row.setInt(3,drop.sourceX());
                    row.setInt(4,drop.sourceY());
                    row.setInt(5,drop.sourceZ());
                    row.setBytes(6,drop.item());
                    row.addBatch();
                }
                row.executeBatch();
            }
            if (extraEvidence!=null) extraEvidence.record(connection,plan);
        }, "Could not save a rollback recovery record. Check for an unfinished rollback in this world.");
    }

    @Override public void finish(UUID intent, Plan plan) {
        transaction(connection -> {
            audit.record(connection, plan);
            if (recoverablePlain) deletePlainMarker(connection,intent);
            if (!drops.isEmpty()) try (var items=connection.prepareStatement(
                "DELETE FROM world_journal_recovery_drops WHERE intent=?")) {
                items.setString(1,intent.toString());
                if (items.executeUpdate()!=drops.size()) throw new SQLException("Rollback recovery drops are missing.");
            }
            try (var cells = connection.prepareStatement("DELETE FROM world_journal_recovery_cells WHERE intent=?");
                 var header = connection.prepareStatement("DELETE FROM world_journal_recovery WHERE id=? AND world=?")) {
                cells.setString(1, intent.toString());
                if (cells.executeUpdate() != plan.changes().size()) throw new SQLException("Rollback recovery cells are missing.");
                header.setString(1, intent.toString());
                header.setString(2, world.toString());
                if (header.executeUpdate() != 1) throw new SQLException("Rollback recovery intent is missing.");
            }
        }, "Could not finish the rollback recovery record.");
    }

    static void deletePlainMarker(Connection connection,UUID id) throws SQLException {
        try (var marker=connection.prepareStatement("DELETE FROM world_journal_recovery_plain WHERE intent=?")) {
            marker.setString(1,id.toString());
            if (marker.executeUpdate()!=1) throw new SQLException("Plain recovery witness is missing.");
        }
    }

    private void transaction(DatabaseTransaction action, String failure) {
        if (!api.database().transaction(action)) throw new IllegalStateException(failure);
    }
}

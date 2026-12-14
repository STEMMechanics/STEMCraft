package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.database.DatabaseTransaction;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalPlayerTransfer.Transfer;

/** Durably locks both the journal world and account while a live transfer is being reversed. */
final class JournalPlayerTransferIntents implements JournalPlayerTransfer.DurableIntent {
    @FunctionalInterface interface Finished {
        void record(Connection connection,UUID intent,Transfer transfer) throws SQLException;
    }

    private final STEMCraftAPI api;
    private final Finished audit;

    JournalPlayerTransferIntents(STEMCraftAPI api,Finished audit) {
        this.api=api;
        this.audit=audit;
    }

    @Override public void prepare(UUID intent,Transfer transfer) {
        transaction(connection -> {
            try (var statement=connection.createStatement()) {
                statement.execute("CREATE TABLE IF NOT EXISTS world_journal_recovery(id TEXT PRIMARY KEY, world TEXT NOT NULL UNIQUE, stamp INTEGER NOT NULL)");
                statement.execute("CREATE TABLE IF NOT EXISTS world_journal_recovery_cells("
                    +"intent TEXT NOT NULL,x INTEGER NOT NULL,y INTEGER NOT NULL,z INTEGER NOT NULL,"
                    +"expected TEXT NOT NULL,replacement TEXT NOT NULL,PRIMARY KEY(intent,x,y,z))");
                statement.execute("CREATE TABLE IF NOT EXISTS world_journal_recovery_players("
                    +"intent TEXT PRIMARY KEY,player TEXT NOT NULL UNIQUE,expected TEXT NOT NULL,replacement TEXT NOT NULL)");
            }
            var c=transfer.cell();
            try (var world=connection.prepareStatement("INSERT INTO world_journal_recovery(id,world,stamp) VALUES(?,?,?)");
                 var chest=connection.prepareStatement("INSERT INTO world_journal_recovery_cells(intent,x,y,z,expected,replacement) VALUES(?,?,?,?,?,?)");
                 var player=connection.prepareStatement("INSERT INTO world_journal_recovery_players(intent,player,expected,replacement) VALUES(?,?,?,?)")) {
                world.setString(1,intent.toString());
                world.setString(2,c.world().toString());
                world.setLong(3,System.currentTimeMillis());
                world.executeUpdate();
                for (var half:transfer.physicalChests()) {
                    var position=half.cell();
                    chest.setString(1,intent.toString());
                    chest.setInt(2,position.x());
                    chest.setInt(3,position.y());
                    chest.setInt(4,position.z());
                    chest.setString(5,blockState(half.blockData(),half.after()));
                    chest.setString(6,blockState(half.blockData(),half.before()));
                    chest.executeUpdate();
                }
                player.setString(1,intent.toString());
                player.setString(2,transfer.player().toString());
                player.setString(3,transfer.after().playerStorage());
                player.setString(4,transfer.before().playerStorage());
                player.executeUpdate();
            }
        }, "Could not prepare both recovery endpoints. Check for an unfinished rollback involving this world or player.");
    }

    @Override public void finish(UUID intent,Transfer transfer) {
        transaction(connection -> {
            // Audit rows and releasing the locks must succeed together, never individually.
            audit.record(connection,intent,transfer);
            try (var player=connection.prepareStatement("DELETE FROM world_journal_recovery_players WHERE intent=? AND player=?");
                 var chest=connection.prepareStatement("DELETE FROM world_journal_recovery_cells WHERE intent=? AND x=? AND y=? AND z=?");
                 var world=connection.prepareStatement("DELETE FROM world_journal_recovery WHERE id=? AND world=?")) {
                player.setString(1,intent.toString()); player.setString(2,transfer.player().toString());
                if (player.executeUpdate()!=1) throw new SQLException("Missing player recovery endpoint.");
                for (var half:transfer.physicalChests()) {
                    chest.setString(1,intent.toString());
                    chest.setInt(2,half.cell().x());
                    chest.setInt(3,half.cell().y());
                    chest.setInt(4,half.cell().z());
                    if (chest.executeUpdate()!=1) throw new SQLException("Missing physical chest recovery endpoint.");
                }
                world.setString(1,intent.toString()); world.setString(2,transfer.cell().world().toString());
                if (world.executeUpdate()!=1) throw new SQLException("Missing world recovery fence.");
            }
        },"Could not finish the two-endpoint recovery record.");
    }

    /** Snapshots are already validated Base64; retain the physical cell's standard journal encoding. */
    private static String blockState(String block,String contents) { return block+'\n'+contents; }

    private void transaction(DatabaseTransaction action,String error) {
        if (!api.database().transaction(action)) throw new IllegalStateException(error);
    }
}

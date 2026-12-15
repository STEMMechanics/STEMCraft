package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Mob;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/** Reconciles the audit of a mob restore or removal after its world outcome was confirmed and saved.
 * An intent without a receipt is never replayed, inferred, or unlocked here.
 */
final class JournalMobSettlement {
    enum State { SAVED, CANCELLED, REMOVED }
    record Receipt(UUID intent,UUID world,UUID original,UUID result,State state,long timestamp,
                   int x,int y,int z,String kind,long operation,String actor,UUID player,String mode) {}

    private JournalMobSettlement() {}

    static void prepareRemoval(Connection c,JournalStore store,Receipt receipt,String proof) throws SQLException {
        try (var ddl=c.createStatement()) {
            ddl.execute("CREATE TABLE IF NOT EXISTS world_journal_recovery_mob("
                +"intent TEXT PRIMARY KEY,original TEXT NOT NULL,replacement TEXT NOT NULL,snapshot TEXT NOT NULL,"
                +"location TEXT NOT NULL,orbs TEXT NOT NULL)");
        }
        try (var q=c.prepareStatement("INSERT INTO world_journal_recovery_mob VALUES(?,?,?,?,?,?)")) {
            q.setString(1,receipt.intent().toString()); q.setString(2,receipt.original().toString());
            // Identical original and result distinguishes a removal intent even without a result receipt.
            q.setString(3,receipt.original().toString()); q.setString(4,proof);
            q.setString(5,receipt.x()+","+receipt.y()+","+receipt.z()); q.setString(6,"[]");
            if (q.executeUpdate()!=1) throw new SQLException("Could not record exact mob removal intent.");
        }
        store.appendEntities(c,List.of(audit(receipt,receipt.timestamp(),"entity-remove-intent",
            proof,receipt.actor(),receipt.player(),receipt.mode())));
    }

    static boolean verifiedRemoval(World world,Receipt receipt) {
        if (receipt.state()!=State.REMOVED || !world.getUID().equals(receipt.world())
            || !receipt.original().equals(receipt.result())) return false;
        int x=receipt.x() >> 4, z=receipt.z() >> 4;
        return world.isChunkLoaded(x,z) && world.getChunkAt(x,z).isEntitiesLoaded()
            && Bukkit.getEntity(receipt.original())==null;
    }

    static void attest(STEMCraftAPI api,Receipt receipt) {
        if (!api.database().transaction(c -> {
            try (var ddl=c.createStatement()) {
                ddl.execute("CREATE TABLE IF NOT EXISTS world_journal_recovery_mob_receipt("
                    +"intent TEXT PRIMARY KEY, state TEXT NOT NULL, stamp INTEGER NOT NULL,"
                    +"x INTEGER NOT NULL,y INTEGER NOT NULL,z INTEGER NOT NULL,kind TEXT NOT NULL,"
                    +"operation INTEGER NOT NULL,actor TEXT,actor_uuid TEXT,mode TEXT)");
            }
            try (var write=c.prepareStatement("INSERT INTO world_journal_recovery_mob_receipt "
                +"SELECT r.id,?,?,?,?,?,?,?,?,?,? FROM world_journal_recovery r "
                +"JOIN world_journal_recovery_mob m ON m.intent=r.id WHERE r.id=? AND r.world=? AND m.original=? AND m.replacement=?")) {
                write.setString(1,receipt.state().name()); write.setLong(2,receipt.timestamp());
                write.setInt(3,receipt.x()); write.setInt(4,receipt.y()); write.setInt(5,receipt.z());
                write.setString(6,receipt.kind()); write.setLong(7,receipt.operation());
                write.setString(8,receipt.actor()); write.setString(9,receipt.player()==null?null:receipt.player().toString());
                write.setString(10,receipt.mode()); write.setString(11,receipt.intent().toString());
                write.setString(12,receipt.world().toString()); write.setString(13,receipt.original().toString());
                write.setString(14,receipt.result().toString());
                if (write.executeUpdate()!=1) throw new SQLException("The mob recovery intent no longer matches.");
            }
        })) throw new IllegalStateException("Could not save a mob recovery receipt. The lock stays in place.");
    }

    static Receipt preview(STEMCraftAPI api,World world) {
        var slot=new Receipt[1];
        if (!api.database().transaction(c -> slot[0]=read(c,world.getUID())))
            throw new IllegalStateException("Could not read the mob recovery receipt.");
        var receipt=slot[0];
        if (receipt==null) throw new IllegalArgumentException("This mob rollback has no confirmed result. Recovery stays locked.");
        if (receipt.state()==State.SAVED) {
            if (!(Bukkit.getEntity(receipt.result()) instanceof Mob mob) || !mob.isValid() || mob.isDead()
                || !world.equals(mob.getWorld()) || !mob.getType().getKey().toString().equals(receipt.kind()))
                throw new IllegalArgumentException("The saved mob is not live and loaded in this world. Recovery stays locked.");
        } else if (receipt.state()==State.REMOVED) {
            if (!verifiedRemoval(world,receipt))
                throw new IllegalArgumentException("Load the original entity chunk and verify the mob is absent. Recovery stays locked.");
        } else if (Bukkit.getEntity(receipt.result())!=null) {
            throw new IllegalArgumentException("The cancelled mob appears to exist. Recovery stays locked.");
        }
        return receipt;
    }

    static void reconcile(STEMCraftAPI api,JournalStore store,World world,Receipt receipt,
                          String admin,UUID user,String mode) {
        if (!Bukkit.isPrimaryThread() || Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording()
            || !receipt.equals(preview(api,world)))
            throw new IllegalArgumentException("The mob recovery state changed or the world is still recording.");
        if (!api.database().transaction(c -> {
            if (!receipt.equals(read(c,world.getUID()))) throw new SQLException("Stale mob recovery receipt.");
            recordResult(c,store,receipt);
            store.appendEntities(c,List.of(audit(receipt,System.currentTimeMillis(),
                receipt.state()==State.REMOVED ? "entity-remove-reconciled" : "entity-revive-reconciled",
                "receipt "+receipt.intent()+": "+receipt.state().name(),admin,user,mode)));
            if (JournalStore.hasTable(c,"world_journal_recovery_drops"))
                try (var drops=c.prepareStatement("DELETE FROM world_journal_recovery_drops WHERE intent=?")) {
                    drops.setString(1,receipt.intent().toString());
                    drops.executeUpdate();
                }
            try (var header=c.prepareStatement("DELETE FROM world_journal_recovery WHERE id=? AND world=?")) {
                header.setString(1,receipt.intent().toString()); header.setString(2,receipt.world().toString());
                if (header.executeUpdate()!=1) throw new SQLException("The world recovery lock disappeared.");
            }
        })) throw new IllegalStateException("Could not reconcile the mob result. Recovery stays locked.");
    }

    static void recordResult(Connection c,JournalStore store,Receipt receipt) throws SQLException {
        store.appendEntities(c,List.of(audit(receipt,receipt.timestamp(),
            switch(receipt.state()) {
                case SAVED -> "entity-revive-complete";
                case CANCELLED -> "entity-revive-cancelled";
                case REMOVED -> "entity-remove-complete";
            },
            (receipt.state()==State.REMOVED ? "spawn #" : "death #")+receipt.operation()+", original mob "+receipt.original(),
            receipt.actor(),receipt.player(),receipt.mode())));
        for (String table:List.of("world_journal_recovery_mob_receipt","world_journal_recovery_mob")) {
            try (var delete=c.prepareStatement("DELETE FROM "+table+" WHERE intent=?")) {
                delete.setString(1,receipt.intent().toString());
                if (delete.executeUpdate()!=1) throw new SQLException("Missing mob settlement row.");
            }
        }
    }

    private static JournalEntityAudit.Entry audit(Receipt r,long time,String action,String cause,String actor,UUID user,String mode) {
        return new JournalEntityAudit.Entry(0,r.world(),time,r.x(),r.y(),r.z(),
            r.state()==State.SAVED?r.result():r.original(),r.kind(),action,cause,actor,user,mode);
    }

    private static Receipt read(Connection c,UUID world) throws SQLException {
        if (!JournalStore.hasTable(c,"world_journal_recovery_mob_receipt")) return null;
        try (var q=c.prepareStatement("SELECT s.intent,m.original,m.replacement,s.state,s.stamp,s.x,s.y,s.z,"
            +"s.kind,s.operation,s.actor,s.actor_uuid,s.mode FROM world_journal_recovery_mob_receipt s "
            +"JOIN world_journal_recovery_mob m ON m.intent=s.intent JOIN world_journal_recovery r ON r.id=s.intent WHERE r.world=?")) {
            q.setString(1,world.toString());
            try (var row=q.executeQuery()) {
                if (!row.next()) return null;
                String player=row.getString(12);
                return new Receipt(UUID.fromString(row.getString(1)),world,UUID.fromString(row.getString(2)),
                    UUID.fromString(row.getString(3)),State.valueOf(row.getString(4)),row.getLong(5),
                    row.getInt(6),row.getInt(7),row.getInt(8),row.getString(9),row.getLong(10),row.getString(11),
                    player==null?null:UUID.fromString(player),row.getString(13));
            }
        }
    }
}

package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.Bukkit;
import org.bukkit.World;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Cell;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Plan;

/** Completes the audit of a block-and-drop operation with a saved, exact final result. Never reclaims items twice. */
final class JournalDropSettlement implements JournalRollbackExecutor.Journal {
    private static final String TABLE="world_journal_recovery_verified_drops";
    private static final String ACTION="journal-survival-break-rollback";
    record Receipt(UUID intent,UUID world,long time,String actor,UUID player,String mode) {}
    record Candidate(Receipt receipt,JournalStore.Recovery recovery,List<UUID> originalDrops) {}

    private final STEMCraftAPI api;
    private final JournalStore store;
    private final World world;
    private final String actor;
    private final UUID player;
    private final String mode;
    private final List<JournalRollbackIntents.Drop> drops;

    JournalDropSettlement(STEMCraftAPI api,JournalStore store,World world,String actor,UUID player,String mode,
                          List<JournalRollbackIntents.Drop> drops) {
        this.api=api; this.store=store; this.world=world; this.actor=actor; this.player=player; this.mode=mode;
        this.drops=List.copyOf(drops);
        if (this.drops.isEmpty()) throw new IllegalArgumentException("Drop settlement requires exact entity evidence.");
    }

    @Override public void prepare(UUID id,Plan plan) {
        new JournalRollbackIntents(api,world.getUID(),(c,ignored)->{},drops).prepare(id,plan);
    }

    @Override public void finish(UUID id,Plan plan) {
        world.save(true);
        var access=new JournalPlacementRollback(world);
        if (plan.changes().stream().anyMatch(change->!change.replacement().equals(access.read(change.cell())))
            || drops.stream().anyMatch(drop->Bukkit.getEntity(drop.entity())!=null))
            throw new IllegalStateException("Saved blocks or reclaimed items changed. Recovery stays locked.");
        var receipt=new Receipt(id,world.getUID(),System.currentTimeMillis(),actor,player,mode);
        if (!api.database().transaction(c -> {
            try (var ddl=c.createStatement()) {
                ddl.execute("CREATE TABLE IF NOT EXISTS "+TABLE+"(intent TEXT PRIMARY KEY,stamp INTEGER NOT NULL,"
                    +"actor TEXT,actor_uuid TEXT,mode TEXT)");
            }
            try (var q=c.prepareStatement("INSERT INTO "+TABLE+" SELECT id,?,?,?,? FROM world_journal_recovery WHERE id=? AND world=?")) {
                q.setLong(1,receipt.time()); q.setString(2,actor); q.setString(3,player==null?null:player.toString());
                q.setString(4,mode); q.setString(5,id.toString()); q.setString(6,world.getUID().toString());
                if (q.executeUpdate()!=1) throw new SQLException("Could not verify the original drop recovery intent.");
            }
        })) throw new IllegalStateException("Could not record the saved drop result. Recovery stays locked.");
        new JournalRollbackIntents(api,world.getUID(),(c,committed)-> {
            store.append(c,world.getUID(),receipt.time(),actor,player,mode,ACTION,committed.changes().stream().map(change ->
                new JournalStore.Change(change.cell().x(),change.cell().y(),change.cell().z(),
                    change.expected(),change.replacement(),null,null,false)).toList());
            deleteReceipt(c,id);
        },drops).finish(id,plan);
    }

    static Candidate preview(STEMCraftAPI api,JournalStore store,World world) {
        var recovery=store.recovery(world.getUID());
        if (recovery==null || recovery.player()!=null || recovery.drops()<1
            || recovery.drops()>JournalPlainRecovery.MAX_BUILD_CHANGES || recovery.cells().size()!=recovery.drops())
            throw new IllegalArgumentException("No supported saved item rollback. Recovery stays locked.");
        var value=new Receipt[1];
        var items=new ArrayList<UUID>();
        if (!api.database().transaction(c -> {
            value[0]=read(c,world.getUID());
            if (value[0]!=null) try (var q=c.prepareStatement("SELECT entity FROM world_journal_recovery_drops WHERE intent=? ORDER BY entity")) {
                q.setString(1,value[0].intent().toString());
                try(var rows=q.executeQuery()) { while(rows.next()) items.add(UUID.fromString(rows.getString(1))); }
            }
        })) throw new IllegalStateException("Could not read the saved item recovery evidence.");
        var receipt=value[0];
        if (receipt==null || !receipt.intent().equals(recovery.id()) || items.size()!=recovery.drops())
            throw new IllegalArgumentException("This item rollback has no confirmed saved outcome. Recovery stays locked.");
        var access=new JournalPlacementRollback(world);
        if (recovery.cells().stream().anyMatch(row -> !row.replacement().equals(access.read(new Cell(world.getUID(),row.x(),row.y(),row.z()))))
            || items.stream().anyMatch(item->Bukkit.getEntity(item)!=null))
            throw new IllegalArgumentException("The restored block or reclaimed item no longer matches the saved outcome.");
        return new Candidate(receipt,recovery,List.copyOf(items));
    }

    static void reconcile(STEMCraftAPI api,JournalStore store,World world,Candidate expected,String admin,UUID user,String mode) {
        if (!Bukkit.isPrimaryThread() || Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording()
            || !expected.equals(preview(api,store,world))) throw new IllegalArgumentException("The item recovery preview became stale.");
        var r=expected.receipt();
        if (!api.database().transaction(c -> {
            if (!Objects.equals(r,read(c,world.getUID()))) throw new SQLException("The saved item receipt changed.");
            store.append(c,r.world(),r.time(),r.actor(),r.player(),r.mode(),ACTION,expected.recovery().cells().stream().map(cell ->
                new JournalStore.Change(cell.x(),cell.y(),cell.z(),cell.expected(),cell.replacement(),null,null,false)).toList());
            store.append(c,r.world(),System.currentTimeMillis(),admin,user,mode,"journal-drop-reconciled",List.of());
            deleteReceipt(c,r.intent());
            try (var items=c.prepareStatement("DELETE FROM world_journal_recovery_drops WHERE intent=?");
                 var cells=c.prepareStatement("DELETE FROM world_journal_recovery_cells WHERE intent=?");
                 var header=c.prepareStatement("DELETE FROM world_journal_recovery WHERE id=? AND world=?")) {
                items.setString(1,r.intent().toString()); cells.setString(1,r.intent().toString());
                header.setString(1,r.intent().toString()); header.setString(2,r.world().toString());
                if (items.executeUpdate()!=expected.originalDrops().size() || cells.executeUpdate()!=expected.recovery().cells().size() || header.executeUpdate()!=1)
                    throw new SQLException("The item recovery record changed.");
            }
        })) throw new IllegalStateException("Could not record the recovered item outcome. Lock stays.");
    }

    private static void deleteReceipt(Connection c,UUID id) throws SQLException {
        try (var q=c.prepareStatement("DELETE FROM "+TABLE+" WHERE intent=?")) {
            q.setString(1,id.toString());
            if (q.executeUpdate()!=1) throw new SQLException("Missing saved item receipt.");
        }
    }

    private static Receipt read(Connection c,UUID world) throws SQLException {
        if (!JournalStore.hasTable(c,TABLE)) return null;
        try (var q=c.prepareStatement("SELECT s.intent,s.stamp,s.actor,s.actor_uuid,s.mode FROM "+TABLE
            +" s JOIN world_journal_recovery r ON r.id=s.intent WHERE r.world=?")) {
            q.setString(1,world.toString());
            try(var row=q.executeQuery()) {
                if (!row.next()) return null;
                return new Receipt(UUID.fromString(row.getString(1)),world,row.getLong(2),row.getString(3),
                    row.getString(4)==null?null:UUID.fromString(row.getString(4)),row.getString(5));
            }
        }
    }
}

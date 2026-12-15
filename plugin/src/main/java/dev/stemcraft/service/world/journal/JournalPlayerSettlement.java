package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalPlayerTransfer.Transfer;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Cell;

/** Settles a confirmed container transfer's audit without writing either inventory again. */
final class JournalPlayerSettlement implements JournalPlayerTransfer.DurableIntent {
    private static final String TABLE="world_journal_recovery_player_receipt";
    record Receipt(UUID intent,UUID world,long time,UUID subject,String storage,String actor,UUID admin,String mode) {}
    record Candidate(Receipt receipt,JournalStore.Recovery recovery) {}

    private final STEMCraftAPI api;
    private final JournalStore store;
    private final World world;
    private final Player player;
    private final String actor;
    private final UUID admin;
    private final String mode;
    private final JournalPlayerTransferIntents delegate;
    private Receipt settled;

    JournalPlayerSettlement(STEMCraftAPI api,JournalStore store,World world,Player player,String actor,UUID admin,String mode,
                            JournalPlayerTransferIntents.Finished completion) {
        this.api=api; this.store=store; this.world=world; this.player=player; this.actor=actor; this.admin=admin; this.mode=mode;
        delegate=new JournalPlayerTransferIntents(api,(c,id,transfer)-> {
            completion.record(c,id,transfer);
            if (settled!=null) deleteReceipt(c,id);
        });
    }

    @Override public void prepare(UUID id,Transfer move) { delegate.prepare(id,move); }

    @Override public void finish(UUID id,Transfer move) {
        var recovery=store.recovery(world.getUID());
        if (recovery==null || !recovery.id().equals(id) || !player.getUniqueId().equals(recovery.player()))
            throw new IllegalStateException("The combined inventory recovery record is missing.");
        var result=new Receipt(id,world.getUID(),System.currentTimeMillis(),player.getUniqueId(),
            move.before().playerStorage(),actor,admin,mode);
        verifyWorld(world,new Candidate(result,recovery),player);
        player.saveData();
        world.save(true);
        verifyWorld(world,new Candidate(result,recovery),player);
        if (!api.database().transaction(c->{
            try (var ddl=c.createStatement()) {
                ddl.execute("CREATE TABLE IF NOT EXISTS "+TABLE+"(intent TEXT PRIMARY KEY,stamp INTEGER NOT NULL,"
                    +"actor TEXT,actor_uuid TEXT,mode TEXT)");
            }
            try (var q=c.prepareStatement("INSERT INTO "+TABLE+" SELECT r.id,?,?,?,? FROM world_journal_recovery r "
                +"JOIN world_journal_recovery_players p ON p.intent=r.id WHERE r.id=? AND r.world=? AND p.player=? AND p.replacement=?")) {
                q.setLong(1,result.time()); q.setString(2,actor); q.setString(3,admin==null?null:admin.toString()); q.setString(4,mode);
                q.setString(5,id.toString()); q.setString(6,world.getUID().toString());
                q.setString(7,result.subject().toString()); q.setString(8,result.storage());
                if (q.executeUpdate()!=1) throw new SQLException("The exact inventory intent is absent.");
            }
        })) throw new IllegalStateException("Could not store the saved inventory receipt. Recovery stays locked.");
        settled=result;
        delegate.finish(id,move);
    }

    static Candidate preview(STEMCraftAPI api,JournalStore store,World world) {
        var recovery=store.recovery(world.getUID());
        if (recovery==null || recovery.player()==null || recovery.drops()!=0 || (recovery.cells().isEmpty() || recovery.cells().size()>2))
            throw new IllegalArgumentException("No supported player and container recovery.");
        var proof=new Receipt[1];
        if (!api.database().transaction(c->proof[0]=read(c,world.getUID())))
            throw new IllegalStateException("Could not read the inventory receipt. Recovery stays locked.");
        if (proof[0]==null || !recovery.id().equals(proof[0].intent()) || !recovery.player().equals(proof[0].subject()))
            throw new IllegalArgumentException("This inventory rollback has no confirmed saved outcome. Recovery stays locked.");
        var candidate=new Candidate(proof[0],recovery);
        verifyWorld(world,candidate,Bukkit.getPlayer(recovery.player()));
        return candidate;
    }

    private static void verifyWorld(World world,Candidate candidate,Player player) {
        if (player==null || player.getWorld()!=world || !candidate.receipt().subject().equals(player.getUniqueId())
            || !JournalPlayerTransfer.storageEquals(player,candidate.receipt().storage()))
            throw new IllegalArgumentException("The player must be online in this world with the exact saved inventory and all menus closed.");
        var rows=candidate.recovery().cells();
        var access=new JournalPlacementRollback(world);
        for (var row:rows) {
            if (!world.isChunkLoaded(row.x()>>4,row.z()>>4) || row.y()<world.getMinHeight() || row.y()>=world.getMaxHeight())
                throw new IllegalArgumentException("The original container is not loaded.");
            var live=access.read(cell(world,row));
            if (rows.size()==1 && live!=null
                && world.getBlockAt(row.x(),row.y(),row.z()).getState() instanceof org.bukkit.block.Barrel barrel)
                live=JournalInventoryState.encode(JournalPlayerTransfer.closedData(barrel),JournalInventoryState.decode(live).items());
            if (!row.replacement().equals(live))
                throw new IllegalArgumentException("The container inventory differs from its saved result.");
        }
        var first=rows.getFirst();
        if (rows.size()==1) {
            if (!(world.getBlockAt(first.x(),first.y(),first.z()).getState() instanceof org.bukkit.block.Container chest)
                || !JournalPlayerTransfer.ordinaryStorage(chest) || !chest.getInventory().getViewers().isEmpty())
                throw new IllegalArgumentException("The storage block changed or somebody has it open.");
        } else if (rows.size()==2) {
            var second=rows.getLast();
            var pair=pair(world,first,second);
            if (pair==null) pair=pair(world,second,first); // Recovery rows are stored in coordinate order.
            if (pair==null || !pair.viewersAre(java.util.Set.of()))
                throw new IllegalArgumentException("The double chest changed or somebody has it open.");
        } else throw new IllegalArgumentException("Unsupported number of physical storage positions.");
    }

    private static Cell cell(World world,JournalStore.RecoveryCell row) {
        return new Cell(world.getUID(),row.x(),row.y(),row.z());
    }

    private static JournalDoubleChest.Pair pair(World world,JournalStore.RecoveryCell a,JournalStore.RecoveryCell b) {
        return JournalDoubleChest.find(world,cell(world,a),JournalInventoryState.decode(a.replacement()).block(),
            new JournalPlayerTransfer.ChestHalf(cell(world,b),JournalInventoryState.decode(b.replacement()).block()));
    }

    static void reconcile(STEMCraftAPI api,JournalStore store,World world,Candidate expected,String actor,UUID admin,String mode) {
        if (!Bukkit.isPrimaryThread() || Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording()
            || !expected.equals(preview(api,store,world)))
            throw new IllegalArgumentException("The inventory recovery preview became stale.");
        var r=expected.receipt();
        var changes=expected.recovery().cells().stream().map(row -> {
            var before=JournalInventoryState.decode(row.expected());
            var after=JournalInventoryState.decode(row.replacement());
            return new JournalStore.Change(row.x(),row.y(),row.z(),before.block(),after.block(),before.items(),after.items(),false);
        }).toList();
        if (!api.database().transaction(c->{
            if (!r.equals(read(c,world.getUID()))) throw new SQLException("The inventory receipt changed.");
            store.append(c,r.world(),r.time(),r.actor(),r.admin(),r.mode(),"player-container-rollback",changes);
            store.append(c,r.world(),System.currentTimeMillis(),actor,admin,mode,"journal-player-reconciled",List.of());
            deleteReceipt(c,r.intent());
            try (var p=c.prepareStatement("DELETE FROM world_journal_recovery_players WHERE intent=? AND player=?");
                 var chest=c.prepareStatement("DELETE FROM world_journal_recovery_cells WHERE intent=?");
                 var header=c.prepareStatement("DELETE FROM world_journal_recovery WHERE id=? AND world=?")) {
                p.setString(1,r.intent().toString()); p.setString(2,r.subject().toString());
                chest.setString(1,r.intent().toString());
                header.setString(1,r.intent().toString()); header.setString(2,r.world().toString());
                if (p.executeUpdate()!=1 || chest.executeUpdate()!=changes.size() || header.executeUpdate()!=1)
                    throw new SQLException("The original recovery endpoints changed.");
            }
        })) throw new IllegalStateException("Could not record the saved inventory outcome. Recovery stays locked.");
    }

    private static void deleteReceipt(Connection c,UUID id) throws SQLException {
        try (var q=c.prepareStatement("DELETE FROM "+TABLE+" WHERE intent=?")) {
            q.setString(1,id.toString());
            if (q.executeUpdate()!=1) throw new SQLException("Missing saved inventory receipt.");
        }
    }

    private static Receipt read(Connection c,UUID world) throws SQLException {
        if (!JournalStore.hasTable(c,TABLE)) return null;
        try (var q=c.prepareStatement("SELECT s.intent,s.stamp,p.player,p.replacement,s.actor,s.actor_uuid,s.mode "
            +"FROM "+TABLE+" s JOIN world_journal_recovery r ON r.id=s.intent "
            +"JOIN world_journal_recovery_players p ON p.intent=s.intent WHERE r.world=?")) {
            q.setString(1,world.toString());
            try (var row=q.executeQuery()) {
                if (!row.next()) return null;
                return new Receipt(UUID.fromString(row.getString(1)),world,row.getLong(2),UUID.fromString(row.getString(3)),
                    row.getString(4),row.getString(5),row.getString(6)==null?null:UUID.fromString(row.getString(6)),row.getString(7));
            }
        }
    }
}

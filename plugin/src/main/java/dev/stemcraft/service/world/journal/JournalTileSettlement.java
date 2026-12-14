package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.integration.worldedit.WorldEditTileSnapshot;
import org.bukkit.Bukkit;
import org.bukkit.World;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Cell;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Change;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Plan;

/** Reconciles a saved supported block entity or bounded nonplain block rollback without applying its data twice. */
final class JournalTileSettlement implements JournalRollbackExecutor.Journal {
    private static final String TABLE="world_journal_recovery_verified_tiles";
    private static final String ACTION=JournalPlacementRollback.APPLIED_ACTION;
    record Receipt(UUID intent,UUID world,long time,String actor,UUID player,String mode) {}
    enum Kind { TILE, CONTAINER, DOOR, BED, CHEST_SHELL, FALLING }
    record Candidate(Receipt receipt,JournalStore.Recovery recovery,Kind kind) {
        boolean inventory() { return kind==Kind.CONTAINER; }
        boolean door() { return kind==Kind.DOOR; }
        boolean bed() { return kind==Kind.BED; }
        boolean chestShell() { return kind==Kind.CHEST_SHELL; }
        boolean falling() { return kind==Kind.FALLING; }
    }

    private final STEMCraftAPI api;
    private final JournalStore store;
    private final World world;
    private final String actor;
    private final UUID player;
    private final String mode;

    JournalTileSettlement(STEMCraftAPI api,JournalStore store,World world,String actor,UUID player,String mode) {
        this.api=api; this.store=store; this.world=world; this.actor=actor; this.player=player; this.mode=mode;
    }

    @Override public void prepare(UUID id,Plan plan) {
        if (!supported(plan)) throw new IllegalArgumentException("This block result is not supported.");
        new JournalRollbackIntents(api,world.getUID(),(c,ignored)->{}).prepare(id,plan);
    }

    @Override public void finish(UUID id,Plan plan) {
        world.save(true);
        if (!matchesSaved(world,kind(plan.changes()),plan.changes()))
            throw new IllegalStateException("The saved block states changed. Recovery stays locked.");
        var receipt=new Receipt(id,world.getUID(),System.currentTimeMillis(),actor,player,mode);
        if (!api.database().transaction(c -> {
            try (var ddl=c.createStatement()) {
                ddl.execute("CREATE TABLE IF NOT EXISTS "+TABLE+"(intent TEXT PRIMARY KEY,stamp INTEGER NOT NULL,"
                    +"actor TEXT,actor_uuid TEXT,mode TEXT)");
            }
            try (var q=c.prepareStatement("INSERT INTO "+TABLE+" SELECT id,?,?,?,? FROM world_journal_recovery WHERE id=? AND world=?")) {
                q.setLong(1,receipt.time()); q.setString(2,actor); q.setString(3,player==null?null:player.toString());
                q.setString(4,mode); q.setString(5,id.toString()); q.setString(6,world.getUID().toString());
                if (q.executeUpdate()!=1) throw new SQLException("Could not verify the original tile recovery intent.");
            }
        })) throw new IllegalStateException("Could not record the saved tile result. Recovery stays locked.");
        new JournalRollbackIntents(api,world.getUID(),(c,committed)-> {
            store.append(c,world.getUID(),receipt.time(),actor,player,mode,ACTION,committed.changes().stream().map(change ->
                change(change.cell().x(),change.cell().y(),change.cell().z(),change.expected(),change.replacement())).toList());
            deleteReceipt(c,id);
        }).finish(id,plan);
    }

    static boolean supported(Plan plan) {
        return kind(plan.changes())!=null;
    }

    private static Kind kind(List<Change> changes) {
        if (changes.isEmpty() || changes.size()>JournalRollbackExecutor.MAX_CHANGES) return null;
        if (changes.stream().allMatch(change -> supported(change.expected(),change.replacement()))) return Kind.TILE;
        if (pairedContainers(changes)) return Kind.CONTAINER;
        if (pairedDoors(changes)) return Kind.DOOR;
        if (restoredBed(changes)) return Kind.BED;
        if (changes.size()==1 && JournalEmptyChest.restoration(changes.getFirst())) return Kind.CHEST_SHELL;
        if (fallingPair(changes)) return Kind.FALLING;
        return null;
    }

    private static boolean fallingPair(List<Change> changes) {
        if (changes.size()!=2 || changes.stream().anyMatch(c -> !JournalFallingBlocks.transition(c.expected(),c.replacement())))
            return false;
        return JournalFallingBlocks.order(changes).isPresent();
    }

    private static boolean pairedDoors(List<Change> changes) {
        if (changes.size()!=2 || changes.getFirst().cell().equals(changes.getLast().cell())) return false;
        boolean restoring=door(changes.getFirst().replacement());
        return changes.stream().allMatch(c -> restoring
            ? JournalWaterRollback.air(c.expected()) && door(c.replacement())
            : door(c.expected()) && JournalWaterRollback.air(c.replacement()))
            && JournalBlockPair.complete(changes);
    }

    private static boolean door(String data) {
        var shape=JournalBlockPair.shape(data);
        return shape!=null && shape.hinge()!=null && !JournalInventoryState.hasInventory(data);
    }

    // Restrict receipts to ordinary coloured beds. Never infer a mate or accept an occupied half.
    private static boolean restoredBed(List<Change> changes) {
        if (changes.size()!=2 || changes.getFirst().cell().equals(changes.getLast().cell())) return false;
        for (var change:changes) {
            var data=change.replacement();
            var shape=JournalBlockPair.shape(data);
            if (!JournalWaterRollback.air(change.expected()) || shape==null || shape.hinge()!=null
                || !data.equals(shape.material()+"[facing="+shape.facing().name().toLowerCase(java.util.Locale.ROOT)
                    +",occupied=false,part="+shape.part()+"]")
                || java.util.Arrays.stream(org.bukkit.DyeColor.values()).noneMatch(colour ->
                    shape.material().equals("minecraft:"+colour.name().toLowerCase(java.util.Locale.ROOT)+"_bed"))) return false;
        }
        return JournalBlockPair.complete(changes);
    }

    private static boolean pairedContainers(List<Change> changes) {
        return changes.size()==2
            && changes.stream().allMatch(change->JournalInventoryState.hasInventory(change.expected())
                && JournalInventoryState.hasInventory(change.replacement()))
            && JournalInventoryState.orderPair(changes).isPresent();
    }

    private static boolean supported(String expected,String result) {
        var from=JournalInventoryState.decode(expected);
        var to=JournalInventoryState.decode(result);
        return from.block().equals(to.block()) && WorldEditTileSnapshot.sameSupportedTile(from.block(),from.items(),to.items());
    }

    private static boolean matchesSaved(World world,Kind kind,List<Change> changes) {
        if (kind==null) return false;
        var access=new JournalPlacementRollback(world);
        for (var change:changes) {
            var cell=change.cell();
            if (!change.replacement().equals(access.read(cell))) return false;
            if (kind==Kind.BED || kind==Kind.FALLING && JournalFallingBlocks.supported(change.replacement())) {
                int y=cell.y()-1;
                if (y<world.getMinHeight()) return false;
                var floor=world.getBlockAt(cell.x(),y,cell.z());
                if (!floor.getType().isSolid() || !JournalPlacementRollback.isPlain(floor.getBlockData().getAsString()))
                    return false;
            }
            if (kind==Kind.CHEST_SHELL) {
                var state=world.getBlockAt(cell.x(),cell.y(),cell.z()).getState();
                if (!JournalEmptyChest.ordinary(state) || !(state instanceof org.bukkit.block.Chest chest)
                    || !chest.getInventory().getViewers().isEmpty()) return false;
            }
        }
        return true;
    }

    private static JournalStore.Change change(int x,int y,int z,String before,String after) {
        var from=JournalInventoryState.decode(before); var to=JournalInventoryState.decode(after);
        return new JournalStore.Change(x,y,z,from.block(),to.block(),from.items(),to.items(),false);
    }

    static boolean hasReceipt(STEMCraftAPI api,World world) { return receipt(api,world)!=null; }

    private static Receipt receipt(STEMCraftAPI api,World world) {
        var value=new Receipt[1];
        if (!api.database().transaction(c -> value[0]=read(c,world.getUID())))
            throw new IllegalStateException("Could not read the saved tile receipt.");
        return value[0];
    }

    static Candidate preview(STEMCraftAPI api,JournalStore store,World world) {
        var recovery=store.recovery(world.getUID());
        if (recovery==null || recovery.drops()!=0 || recovery.player()!=null || recovery.plainAfterOperation()!=null
            || recovery.cells().isEmpty() || recovery.cells().size()>JournalRollbackExecutor.MAX_CHANGES)
            throw new IllegalArgumentException("No supported saved block entity rollback. Recovery stays locked.");
        var changes=recovery.cells().stream().map(row ->
            new Change(new Cell(world.getUID(),row.x(),row.y(),row.z()),row.expected(),row.replacement())).toList();
        var kind=kind(changes);
        if (kind==null)
            throw new IllegalArgumentException("The recovery does not describe a verified tile or supported block pair.");
        var receipt=receipt(api,world);
        if (receipt==null || !receipt.intent().equals(recovery.id()))
            throw new IllegalArgumentException("This tile rollback has no confirmed saved outcome. Recovery stays locked.");
        if (!matchesSaved(world,kind,changes))
            throw new IllegalArgumentException("Restored block data is unavailable or no longer matches the saved outcome.");
        return new Candidate(receipt,recovery,kind);
    }

    static void reconcile(STEMCraftAPI api,JournalStore store,World world,Candidate expected,String admin,UUID user,String mode) {
        if (!Bukkit.isPrimaryThread() || Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording()
            || !expected.equals(preview(api,store,world))) throw new IllegalArgumentException("The tile recovery preview became stale.");
        var r=expected.receipt();
        if (!api.database().transaction(c -> {
            if (!Objects.equals(r,read(c,world.getUID()))) throw new SQLException("The saved tile receipt changed.");
            store.append(c,r.world(),r.time(),r.actor(),r.player(),r.mode(),ACTION,expected.recovery().cells().stream().map(cell ->
                change(cell.x(),cell.y(),cell.z(),cell.expected(),cell.replacement())).toList());
            store.append(c,r.world(),System.currentTimeMillis(),admin,user,mode,switch(expected.kind()) {
                case TILE -> "journal-tile-reconciled";
                case CONTAINER -> "journal-container-reconciled";
                case DOOR -> "journal-door-reconciled";
                case BED -> "journal-bed-reconciled";
                case CHEST_SHELL -> "journal-chest-shell-reconciled";
                case FALLING -> "journal-falling-reconciled";
            },List.of());
            deleteReceipt(c,r.intent());
            try (var cells=c.prepareStatement("DELETE FROM world_journal_recovery_cells WHERE intent=?");
                 var header=c.prepareStatement("DELETE FROM world_journal_recovery WHERE id=? AND world=?")) {
                cells.setString(1,r.intent().toString());
                header.setString(1,r.intent().toString()); header.setString(2,r.world().toString());
                if (cells.executeUpdate()!=expected.recovery().cells().size() || header.executeUpdate()!=1)
                    throw new SQLException("The tile recovery record changed.");
            }
        })) throw new IllegalStateException("Could not record the recovered tile outcome. Lock stays.");
    }

    private static void deleteReceipt(Connection c,UUID id) throws SQLException {
        try (var q=c.prepareStatement("DELETE FROM "+TABLE+" WHERE intent=?")) {
            q.setString(1,id.toString());
            if (q.executeUpdate()!=1) throw new SQLException("Missing saved tile receipt.");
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

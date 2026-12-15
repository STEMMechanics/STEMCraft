package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.World;
import org.bukkit.Bukkit;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;
import static dev.stemcraft.service.world.journal.JournalPlacementRollback.buildingOrAir;

/** An explicit cancellation of a proved interrupted plain-block rollback, never an automatic replay. */
final class JournalPlainRecovery {
    static final int MAX_BUILD_CHANGES = 256;
    private static final long MAX_AGE_MS=24*60*60*1_000L;
    record Candidate(JournalStore.Recovery record,List<Change> evidence) {
        Candidate { evidence=List.copyOf(evidence); }
        long writes() { return evidence.stream().filter(c -> !c.expected().equals(c.replacement())).count(); }
    }

    private JournalPlainRecovery() {}

    static int limit(Plan plan) {
        return ordinary(plan) ? MAX_BUILD_CHANGES : JournalRollbackExecutor.MAX_CHANGES;
    }

    static boolean ordinary(Plan plan) {
        return !plan.changes().isEmpty() && plan.changes().size()<=MAX_BUILD_CHANGES
            && plan.changes().stream().allMatch(c -> buildingOrAir(c.expected()) && buildingOrAir(c.replacement()));
    }

    static Candidate inspect(UUID world,JournalStore.Recovery recovery,Function<Cell,String> current,Predicate<Cell> touched) {
        if (recovery==null || recovery.plainAfterOperation()==null || recovery.player()!=null || recovery.drops()!=0
            || recovery.cells().isEmpty() || recovery.cells().size()>MAX_BUILD_CHANGES)
            throw new IllegalArgumentException("No eligible interrupted plain-block rollback. The recovery lock stays in place.");
        var evidence=new ArrayList<Change>();
        var seen=new HashSet<Cell>();
        for (var row:recovery.cells()) {
            var cell=new Cell(world,row.x(),row.y(),row.z());
            if (!seen.add(cell) || !buildingOrAir(row.expected()) || !buildingOrAir(row.replacement()) || touched.test(cell))
                throw new IllegalArgumentException("Newer activity or non-plain data prevents safe recovery.");
            String live=current.apply(cell);
            if (live==null || !live.equals(row.expected()) && !live.equals(row.replacement()))
                throw new IllegalArgumentException("An affected block is unavailable or no longer matches the recovery record.");
            evidence.add(new Change(cell,live,row.expected()));
        }
        return new Candidate(recovery,evidence);
    }

    static Candidate preview(JournalStore store,World world) {
        var recovery=store.recovery(world.getUID());
        if (recovery!=null) {
            long now=System.currentTimeMillis();
            if (recovery.time()>now || now-recovery.time()>MAX_AGE_MS)
                throw new IllegalArgumentException("The plain recovery witness is over 24 hours old or has an invalid timestamp.");
        }
        var access=new JournalPlacementRollback(world);
        var candidate=inspect(world.getUID(),recovery,access::read,cell ->
            !store.find(new JournalStore.Filter(cell.world(),null,null,null,null,cell.x(),cell.y(),cell.z()),
                recovery.plainAfterOperation(),1).isEmpty());
        if (candidate.evidence().stream().anyMatch(c -> !c.expected().equals(c.replacement()) && !access.canWrite(c)))
            throw new IllegalArgumentException("An affected position is no longer safe to restore.");
        return candidate;
    }

    static void cancel(STEMCraftAPI api,JournalStore store,World world,Candidate saved,String actor,UUID player,String mode) {
        if (!Bukkit.isPrimaryThread() || Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording())
            throw new IllegalArgumentException("Cancel recovery requires the main thread and no legacy recording.");
        if (!saved.equals(preview(store,world)))
            throw new IllegalArgumentException("The recovery state changed. Review a fresh preview.");
        var access=new JournalPlacementRollback(world);
        for (var change:saved.evidence()) {
            if (!change.expected().equals(access.read(change.cell())))
                throw new IllegalStateException("Recovery interrupted; the original lock is still in place.");
            if (change.expected().equals(change.replacement())) continue;
            if (!access.canWrite(change)) throw new IllegalStateException("Recovery position became unsafe; the lock remains.");
            access.write(change.cell(),change.replacement());
            if (!change.replacement().equals(access.read(change.cell())))
                throw new IllegalStateException("Recovery write failed; the lock remains.");
        }
        // Flush the tested Paper world's save before releasing the separate SQLite guard.
        world.save(true);
        for (var change:saved.evidence()) {
            if (!change.replacement().equals(access.read(change.cell())))
                throw new IllegalStateException("A block changed during the save; the recovery lock remains.");
        }
        store.resolvePlainRecovery(world.getUID(),saved.record(),actor,player,mode,saved.evidence().stream().map(c ->
            new JournalStore.Change(c.cell().x(),c.cell().y(),c.cell().z(),c.expected(),c.replacement(),null,null,false)).toList());
    }
}

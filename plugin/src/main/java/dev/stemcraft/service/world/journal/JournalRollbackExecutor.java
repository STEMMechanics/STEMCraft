package dev.stemcraft.service.world.journal;

import java.io.Serial;
import java.util.HashSet;
import java.util.Objects;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;

/** Applies an already re-planned batch while the caller owns the server thread. */
final class JournalRollbackExecutor {
    static final int MAX_CHANGES = 12;

    interface WorldAccess {
        /** Null for absent or unsupported live state. Must not load chunks. */
        String read(Cell cell);

        /** This check includes inventory, block-entity and physics constraints. */
        boolean canWrite(Change change);

        /** Writes exactly the requested state without drops or physics. */
        void write(Cell cell, String value);
    }

    interface Journal {
        /** Persist the complete plan first; refuse any unresolved intent for this world. */
        void prepare(UUID intent, Plan plan);

        /** Atomically record the resulting changes and mark the prepared intent complete. */
        void finish(UUID intent, Plan plan);
    }

    static final class InterruptedRollback extends IllegalStateException {
        @Serial private static final long serialVersionUID = 1L;

        InterruptedRollback(UUID intent, RuntimeException cause) {
            super("Rollback interrupted. Save recovery reference " + intent
                + " and check the world before running another rollback.", cause);
        }
    }

    private JournalRollbackExecutor() {}

    /**
     * Confirmation must regenerate and compare the plan before calling this (including
     * journal row IDs and skipped operation reasons). A prepared but unfinished intent
     * is deliberately not auto-reverted: files on disk may have been saved mid-operation.
     * The recovery record is the only source of truth after a process or database failure.
     */
    static void apply(UUID intent, Plan plan, WorldAccess world, Journal journal) {
        apply(intent,plan,world,journal,MAX_CHANGES);
    }

    static void apply(UUID intent, Plan plan, WorldAccess world, Journal journal, int limit) {
        apply(intent,plan,world,journal,limit,() -> {});
    }

    static void apply(UUID intent,Plan plan,WorldAccess world,Journal journal,int limit,Runnable beforeWrites) {
        Objects.requireNonNull(intent, "intent");
        if (limit<1 || limit>JournalWaterRollback.MAX_CELLS || plan.changes().isEmpty() || plan.changes().size()>limit)
            throw new IllegalArgumentException("Rollback requires 1–" + limit + " verified changes.");

        var scope = plan.changes().getFirst().cell().world();
        var distinct = new HashSet<Cell>();
        for (var change : plan.changes()) {
            if (!scope.equals(change.cell().world()) || !distinct.add(change.cell()))
                throw new IllegalArgumentException("Rollback would cross worlds or write the same block twice.");
            if (!valid(change, world))
                throw new IllegalStateException("World state changed or cannot be safely restored. Preview again.");
        }

        // Do not mutate the world unless the before/after evidence is durable.
        journal.prepare(intent, plan);
        try {
            beforeWrites.run();
            for (var change : plan.changes()) {
                if (!valid(change, world)) throw new IllegalStateException("Live state changed during rollback.");
                world.write(change.cell(), change.replacement());
                if (!change.replacement().equals(world.read(change.cell())))
                    throw new IllegalStateException("The world did not retain the rollback state.");
            }
            journal.finish(intent, plan);
        } catch (RuntimeException failure) {
            // Do not overwrite anything else after a partial failure. The unfinished intent
            // retains every coordinate and expected/replacement value for offline inspection.
            throw new InterruptedRollback(intent, failure);
        }
    }

    private static boolean valid(Change change, WorldAccess world) {
        return change.expected().equals(world.read(change.cell())) && world.canWrite(change);
    }
}

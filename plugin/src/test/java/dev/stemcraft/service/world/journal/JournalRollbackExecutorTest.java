package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;
import static org.junit.jupiter.api.Assertions.*;

class JournalRollbackExecutorTest {
    private static final UUID WORLD = UUID.fromString("a0000000-0000-0000-0000-000000000001");
    private static final UUID INTENT = UUID.fromString("b0000000-0000-0000-0000-000000000001");
    private static final Cell A = new Cell(WORLD, 1, 64, 2);
    private static final Cell B = new Cell(WORLD, 2, 64, 2);
    private static final Plan PLAN = new Plan(List.of(new Change(A, "stone", "air"), new Change(B, "dirt", "air")),
        List.of(2L, 1L), Map.of());

    @Test void persistsIntentBeforeWritesAndRecordsCompletionAfterEveryVerifiedWrite() {
        var fixture = new Fixture();
        JournalRollbackExecutor.apply(INTENT, PLAN, fixture, fixture);
        assertTrue(fixture.completed);
        assertEquals(Map.of(A, "air", B, "air"), fixture.state);
    }

    @Test void evenTheFirstBlockIsUntouchedIfALaterBlockFailsPreflightOrIntentCouldNotBeSaved() {
        var first = new Fixture();
        first.state.put(B, "different");
        assertThrows(IllegalStateException.class, () -> JournalRollbackExecutor.apply(INTENT, PLAN, first, first));
        assertFalse(first.pending);
        assertEquals("stone", first.state.get(A));

        var second = new Fixture();
        second.rejectPrepare = true;
        assertThrows(IllegalStateException.class, () -> JournalRollbackExecutor.apply(INTENT, PLAN, second, second));
        assertFalse(second.pending);
        assertEquals(Map.of(A, "stone", B, "dirt"), second.state);
    }

    @Test void aPartialWorldWritePreservesTheIntentAndNeverClaimsSuccess() {
        var fixture = new Fixture();
        fixture.rejectSecondWrite = true;
        var error = assertThrows(IllegalStateException.class,
            () -> JournalRollbackExecutor.apply(INTENT, PLAN, fixture, fixture));
        assertTrue(error.getMessage().contains(INTENT.toString()));
        assertTrue(fixture.pending);
        assertFalse(fixture.completed);
        assertEquals(Map.of(A, "air", B, "dirt"), fixture.state);
    }

    @Test void journalFailureAfterWritesPreservesTheIntentAndNeverClaimsSuccess() {
        var fixture = new Fixture();
        fixture.rejectFinish = true;
        assertThrows(IllegalStateException.class, () -> JournalRollbackExecutor.apply(INTENT, PLAN, fixture, fixture));
        assertEquals(Map.of(A, "air", B, "air"), fixture.state);
        assertTrue(fixture.pending);
        assertFalse(fixture.completed);
    }

    private static final class Fixture implements JournalRollbackExecutor.WorldAccess, JournalRollbackExecutor.Journal {
        final Map<Cell, String> state = new HashMap<>(Map.of(A, "stone", B, "dirt"));
        boolean rejectPrepare, rejectFinish, rejectSecondWrite, pending, completed;

        @Override public String read(Cell cell) { return state.get(cell); }
        @Override public boolean canWrite(Change change) { return "air".equals(change.replacement()); }
        @Override public void write(Cell cell, String value) {
            assertTrue(pending);
            if (rejectSecondWrite && B.equals(cell)) throw new IllegalStateException("World write failed.");
            state.put(cell, value);
        }
        @Override public void prepare(UUID intent, Plan plan) {
            if (rejectPrepare || pending) throw new IllegalStateException("Cannot save intent.");
            assertEquals(INTENT, intent);
            assertEquals(PLAN, plan);
            pending = true;
        }
        @Override public void finish(UUID intent, Plan plan) {
            if (rejectFinish) throw new IllegalStateException("Cannot finalize intent.");
            assertEquals("air", state.get(B));
            completed = true;
            pending = false;
        }
    }
}

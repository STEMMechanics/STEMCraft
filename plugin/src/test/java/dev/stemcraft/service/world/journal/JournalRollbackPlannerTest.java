package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;
import static org.junit.jupiter.api.Assertions.*;

class JournalRollbackPlannerTest {
    private static final UUID WORLD = UUID.fromString("3ca84148-c628-4cfb-8254-127b8ae182fb");
    private static final Cell A = new Cell(WORLD, -2, 70, 3);
    private static final Cell B = new Cell(WORLD, -1, 70, 3);
    private static final Cell OTHER = new Cell(UUID.fromString("1ca84148-c628-4cfb-8254-127b8ae182fb"), -2, 70, 3);

    @Test
    void simulatesNewestFirstAndCoalescesAChainIntoOneChange() {
        var plan = plan(List.of(edit(1, A, "air", "stone"), edit(2, A, "stone", "dirt")),
            Set.of(1L, 2L), Map.of(A, "dirt"));
        assertEquals(List.of(new Change(A, "dirt", "air")), plan.changes());
        assertEquals(List.of(2L, 1L), plan.appliedEditIds());
        assertTrue(plan.skippedOperations().isEmpty());
    }

    @Test
    void neverRewindsUnderANewerUnselectedEditEvenIfBlockLooksIdentical() {
        var plan = plan(List.of(edit(1, A, "air", "stone"), edit(2, A, "stone", "air"), edit(3, A, "air", "stone"),
                edit(4, OTHER, "air", "stone")), Set.of(1L, 4L), Map.of(A, "stone", OTHER, "stone"));
        assertEquals(Map.of(1L, SkipReason.LATER_CHANGE), plan.skippedOperations());
        assertEquals(List.of(new Change(OTHER, "stone", "air")), plan.changes());
    }

    @Test
    void completeMultiCellOperationIsAtomicAndAPartialSelectionHasNoEffect() {
        var a = new Edit(1, 7, A, "a-full", "a-empty", true);
        var b = new Edit(2, 7, B, "b-empty", "b-full", true);
        var live = Map.of(A, "a-empty", B, "b-full");
        assertEquals(2, plan(List.of(a, b), Set.of(1L, 2L), live).changes().size());

        var partial = plan(List.of(a, b), Set.of(1L), live);
        assertEquals(Map.of(7L, SkipReason.PARTIAL_SELECTION), partial.skippedOperations());
        assertTrue(partial.changes().isEmpty());
        assertTrue(partial.appliedEditIds().isEmpty());

        var stale = plan(List.of(a, b), Set.of(1L, 2L), Map.of(A, "a-changed", B, "b-full"));
        assertEquals(Map.of(7L, SkipReason.STATE_MISMATCH), stale.skippedOperations());
        assertTrue(stale.changes().isEmpty());
    }

    @Test
    void unsafeAndUnloadedCellsDoNotCausePartialWrites() {
        var unsupported = new Edit(2, 2, A, null, null, false);
        var plan = plan(List.of(edit(1, A, "air", "stone"), unsupported, edit(3, B, "dirt", "stone")),
            Set.of(1L, 2L, 3L), Map.of(A, "stone"));
        assertEquals(Map.of(1L, SkipReason.LATER_CHANGE, 2L, SkipReason.UNSUPPORTED, 3L, SkipReason.STATE_MISMATCH),
            plan.skippedOperations());
        assertTrue(plan.changes().isEmpty());
    }

    @Test
    void rejectsMissingRowsDuplicateIdsAndInterleavedOperations() {
        var row = edit(1, A, "air", "stone");
        assertThrows(IllegalArgumentException.class, () -> plan(List.of(row), Set.of(2L), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> plan(List.of(row, row), Set.of(1L), Map.of()));
        assertThrows(IllegalArgumentException.class,
            () -> plan(List.of(row, edit(2, B, "air", "stone"), new Edit(3, 1, A, "stone", "dirt", true)),
                Set.of(1L, 3L), Map.of(A, "dirt")));
    }

    private static Edit edit(long id, Cell cell, String before, String after) {
        return new Edit(id, id, cell, before, after, true);
    }
}

package dev.stemcraft.service.world.journal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Builds a rollback preview without reading or changing the world. */
public final class JournalRollbackPlanner {
    private JournalRollbackPlanner() {}

    public record Cell(UUID world, int x, int y, int z) {
        public Cell {
            Objects.requireNonNull(world, "world");
        }
    }

    public record Edit(long id, long operation, Cell cell, String before, String after, boolean reversible) {
        public Edit {
            if (id <= 0 || operation <= 0) throw new IllegalArgumentException("Invalid journal row or operation ID.");
            Objects.requireNonNull(cell, "cell");
            if (reversible) {
                Objects.requireNonNull(before, "before");
                Objects.requireNonNull(after, "after");
            }
        }
    }

    public record Change(Cell cell, String expected, String replacement) {}

    public enum SkipReason {
        PARTIAL_SELECTION, UNSUPPORTED, LATER_CHANGE, STATE_MISMATCH
    }

    public record Plan(List<Change> changes, List<Long> appliedEditIds, Map<Long, SkipReason> skippedOperations) {
        public Plan {
            changes = List.copyOf(changes);
            appliedEditIds = List.copyOf(appliedEditIds);
            skippedOperations = Map.copyOf(skippedOperations);
        }
    }

    /**
     * The caller supplies every row of each selected operation, and all rows newer than the
     * oldest selected row at each affected cell. Never pass only the matching lookup results:
     * an unrelated newer row must block a rollback even if the live block looks the same.
     * Rows belonging to an atomic operation must have been written contiguously.
     *
     * @param history complete rows in scope, including newer rows that do not match the filter
     * @param selectedIds exact rows to undo
     * @param live block states from loaded cells only; an absent cell cannot be rolled back
     */
    public static Plan plan(List<Edit> history, Set<Long> selectedIds, Map<Cell, String> live) {
        var ordered = history.stream().sorted(Comparator.comparingLong(Edit::id).reversed()).toList();
        var operations = new LinkedHashMap<Long, List<Edit>>();
        var rowIds = new HashSet<Long>();
        long previousOperation = 0;
        for (Edit row : ordered) {
            if (!rowIds.add(row.id())) throw new IllegalArgumentException("Duplicate journal row " + row.id());
            if (row.operation() != previousOperation && operations.containsKey(row.operation())) {
                throw new IllegalArgumentException("Interleaved journal operation " + row.operation());
            }
            operations.computeIfAbsent(row.operation(), ignored -> new ArrayList<>()).add(row);
            previousOperation = row.operation();
        }
        if (!rowIds.containsAll(selectedIds)) throw new IllegalArgumentException("Selected journal rows are missing.");

        var states = new LinkedHashMap<Cell, String>(live);
        var touched = new LinkedHashMap<Cell, String>();
        var blocked = new HashSet<Cell>();
        var applied = new ArrayList<Long>();
        var skipped = new LinkedHashMap<Long, SkipReason>();
        for (var operation : operations.entrySet()) {
            List<Edit> rows = operation.getValue();
            long selected = rows.stream().filter(row -> selectedIds.contains(row.id())).count();
            if (selected == 0) {
                // Preserve any newer unselected edit, even if it ended on an identical block.
                rows.forEach(row -> blocked.add(row.cell()));
                continue;
            }
            var tentative = new LinkedHashMap<Cell, String>();
            SkipReason reason = check(rows, selected, blocked, states, tentative);
            if (reason != null) {
                skipped.put(operation.getKey(), reason);
                // Do not try to skip this operation and rewind earlier edits underneath it.
                rows.forEach(row -> blocked.add(row.cell()));
                continue;
            }
            states.putAll(tentative);
            touched.putAll(tentative);
            rows.forEach(row -> applied.add(row.id()));
        }

        var changes = new ArrayList<Change>();
        for (var cell : touched.entrySet()) {
            String expected = live.get(cell.getKey());
            String replacement = cell.getValue();
            if (!replacement.equals(expected)) changes.add(new Change(cell.getKey(), expected, replacement));
        }
        return new Plan(changes, applied, skipped);
    }

    private static SkipReason check(List<Edit> rows, long selected, Set<Cell> blocked,
                                    Map<Cell, String> states, Map<Cell, String> tentative) {
        if (selected != rows.size()) return SkipReason.PARTIAL_SELECTION;
        for (Edit row : rows) {
            if (!row.reversible()) return SkipReason.UNSUPPORTED;
            if (blocked.contains(row.cell())) return SkipReason.LATER_CHANGE;
            String current = tentative.getOrDefault(row.cell(), states.get(row.cell()));
            if (!row.after().equals(current)) return SkipReason.STATE_MISMATCH;
            tentative.put(row.cell(), row.before());
        }
        return null;
    }
}

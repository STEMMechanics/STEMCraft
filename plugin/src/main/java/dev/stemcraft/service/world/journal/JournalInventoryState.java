package dev.stemcraft.service.world.journal;

import dev.stemcraft.integration.worldedit.WorldEditTileSnapshot;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Change;

/** Internal snapshot codec. Audit chat shows only block data, never these encoded item bytes. */
final class JournalInventoryState {
    private static final char SEPARATOR = '\n';
    private static final int MAX_BYTES = 128 * 1024;

    private JournalInventoryState() {}

    record State(String block, byte[] items) {}

    static String encode(String block, byte[] contents) {
        return contents == null ? block : block + SEPARATOR + Base64.getEncoder().encodeToString(contents);
    }

    static State decode(String value) {
        int split = value.indexOf(SEPARATOR);
        if (split < 0) return new State(value, null);
        if (value.length() - split > MAX_BYTES * 4 / 3 + 5)
            throw new IllegalArgumentException("Inventory snapshot exceeds the rollback limit.");
        byte[] items = Base64.getDecoder().decode(value.substring(split + 1));
        if (items.length > MAX_BYTES) throw new IllegalArgumentException("Inventory snapshot exceeds the rollback limit.");
        return new State(value.substring(0, split), items);
    }

    static boolean hasInventory(String value) {
        return value.indexOf(SEPARATOR) >= 0 && !WorldEditTileSnapshot.isTypedTile(decode(value).items());
    }

    private static ItemStack[] items(String value) {
        byte[] data = decode(value).items();
        if (data == null) throw new IllegalArgumentException("Missing container snapshot.");
        return ItemStack.deserializeItemsFromBytes(data);
    }

    static Optional<List<Change>> orderPair(List<Change> changes) {
        if (changes.size() != 2) return Optional.empty();
        var before = new ArrayList<Map<ItemStack,Integer>>();
        var after = new ArrayList<Map<ItemStack,Integer>>();
        for (var change : changes) {
            var expected = decode(change.expected());
            var replacement = decode(change.replacement());
            if (!expected.block().equals(replacement.block()) || expected.items() == null || replacement.items() == null)
                return Optional.empty();
            var a = items(change.expected());
            var b = items(change.replacement());
            if (a.length != b.length) return Optional.empty();
            before.add(amounts(a));
            after.add(amounts(b));
        }
        return orderConservingPair(before.get(0), after.get(0), before.get(1), after.get(1))
            .map(i -> List.of(changes.get(i),changes.get(1 - i)));
    }

    /**
     * Exactly one family must move from one endpoint to the other; no swaps, gains,
     * losses, or mixed changes. Remove first, so a failed write cannot duplicate it.
     */
    static <T> Optional<Integer> orderConservingPair(Map<T,Integer> beforeA,Map<T,Integer> afterA,
                                                      Map<T,Integer> beforeB,Map<T,Integer> afterB) {
        var a = difference(beforeA,afterA);
        var b = difference(beforeB,afterB);
        if (a.size()!=1 || b.size()!=1) return Optional.empty();
        var entry=a.entrySet().iterator().next();
        if (!Objects.equals(b.get(entry.getKey()),-entry.getValue())) return Optional.empty();
        return Optional.of(entry.getValue()<0 ? 0 : 1);
    }

    private static <T> Map<T,Integer> difference(Map<T,Integer> before,Map<T,Integer> after) {
        var result=new HashMap<T,Integer>(after);
        before.forEach((key,value) -> result.merge(key,-value,Integer::sum));
        result.values().removeIf(value -> value==0);
        return result;
    }

    private static Map<ItemStack,Integer> amounts(ItemStack[] items) {
        var result = new HashMap<ItemStack,Integer>();
        for (var item : items) {
            if (item != null && !item.getType().isAir() && item.getAmount()>0)
                result.merge(item.asOne(),item.getAmount(),Math::addExact);
        }
        return result;
    }
}

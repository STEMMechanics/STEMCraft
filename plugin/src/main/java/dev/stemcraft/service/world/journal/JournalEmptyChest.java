package dev.stemcraft.service.world.journal;

import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Optional;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Change;

/** Block-only recovery: reconstruct the chest shell, not items potentially already dropped or picked up. */
final class JournalEmptyChest {
    static final String NO_DROPS_EXPLOSION="explosion-no-drops";
    private JournalEmptyChest() {}

    static boolean ordinary(BlockState state) {
        return state.getType() == Material.CHEST
            && state instanceof Chest chest
            && state.getBlockData() instanceof org.bukkit.block.data.type.Chest data
            && data.getType() == org.bukkit.block.data.type.Chest.Type.SINGLE
            && !data.isWaterlogged()
            && !chest.isLocked()
            && chest.customName() == null
            && !chest.hasLootTable()
            && chest.getPersistentDataContainer().isEmpty()
            && chest.getSnapshotInventory().getSize() == 27;
    }

    // Require standard block data with no water, partner, or unrecognized properties.
    static boolean shell(String state) {
        return state.matches("minecraft:chest\\[facing=(north|east|south|west),type=single,waterlogged=false\\]");
    }

    static boolean removed(String before,String after) {
        return shell(before) && ("minecraft:air".equals(after) || "minecraft:cave_air".equals(after));
    }

    static boolean restoration(Change change) {
        var before=JournalInventoryState.decode(change.expected());
        var after=JournalInventoryState.decode(change.replacement());
        return before.items()==null && removed(after.block(),before.block()) && after.items()!=null
            && empty(after.items());
    }

    static Optional<List<Change>> order(List<Change> changes) {
        return !changes.isEmpty() && changes.stream().allMatch(JournalEmptyChest::restoration)
            ? Optional.of(List.copyOf(changes)) : Optional.empty();
    }

    static byte[] emptyContents() {
        return ItemStack.serializeItemsAsBytes(new ItemStack[27]);
    }

    private static boolean empty(byte[] contents) {
        ItemStack[] slots=ItemStack.deserializeItemsFromBytes(contents);
        if (slots.length!=27) return false;
        for (var item:slots) if (item!=null && !item.getType().isAir()) return false;
        return true;
    }
}

package dev.stemcraft.service.world.journal;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Chest;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Cell;
import static dev.stemcraft.service.world.journal.JournalPlayerTransfer.ChestHalf;

final class JournalDoubleChest {
    record Pair(Chest first,Chest second) {
        ChestHalf companion() { return new ChestHalf(cell(second),second.getBlockData().getAsString()); }
        Inventory firstSlots() { return first.getBlockInventory(); }
        Inventory secondSlots() { return second.getBlockInventory(); }
        boolean viewersAre(Set<Player> expected) {
            // A freshly created combined wrapper does not expose the native menu's viewer list.
            // Paper registers the opener on both live physical halves.
            return new HashSet<>(firstSlots().getViewers()).equals(expected)
                && new HashSet<>(secondSlots().getViewers()).equals(expected);
        }
        String storage() { return join(JournalPlayerTransfer.encode(firstSlots().getContents()),JournalPlayerTransfer.encode(secondSlots().getContents())); }
    }

    private JournalDoubleChest() {}

    static Pair from(Inventory slots) {
        Pair pair=halves(slots);
        if (pair==null || slots.getSize()!=54 || !Arrays.equals(slots.getContents(),
            concatenate(pair.firstSlots().getContents(),pair.secondSlots().getContents()))) return null;
        return pair;
    }

    private static Pair halves(Inventory slots) {
        if (!(slots.getHolder() instanceof DoubleChest doubleChest)
            || !(doubleChest.getLeftSide() instanceof Chest oldFirst)
            || !(doubleChest.getRightSide() instanceof Chest oldSecond)) return null;
        World world=oldFirst.getWorld();
        if (!world.getUID().equals(oldSecond.getWorld().getUID())) return null;
        Chest first=live(world,cell(oldFirst)),second=live(world,cell(oldSecond));
        if (first==null || second==null || !validPair(first,second)) return null;
        return new Pair(first,second);
    }

    static Pair find(World world,Cell primary,String blockData,ChestHalf companion) {
        if (companion==null || !world.getUID().equals(companion.cell().world())) return null;
        Chest first=live(world,primary),second=live(world,companion.cell());
        if (first==null || second==null || !validPair(first,second)
            || !first.getBlockData().getAsString().equals(blockData)
            || !second.getBlockData().getAsString().equals(companion.blockData())) return null;
        var found=halves(first.getInventory());
        return found!=null && cell(found.first()).equals(primary)
            && found.first().getBlockData().getAsString().equals(blockData)
            && found.companion().equals(companion) ? found : null;
    }

    private static boolean validPair(Chest a,Chest b) {
        if (!ordinary(a) || !ordinary(b) || a.getY()!=b.getY()
            || Math.abs(a.getX()-b.getX())+Math.abs(a.getZ()-b.getZ())!=1) return false;
        var first=(org.bukkit.block.data.type.Chest)a.getBlockData();
        var second=(org.bukkit.block.data.type.Chest)b.getBlockData();
        return first.getFacing()==second.getFacing() && first.getType()!=second.getType();
    }

    private static boolean ordinary(Chest chest) {
        return chest.getType()==Material.CHEST && !chest.isLocked() && chest.customName()==null && !chest.hasLootTable()
            && chest.getPersistentDataContainer().isEmpty() && chest.getSnapshotInventory().getSize()==27
            && chest.getBlockData() instanceof org.bukkit.block.data.type.Chest data
            && data.getType()!=org.bukkit.block.data.type.Chest.Type.SINGLE && !data.isWaterlogged();
    }

    static Cell cell(Chest chest) { return new Cell(chest.getWorld().getUID(),chest.getX(),chest.getY(),chest.getZ()); }

    private static Chest live(World world,Cell cell) {
        if (!world.getUID().equals(cell.world()) || cell.y()<world.getMinHeight() || cell.y()>=world.getMaxHeight()
            || !world.isChunkLoaded(cell.x()>>4,cell.z()>>4)) return null;
        return world.getBlockAt(cell.x(),cell.y(),cell.z()).getState() instanceof Chest chest ? chest : null;
    }

    static String join(String first,String second) { return first+":"+second; }

    static String[] split(String storage) {
        String[] pieces=storage.split(":",-1);
        if (pieces.length!=2 || pieces[0].isEmpty() || pieces[1].isEmpty())
            throw new IllegalArgumentException("Expected two physical chest snapshots.");
        return pieces;
    }

    static ItemStack[] stacks(String storage) {
        var pieces=split(storage);
        return concatenate(JournalPlayerTransfer.decode(pieces[0],27),JournalPlayerTransfer.decode(pieces[1],27));
    }

    private static ItemStack[] concatenate(ItemStack[] first,ItemStack[] second) {
        var result=Arrays.copyOf(first,54);
        System.arraycopy(second,0,result,27,27);
        return result;
    }
}

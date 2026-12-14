package dev.stemcraft.service.world.journal;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Hopper;
import org.bukkit.event.inventory.HopperInventorySearchEvent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Cell;

/** Captures an ordinary physical source before Paper temporarily shrinks its stack for the move event. */
final class JournalHopperWitness {
    private static final int LIMIT=2048;
    private int tick;
    private final Map<Cell,BlockState> sourceByHopper=new HashMap<>();
    private final Set<Cell> seen=new HashSet<>();

    void search(HopperInventorySearchEvent event,List<BlockState> source,int now) {
        reset(now);
        if (event.getContainerType()!=HopperInventorySearchEvent.ContainerType.SOURCE
            || event.getBlock().getType()!=Material.HOPPER) return;
        var hopper=cell(event.getBlock());
        if (seen.contains(hopper)) { sourceByHopper.remove(hopper); return; }
        if (seen.size()>=LIMIT) return;
        seen.add(hopper);
        if (source.size()!=1) return;
        var original=source.getFirst();
        var position=cell(original);
        if (position.equals(cell(event.getSearchBlock())) && position.world().equals(hopper.world())
            && position.x()==hopper.x() && position.y()==hopper.y()+1 && position.z()==hopper.z())
            sourceByHopper.put(hopper,original);
    }

    BlockState take(List<BlockState> currentSource,List<BlockState> destination,org.bukkit.inventory.Inventory initiator,int now) {
        reset(now);
        if (!(initiator.getHolder() instanceof Hopper block) || destination.size()!=1) return null;
        var hopper=cell(block);
        if (!hopper.equals(cell(destination.getFirst()))) return null;
        var proof=sourceByHopper.remove(hopper);
        if (proof==null || currentSource.size()!=1 || !cell(proof).equals(cell(currentSource.getFirst()))
            || !proof.getBlockData().getAsString().equals(currentSource.getFirst().getBlockData().getAsString())) return null;
        return proof;
    }

    private void reset(int now) {
        if (tick!=now) { tick=now; sourceByHopper.clear(); seen.clear(); }
    }

    private static Cell cell(Block block) {return new Cell(block.getWorld().getUID(),block.getX(),block.getY(),block.getZ());}

    private static Cell cell(BlockState block) {return new Cell(block.getWorld().getUID(),block.getX(),block.getY(),block.getZ());}
}

package dev.stemcraft.service.world.journal;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.type.Piston;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Snapshot a piston stroke's actual geometry, not both hypothetical movement directions. */
final class JournalPistonMove {
    record Position(int x,int y,int z) {
        static Position at(Block block) { return new Position(block.getX(),block.getY(),block.getZ()); }
        Block in(World world) { return world.getBlockAt(x,y,z); }
        boolean loaded(World world) { return world.isChunkLoaded(x>>4,z>>4); }
    }
    enum Phase { UNLOADED, MOVING, SETTLED }
    record Stroke(UUID world, List<BlockState> before, Map<Position,String> destinations) {
        Phase phase(World live) {
            if (!world.equals(live.getUID())) return Phase.UNLOADED;
            for (var state:before) if (!live.isChunkLoaded(state.getX()>>4,state.getZ()>>4)) return Phase.UNLOADED;
            for (var state:before)
                if (live.getBlockAt(state.getX(),state.getY(),state.getZ()).getType()==Material.MOVING_PISTON) return Phase.MOVING;
            return Phase.SETTLED;
        }
        /** Expected occupied destinations are stronger evidence than movement placeholders. */
        boolean destinationsMatch(World live) {
            return destinations.entrySet().stream().allMatch(entry ->
                entry.getKey().in(live).getBlockData().getAsString().equals(entry.getValue()));
        }
    }
    private JournalPistonMove() {}

    static Stroke capture(Block base, boolean extending, List<Block> moved, List<Block> destroyed) {
        var actuator=base.getBlockData();
        BlockFace headFacing;
        if (actuator instanceof Piston piston) headFacing=piston.getFacing();
        else if (!extending && actuator instanceof Directional moving && base.getType()==Material.MOVING_PISTON)
            headFacing=moving.getFacing();
        else throw new IllegalStateException("Piston event has unrecognised actuator data.");
        BlockFace movement=extending ? headFacing : headFacing.getOppositeFace();
        var cells=new LinkedHashMap<Position,BlockState>();
        var destinations=new LinkedHashMap<Position,String>();
        remember(cells,base);
        remember(cells,base.getRelative(headFacing));
        for (Block source:moved) {
            Block destination=source.getRelative(movement);
            remember(cells,source);
            remember(cells,destination);
            destinations.put(Position.at(destination),source.getBlockData().getAsString());
        }
        for (Block block:destroyed) remember(cells,block);
        return new Stroke(base.getWorld().getUID(),List.copyOf(cells.values()),Map.copyOf(destinations));
    }
    private static void remember(Map<Position,BlockState> cells,Block block) {
        var pos=Position.at(block);
        if (!pos.loaded(block.getWorld())) throw new IllegalStateException("Piston event crosses an unloaded chunk.");
        cells.computeIfAbsent(pos,ignored -> block.getState());
    }
}

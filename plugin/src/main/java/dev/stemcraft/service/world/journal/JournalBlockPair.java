package dev.stemcraft.service.world.journal;

import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Door;

import java.util.List;

/** Capture the affected mate without loading neighbouring chunks or guessing its state. */
final class JournalBlockPair {
    private JournalBlockPair() {}

    /** Null means this material has no second position in the supported paired types. */
    static BlockFace offset(BlockData data) {
        if (data instanceof Door door) {
            return door.getHalf()==Bisected.Half.BOTTOM ? BlockFace.UP : BlockFace.DOWN;
        }
        if (data instanceof Bed bed) {
            return bed.getPart()==Bed.Part.FOOT ? bed.getFacing() : bed.getFacing().getOppositeFace();
        }
        return null;
    }

    static boolean matches(BlockData first,BlockData second) {
        if (first.getMaterial()!=second.getMaterial()) return false;
        if (first instanceof Door a && second instanceof Door b)
            return a.getHalf()!=b.getHalf() && a.getFacing()==b.getFacing() && a.getHinge()==b.getHinge();
        if (first instanceof Bed a && second instanceof Bed b)
            return a.getPart()!=b.getPart() && a.getFacing()==b.getFacing();
        return false;
    }

    static List<BlockState> snapshot(Block block) {
        var first=block.getState();
        var offset=offset(first.getBlockData());
        if (offset==null) return List.of(first);
        int x=first.getX()+offset.getModX(), y=first.getY()+offset.getModY(), z=first.getZ()+offset.getModZ();
        var world=first.getWorld();
        if (y<world.getMinHeight() || y>=world.getMaxHeight() || !world.isChunkLoaded(x>>4,z>>4)) return List.of(first);
        var second=world.getBlockAt(x,y,z).getState();
        return matches(first.getBlockData(),second.getBlockData()) ? List.of(first,second) : List.of(first);
    }
}

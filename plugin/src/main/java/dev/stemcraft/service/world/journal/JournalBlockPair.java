package dev.stemcraft.service.world.journal;

import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Door;

import java.util.List;
import java.util.HashMap;
import java.util.Map;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Cell;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Change;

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

    record Shape(String material, BlockFace facing, String hinge, String part, BlockFace other, String state) {
        boolean needsFloor() { return "lower".equals(part) || hinge==null; }
        boolean matches(Shape otherHalf) {
            return otherHalf != null && material.equals(otherHalf.material) && facing==otherHalf.facing
                && java.util.Objects.equals(hinge,otherHalf.hinge) && state.equals(otherHalf.state) && !part.equals(otherHalf.part)
                && other == otherHalf.other.getOppositeFace();
        }
    }

    /** Parse canonical Minecraft block data without asking Bukkit to load a world or registry. */
    static Shape shape(String state) {
        int start=state.indexOf('[');
        if (start<0 || !state.endsWith("]")) return null;
        String material=state.substring(0,start);
        boolean door=material.endsWith("_door") && !material.endsWith("_trapdoor");
        if (!door && !material.endsWith("_bed")) return null;
        var properties=new HashMap<String,String>();
        for (String value:state.substring(start+1,state.length()-1).split(",")) {
            int equals=value.indexOf('=');
            if (equals>0) properties.put(value.substring(0,equals),value.substring(equals+1));
        }
        BlockFace facing=switch (properties.getOrDefault("facing","")) {
            case "north" -> BlockFace.NORTH;
            case "south" -> BlockFace.SOUTH;
            case "west" -> BlockFace.WEST;
            case "east" -> BlockFace.EAST;
            default -> null;
        };
        if (facing==null) return null;
        if (door) {
            var half=properties.getOrDefault("half","");
            var hinge=properties.getOrDefault("hinge","");
            if (!(half.equals("lower") || half.equals("upper")) || !(hinge.equals("left") || hinge.equals("right")))
                return null;
            String open=properties.getOrDefault("open",""), powered=properties.getOrDefault("powered","");
            if (!(open.equals("true") || open.equals("false")) || !(powered.equals("true") || powered.equals("false"))) return null;
            return new Shape(material,facing,hinge,half,half.equals("lower") ? BlockFace.UP : BlockFace.DOWN,open+":"+powered);
        }
        if (!"false".equals(properties.get("occupied"))) return null;
        var part=properties.getOrDefault("part","");
        if (!(part.equals("head") || part.equals("foot"))) return null;
        return new Shape(material,facing,null,part,part.equals("foot") ? facing : facing.getOppositeFace(),"unoccupied");
    }

    static boolean complete(List<Change> changes) {
        var before=new HashMap<Cell,String>();
        var after=new HashMap<Cell,String>();
        for (var change:changes) {
            before.put(change.cell(),change.expected());
            after.put(change.cell(),change.replacement());
        }
        return complete(before) && complete(after);
    }

    private static boolean complete(Map<Cell,String> states) {
        for (var entry:states.entrySet()) {
            var thisHalf=shape(entry.getValue());
            if (thisHalf==null) continue;
            var cell=entry.getKey();
            var direction=thisHalf.other();
            var opposite=new Cell(cell.world(),cell.x()+direction.getModX(),cell.y()+direction.getModY(),cell.z()+direction.getModZ());
            var candidate=states.get(opposite);
            if (candidate==null || !thisHalf.matches(shape(candidate))) return false;
        }
        return true;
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

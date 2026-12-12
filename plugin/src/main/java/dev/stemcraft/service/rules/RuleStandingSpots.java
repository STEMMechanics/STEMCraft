package dev.stemcraft.service.rules;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.data.Waterlogged;

import java.util.EnumSet;

final class RuleStandingSpots {
    static final String KIND = "safe-standing-spot";
    private static final int MAX_RADIUS = 6;
    private static final EnumSet<Material> HAZARDS = EnumSet.of(Material.LAVA, Material.WATER,
        Material.BUBBLE_COLUMN, Material.FIRE, Material.SOUL_FIRE, Material.CAMPFIRE, Material.SOUL_CAMPFIRE,
        Material.MAGMA_BLOCK, Material.CACTUS, Material.SWEET_BERRY_BUSH, Material.WITHER_ROSE,
        Material.POINTED_DRIPSTONE, Material.POWDER_SNOW, Material.COBWEB, Material.NETHER_PORTAL,
        Material.END_PORTAL, Material.END_GATEWAY);

    private RuleStandingSpots() { }

    static Object normalizeRadius(Object raw) {
        if (!(raw instanceof Number number)) return RuleExpressions.basicNumber(raw);
        if (!validRadius(number.doubleValue()))
            throw new IllegalArgumentException("Choose a search radius from 1 to 6 blocks.");
        return number.doubleValue();
    }

    static RulePositions.Point find(RulePositions.Point origin, double radius) {
        if (!validRadius(radius)) return null;
        var world = worldAt(origin);
        if (world == null || origin.y() < world.getMinHeight() || origin.y() >= world.getMaxHeight()) return null;
        int y = (int)Math.floor(origin.y());
        RulePositions.Point nearest = null;
        double limit = radius * radius;
        // Feet remain on the origin's block layer. Only examine block centres within the horizontal radius.
        for (int x = (int)Math.ceil(origin.x()-radius-.5); x <= Math.floor(origin.x()+radius-.5); x++) {
            for (int z = (int)Math.ceil(origin.z()-radius-.5); z <= Math.floor(origin.z()+radius-.5); z++) {
                double dx = x+.5-origin.x(), dz = z+.5-origin.z();
                double distance = dx*dx+dz*dz;
                if (distance > limit || nearest != null && distance == limit) continue;
                var at = new Location(world,x+.5,y,z+.5);
                if (!canStandAt(at)) continue;
                nearest = RulePositions.Point.of(at);
                limit = distance;
            }
        }
        return nearest;
    }

    static boolean canStand(RulePositions.Point point) {
        var world = worldAt(point);
        return world != null && canStandAt(new Location(world,point.x(),point.y(),point.z()));
    }

    private static org.bukkit.World worldAt(RulePositions.Point point) {
        if (point == null || point.world() == null || !Double.isFinite(point.x()) || !Double.isFinite(point.y())
                || !Double.isFinite(point.z()) || Math.abs(point.x()) >= 30_000_000
                || Math.abs(point.z()) >= 30_000_000) return null;
        return Bukkit.getWorld(point.world());
    }

    private static boolean canStandAt(Location at) {
        var world = at.getWorld();
        // Normal player size, independent of the event and any particular player.
        final double halfWidth = .3, height = 1.8, epsilon = .001;
        int floorY = (int)Math.floor(at.getY()-epsilon);
        int top = (int)Math.floor(at.getY()+height-epsilon);
        if (floorY < world.getMinHeight() || top >= world.getMaxHeight()
                || !world.getWorldBorder().isInside(at)) return false;
        int xMin = (int)Math.floor(at.getX()-halfWidth+epsilon), xMax = (int)Math.floor(at.getX()+halfWidth-epsilon);
        int zMin = (int)Math.floor(at.getZ()-halfWidth+epsilon), zMax = (int)Math.floor(at.getZ()+halfWidth-epsilon);
        for (int x=xMin; x<=xMax; x++) for (int z=zMin; z<=zMax; z++) {
            if (!world.isChunkLoaded(x>>4,z>>4)) return false;
            for (int y=floorY+1; y<=top; y++)
                if (!clear(world.getBlockAt(x,y,z))) return false;
            Block floor = world.getBlockAt(x,floorY,z);
            var bounds = floor.getBoundingBox();
            if (!floor.getType().isSolid() || hazardous(floor) || Math.abs(at.getY()-bounds.getMaxY()) > epsilon
                    || bounds.getMinX() > Math.max(x,at.getX()-halfWidth)+epsilon
                    || bounds.getMaxX() < Math.min(x+1,at.getX()+halfWidth)-epsilon
                    || bounds.getMinZ() > Math.max(z,at.getZ()-halfWidth)+epsilon
                    || bounds.getMaxZ() < Math.min(z+1,at.getZ()+halfWidth)-epsilon) return false;
        }
        return true;
    }

    private static boolean validRadius(double radius) {
        return Double.isFinite(radius) && radius >= 1 && radius <= MAX_RADIUS;
    }

    private static boolean clear(Block block) {
        return block.isPassable() && !hazardous(block);
    }

    private static boolean hazardous(Block block) {
        return HAZARDS.contains(block.getType()) || block.isLiquid()
            || block.getBlockData() instanceof Waterlogged wet && wet.isWaterlogged();
    }
}

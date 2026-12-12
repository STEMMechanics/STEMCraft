package dev.stemcraft.service.rules;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** A brief, self-only horizontal movement on supported, loaded terrain. */
public final class RulePlayerMovement {
    public static final String ACTION = "move-player-toward";
    private static final double RANGE = 6.0;
    private static final double SPEED = 0.26;
    private static final int TICKS = 32;
    private static final Set<UUID> MOVING = new HashSet<>();

    private RulePlayerMovement() {}

    static String playerSource(Object source, boolean ordinary) {
        if ("owner".equals(source) || "player".equals(source) || !ordinary && TypedProcedures.isAlias(source))
            return (String) source;
        throw new IllegalArgumentException("Connect the player who started this event.");
    }

    public static void start(Object actor, Object selected, RulePositions.Point point) {
        if (!(actor instanceof Player player) || !(selected instanceof Player target)
            || !player.getUniqueId().equals(target.getUniqueId()) || !eligible(player)) return;
        Location goal = RuleMobActions.loadedLocation(player,point);
        if (goal == null || !player.getWorld().equals(goal.getWorld())) return;
        Location origin = player.getLocation();
        if (!withinRange(origin,goal) || step(origin,goal) == null) return;
        var plugin = Bukkit.getPluginManager().getPlugin("STEMCraft");
        UUID id = player.getUniqueId();
        if (plugin == null || !plugin.isEnabled() || !MOVING.add(id)) return;

        var motion = new Motion(origin);
        try {
            Bukkit.getScheduler().runTaskTimer(plugin,task -> {
                boolean applied = false;
                try {
                    if (++motion.ticks <= TICKS && eligible(player) && player.getWorld().equals(goal.getWorld())) {
                        Location now = player.getLocation();
                        Vector next = step(now,goal);
                        boolean stalled = motion.lastPush != null && horizontalSquared(now,motion.previous) < .0004;
                        motion.stalled = stalled ? motion.stalled+1 : 0;
                        if (next != null && now.distanceSquared(origin) <= RANGE*RANGE && motion.stalled < 3
                            && supported(now,new Vector(),player.getWidth(),player.getHeight())
                            && supported(now,next,player.getWidth(),player.getHeight())) {
                            motion.previous = now;
                            motion.lastPush = next;
                            next.setY(player.getVelocity().getY());
                            player.setVelocity(next);
                            applied = true;
                        }
                    }
                } finally {
                    if (!applied) {
                        try {
                            if (player.isOnline() && player.getWorld().equals(goal.getWorld()) && motion.lastPush != null) {
                                Vector current = player.getVelocity();
                                if (Math.abs(current.getX()-motion.lastPush.getX()) < .12
                                    && Math.abs(current.getZ()-motion.lastPush.getZ()) < .12)
                                    player.setVelocity(new Vector(0,current.getY(),0));
                            }
                        } finally {
                            MOVING.remove(id);
                            task.cancel();
                        }
                    }
                }
            },1L,1L);
        } catch (RuntimeException failure) {
            MOVING.remove(id);
            throw failure;
        }
    }

    private static boolean eligible(Player player) {
        return player.isOnline() && !player.isDead() && player.getGameMode() != GameMode.SPECTATOR
            && !player.isSneaking() && !player.isFlying() && !player.isGliding()
            && !player.isSwimming() && !player.isInsideVehicle();
    }

    static boolean withinRange(Location start, Location goal) {
        return Math.abs(goal.getY()-start.getY()) <= .55 && horizontalSquared(start,goal) <= RANGE*RANGE;
    }

    static Vector step(Location now, Location goal) {
        double dx = goal.getX()-now.getX(), dz = goal.getZ()-now.getZ();
        double distance = Math.hypot(dx,dz);
        if (!withinRange(now,goal) || distance < .23) return null;
        double scale = Math.min(SPEED,distance)/distance;
        return new Vector(dx*scale,0,dz*scale);
    }

    private static double horizontalSquared(Location a, Location b) {
        double x = a.getX()-b.getX(), z = a.getZ()-b.getZ();
        return x*x+z*z;
    }

    // Check footing and clearance at this step, not at the goal: the player can approach an obstruction.
    // Use actual terrain rather than the player's reported on-ground flag, which can lag the event.
    private static boolean supported(Location at, Vector forward, double width, double height) {
        var world = at.getWorld();
        Location next = at.clone().add(forward);
        if (!world.getWorldBorder().isInside(next) || next.getBlockY()-1 < world.getMinHeight()
            || next.getY()+height >= world.getMaxHeight()) return false;
        double radius = width/2.0;
        int bottom = (int)Math.floor(next.getY()+.02), top = (int)Math.floor(next.getY()+height-.02);
        for (int x = (int)Math.floor(next.getX()-radius); x <= (int)Math.floor(next.getX()+radius); x++) {
            for (int z = (int)Math.floor(next.getZ()-radius); z <= (int)Math.floor(next.getZ()+radius); z++) {
                if (!world.isChunkLoaded(x>>4,z>>4)) return false;
                for (int y = bottom; y <= top; y++)
                    if (!world.getBlockAt(x,y,z).isPassable()) return false;
            }
        }
        var floor = world.getBlockAt(next.getBlockX(),bottom-1,next.getBlockZ());
        if (!floor.getType().isSolid()) return false;
        var bounds = floor.getBoundingBox();
        return next.getY()-bounds.getMaxY() <= .06 && next.getY()-bounds.getMaxY() >= -.02
            && next.getX() >= bounds.getMinX() && next.getX() <= bounds.getMaxX()
            && next.getZ() >= bounds.getMinZ() && next.getZ() <= bounds.getMaxZ();
    }

    private static final class Motion {
        Location previous;
        Vector lastPush;
        int ticks;
        int stalled;
        Motion(Location origin) { this.previous = origin; }
    }
}

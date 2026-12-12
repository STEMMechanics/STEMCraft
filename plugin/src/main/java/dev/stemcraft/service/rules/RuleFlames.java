package dev.stemcraft.service.rules;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** A short-lived contact hazard. It never edits blocks or places Minecraft fire. */
final class RuleFlames {
    static final String ACTION = "leave-flame";
    static final int MAX_SECONDS = 5;
    private static final int MAX_ACTIVE = 64;
    private static final int MAX_PER_PLAYER = 12;
    private static final Map<Spot, UUID> active = new HashMap<>();
    private record Spot(UUID world,int x,int y,int z) { }

    private RuleFlames() { }

    static void leave(Player source, Location at, double seconds) {
        if (!Double.isFinite(seconds) || seconds < 1 || seconds > MAX_SECONDS
            || !source.isOnline() || source.isDead() || !at.getWorld().getWorldBorder().isInside(at)
            || !at.getBlock().getType().isAir()) return;
        var plugin = Bukkit.getPluginManager().getPlugin("STEMCraft");
        if (plugin == null || !plugin.isEnabled() || active.size() >= MAX_ACTIVE) return;
        var world = at.getWorld();
        var spot = new Spot(world.getUID(),at.getBlockX(),at.getBlockY(),at.getBlockZ());
        UUID sourceId = source.getUniqueId();
        if (active.containsKey(spot) || active.values().stream().filter(sourceId::equals).count() >= MAX_PER_PLAYER) return;
        var centre = new Location(world,spot.x()+.5,spot.y()+.15,spot.z()+.5);
        var contact = new BoundingBox(spot.x()+.10,spot.y(),spot.z()+.10,spot.x()+.9,spot.y()+.55,spot.z()+.9);
        int lifetime = (int)Math.round(seconds*20);
        int started = Bukkit.getCurrentTick();
        active.put(spot,sourceId);
        Bukkit.getScheduler().runTaskTimer(plugin,task -> {
            if (Bukkit.getCurrentTick()-started >= lifetime || !source.isOnline() || source.isDead()
                || !source.getWorld().equals(world) || !world.isChunkLoaded(spot.x() >> 4,spot.z() >> 4)
                || !world.getBlockAt(spot.x(),spot.y(),spot.z()).getType().isAir()) {
                active.remove(spot);
                task.cancel();
                return;
            }
            world.spawnParticle(Particle.FLAME,centre,5,.24,.12,.24,.007);
            for (var candidate : world.getNearbyEntities(contact)) {
                if (candidate instanceof LivingEntity target && !target.equals(source) && target.getFireTicks() <= 0)
                    RulePlayerFire.igniteLiving(source,target,2);
            }
        },0,5);
    }
}

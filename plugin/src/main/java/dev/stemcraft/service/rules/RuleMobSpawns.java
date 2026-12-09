package dev.stemcraft.service.rules;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.CreatureSpawnEvent;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** One passive mob spawn budget per player, shared across ScriptBlocks editors and hats. */
public final class RuleMobSpawns {
    public static final List<String> TYPES = List.of("chicken","pig","sheep","cow","rabbit","zombie","skeleton","spider");
    private static final Map<UUID,Budget> budgets = new HashMap<>();
    private static int lastPrune;
    private record Budget(int window, int count) { }

    private RuleMobSpawns() { }

    /** Main-thread only. Rejects remote, obstructed or unloaded locations. */
    public static org.bukkit.entity.LivingEntity spawn(Player player,String mob,RulePositions.Point point) {
        return spawn(player, player, mob, point);
    }

    static org.bukkit.entity.LivingEntity spawn(org.bukkit.entity.Entity anchor, Player player, String mob, RulePositions.Point point) {
        if (anchor == null || player != null && (!player.isOnline() || player.isDead() || player.getGameMode() == GameMode.SPECTATOR)
            || !TYPES.contains(mob) || point == null) return null;
        var world = anchor.getWorld();
        if (!point.belongsTo(world)) return null;
        var at = new Location(world,point.x(),point.y(),point.z());
        if (at.getBlockY() < world.getMinHeight() || at.getBlockY() >= world.getMaxHeight()-1
            || at.distanceSquared(anchor.getLocation()) > 256 || !world.isChunkLoaded(at.getBlockX() >> 4,at.getBlockZ() >> 4)
            || !at.getBlock().isPassable()) return null;
        EntityType type = EntityType.valueOf(mob.toUpperCase(Locale.ROOT));
        if (world.getDifficulty() == org.bukkit.Difficulty.PEACEFUL && List.of("zombie","skeleton","spider").contains(mob)) return null;
        UUID budgetKey = player != null ? player.getUniqueId() : world.getUID();
        int tick=Bukkit.getCurrentTick();
        if (tick-lastPrune >= 600) {
            budgets.values().removeIf(budget -> tick-budget.window() >= 600);
            lastPrune = tick;
        }
        var budget=budgets.get(budgetKey);
        int count=budget == null || tick-budget.window() >= 600 ? 0 : budget.count();
        if (count >= 12) return null;
        budgets.put(budgetKey,new Budget(count == 0 ? tick : budget.window(),count+1));
        String tag="stemcraft_script_"+budgetKey;
        if (world.getNearbyEntities(anchor.getLocation(),16,16,16,e -> e.getScoreboardTags().contains(tag)).size() >= 12)
            return null;
        var spawned = world.spawnEntity(at,type,CreatureSpawnEvent.SpawnReason.CUSTOM);
        if (!(spawned instanceof org.bukkit.entity.LivingEntity living) || !RuleMobActions.exists(living)) return null;
        living.addScoreboardTag(tag);
        return living;
    }
}

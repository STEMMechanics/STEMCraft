package dev.stemcraft.service.rules;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.CreatureSpawnEvent;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** One passive mob spawn budget per player, shared across ScriptBlocks editors and hats. */
public final class RuleMobSpawns {
    public static final List<String> TYPES = java.util.Arrays.stream(EntityType.values())
        .filter(RuleMobSpawns::supportedVanilla)
        .map(type -> type.name().toLowerCase(Locale.ROOT)).sorted().toList();
    private static final java.util.Set<String> VANILLA_IDS = java.util.Set.copyOf(TYPES);
    private static boolean supportedVanilla(EntityType type) {
        // Bosses remain outside workshop spawn blocks, even when supplied as text.
        var entity = type.getEntityClass();
        return type.isSpawnable() && entity != null && Mob.class.isAssignableFrom(entity)
            && type != EntityType.WITHER && type != EntityType.ENDER_DRAGON;
    }

    public static final String CUSTOM = "spawn-custom-mob";

    /** Defines the allowed entity and applies the content-pack metadata after bounded spawning. */
    public record CustomMob(EntityType type, java.util.function.BiConsumer<org.bukkit.entity.LivingEntity, Player> configure) {}

    private static java.util.function.Function<String, CustomMob> customMobs = ignored -> null;

    private static java.util.function.Function<org.bukkit.entity.Entity, String> mobIdentity = ignored -> null;

    private static java.util.function.Supplier<List<String>> customIds = List::of;

    public static List<String> customChoices() { return customIds.get(); }

    public static void registerCustomMobs(java.util.function.Function<String, CustomMob> lookup,
                                          java.util.function.Function<org.bukkit.entity.Entity, String> identity,
                                          java.util.function.Supplier<List<String>> ids) {
        customMobs = lookup;
        mobIdentity = identity;
        customIds = ids;
    }

    public static String customIdOf(org.bukkit.entity.Entity mob) {
        String identity = mob == null ? null : mobIdentity.apply(mob);
        return identity == null ? "" : identity;
    }

    public static String customId(Object value) {
        if (value instanceof String text) {
            String id = resolvedCustomId(text);
            if (id != null) return id;
        }
        throw new IllegalArgumentException("Enter a custom mob ID like workshop/super-zombie.");
    }

    public static String resolvedCustomId(String text) {
        if (text == null || text.length() > 121) return null;
        String id = text.strip().toLowerCase(Locale.ROOT);
        return id.matches("[a-z0-9][a-z0-9_-]{0,59}/[a-z0-9][a-z0-9_-]{0,59}") ? id : null;
    }

    /** Resolve an approved vanilla mob from its Minecraft name. Never treat it as a custom mob ID. */
    public static String vanillaId(String text) {
        if (text == null || text.length() > 80) return null;
        String id = text.strip().toLowerCase(Locale.ROOT).replace(' ','_');
        if (id.startsWith("minecraft:")) id = id.substring("minecraft:".length());
        return VANILLA_IDS.contains(id) ? id : null;
    }

    public static Object vanillaSource(Object raw, boolean ordinary) {
        if (raw instanceof String text) {
            String id = vanillaId(text);
            if (id == null) throw new IllegalArgumentException("Choose a supported Minecraft mob, like turtle.");
            return id;
        }
        return ordinary ? RuleExpressions.basicTextOperand(raw) : RuleExpressions.textOperand(raw);
    }

    static Map<String,Object> customBlock(List<String> contexts) {
        return Map.of("id", CUSTOM, "label", "spawn custom mob", "category", "mobs", "contexts", contexts, "children", "",
            "fields", List.of(Map.of("id", "custom-id", "kind", "action-message", "label", "", "initial", "workshop/super-zombie"),
                Map.of("id", "position", "kind", "position", "label", "at")));
    }

    public static boolean isSpawn(Object action) { return "spawn-mob".equals(action) || CUSTOM.equals(action); }

    public static Map<String,Object> validateCustom(Map<?,?> row, boolean item) {
        var args = new java.util.LinkedHashMap<String,Object>();
        Object source = row.get("custom-id");
        args.put("custom-id", source instanceof String ? customId(source)
            : item ? RuleExpressions.basicTextOperand(source) : RuleExpressions.textOperand(source));
        args.put("position", item ? RulePositions.normalizeItemLocation(row.get("position")) : RulePositions.normalize(row.get("position")));
        if (row.containsKey("result")) args.put("result", RuleMobActions.spawnId(row.get("result")));
        return Map.copyOf(args);
    }

    private static final Map<UUID,Budget> budgets = new HashMap<>();
    private static int lastPrune;
    private static final String OWNER_PREFIX = "stemcraft_script_";

    static boolean owns(org.bukkit.entity.Mob mob, Entity actor) {
        var id = actor instanceof Player player ? player.getUniqueId() : mob.getWorld().getUID();
        return mob.getScoreboardTags().contains(OWNER_PREFIX + id)
            || actor == mob && mob.getScoreboardTags().stream().anyMatch(tag -> tag.startsWith(OWNER_PREFIX));
    }
    static void inheritOwnership(Entity parent, Entity child) {
        parent.getScoreboardTags().stream().filter(tag -> tag.startsWith(OWNER_PREFIX)).findFirst()
            .ifPresent(child::addScoreboardTag);
    }

    private record Budget(int window, int count) { }

    private RuleMobSpawns() { }

    /** Main-thread only. Rejects remote, obstructed or unloaded locations. */
    public static org.bukkit.entity.LivingEntity spawn(Player player,String mob,RulePositions.Point point) {
        return spawn(player, player, mob, point);
    }

    static org.bukkit.entity.LivingEntity spawn(org.bukkit.entity.Entity anchor, Player player, String mob, RulePositions.Point point) {
        return spawnFrom(anchor == null ? null : anchor.getLocation(),player,mob,point);
    }

    static LivingEntity spawnFrom(Location origin,Player player,String mob,RulePositions.Point point) {
        // A slash distinguishes a custom content-pack ID from the supported vanilla mob IDs.
        CustomMob custom = mob.contains("/") ? customMobs.apply(mob) : null;
        if (custom == null && !VANILLA_IDS.contains(mob)) return null;
        var type = custom == null ? EntityType.valueOf(mob.toUpperCase(Locale.ROOT)) : custom.type();
        if (origin == null || player != null && (!player.isOnline() || player.isDead() || player.getGameMode() == GameMode.SPECTATOR)
            || point == null) return null;
        var world = origin.getWorld();
        if (!point.belongsTo(world)) return null;
        var at = new Location(world,point.x(),point.y(),point.z());
        if (at.getBlockY() < world.getMinHeight() || at.getBlockY() >= world.getMaxHeight()-1
            || at.distanceSquared(origin) > 256 || !world.isChunkLoaded(at.getBlockX() >> 4,at.getBlockZ() >> 4)
            || !at.getBlock().isPassable()) return null;
        if (world.getDifficulty() == org.bukkit.Difficulty.PEACEFUL
            && type.getEntityClass() != null && org.bukkit.entity.Monster.class.isAssignableFrom(type.getEntityClass())) return null;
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
        String tag=OWNER_PREFIX+budgetKey;
        if (world.getNearbyEntities(origin,16,16,16,e -> e.getScoreboardTags().contains(tag)).size() >= 12)
            return null;
        var entityClass = type.getEntityClass();
        if (entityClass == null || !LivingEntity.class.isAssignableFrom(entityClass)) return null;
        // Set ownership before Bukkit publishes the creature spawn event.
        var living = world.spawn(at,entityClass.asSubclass(LivingEntity.class),CreatureSpawnEvent.SpawnReason.CUSTOM,
            true,mobEntity -> mobEntity.addScoreboardTag(tag));
        if (!RuleMobActions.exists(living)) return null;
        if (custom != null) custom.configure().accept(living,player);
        return living;
    }
}

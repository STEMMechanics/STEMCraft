package dev.stemcraft.service.rules;

import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Mob;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Mob count reporters use explicit locations and lists, not the editor's context. */
public final class RuleMobCounts {
    public static final String RANGE = "mob-count-in-range";
    public static final String TYPE_RANGE = "mob-type-count-in-range";
    public static final String TYPE_LIST = "mob-type-count-in-list";
    public static final Set<String> REPORTERS = Set.of(RANGE, TYPE_RANGE, TYPE_LIST);

    private RuleMobCounts() { }

    private static boolean isMobType(EntityType type) {
        Class<? extends Entity> entity = type.getEntityClass();
        return entity != null && Mob.class.isAssignableFrom(entity);
    }

    static String normalizeType(Object raw) {
        if (raw instanceof String id) {
            id = id.strip().toLowerCase(Locale.ROOT);
            if (id.startsWith("minecraft:")) id = id.substring("minecraft:".length());
            try {
                if (isMobType(EntityType.valueOf(id.toUpperCase(Locale.ROOT)))) return id;
            } catch (IllegalArgumentException ignored) {
                // Give the same validation message for any unrecognised ID.
            }
        }
        throw new IllegalArgumentException("Choose a Minecraft mob type, like turtle.");
    }

    public static List<Map<String,Object>> catalogue() {
        var types = Arrays.stream(EntityType.values()).filter(RuleMobCounts::isMobType)
            .map(type -> type.name().toLowerCase(Locale.ROOT)).sorted().toList();
        String nearby = "Counts live mobs in loaded chunks up to 32 blocks from the location.";
        return List.of(
            Map.of("id",RANGE,"label","number of mobs within","kind","number","category","mobs","tooltip",nearby),
            Map.of("id",TYPE_RANGE,"label","number of","kind","number","category","mobs","tooltip",nearby,"mob-types",types),
            Map.of("id",TYPE_LIST,"label","number of","kind","number","category","mobs",
                "tooltip","Counts matching live mobs in the list. Other values are ignored.","mob-types",types));
    }

    public static double nearby(Entity actor, RulePositions.Point point, double radius, String type) {
        if (!Double.isFinite(radius) || radius < 0 || radius > 32) return Double.NaN;
        var at = RuleMobActions.loadedLocation(actor,point);
        if (at == null) return Double.NaN;
        EntityType selected = type == null ? null : EntityType.valueOf(type.toUpperCase(Locale.ROOT));
        double radiusSquared = radius * radius;
        // Do not reuse the capped, sorted list reporter: a spawn guard needs the full count.
        return at.getWorld().getNearbyEntities(at,radius,radius,radius,e ->
            matches(e,selected) && e.getLocation().distanceSquared(at) <= radiusSquared).size();
    }

    public static long inList(Iterable<?> entries, String type) {
        EntityType selected = EntityType.valueOf(type.toUpperCase(Locale.ROOT));
        long count = 0;
        for (Object entry : entries) if (matches(entry,selected)) count++;
        return count;
    }

    private static boolean matches(Object entry, EntityType selected) {
        return entry instanceof Mob mob && RuleMobActions.exists(mob) && (selected == null || mob.getType() == selected);
    }
}

package dev.stemcraft.service.rules;

import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Mob;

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

    static String normalizeType(String text) {
        EntityType type = minecraftMob(text);
        if (type != null) return type.name().toLowerCase(Locale.ROOT);
        throw new IllegalArgumentException("Choose a Minecraft mob type, like turtle.");
    }

    private static EntityType minecraftMob(String text) {
        if (text == null || text.length() > 80) return null;
        String id = text.strip().toLowerCase(Locale.ROOT).replace(' ','_');
        if (id.startsWith("minecraft:")) id = id.substring("minecraft:".length());
        try {
            EntityType type = EntityType.valueOf(id.toUpperCase(Locale.ROOT));
            return isMobType(type) ? type : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public static List<Map<String,Object>> catalogue() {
        String nearby = "Counts live mobs in loaded chunks up to 32 blocks from the location.";
        return List.of(
            Map.of("id",RANGE,"label","number of mobs within","kind","number","category","mobs","tooltip",nearby),
            Map.of("id",TYPE_RANGE,"label","number of","kind","number","category","mobs","tooltip",nearby),
            Map.of("id",TYPE_LIST,"label","number of","kind","number","category","mobs",
                "tooltip","Counts matching live mobs in the list. Other values are ignored."));
    }

    public static double nearbyByType(Entity actor, RulePositions.Point point, double radius, String type) {
        EntityType selected = minecraftMob(type);
        return selected == null ? 0 : nearbyCount(actor,point,radius,selected);
    }

    public static double nearby(Entity actor, RulePositions.Point point, double radius, String type) {
        return type == null ? nearbyCount(actor,point,radius,null) : nearbyByType(actor,point,radius,type);
    }

    private static double nearbyCount(Entity actor, RulePositions.Point point, double radius, EntityType selected) {
        if (!Double.isFinite(radius) || radius < 0 || radius > 32) return Double.NaN;
        var at = RuleMobActions.loadedLocation(actor,point);
        if (at == null) return Double.NaN;
        double radiusSquared = radius * radius;
        // Do not reuse the capped, sorted list reporter: a spawn guard needs the full count.
        return at.getWorld().getNearbyEntities(at,radius,radius,radius,e ->
            matches(e,selected) && e.getLocation().distanceSquared(at) <= radiusSquared).size();
    }

    public static long inList(Iterable<?> entries, String type) {
        EntityType selected = minecraftMob(type);
        if (selected == null) return 0;
        long count = 0;
        for (Object entry : entries) if (matches(entry,selected)) count++;
        return count;
    }

    private static boolean matches(Object entry, EntityType selected) {
        return entry instanceof Mob mob && RuleMobActions.exists(mob) && (selected == null || mob.getType() == selected);
    }
}

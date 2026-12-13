package dev.stemcraft.service.rules;

import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Value operations are pure: offsetting a position does not move a player or alter the world. */
public final class RulePositions {
    public record Point(double x,double y,double z, java.util.UUID world) {
        Point(double x,double y,double z) { this(x,y,z,null); }
        public static Point of(org.bukkit.Location at) {
            return at == null ? null : new Point(at.getX(),at.getY(),at.getZ(),at.getWorld() == null ? null : at.getWorld().getUID());
        }
        public boolean sameWorld(Point other) { return world == null || other.world == null || world.equals(other.world); }
        boolean belongsTo(org.bukkit.World level) { return world == null || level != null && world.equals(level.getUID()); }
        public double coordinate(String axis) { return switch (axis) { case "x" -> x; case "y" -> y; default -> z; }; }
        public boolean samePosition(Point other) { return sameWorld(other) && x == other.x && y == other.y && z == other.z; }
        Point offset(double dx,double dy,double dz) { return new Point(x+dx,y+dy,z+dz,world); }
    }

    private RulePositions() { }

    public static boolean canPlayerStand(Point point) { return RuleStandingSpots.canStand(point); }

    static String axis(Object raw) {
        String axis=String.valueOf(raw);
        if (!Set.of("x","y","z").contains(axis)) throw new IllegalArgumentException("Choose X, Y or Z.");
        return axis;
    }

    public static Map<String,Object> normalize(Object raw) { return normalize(raw,1); }

    private static Map<String,Object> normalize(Object raw,int depth) {
        if (!(raw instanceof Map<?,?> pos) || depth > 4)
            throw new IllegalArgumentException("Connect a location with at most three offsets.");
        String kind=String.valueOf(pos.get("kind"));
        return switch (kind) {
            case "player","owner","from","to","location","npc-location","respawn-point" -> Map.of("kind",kind);
            case "block-position" -> Map.of("kind",kind,"position",normalize(pos.get("position"),depth+1));
            case "location-of" -> {
                String object = String.valueOf(pos.get("object"));
                if (object.startsWith("variable:") || object.startsWith("spawn:")) yield Map.of("kind",kind,"object",RuleMobActions.reference(object));
                if (!Set.of("player","owner","npc","block","tool","damager","mob","entry-block","entry-item",
                    "held-main","held-off","held-main-owner","held-off-owner","spawned-mob","entry-mob","target").contains(object))
                    throw new IllegalArgumentException("Connect a player, block, item, mob or NPC.");
                yield Map.of("kind",kind,"object",object);
            }
            case "in-front" -> {
                Object player = pos.get("player"), steps = pos.get("steps");
                if (!(player instanceof String name) || !Set.of("owner","player").contains(name))
                    throw new IllegalArgumentException("Connect a player.");
                if (steps instanceof Number distance && !validSteps(distance.doubleValue()))
                    throw new IllegalArgumentException("Choose a whole number from −8 to 8.");
                checkOffsetDepth(steps,0);
                yield Map.of("kind",kind,"player",name,"steps",RuleExpressions.basicNumber(steps));
            }
            case "location-variable" -> Map.of("kind",kind,"name",RuleVariables.name(pos.get("name")));
            case "coordinates" -> Map.of("kind",kind,"x",coordinateOperand(pos.get("x"),30000000),
                "y",coordinateOperand(pos.get("y"),2048),"z",coordinateOperand(pos.get("z"),30000000));
            case RuleStandingSpots.KIND -> Map.of("kind",kind,"base",normalize(pos.get("base"),depth+1),
                "radius", searchRadius(pos.get("radius")));
            case "offset" -> Map.of("kind",kind,"base",normalize(pos.get("base"),depth+1),
                "x",offsetOperand(pos.get("x")),"y",offsetOperand(pos.get("y")),"z",offsetOperand(pos.get("z")));
            default -> throw new IllegalArgumentException("Choose a location.");
        };
    }

    /** The ordinary item event supplies one actor, not combat or drop chips. */
    public static Map<String,Object> normalizeItemLocation(Object raw) {
        var source = normalize(raw);
        requireItemSource(source);
        return source;
    }

    private static void requireItemSource(Map<?,?> source) {
        String kind = String.valueOf(source.get("kind"));
        if ("block-position".equals(kind)) {
            requireItemSource((Map<?,?>)source.get("position"));
        } else if ("offset".equals(kind) || RuleStandingSpots.KIND.equals(kind)) {
            requireItemSource((Map<?,?>) source.get("base"));
        } else if ("location-of".equals(kind)
                && !Set.of("owner","player","spawned-mob","entry-mob","block","tool").contains(source.get("object"))
                && !String.valueOf(source.get("object")).startsWith("variable:")
                && !String.valueOf(source.get("object")).startsWith("spawn:")) {
            throw new IllegalArgumentException("This item event does not supply that object.");
        } else if (Set.of("from","to","npc-location").contains(kind)) {
            throw new IllegalArgumentException("This item event does not supply that location.");
        }
    }

    public static Map<String,Object> normalizeItemComparison(Map<?,?> raw) {
        Object relation = raw.get("relation");
        if (!Set.of("eq","ne").contains(relation)) throw new IllegalArgumentException("Choose equals or does not equal.");
        return Map.of("op","position-compare","relation",relation,
            "left",normalizeItemLocation(raw.get("left")),"right",normalizeItemLocation(raw.get("right")));
    }

    public static boolean compare(Map<?,?> expr, Function<Map<?,?>,Point> locations) {
        Point left = locations.apply((Map<?,?>)expr.get("left"));
        Point right = locations.apply((Map<?,?>)expr.get("right"));
        return left != null && right != null && left.samePosition(right) != "ne".equals(expr.get("relation"));
    }

    private static Object searchRadius(Object raw) {
        checkOffsetDepth(raw,0);
        return RuleStandingSpots.normalizeRadius(raw);
    }

    private static Object offsetOperand(Object raw) {
        if (raw instanceof Number) return coord(raw,64);
        checkOffsetDepth(raw,0);
        return RuleExpressions.basicNumber(raw);
    }

    private static Object coordinateOperand(Object raw,int max) {
        if (raw instanceof Number) return coord(raw,max);
        checkOffsetDepth(raw,0);
        return RuleExpressions.basicNumber(raw);
    }

    // Numeric blocks such as Distance can contain locations themselves.
    private static void checkOffsetDepth(Object raw,int depth) {
        if (depth > 7) throw new IllegalArgumentException("Use at most seven nested blocks in a location offset.");
        if (raw instanceof Map<?,?> data) for (Object value : data.values()) checkOffsetDepth(value,depth+1);
    }

    private static double coord(Object raw,int max) {
        if (raw instanceof Number value && bounded(value.doubleValue(),max))
            return value.doubleValue();
        throw new IllegalArgumentException("Choose a coordinate from −" + max + " to " + max + ".");
    }

    public static Point locate(Map<?,?> pos, Function<String,Point> source) {
        return locate(pos,source,(player,steps) -> null);
    }

    public static Point locate(Map<?,?> pos, Function<String,Point> source,
                               java.util.function.BiFunction<String,Integer,Point> inFront) {
        return locate(pos,source,inFront,value -> value instanceof Number n ? n.doubleValue() : Double.NaN);
    }

    public static Point locate(Map<?,?> pos, Function<String,Point> source,
                               java.util.function.BiFunction<String,Integer,Point> inFront,
                               java.util.function.ToDoubleFunction<Object> numbers) {
        return switch (String.valueOf(pos.get("kind"))) {
            case "coordinates" -> {
                double x=numbers.applyAsDouble(pos.get("x")), y=numbers.applyAsDouble(pos.get("y")), z=numbers.applyAsDouble(pos.get("z"));
                yield bounded(x,30000000) && bounded(y,2048) && bounded(z,30000000) ? new Point(x,y,z) : null;
            }
            case "location-variable" -> source.apply("variable:" + pos.get("name"));
            case "location-of" -> source.apply("object:" + pos.get("object"));
            case "block-position" -> {
                var point = locate((Map<?,?>)pos.get("position"),source,inFront,numbers);
                yield point == null ? null : new Point(Math.floor(point.x()),Math.floor(point.y()),Math.floor(point.z()),point.world());
            }
            case "in-front" -> {
                double steps = numbers.applyAsDouble(pos.get("steps"));
                yield validSteps(steps) ? inFront.apply((String)pos.get("player"),(int)steps) : null;
            }
            case RuleStandingSpots.KIND -> {
                Point base = locate((Map<?,?>)pos.get("base"),source,inFront,numbers);
                yield base == null ? null : RuleStandingSpots.find(base,numbers.applyAsDouble(pos.get("radius")));
            }
            case "offset" -> {
                Point base=locate((Map<?,?>)pos.get("base"),source,inFront,numbers);
                if (base == null) yield null;
                double x=numbers.applyAsDouble(pos.get("x")), y=numbers.applyAsDouble(pos.get("y")), z=numbers.applyAsDouble(pos.get("z"));
                yield boundedOffset(x) && boundedOffset(y) && boundedOffset(z) ? base.offset(x,y,z) : null;
            }
            default -> source.apply(String.valueOf(pos.get("kind")));
        };
    }

    private static boolean validSteps(double steps) {
        return steps >= -8 && steps <= 8 && steps == Math.rint(steps);
    }

    public static Point inFront(org.bukkit.Location at,int steps) {
        if (at == null || !Float.isFinite(at.getYaw()) || Math.abs(steps) > 8) return null;
        int direction = Math.floorMod(Math.round(at.getYaw() / 90),4);
        var point = Point.of(at);
        int x = direction == 1 ? -steps : direction == 3 ? steps : 0;
        int z = direction == 0 ? steps : direction == 2 ? -steps : 0;
        return point.offset(x,0,z);
    }

    private static boolean boundedOffset(double value) { return Double.isFinite(value) && Math.abs(value) <= 64; }

    private static boolean bounded(double value,int max) { return Double.isFinite(value) && Math.abs(value) <= max; }
}

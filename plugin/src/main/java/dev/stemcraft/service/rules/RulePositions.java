package dev.stemcraft.service.rules;

import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Value operations are pure: offsetting a position does not move a player or alter the world. */
final class RulePositions {
    record Point(double x,double y,double z) {
        double coordinate(String axis) { return switch (axis) { case "x" -> x; case "y" -> y; default -> z; }; }
        boolean samePosition(Point other) { return x == other.x && y == other.y && z == other.z; }
        Point offset(double dx,double dy,double dz) { return new Point(x+dx,y+dy,z+dz); }
    }

    private RulePositions() { }

    static String axis(Object raw) {
        String axis=String.valueOf(raw);
        if (!Set.of("x","y","z").contains(axis)) throw new IllegalArgumentException("Choose X, Y or Z.");
        return axis;
    }

    static Map<String,Object> normalize(Object raw) { return normalize(raw,1); }

    private static Map<String,Object> normalize(Object raw,int depth) {
        if (!(raw instanceof Map<?,?> pos) || depth > 4)
            throw new IllegalArgumentException("Connect a position with at most three offsets.");
        String kind=String.valueOf(pos.get("kind"));
        return switch (kind) {
            case "player","owner","from","to" -> Map.of("kind",kind);
            case "coordinates" -> Map.of("kind",kind,"x",coord(pos.get("x"),30000000),
                "y",coord(pos.get("y"),2048),"z",coord(pos.get("z"),30000000));
            case "offset" -> Map.of("kind",kind,"base",normalize(pos.get("base"),depth+1),
                "x",coord(pos.get("x"),64),"y",coord(pos.get("y"),64),"z",coord(pos.get("z"),64));
            default -> throw new IllegalArgumentException("Choose a position.");
        };
    }

    private static double coord(Object raw,int max) {
        if (raw instanceof Number value && Double.isFinite(value.doubleValue()) && Math.abs(value.doubleValue()) <= max)
            return value.doubleValue();
        throw new IllegalArgumentException("Choose a coordinate from −" + max + " to " + max + ".");
    }

    static Point locate(Map<?,?> pos, Function<String,Point> source) {
        return switch (String.valueOf(pos.get("kind"))) {
            case "coordinates" -> new Point(number(pos,"x"),number(pos,"y"),number(pos,"z"));
            case "offset" -> {
                Point base=locate((Map<?,?>)pos.get("base"),source);
                yield base == null ? null : base.offset(number(pos,"x"),number(pos,"y"),number(pos,"z"));
            }
            default -> source.apply(String.valueOf(pos.get("kind")));
        };
    }

    private static double number(Map<?,?> pos,String key) { return ((Number)pos.get(key)).doubleValue(); }
}

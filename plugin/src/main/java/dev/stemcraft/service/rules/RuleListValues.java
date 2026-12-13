package dev.stemcraft.service.rules;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Typed list and position values shared by visual rules. Only bounded queries are allowed. */
public final class RuleListValues {
    public static final String EFFECTS = "player-effects";
    public static final String SPLIT = "split-text";
    public static final String RANDOM_TEXT = "random-text-from-list";
    public static final String CONTAINS_TEXT = "text-in-list";
    public static final String ANY_IN = "any-list-items-in";
    public static final String ALL_IN = "all-list-items-in";
    private RuleListValues() { }
    public record TextEntry(String text) { }

    public static List<String> split(String text,String separator) {
        if (text == null || text.isEmpty() || separator == null || separator.isEmpty()) return List.of();
        return java.util.Arrays.stream(text.split(java.util.regex.Pattern.quote(separator),-1))
            .limit(24).toList();
    }

    public static String randomText(List<String> entries) {
        return entries.isEmpty() ? "" : entries.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(entries.size()));
    }

    static Map<String,Object> textSource(Object raw,boolean ordinary,Function<Object,Object> text) {
        if (!(raw instanceof Map<?,?> source)) throw new IllegalArgumentException("Connect a list of text.");
        if (SPLIT.equals(source.get("kind"))) return Map.of("kind",SPLIT,"text",text.apply(source.get("text")),
            "separator",text.apply(source.get("separator")));
        if (EFFECTS.equals(source.get("kind"))) return effects(source,ordinary);
        if (Set.of("list",RuleVariables.GET,"empty-list").contains(String.valueOf(source.get("kind")))) return normalize(raw);
        throw new IllegalArgumentException("Connect a list of text from Split, a variable, or a named list.");
    }

    public static boolean membershipOp(Object op) {
        return CONTAINS_TEXT.equals(op) || ANY_IN.equals(op) || ALL_IN.equals(op);
    }

    public static Map<String,Object> membership(Map<?,?> row,boolean basic) {
        return membership(row,basic,RuleExpressions::basicTextOperand);
    }

    static Map<String,Object> membership(Map<?,?> row,boolean basic,Function<Object,Object> text) {
        String op = String.valueOf(row.get("op"));
        if (!membershipOp(op)) throw new IllegalArgumentException("Choose a list comparison.");
        Function<Object,Map<String,Object>> list = basic ? RuleListValues::basicSource : RuleListValues::normalize;
        if (CONTAINS_TEXT.equals(op))
            return Map.of("op",op,"text",text.apply(row.get("text")),"list",list.apply(row.get("list")));
        return Map.of("op",op,"left",list.apply(row.get("left")),"right",list.apply(row.get("right")));
    }

    public static boolean testMembership(Map<?,?> condition,Function<Object,String> text,
            Function<Map<?,?>,? extends List<?>> lists,Function<Object,Object> key) {
        Object op = condition.get("op");
        if (CONTAINS_TEXT.equals(op)) {
            String term = text.apply(condition.get("text"));
            if (term == null) return false;
            var needle = new TextEntry(term.toLowerCase(Locale.ROOT));
            return lists.apply((Map<?,?>)condition.get("list")).stream().map(key).anyMatch(needle::equals);
        }
        var candidates = new java.util.HashSet<Object>();
        lists.apply((Map<?,?>)condition.get("right")).forEach(entry -> candidates.add(key.apply(entry)));
        var left = lists.apply((Map<?,?>)condition.get("left")).stream().map(key);
        return ANY_IN.equals(op) ? left.anyMatch(candidates::contains) : left.allMatch(candidates::contains);
    }

    public static Object comparisonKey(Object entry) {
        if (entry instanceof TextEntry text) return new TextEntry(text.text().toLowerCase(Locale.ROOT));
        if (entry instanceof org.bukkit.entity.Entity entity) return entity.getUniqueId();
        return entry;
    }

    private static Map<String,Object> effects(Map<?,?> source,boolean ordinary) {
        return Map.of("kind",EFFECTS,"player",RuleExpressions.requiredPlayer(source.get("player"),!ordinary,"Effects of"));
    }

    public static String name(Object raw) {
        if (raw instanceof String text && text.strip().matches("[a-zA-Z][a-zA-Z0-9_]{0,23}"))
            return text.strip().toLowerCase(Locale.ROOT);
        throw new IllegalArgumentException("Use a list name like nearby or team_1 (up to 24 letters, numbers or underscores).");
    }

    static Map<String,Object> normalize(Object raw) {
        if (!(raw instanceof Map<?,?> value)) throw new IllegalArgumentException("Connect a list.");
        if (EFFECTS.equals(value.get("kind"))) return effects(value,false);
        if (SPLIT.equals(value.get("kind"))) return textSource(raw,false,RuleExpressions::textOperand);
        if ("online-players".equals(value.get("kind"))) return Map.of("kind", "online-players");
        if ("world-list".equals(value.get("kind"))) return Map.of("kind","world-list");
        if ("players-in-world".equals(value.get("kind"))) return playersInWorld(value);
        if ("empty-list".equals(value.get("kind"))) return Map.of("kind", "empty-list");
        if (RuleVariables.GET.equals(value.get("kind"))) return Map.of("kind",RuleVariables.GET,"name",RuleVariables.name(value.get("name")));
        if ("list".equals(value.get("kind"))) return Map.of("kind","list","name",name(value.get("name")));
        if ("event-list".equals(value.get("kind"))) {
            if (!java.util.Set.of("blocks","items").contains(String.valueOf(value.get("name"))))
                throw new IllegalArgumentException("Choose a list from the event.");
            return Map.of("kind","event-list","name",value.get("name"));
        }
        if ("mobs-in-range".equals(value.get("kind"))) {
            return mobRange(value,false);
        }
        if (!"players-in-range".equals(value.get("kind"))) throw new IllegalArgumentException("Choose a list.");
        return playerRange(value,false);
    }

    private static Map<String,Object> playersInWorld(Map<?,?> input) {
        String kind = "players-in-world";
        if (Boolean.TRUE.equals(input.get("world-entry"))) return Map.of("kind",kind,"world-entry",true);
        if (input.containsKey("world")) return Map.of("kind",kind,"world",RuleExpressions.worldOperand(input.get("world"),RuleExpressions::basicTextOperand));
        return Map.of("kind",kind,"player",RuleExpressions.requiredPlayer(input.get("player"),true,"Players in world"));
    }

    private static Map<String,Object> playerRange(Map<?,?> row, boolean ordinary) {
        Object raw = row.get("radius");
        checkMobRadiusDepth(raw,1);
        if (raw instanceof Number number && boundedPlayerRadius(number.doubleValue()) == 0)
            throw new IllegalArgumentException("Choose a range between 1 and 12 blocks.");
        if (!(row.get("exclude-owner") instanceof Boolean exclude))
            throw new IllegalArgumentException("Choose whether to include the player who started the script.");
        return Map.of("kind","players-in-range","radius",numericRadius(raw,ordinary),"exclude-owner",exclude,"position",ordinary
            ? RulePositions.normalizeItemLocation(row.get("position")) : RulePositions.normalize(row.get("position")));
    }

    public static int boundedPlayerRadius(double radius) {
        return radius >= 1 && radius <= 12 && radius == Math.rint(radius) ? (int) radius : 0;
    }

    private static Object numericRadius(Object input, boolean ordinary) {
        return ordinary ? RuleExpressions.basicNumber(input) : RuleExpressions.numberOperand(input,
            (op,id,value) -> {
                if (Set.of("damage","applied-damage","entry-count").contains(id)) return id;
                throw new IllegalArgumentException("Connect a number for the range.");
            });
    }

    private static Map<String,Object> mobRange(Map<?,?> row, boolean ordinary) {
        Object raw = row.get("radius");
        checkMobRadiusDepth(raw, 1);
        Object radius;
        if (raw instanceof Number number) {
            int distance = boundedRadius(number.doubleValue());
            if (distance == 0) throw new IllegalArgumentException("Choose a range between 1 and 32 blocks.");
            radius = distance;
        } else if (raw instanceof Map<?,?> input && input.containsKey("text")) {
            var source = input.get("text");
            radius = Map.of("text",ordinary ? RuleExpressions.basicTextOperand(source) : RuleExpressions.textOperand(source));
        } else {
            radius = numericRadius(raw,ordinary);
        }
        return Map.of("kind","mobs-in-range","radius",radius,"position", ordinary
            ? RulePositions.normalizeItemLocation(row.get("position")) : RulePositions.normalize(row.get("position")));
    }

    private static void checkMobRadiusDepth(Object input, int depth) {
        if (depth > 14) throw new IllegalArgumentException("Use fewer nested blocks for the mob range.");
        if (input instanceof Map<?,?> map) for (var value : map.values()) checkMobRadiusDepth(value,depth+1);
        else if (input instanceof List<?> list) for (var value : list) checkMobRadiusDepth(value,depth+1);
    }

    public static int resolveMobRadius(Object input, java.util.function.ToDoubleFunction<Object> numbers,
                                       Function<Object,String> texts) {
        if (!(input instanceof Map<?,?> field) || !field.containsKey("text"))
            return boundedRadius(numbers.applyAsDouble(input));
        String text = texts.apply(field.get("text"));
        if (text == null || text.length() > 16 || !text.strip().matches("[0-9]{1,2}")) return 0;
        return boundedRadius(Integer.parseInt(text.strip()));
    }

    private static int boundedRadius(double radius) {
        return radius >= 1 && radius <= 32 && radius == Math.rint(radius) ? (int) radius : 0;
    }

    public static Map<String,Object> messageRecipients(Object raw, boolean ordinary) {
        if (raw instanceof Map<?,?> row) {
            if (Set.of("player","owner").contains(String.valueOf(row.get("kind")))) return Map.of("kind",row.get("kind"));
            if ("named-player".equals(row.get("kind"))) return Map.of("kind","named-player","name",ordinary
                ? RuleExpressions.basicTextOperand(row.get("name")) : RuleExpressions.textOperand(row.get("name")));
        }
        return ordinary ? basicSource(raw) : normalize(raw);
    }

    /** List sources common to the item-use and attached script runtimes. */
    public static Map<String,Object> basicSource(Object value) {
        if (value instanceof Map<?,?> row) {
            if (EFFECTS.equals(row.get("kind"))) return effects(row,true);
            if ("mobs-in-range".equals(row.get("kind"))) return mobRange(row,true);
            if ("players-in-range".equals(row.get("kind"))) return playerRange(row,true);
            if (SPLIT.equals(row.get("kind"))) return textSource(value,true,RuleExpressions::basicTextOperand);
        }
        var normalized = normalize(value);
        if (!Set.of("online-players","world-list","empty-list","list","mobs-in-range","players-in-range","players-in-world",RuleVariables.GET).contains(normalized.get("kind")))
            throw new IllegalArgumentException("Connect a list of players, mobs or worlds, an empty list, or a named list.");
        return normalized;
    }

    /** Clear saved lists or the writable drop list, never a read-only server query. */
    public static Map<String,Object> clearSource(Object raw) {
        var source = normalize(raw);
        String kind = (String)source.get("kind");
        if ("list".equals(kind) || RuleVariables.GET.equals(kind)
            || "event-list".equals(kind) && "items".equals(source.get("name"))) return source;
        throw new IllegalArgumentException("Connect Drops, a named list, or a list variable to Clear.");
    }

    static <E> List<E> resolve(Map<?,?> value, Map<String,List<E>> locals, Map<String,List<E>> event,
                              Function<Map<?,?>,Iterable<E>> query) {
        if ("empty-list".equals(value.get("kind"))) return List.of();
        if (Set.of("online-players","world-list").contains(value.get("kind")))
            return java.util.stream.StreamSupport.stream(query.apply(value).spliterator(), false).toList();
        if ("list".equals(value.get("kind"))) return locals.getOrDefault(value.get("name"),List.of());
        if ("event-list".equals(value.get("kind"))) return event.getOrDefault(value.get("name"),List.of());
        return java.util.stream.StreamSupport.stream(query.apply(value).spliterator(),false).limit(24).toList();
    }
}

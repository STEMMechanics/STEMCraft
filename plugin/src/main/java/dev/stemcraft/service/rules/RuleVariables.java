package dev.stemcraft.service.rules;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Typed values scoped to an event, a consumable activation, or a shared script instance. */
public final class RuleVariables {
    public static final String SET = "set-variable";
    public static final String UNSET = "unset-variable";
    public static final String IS_UNSET = "variable-is-unset";
    public static final String GET = "variable";
    public static final String TYPE = "variable-type";
    private final Map<String, Value> values;
    private final AliasFrame aliases;
    private record AliasFrame(Map<String, Value> values,AliasFrame parent) { }

    public RuleVariables() {
        this(new HashMap<>(),null);
    }

    private RuleVariables(Map<String, Value> values,AliasFrame aliases) {
        this.values = values;
        this.aliases = aliases;
    }

    RuleVariables withAliases(Map<String, Value> additions) {
        return new RuleVariables(values,new AliasFrame(new HashMap<>(additions),aliases));
    }

    private AliasFrame aliasFor(String name) {
        for (var frame = aliases; frame != null; frame = frame.parent())
            if (frame.values().containsKey(name)) return frame;
        return null;
    }

    public enum Type { NUMBER, TEXT, BOOLEAN, LIST, PLAYER, MOB, LOCATION, ENTITY, BLOCK, ITEM, WORLD, MATERIAL, CATEGORY }

    public record Value(Type type, Object data, String playerLabel) {
        public double number() {
            return type == Type.NUMBER ? ((Number) data).doubleValue() : Double.NaN;
        }
        public boolean truth() {
            return type == Type.BOOLEAN && Boolean.TRUE.equals(data);
        }
    }

    public static String name(Object raw) {
        if (raw instanceof String text && text.strip().matches("[a-zA-Z][a-zA-Z0-9_-]{0,23}"))
            return text.strip().toLowerCase(Locale.ROOT);
        throw new IllegalArgumentException("Start a variable name with a letter. Use up to 24 letters, numbers, dashes or underscores.");
    }

    public static Value number(double value) {
        return Double.isFinite(value) ? new Value(Type.NUMBER, value, null) : null;
    }

    public static Value text(String value) {
        return value == null ? null : new Value(Type.TEXT, value, null);
    }

    public static Value location(RulePositions.Point location) {
        return location == null ? null : new Value(Type.LOCATION,location,null);
    }

    public RulePositions.Point location(String name) {
        Value value = get(name);
        return value != null && value.type() == Type.LOCATION ? (RulePositions.Point)value.data() : null;
    }

    public static Value bool(boolean value) {
        return new Value(Type.BOOLEAN, value, null);
    }

    public static Value list(List<?> entries) {
        return new Value(Type.LIST, entries instanceof ConsumableScriptInterpreter.DropList<?> ? entries : List.copyOf(entries), null);
    }

    public static Value player(Object player, String label) {
        return player == null ? null : new Value(Type.PLAYER, player, label);
    }

    public static Value mob(org.bukkit.entity.Entity entity) {
        return entity == null ? null : new Value(Type.MOB,entity,entity.getName());
    }

    public Value get(String name) {
        var scope = aliasFor(name);
        return scope == null ? values.get(name) : scope.values().get(name);
    }

    public void set(String name, Value value) {
        var scope = aliasFor(name);
        if (scope != null) scope.values().put(name,value);
        else if (value == null) values.remove(name);
        else values.put(name, value);
    }

    /** Stable scalar snapshot for attached mobs; world/object instances remain runtime only. */
    Map<String,Value> scalarValues() {
        var scalars = new java.util.TreeMap<String,Value>();
        values.forEach((name,value) -> {
            if (value != null && java.util.Set.of(Type.TEXT,Type.NUMBER,Type.BOOLEAN).contains(value.type()))
                scalars.put(name,value);
        });
        return scalars;
    }

    /** Freeze pending drop entries when their event ends; never keep its mutation callbacks. */
    void detachEventLists() {
        values.replaceAll((name, value) -> {
            if (value.type() != Type.LIST || !(value.data() instanceof List<?> list)) return value;
            if (!(list instanceof ConsumableScriptInterpreter.DropList<?>)
                && list.stream().noneMatch(entry -> entry instanceof ConsumableScriptInterpreter.Entry<?> item
                    && (item.scale() != null || item.setAmount() != null))) return value;
            return list(list.stream().map(entry -> entry instanceof ConsumableScriptInterpreter.Entry<?> item
                ? detachedEntry(item) : entry).toList());
        });
    }

    private static <P> ConsumableScriptInterpreter.Entry<P> detachedEntry(ConsumableScriptInterpreter.Entry<P> item) {
        if (item.scale() == null && item.setAmount() == null) return item;
        int amount = item.count() == null ? 0 : item.count().getAsInt();
        return new ConsumableScriptInterpreter.Entry<>(item.player(),item.material(),
            item.count() == null ? null : () -> amount,null,item.point(),item.world(),null,item.mob());
    }

    public boolean isUnset(String name) {
        return get(name) == null;
    }

    public void unset(String name) {
        set(name, null);
    }

    public String type(String name) {
        Value value = get(name);
        return value == null ? "unset" : value.type().name().toLowerCase(Locale.ROOT);
    }

    public double number(String name) {
        Value value = get(name);
        return value == null ? Double.NaN : value.number();
    }

    public boolean truth(String name) {
        Value value = get(name);
        return value != null && value.truth();
    }

    public String textValue(String name) {
        return display(get(name));
    }

    public static String display(Value value) {
        if (value == null) return null;
        return switch (value.type()) {
            case NUMBER -> BigDecimal.valueOf(value.number()).stripTrailingZeros().toPlainString();
            case TEXT, BOOLEAN, WORLD, MATERIAL, CATEGORY -> value.data().toString();
            case LOCATION -> {
                var point = (RulePositions.Point)value.data();
                yield "x: "+display(number(point.x()))+", y: "+display(number(point.y()))+", z: "+display(number(point.z()));
            }
            case PLAYER, MOB, ENTITY, BLOCK, ITEM -> value.playerLabel();
            case LIST -> {
                int size = ((List<?>)value.data()).size();
                yield "[" + size + (size == 1 ? " entry]" : " entries]");
            }
        };
    }

    /** Values available in simpler item-use profiles as well as the generic workspace. */
    public static Map<String,Object> basicOperand(Object raw) {
        if (raw instanceof String literal && literal.length() <= 512) return Map.of("kind","text","value",literal);
        if (!(raw instanceof Map<?,?> value)) throw new IllegalArgumentException("Connect a value to this block.");
        String kind = String.valueOf(value.get("kind"));
        Object input = value.get("value");
        return switch (kind) {
            case "mob-reference" -> Map.of("kind",kind,"value",RuleMobActions.reference(input));
            case GET, TYPE -> Map.of("kind",kind,"name",name(value.get("name")));
            case "position" -> Map.of("kind",kind,"value",RulePositions.normalizeItemLocation(input));
            case "number" -> Map.of("kind",kind,"value",RuleExpressions.basicNumber(input));
            case "text" -> Map.of("kind","text","value",RuleExpressions.basicTextOperand(input));
            case "literal", "category" -> {
                if (!(input instanceof String text) || text.length() > 512)
                    throw new IllegalArgumentException("Use text up to 512 characters.");
                yield Map.of("kind","text","value",text);
            }
            case "condition" -> {
                if (!(input instanceof Map<?,?> condition) || !java.util.Set.of("random-chance","has-respawn-point","variable-truth",IS_UNSET,"boolean","is-player-online","is-player-crouching","number-compare","text-equals","position-compare",RuleExpressions.LOCATION_SOLID,RuleExpressions.CAN_PLAYER_STAND,RuleExpressions.HAS_EFFECT,
                    RuleListValues.CONTAINS_TEXT,RuleListValues.ANY_IN,RuleListValues.ALL_IN).contains(String.valueOf(condition.get("op"))))
                    throw new IllegalArgumentException("Connect a supported item condition.");
                String op = String.valueOf(condition.get("op"));
                if (RuleExpressions.LOCATION_SOLID.equals(op) || RuleExpressions.CAN_PLAYER_STAND.equals(op)) yield Map.of("kind",kind,"value",
                    Map.of("op",op,"position",RulePositions.normalizeItemLocation(condition.get("position"))));
                if ("position-compare".equals(op)) yield Map.of("kind",kind,"value",RulePositions.normalizeItemComparison(condition));
                if ("text-equals".equals(op)) yield Map.of("kind",kind,"value",RuleExpressions.basicTextCompare(condition));
                if ("random-chance".equals(op)) yield Map.of("kind",kind,"value",Map.of("op",op,
                    "percent",RuleExpressions.basicNumber(condition.get("percent"))));
                if ("number-compare".equals(op)) yield Map.of("kind",kind,"value",RuleExpressions.basicNumberCompare(condition));
                if ("variable-truth".equals(op) || IS_UNSET.equals(op)) yield Map.of("kind",kind,"value", Map.of("op",op,"name",name(condition.get("name"))));
                if ("boolean".equals(op) && condition.get("value") instanceof Boolean supplied)
                    yield Map.of("kind",kind,"value",Map.of("op",op,"value",supplied));
                if ("has-respawn-point".equals(op)) yield Map.of("kind",kind,"value",Map.of("op",op));
                if (RuleListValues.membershipOp(op)) yield Map.of("kind",kind,"value",RuleListValues.membership(condition,true));
                if (RuleExpressions.HAS_EFFECT.equals(op)) yield Map.of("kind",kind,"value",RuleExpressions.itemHasEffect(condition));
                if ("is-player-crouching".equals(op))
                    yield Map.of("kind",kind,"value",Map.of("op",op,"player",
                        RuleExpressions.itemCrouchPlayer(condition.get("player"))));
                if ("is-player-online".equals(op))
                    yield Map.of("kind",kind,"value",Map.of("op",op,"name",
                        RuleExpressions.basicOnlineNameOperand(condition.get("name"))));
                throw new IllegalArgumentException("Connect a Boolean value.");
            }
            case "object" -> {
                if (!(input instanceof Map<?,?> object) || !"player".equals(object.get("kind")))
                    throw new IllegalArgumentException("Connect the player from this item event here.");
                yield Map.of("kind",kind,"value",Map.of("kind","player"));
            }
            case "list-value" -> Map.of("kind",kind,"value",RuleListValues.basicSource(input));
            default -> throw new IllegalArgumentException("Use number, text, Boolean, list, player, or variable here.");
        };
    }
}

package dev.stemcraft.service.rules;

import java.util.Map;

/** Bounded, composable boolean operators shared by rule domains. */
final class RuleExpressions {
    private static final int MAX_DEPTH = 7;
    private RuleExpressions() { }

    @FunctionalInterface interface ValueNormalizer {
        Object normalize(String op, String reporter, Object input);
    }
    @FunctionalInterface interface NumberLookup {
        double value(Map<?,?> reporter);
    }
    @FunctionalInterface interface ObjectTextLookup {
        String value(String property, String object);
    }
    @FunctionalInterface interface Comparison {
        boolean compare(String op, String reporter, Object value);
    }

    static Map<String, Object> normalize(Object input, ValueNormalizer values) {
        return normalize(input, values, 1);
    }
    private static Map<String, Object> normalize(Object input, ValueNormalizer values, int depth) {
        if (!(input instanceof Map<?, ?> expr) || depth > MAX_DEPTH)
            throw new IllegalArgumentException("The condition is missing or has too many nested operators.");
        String op = String.valueOf(expr.get("op"));
        if ("and".equals(op) || "or".equals(op)) {
            return Map.of("op", op, "left", normalize(expr.get("left"), values, depth + 1),
                "right", normalize(expr.get("right"), values, depth + 1));
        }
        if ("not".equals(op)) return Map.of("op",op,"left",normalize(expr.get("left"),values,depth + 1));
        if ("position-compare".equals(op))
            return Map.of("op",op,"relation",equality(expr.get("relation")),
                "left",RulePositions.normalize(expr.get("left")),"right",RulePositions.normalize(expr.get("right")));
        if ("number-compare".equals(op)) {
            String relation = String.valueOf(expr.get("relation"));
            if (!java.util.Set.of("lt","lte","eq","ne","gte","gt").contains(relation))
                throw new IllegalArgumentException("Choose a number comparison.");
            return Map.of("op",op,"relation",relation,
                "left",numberOperand(expr.get("left"),values),"right",numberOperand(expr.get("right"),values));
        }
        if ("text-equals".equals(op)) {
            return Map.of("op",op,"relation",expr.containsKey("relation") ? equality(expr.get("relation")) : "eq","left",textOperand(expr.get("left")),"right",textOperand(expr.get("right")));
        }
        if ("has-item".equals(op)) return Map.of("op",op,"material",itemId(expr.get("material")));
        if ("entity-kind".equals(op)) {
            if (!(expr.get("entity") instanceof Map<?,?> entity) || !"damager".equals(entity.get("kind"))
                || !java.util.Set.of("mob","player").contains(String.valueOf(expr.get("value"))))
                throw new IllegalArgumentException("Connect an entity and choose mob or player.");
            return Map.of("op",op,"entity",Map.of("kind","damager"),"value",expr.get("value"));
        }
        if (!"is".equals(op) && !"category".equals(op)) throw new IllegalArgumentException("Choose a comparison.");
        String reporter = String.valueOf(expr.get("source"));
        return Map.of("op", op, "source", reporter, "value", values.normalize(op, reporter, expr.get("value")));
    }

    private static String equality(Object raw) {
        if ("eq".equals(raw)) return "eq";
        if ("ne".equals(raw)) return "ne";
        throw new IllegalArgumentException("Choose equals or does not equal.");
    }

    static String itemId(Object raw) {
        String id = String.valueOf(raw).strip().toLowerCase(java.util.Locale.ROOT);
        if (id.matches("stemcraft:[a-z0-9_][a-z0-9_-]{0,63}")) return id;
        if (id.startsWith("minecraft:")) id = id.substring("minecraft:".length());
        var material = id.matches("[a-z0-9_]{1,64}") ? org.bukkit.Material.getMaterial(id.toUpperCase(java.util.Locale.ROOT)) : null;
        if (material == null || !material.isItem() || material.isAir() || material.isLegacy())
            throw new IllegalArgumentException("Use an item ID such as apple or stemcraft:apple_pie.");
        return id;
    }

    static Object textOperand(Object raw) {
        if (raw instanceof Map<?,?> query) {
            Object property = query.get("property"), kind = query.get("kind");
            if ("event".equals(property) && "cause".equals(kind))
                return Map.of("property",property,"kind",kind);
            if ("held-item".equals(property) && ("main".equals(kind) || "off".equals(kind)))
                return Map.of("property",property,"kind",kind);
            if ("world".equals(property) && kind instanceof String id && java.util.Set.of("name","dimension","biome","weather").contains(id))
                return Map.of("property",property,"kind",kind);
        }
        if (raw instanceof String text && text.length() <= 100) return text;
        if (raw instanceof Map<?,?> value && value.get("property") instanceof String property
            && java.util.Set.of("name","type").contains(property)
            && value.get("kind") instanceof String kind && java.util.Set.of("block","tool","player","damager").contains(kind))
            return Map.of("property",property,"kind",kind);
        throw new IllegalArgumentException("Connect text, a name or a type to both sides of the text comparison.");
    }

    static String textValue(Object operand, ObjectTextLookup objects) {
        if (operand instanceof String text) return text;
        var value = (Map<?,?>) operand;
        return objects.value(String.valueOf(value.get("property")),String.valueOf(value.get("kind")));
    }

    static Object numberOperand(Object raw, ValueNormalizer values) { return numberOperand(raw, values, 1); }

    private static Object numberOperand(Object raw, ValueNormalizer values, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("Use at most seven nested maths blocks.");
        if (raw instanceof Number n && Double.isFinite(n.doubleValue()) && Math.abs(n.doubleValue()) <= 100000)
            return n.doubleValue();
        if (raw instanceof Map<?,?> reporter && reporter.get("reporter") instanceof String id) {
            if ("item-count".equals(id)) return Map.of("reporter",id,"material",itemId(reporter.get("material")));
            if ("round".equals(id)) {
                String mode = String.valueOf(reporter.get("mode"));
                if (!java.util.Set.of("nearest","up","down").contains(mode)) throw new IllegalArgumentException("Choose a rounding mode.");
                return Map.of("reporter",id,"mode",mode,"value",numberOperand(reporter.get("value"),values,depth+1));
            }
            if ("arithmetic".equals(id)) {
                String operator = String.valueOf(reporter.get("operator"));
                if (!java.util.Set.of("add","subtract","multiply","divide","remainder").contains(operator))
                    throw new IllegalArgumentException("Choose a maths operator.");
                return Map.of("reporter",id,"operator",operator,"left",numberOperand(reporter.get("left"),values,depth+1),
                    "right",numberOperand(reporter.get("right"),values,depth+1));
            }
            if ("distance".equals(id)) return Map.of("reporter",id,"left",RulePositions.normalize(reporter.get("left")),
                "right",RulePositions.normalize(reporter.get("right")));
            if ("coordinate".equals(id)) return Map.of("reporter",id,
                "axis",RulePositions.axis(reporter.get("axis")),"position",RulePositions.normalize(reporter.get("position")));
            return Map.of("reporter", values.normalize("number-compare", id, null));
        }
        throw new IllegalArgumentException("Put a number or a number value on both sides of the comparison.");
    }

    static double numberValue(Object operand, NumberLookup numbers) {
        if (operand instanceof Number n) return n.doubleValue();
        var reporter = (Map<?,?>) operand;
        if ("round".equals(reporter.get("reporter"))) {
            double value = numberValue(reporter.get("value"),numbers);
            return switch (String.valueOf(reporter.get("mode"))) {
                case "up" -> Math.ceil(value);
                case "down" -> Math.floor(value);
                default -> Math.abs(value) >= 0x1.0p52 ? value : Math.floor(value + 0.5);
            };
        }
        if ("arithmetic".equals(reporter.get("reporter"))) {
            double left = numberValue(reporter.get("left"),numbers), right = numberValue(reporter.get("right"),numbers);
            double result = switch (String.valueOf(reporter.get("operator"))) {
                case "add" -> left + right;
                case "subtract" -> left - right;
                case "multiply" -> left * right;
                case "divide" -> left / right;
                default -> left % right;
            };
            return Double.isFinite(result) ? result : Double.NaN;
        }
        return numbers.value(reporter);
    }

    private static boolean numeric(Map<?,?> expr, NumberLookup numbers) {
        double left = numberValue(expr.get("left"),numbers), right = numberValue(expr.get("right"),numbers);
        if (!Double.isFinite(left) || !Double.isFinite(right)) return false;
        return switch (String.valueOf(expr.get("relation"))) {
            case "lt" -> left < right;
            case "lte" -> left <= right;
            case "eq" -> left == right;
            case "ne" -> left != right;
            case "gte" -> left >= right;
            case "gt" -> left > right;
            default -> false;
        };
    }

    /** Evaluate only normalized data, short-circuiting compound tests. */
    static boolean test(Map<?, ?> expr, Comparison comparison) {
        return test(expr, comparison, ignored -> Double.NaN);
    }

    static boolean test(Map<?, ?> expr, Comparison comparison, NumberLookup numbers) {
        return test(expr,comparison,numbers,(property,object) -> null);
    }

    static boolean test(Map<?, ?> expr, Comparison comparison, NumberLookup numbers, ObjectTextLookup objects) {
        return test(expr,comparison,numbers,objects,position -> null);
    }

    static boolean test(Map<?, ?> expr, Comparison comparison, NumberLookup numbers, ObjectTextLookup objects,
                        java.util.function.Function<Map<?,?>,RulePositions.Point> positions) {
        String op = String.valueOf(expr.get("op"));
        return switch (op) {
            case "and" -> test((Map<?, ?>) expr.get("left"), comparison, numbers, objects,positions) && test((Map<?, ?>) expr.get("right"), comparison, numbers, objects,positions);
            case "or" -> test((Map<?, ?>) expr.get("left"), comparison, numbers, objects,positions) || test((Map<?, ?>) expr.get("right"), comparison, numbers, objects,positions);
            case "not" -> !test((Map<?, ?>) expr.get("left"),comparison,numbers,objects,positions);
            case "position-compare" -> {
                var left = positions.apply((Map<?,?>)expr.get("left"));
                var right = positions.apply((Map<?,?>)expr.get("right"));
                yield left != null && right != null && (left.samePosition(right) != "ne".equals(expr.get("relation")));
            }
            case "text-equals" -> {
                String left = textValue(expr.get("left"),objects), right = textValue(expr.get("right"),objects);
                yield left != null && right != null && (left.equals(right) != "ne".equals(expr.get("relation")));
            }
            case "number-compare" -> numeric(expr,numbers);
            case "has-item" -> numbers.value(Map.of("reporter","item-count","material",expr.get("material"))) > 0;
            default -> comparison.compare(op, String.valueOf(expr.get("source")), expr.get("value"));
        };
    }
}

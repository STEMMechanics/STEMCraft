package dev.stemcraft.service.rules;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

/** Text operations over code points (not UTF-16 indices), with bounded output. */
final class RuleTextOperations {
    private static final int MAX = 512;
    static final Set<String> TEXT = Set.of("uppercase","lowercase","trim","title-case","substring","character-at","join","number-as-text");
    static final Set<String> NUMBER = Set.of("text-length","find-text");

    private RuleTextOperations() { }

    static Map<String,Object> normalize(Map<?,?> node, String id, boolean numeric,
                                       Function<Object,Object> text, Function<Object,Object> number) {
        String key = numeric ? "reporter" : "text-op";
        return switch (id) {
            case "number-as-text" -> Map.of(key,id,"number",number.apply(node.get("number")));
            case "join" -> Map.of(key,id,"text",text.apply(node.get("text")),"other",text.apply(node.get("other")));
            case "find-text" -> Map.of(key,id,"text",text.apply(node.get("text")),"search",text.apply(node.get("search")));
            case "substring" -> Map.of(key,id,"text",text.apply(node.get("text")),
                "start",number.apply(node.get("start")),"end",number.apply(node.get("end")));
            case "character-at" -> Map.of(key,id,"text",text.apply(node.get("text")),"index",number.apply(node.get("index")));
            default -> Map.of(key,id,"text",text.apply(node.get("text")));
        };
    }

    static String text(Map<?,?> node, String id, Function<Object,String> text, ToDoubleFunction<Object> number) {
        if ("number-as-text".equals(id)) {
            double value = number.applyAsDouble(node.get("number"));
            return Double.isFinite(value) ? BigDecimal.valueOf(value).stripTrailingZeros().toPlainString() : null;
        }
        String input = bound(text.apply(node.get("text")));
        if (input == null) return null;
        return switch (id) {
            case "trim" -> input.strip();
            case "uppercase" -> bound(input.toUpperCase(Locale.ROOT));
            case "lowercase" -> bound(input.toLowerCase(Locale.ROOT));
            case "title-case" -> title(input);
            case "join" -> {
                String other = bound(text.apply(node.get("other")));
                yield other == null ? null : bound(input + other);
            }
            case "substring" -> {
                int[] points = input.codePoints().toArray();
                int from = Math.clamp(index(number.applyAsDouble(node.get("start"))) - 1,-1,points.length);
                int to = Math.clamp(index(number.applyAsDouble(node.get("end"))),0,points.length);
                yield from < 0 || from >= to ? "" : new String(points,from,to-from);
            }
            case "character-at" -> {
                int[] points = input.codePoints().toArray();
                int at = index(number.applyAsDouble(node.get("index"))) - 1;
                yield at < 0 || at >= points.length ? "" : new String(points,at,1);
            }
            default -> null;
        };
    }

    static double number(Map<?,?> node, String id, Function<Object,String> text) {
        String input = bound(text.apply(node.get("text")));
        if (input == null) return Double.NaN;
        if ("text-length".equals(id)) return input.codePointCount(0,input.length());
        String search = bound(text.apply(node.get("search")));
        if (search == null) return Double.NaN;
        if (search.isEmpty()) return 0;
        int[] points = input.codePoints().toArray(), needle = search.codePoints().toArray();
        for (int i=0; i<=points.length-needle.length; i++)
            if (Arrays.equals(points,i,i+needle.length,needle,0,needle.length)) return i+1;
        return 0;
    }

    private static int index(double value) {
        return Double.isFinite(value) && value >= 1 ? (int)Math.min(MAX+1,value) : 0;
    }

    private static String bound(String text) {
        if (text == null) return null;
        return text.codePointCount(0,text.length()) > MAX ? text.substring(0,text.offsetByCodePoints(0,MAX)) : text;
    }

    private static String title(String input) {
        StringBuilder out = new StringBuilder(input.length());
        boolean start = true;
        int wordLetters = 0;
        for (int cp : input.toLowerCase(Locale.ROOT).codePoints().toArray()) {
            out.appendCodePoint(start ? Character.toTitleCase(cp) : cp);
            int type = Character.getType(cp);
            if (Character.isLetterOrDigit(cp)) {
                wordLetters++;
                start = false;
            } else if (cp == 39 || cp == 0x2019) {
                // Keep contractions intact, but capitalize names like O’Neil.
                start = wordLetters == 1;
            } else if (type != Character.NON_SPACING_MARK && type != Character.COMBINING_SPACING_MARK) {
                wordLetters = 0;
                start = true;
            }
        }
        return bound(out.toString());
    }
}

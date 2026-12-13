package dev.stemcraft.api.service.rules;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Optional editor-only stack positions, disconnected Blockly drafts, variable names and result labels. Never compile these as rules. */
public final class ScriptWorkspaceLayout {
    public static final String KEY = "editor-layout";
    private static final int MAX_STACKS = 160;
    private static final int MAX_DEPTH = 48;
    private static final Set<String> BLOCK_KEYS = Set.of("type", "fields", "extraState", "inputs", "next");

    private ScriptWorkspaceLayout() { }

    public static Map<String,Object> fromWorkspace(Object raw) {
        if (raw instanceof List<?> roots && roots.size() == 1 && roots.getFirst() instanceof Map<?,?> root
            && root.containsKey(KEY)) return normalize(root.get(KEY));
        return Map.of();
    }

    public static Map<String,Object> normalize(Object raw) {
        if (!(raw instanceof Map<?,?> layout) || !Set.of("stacks","drafts","variables","result-labels").containsAll(layout.keySet()))
            throw invalid();
        var result = new LinkedHashMap<String,Object>();
        if (layout.containsKey("stacks")) {
            if (!(layout.get("stacks") instanceof Map<?,?> positions) || positions.size() > MAX_STACKS) throw invalid();
            var stacks = new LinkedHashMap<String,Object>();
            positions.forEach((key,value) -> {
                if (!(key instanceof String id) || !id.matches("[A-Za-z0-9_.:/-]{1,180}")) throw invalid();
                stacks.put(id, position(value));
            });
            if (!stacks.isEmpty()) result.put("stacks", stacks);
        }
        if (layout.containsKey("drafts")) {
            if (!(layout.get("drafts") instanceof List<?> rows) || rows.size() > MAX_STACKS) throw invalid();
            var drafts = new ArrayList<Map<String,Object>>();
            int[] budget = {1024, 32_768};
            for (var row : rows) {
                if (!(row instanceof Map<?,?> draft) || !draft.keySet().equals(Set.of("x","y","block"))) throw invalid();
                var pos = position(Map.of("x", coordinate(draft.get("x")), "y", coordinate(draft.get("y"))));
                drafts.add(Map.of("x",pos.get("x"),"y",pos.get("y"),"block",block(draft.get("block"),0,budget)));
            }
            if (!drafts.isEmpty()) result.put("drafts", List.copyOf(drafts));
        }
        if (layout.containsKey("variables")) {
            if (!(layout.get("variables") instanceof List<?> names) || names.size() > 320) throw invalid();
            var variables = new java.util.TreeSet<String>();
            for (var value : names) {
                if (!(value instanceof String name) || !name.matches("[a-z][a-z0-9_-]{0,23}")) throw invalid();
                variables.add(name);
            }
            if (!variables.isEmpty()) result.put("variables", List.copyOf(variables));
        }
        if (layout.containsKey("result-labels")) {
            if (!(layout.get("result-labels") instanceof Map<?,?> labels) || labels.size() > 1024) throw invalid();
            var names = new LinkedHashMap<String,Object>();
            labels.forEach((key,value) -> {
                if (!(key instanceof String id) || !id.matches("(spawn|event):[A-Za-z0-9_.:/-]{1,170}")
                    || !(value instanceof String label) || label.isBlank() || label.length() > 48
                    || label.chars().anyMatch(ch -> ch < 32 || ch == 127)) throw invalid();
                names.put(id, label);
            });
            if (!names.isEmpty()) result.put("result-labels",names);
        }
        return result;
    }

    private static Map<String,Object> position(Object raw) {
        if (!(raw instanceof Map<?,?> pos) || !pos.keySet().equals(Set.of("x","y"))) throw invalid();
        return Map.of("x", coordinate(pos.get("x")), "y", coordinate(pos.get("y")));
    }

    private static double coordinate(Object value) {
        if (value instanceof Number n && Double.isFinite(n.doubleValue()) && Math.abs(n.doubleValue()) <= 100_000)
            return n.doubleValue();
        throw invalid();
    }

    private static Map<String,Object> block(Object raw,int depth,int[] budget) {
        if (depth > MAX_DEPTH || --budget[0] < 0 || !(raw instanceof Map<?,?> data)
            || !BLOCK_KEYS.containsAll(data.keySet()) || !(data.get("type") instanceof String type)
            || !type.matches("[A-Za-z0-9_.:/-]{1,160}")) throw invalid();
        var clean = new LinkedHashMap<String,Object>();
        clean.put("type", type);
        if (data.containsKey("fields")) {
            if (!(data.get("fields") instanceof Map<?,?> fields)) throw invalid();
            clean.put("fields", plain(fields,0,budget));
        }
        if (data.containsKey("extraState")) clean.put("extraState",plain(data.get("extraState"),0,budget));
        if (data.containsKey("inputs")) {
            if (!(data.get("inputs") instanceof Map<?,?> inputs) || inputs.size() > 48) throw invalid();
            var sanitized = new LinkedHashMap<String,Object>();
            inputs.forEach((key,value) -> sanitized.put(key(key), connection(value,depth,budget)));
            clean.put("inputs",sanitized);
        }
        if (data.containsKey("next")) clean.put("next",connection(data.get("next"),depth,budget));
        return clean;
    }

    private static Map<String,Object> connection(Object raw,int depth,int[] budget) {
        if (!(raw instanceof Map<?,?> data) || data.isEmpty() || !Set.of("block","shadow").containsAll(data.keySet())) throw invalid();
        var clean = new LinkedHashMap<String,Object>();
        data.forEach((key,value) -> clean.put((String) key,block(value,depth+1,budget)));
        return clean;
    }

    private static Object plain(Object raw,int depth,int[] budget) {
        if (depth > 10 || --budget[0] < 0 || (budget[1] -= 8) < 0) throw invalid();
        if (raw instanceof String s && s.length() <= 2048 && (budget[1] -= s.length()) >= 0) return s;
        if (raw instanceof Boolean || raw instanceof Number n && Double.isFinite(n.doubleValue())) return raw;
        if (raw instanceof List<?> list && list.size() <= 96)
            return list.stream().map(value -> plain(value,depth+1,budget)).toList();
        if (raw instanceof Map<?,?> map && map.size() <= 96) {
            var result = new LinkedHashMap<String,Object>();
            map.forEach((k,v) -> {
                String id = key(k);
                if ((budget[1] -= id.length()) < 0) throw invalid();
                result.put(id,plain(v,depth+1,budget));
            });
            return result;
        }
        throw invalid();
    }

    private static String key(Object value) {
        if (!(value instanceof String k) || !k.matches("[A-Za-z0-9_.:/-]{1,160}")
            || Set.of("__proto__","constructor","prototype").contains(k)) throw invalid();
        return k;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("The ScriptBlocks canvas layout is invalid or too large.");
    }
}

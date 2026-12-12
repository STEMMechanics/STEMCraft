package dev.stemcraft.service.rules;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Script-local command blocks. Expansion happens before the ordinary event validator. */
final class ScriptProcedures {
    static final String DEFINITIONS = "procedures";
    static final String CALL = "call-procedure";
    static final String ID = "procedure";
    static final String CHILDREN = "children";
    private static final int LIMIT = 6;

    record Definition(String id, String name, List<?> body) { }

    private ScriptProcedures() { }

    static String identifier(Object raw) {
        if (raw instanceof String id && id.matches("[a-z0-9-]{1,40}")) return id;
        throw new IllegalArgumentException("This My Block has an invalid ID.");
    }

    static List<Definition> read(Object raw) {
        if (!(raw instanceof List<?> rows) || rows.size() > LIMIT)
            throw new IllegalArgumentException("Create at most " + LIMIT + " My Blocks.");
        List<Definition> definitions = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (Object row : rows) {
            if (!(row instanceof Map<?, ?> definition) || !(definition.get("name") instanceof String name)
                || name.isBlank() || name.length() > 32 || name.codePoints().anyMatch(Character::isISOControl)
                || !(definition.get(CHILDREN) instanceof List<?> body))
                throw new IllegalArgumentException("Give each My Block a name of up to 32 characters and a body.");
            String id = identifier(definition.get("id"));
            if (!ids.add(id) || !names.add(name.trim().toLowerCase(Locale.ROOT)))
                throw new IllegalArgumentException("Each My Block needs a unique name and ID.");
            definitions.add(new Definition(id, name.trim(), body));
        }
        return List.copyOf(definitions);
    }

    static List<?> expand(List<?> roots, List<Definition> definitions, int maxBlocks, int maxDepth) {
        Map<String, Definition> byId = new LinkedHashMap<>();
        for (Definition definition : definitions) byId.put(definition.id(), definition);
        // Verify even unused definitions. A later edit can call any of them.
        for (Definition definition : definitions)
            expand(definition.body(), byId, new HashSet<>(Set.of(definition.id())), maxBlocks, maxDepth, 1, new int[1]);
        return expand(roots, byId, new HashSet<>(), maxBlocks, maxDepth, 1, new int[1]);
    }

    private static List<?> expand(List<?> rows, Map<String, Definition> definitions, Set<String> chain,
                                  int maxBlocks, int maxDepth, int depth, int[] work) {
        if (!rows.isEmpty() && depth > maxDepth)
            throw new IllegalArgumentException("My Blocks would make this script too deeply nested.");
        List<Object> expanded = new ArrayList<>();
        for (Object row : rows) {
            if (++work[0] > maxBlocks * 2)
                throw new IllegalArgumentException("My Blocks would make this script too large.");
            if (!(row instanceof Map<?, ?> node)) throw new IllegalArgumentException("Choose a block.");
            if (CALL.equals(node.get("type"))) {
                String id = identifier(node.get(ID));
                Definition definition = definitions.get(id);
                if (definition == null) throw new IllegalArgumentException("Choose a My Block that still exists.");
                if (!chain.add(id)) throw new IllegalArgumentException("My Blocks cannot call themselves, even through another block.");
                expanded.addAll(expand(definition.body(), definitions, chain, maxBlocks, maxDepth, depth, work));
                chain.remove(id);
            } else {
                Map<Object, Object> copy = new LinkedHashMap<>(node);
                copy.remove(DEFINITIONS);
                for (String branch : List.of(CHILDREN, "otherwise")) {
                    if (copy.get(branch) instanceof List<?> children)
                        copy.replace(branch, expand(children, definitions, chain, maxBlocks, maxDepth, depth + 1, work));
                }
                expanded.add(copy);
            }
        }
        return List.copyOf(expanded);
    }
}

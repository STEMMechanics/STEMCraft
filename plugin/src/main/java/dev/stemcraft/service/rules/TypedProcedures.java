package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.rules.RuleBlock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Compile-time lowering for typed procedure frames. These internal nodes never appear in saved YAML. */
final class TypedProcedures {
    static final String CALL = ScriptProcedures.CALL;
    static final String PARAMETER = "procedure-parameter";
    static final String RETURN = "return-procedure";
    static final String EXEC_CALL = "@procedure-call";
    static final String EXEC_RETURN = "@procedure-return";
    static final String EXEC_EVAL = "@procedure-evaluate";
    private static final Set<String> TYPES = Set.of("number", "text", "boolean", "list", "location", "player", "mob",
        "entity", "block", "item", "world", "material", "category");
    private static final int MAX_WORK = 240;

    record Slot(String name, String type) { }
    private record Definition(List<?> body, Map<String, Slot> slots, String result) { }
    record Operand(String type, Object expression, List<Binding> bindings) { }
    record Binding(String name, Call call) { }
    record Call(String result, Map<String, Operand> arguments, List<?> body) { }
    record Eval(Map<?, ?> block, List<Binding> bindings) { }
    record Returns(Operand value) { }
    record Program(List<?> blocks, Map<String, Object> authoredArgs, List<?> authoredChildren) { }
    record CheckedOperand(String type,Object expression,List<CheckedBinding> bindings) { }
    record CheckedCall(String result, Map<String, CheckedOperand> arguments, List<RuleBlock> body) { }
    record CheckedBinding(String name, CheckedCall call) { }

    private final Map<String, Definition> definitions = new LinkedHashMap<>();
    private int work;
    private int nextSlot;
    private TypedProcedures() { }

    static boolean applicable(Map<?, ?> root) {
        return root.get(ScriptProcedures.DEFINITIONS) instanceof List<?> list && list.stream()
            .anyMatch(raw -> raw instanceof Map<?, ?> def && (def.containsKey("parts") || def.containsKey("returnType")));
    }

    static Program compile(Map<?, ?> root) {
        if (!(root.get("seconds") instanceof Number seconds) || seconds.intValue() < 1
            || seconds.intValue() > 60 || seconds.doubleValue() != seconds.intValue())
            throw invalid("Set the consumable script duration to 1–60 seconds.");
        var compiler = new TypedProcedures();
        var definitions = ScriptProcedures.read(root.get(ScriptProcedures.DEFINITIONS));
        var rawDefinitions = rows(root.get(ScriptProcedures.DEFINITIONS));
        var preserved = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < definitions.size(); i++) {
            var definition = definitions.get(i);
            var raw = (Map<?, ?>) rawDefinitions.get(i);
            var parts = new ArrayList<Map<String, Object>>();
            var slots = new LinkedHashMap<String, Slot>();
            var names = new HashSet<String>();
            for (Object part : optionalRows(raw.get("parts"))) {
                if (parts.size() >= 12 || !(part instanceof Map<?, ?> element))
                    throw invalid("Use at most 12 label and input parts in a My Block.");
                if ("label".equals(element.get("kind"))) {
                    parts.add(Map.of("kind", "label", "text", label(element.get("text"))));
                } else if ("input".equals(element.get("kind"))) {
                    String id = ScriptProcedures.identifier(element.get("id"));
                    String name = label(element.get("name"));
                    String type = type(element.get("type"));
                    if (slots.containsKey(id) || !names.add(name.toLowerCase(java.util.Locale.ROOT)))
                        throw invalid("My Block inputs need different names and IDs.");
                    slots.put(id, new Slot(compiler.alias(), type));
                    parts.add(Map.of("kind", "input", "id", id, "name", name, "type", type));
                } else throw invalid("Choose a label or a typed My Block input.");
            }
            String result = raw.containsKey("returnType") ? type(raw.get("returnType")) : null;
            var body = rows(clean(definition.body(), 0, new int[1]));
            if (result != null && !containsReturn(body))
                throw invalid("Add a Return block to this My Block or remove its return type.");
            compiler.definitions.put(definition.id(), new Definition(body, java.util.Collections.unmodifiableMap(new LinkedHashMap<>(slots)), result));
            var saved = new LinkedHashMap<String, Object>();
            saved.put("id", definition.id());
            saved.put("name", definition.name());
            if (!parts.isEmpty()) saved.put("parts", List.copyOf(parts));
            if (result != null) saved.put("returnType", result);
            saved.put("children", body);
            preserved.add(Map.copyOf(saved));
        }
        for (var definition : compiler.definitions.entrySet()) {
            // Catch cycles and malformed disconnected definitions, too.
            compiler.work = 0;
            compiler.lower(definition.getValue().body(), definition.getValue(), Set.of(definition.getKey()), 1);
        }
        compiler.work = 0;
        var children = optionalRows(clean(root.get(ScriptProcedures.CHILDREN), 0, new int[1]));
        var authoredArgs = Map.of("seconds", root.get("seconds"), ScriptProcedures.DEFINITIONS, List.copyOf(preserved));
        return new Program(List.of(Map.of("type", "active-for", "seconds", root.get("seconds"),
            "children", compiler.lower(children, null, Set.of(), 1))), authoredArgs, children);
    }

    private List<?> lower(List<?> rows, Definition frame, Set<String> path, int depth) {
        if (depth > 8) throw invalid("My Blocks are nested too deeply.");
        var out = new ArrayList<>();
        for (Object row : rows) {
            spend();
            if (!(row instanceof Map<?, ?> block)) throw invalid("Choose a block.");
            String kind = String.valueOf(block.get("type"));
            if (CALL.equals(kind)) {
                out.add(call(block, frame, path));
                continue;
            }
            if (RETURN.equals(kind)) {
                if (frame == null || frame.result() == null) throw invalid("Return needs a My Block with a return type.");
                out.add(new Returns(operand(block.get("value"), frame.result(), frame, path)));
                continue;
            }
            if (frame != null && Set.of("active-for", "when-started", "when-ended", "while-active", "when-block-break",
                "on-item-drops", "on-walk", "on-damage", "on-explosion", "spawn-mob", "repeat", "on-mine").contains(kind))
                throw invalid("My Blocks cannot contain a spawn block or start another event.");
            var rebuilt = new LinkedHashMap<String, Object>();
            var bindings = new ArrayList<Binding>();
            for (var field : block.entrySet()) {
                String key = String.valueOf(field.getKey());
                Object value = Set.of("children", "otherwise").contains(key)
                    ? lower(rows(field.getValue()),frame,path,depth+1)
                    : lowerValue(field.getValue(),frame,path,bindings,1);
                rebuilt.put(key,value);
            }
            out.add(bindings.isEmpty() ? Map.copyOf(rebuilt) : new Eval(Map.copyOf(rebuilt), List.copyOf(bindings)));
        }
        return List.copyOf(out);
    }

    private Call call(Map<?, ?> node, Definition frame, Set<String> path) {
        spend();
        String id = ScriptProcedures.identifier(node.get(ScriptProcedures.ID));
        var definition = definitions.get(id);
        if (definition == null) throw invalid("Choose a My Block that still exists.");
        if (path.contains(id)) throw invalid("My Blocks cannot call themselves, even through another block.");
        Map<?, ?> args = node.get("arguments") instanceof Map<?, ?> supplied ? supplied : Map.of();
        if (!args.keySet().equals(definition.slots().keySet())) throw invalid("Connect all of this My Block’s inputs.");
        var values = new LinkedHashMap<String, Operand>();
        for (var entry : definition.slots().entrySet()) {
            var slot = entry.getValue();
            values.put(slot.name(), operand(args.get(entry.getKey()),slot.type(),frame,path));
        }
        var nested = new HashSet<>(path);
        nested.add(id);
        return new Call(definition.result(), java.util.Collections.unmodifiableMap(values), lower(definition.body(),definition,nested,1));
    }

    private Operand operand(Object raw, String type, Definition frame, Set<String> path) {
        var bindings = new ArrayList<Binding>();
        // Validate statically when the input has a known procedure signature. Dynamic variables are checked at runtime.
        if (raw instanceof Map<?, ?> marker) {
            String formalType = markerType(marker,frame);
            if (formalType != null && !compatible(type,formalType))
                throw invalid("This input needs " + type + ", not " + formalType + ".");
        }
        return new Operand(type, lowerValue(raw,frame,path,bindings,1), List.copyOf(bindings));
    }

    private String markerType(Map<?, ?> marker, Definition frame) {
        if (PARAMETER.equals(marker.get("kind"))) return parameter(marker,frame).type();
        if (CALL.equals(marker.get("kind"))) {
            var definition = definitions.get(marker.get("procedure"));
            if (definition == null || definition.result() == null) throw invalid("This My Block does not return a value.");
            return definition.result();
        }
        return null;
    }

    private static Slot parameter(Map<?, ?> marker, Definition frame) {
        var slot = frame == null ? null : frame.slots().get(marker.get("id"));
        if (slot == null) throw invalid("Use a parameter only inside its own My Block definition.");
        return slot;
    }

    private Object lowerValue(Object raw,Definition frame,Set<String> path,List<Binding> bindings,int depth) {
        if (depth > 18) throw invalid("The connected values are nested too deeply.");
        if (raw instanceof Map<?, ?> map) {
            if (PARAMETER.equals(map.get("kind"))) {
                Slot slot = parameter(map,frame);
                return aliasValue(map,slot.name(),slot.type());
            }
            if (CALL.equals(map.get("kind"))) {
                String type = markerType(map,frame);
                String alias = alias();
                bindings.add(new Binding(alias,call(map,frame,path)));
                return aliasValue(map,alias,type);
            }
            var out = new LinkedHashMap<String,Object>();
            map.forEach((key,value) -> out.put(String.valueOf(key),lowerValue(value,frame,path,bindings,depth+1)));
            return Map.copyOf(out);
        }
        if (raw instanceof List<?> list) return list.stream().map(value -> lowerValue(value,frame,path,bindings,depth+1)).toList();
        return raw;
    }

    private static Object aliasValue(Map<?, ?> marker,String alias,String type) {
        String use = marker.get("use") instanceof String shape ? shape : "value";
        if (!"value".equals(use) && !switch (use) {
            case "condition" -> "boolean".equals(type);
            case "position" -> "location".equals(type);
            case "list" -> Set.of("list","player").contains(type);
            case "text" -> Set.of("text","material","category").contains(type);
            case "mob", "entity" -> Set.of("player","mob","entity").contains(type);
            case "object" -> Set.of("player","mob","entity","block","item").contains(type);
            default -> type.equals(use);
        }) throw invalid("A " + type + " My Block value does not fit this socket (" + use + ").");
        return switch (use) {
            case "number" -> Map.of("reporter","variable","name",alias);
            case "text" -> Map.of("property","variable","kind",alias);
            case "condition" -> Map.of("op","variable-truth","name",alias);
            case "position" -> Map.of("kind","location-variable","name",alias);
            case "mob", "entity", "player", "item", "block", "world", "object", "material", "category" -> "variable:" + alias;
            default -> Map.of("kind","variable","name",alias);
        };
    }

    static boolean compatible(String expected,String actual) {
        return expected.equals(actual) || "entity".equals(expected) && Set.of("player","mob").contains(actual);
    }

    static Object objectOperand(Map<?, ?> value) {
        String kind = String.valueOf(value.get("kind"));
        Object raw = value.get("value");
        return switch (kind) {
            case "block-at" -> Map.of("kind",kind,"value",RulePositions.normalize(raw));
            case "item-reference", "block-reference" -> {
                if (!(raw instanceof String source) || !(isAlias(source) || source.matches("(block|tool|entry-item|entry-block|held-(main|off)(-owner)?)")))
                    throw invalid("Connect an item or block supplied by this event or loop.");
                yield Map.of("kind",kind,"value",source);
            }
            case "world" -> {
                if (!(raw instanceof Map<?, ?> world)) throw invalid("Connect a world block.");
                var selector = new LinkedHashMap<String,Object>();
                if (world.containsKey("world"))
                    selector.put("world",RuleExpressions.worldOperand(world.get("world"),RuleExpressions::textOperand));
                else if (world.get("player") instanceof String player && (Set.of("owner","player").contains(player) || isAlias(player)))
                    selector.put("player",player);
                else if (Boolean.TRUE.equals(world.get("world-entry"))) selector.put("world-entry",true);
                else throw invalid("Connect a known world or a player’s world.");
                yield Map.of("kind",kind,"value",Map.copyOf(selector));
            }
            case "material" -> {
                if (raw == null) throw invalid("Connect a Minecraft material ID.");
                yield Map.of("kind",kind,"value",RuleExpressions.textOperand(raw));
            }
            default -> throw invalid("Connect a supported My Block value.");
        };
    }

    static String inferType(Object value) {
        if (value instanceof String) return "text";
        if (!(value instanceof Map<?, ?> map)) return null;
        return switch (String.valueOf(map.get("kind"))) {
            case "number","text","material","category","world" -> String.valueOf(map.get("kind"));
            case "condition" -> "boolean";
            case "position" -> "location";
            case "block-at" -> "block";
            case "list-value" -> "list";
            case "mob-reference" -> Set.of("owner","player").contains(map.get("value")) ? "player" : null;
            case "object" -> map.get("value") instanceof Map<?,?> object
                && Set.of("owner","player").contains(object.get("kind")) ? "player" : null;
            case "item-reference", "block-reference" -> isAlias(map.get("value")) ? null
                : Set.of("block","entry-block").contains(map.get("value")) ? "block" : "item";
            default -> null;
        };
    }

    private static boolean containsReturn(List<?> blocks) {
        for (Object raw : blocks) if (raw instanceof Map<?, ?> block) {
            if (RETURN.equals(block.get("type"))) return true;
            if (containsReturn(optionalRows(block.get("children"))) || containsReturn(optionalRows(block.get("otherwise")))) return true;
        }
        return false;
    }

    static void rejectInternal(Object authored) { rejectInternal(authored,0,new int[1]); }

    private static void rejectInternal(Object authored,int depth,int[] budget) {
        if (depth > 24 || ++budget[0] > 16_000) throw invalid("This ScriptBlocks program is too large.");
        if (authored instanceof String value) {
            if (isAlias(value) || value.matches("zzprocinput[0-9]{1,4}") || Set.of(EXEC_CALL,EXEC_RETURN,EXEC_EVAL).contains(value))
                throw invalid("Internal procedure instructions and aliases cannot be authored.");
        } else if (authored instanceof List<?> rows) {
            for (Object row : rows) rejectInternal(row,depth+1,budget);
        } else if (authored instanceof Map<?, ?> map) {
            for (var field : map.entrySet()) {
                rejectInternal(field.getKey(),depth+1,budget);
                rejectInternal(field.getValue(),depth+1,budget);
            }
        }
    }

    static boolean isAlias(Object raw) {
        return raw instanceof String reference && reference.matches("variable:zzprocinput[0-9]{1,4}");
    }

    private static Object clean(Object raw,int depth,int[] count) {
        if (depth > 20 || ++count[0] > 800) throw invalid("This My Blocks program is too large.");
        if (raw == null || raw instanceof Boolean || raw instanceof Number) return raw;
        if (raw instanceof String s && s.length() <= 512) return s;
        if (raw instanceof List<?> list) return list.stream().map(v -> clean(v,depth+1,count)).toList();
        if (raw instanceof Map<?, ?> map) {
            var copy = new LinkedHashMap<String, Object>();
            for (var e : map.entrySet()) {
                if (!(e.getKey() instanceof String key) || key.length() > 64 || e.getValue() == null)
                    throw invalid("Choose a valid My Block value.");
                if (Set.of("name","variable-name").contains(key) && e.getValue() instanceof String name
                    && name.matches("zzprocinput[0-9]{1,4}"))
                    throw invalid("Choose another name for this variable.");
                copy.put(key,clean(e.getValue(),depth+1,count));
            }
            return Map.copyOf(copy);
        }
        throw invalid("Choose a valid My Block value.");
    }

    private static List<?> rows(Object raw) {
        if (raw instanceof List<?> list) return list;
        throw invalid("Add blocks using the My Blocks editor.");
    }

    private static List<?> optionalRows(Object raw) { return raw == null ? List.of() : rows(raw); }

    private static String label(Object raw) {
        if (raw instanceof String name && !name.isBlank() && name.length() <= 32
            && name.codePoints().noneMatch(Character::isISOControl)) return name.trim();
        throw invalid("Give each My Block part a name of up to 32 characters.");
    }

    private static String type(Object raw) {
        if (raw instanceof String name && TYPES.contains(name)) return name;
        throw invalid("Choose a supported My Block type.");
    }

    private void spend() { if (++work > MAX_WORK) throw invalid("My Blocks would make this script too large."); }
    private String alias() { return "zzprocinput" + (++nextSlot); }
    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
}

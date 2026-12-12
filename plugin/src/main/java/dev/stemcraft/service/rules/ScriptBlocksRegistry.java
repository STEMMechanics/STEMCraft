package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.editor.WebViewField;
import dev.stemcraft.api.service.rules.ScriptAction;
import dev.stemcraft.api.service.rules.ScriptBlocks;
import dev.stemcraft.api.service.rules.ScriptContext;
import dev.stemcraft.api.service.rules.ScriptEvent;
import dev.stemcraft.api.service.rules.ScriptInput;

import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** Core registry; hosts own their events, accepted saved syntax, and lifecycle. */
final class ScriptBlocksRegistry implements ScriptBlocks {
    private static final Pattern ACTION_ID = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,31}:[a-z0-9][a-z0-9_.-]{0,63}");
    private static final int MAX_INPUTS = 16;
    private final Map<String, Binding> registered = new ConcurrentHashMap<>();

    private final ConsumableScriptProfile playerScripts;

    ScriptBlocksRegistry() { this(null); }
    ScriptBlocksRegistry(ConsumableScriptProfile playerScripts) { this.playerScripts = playerScripts; }

    @Override public List<Map<String, Object>> sharedCatalogue(String branchContext) {
        return ConsumableScriptBlocks.sharedCatalogue(branchContext);
    }

    @Override public List<Map<String, Object>> sharedReporters() { return ConsumableScriptBlocks.reporters(); }

    @Override public void validateShared(List<?> program, ScriptContext context, String eventId) {
        compileShared(program,context,eventId);
    }

    @Override public void runShared(List<?> program, ScriptEvent event) {
        runShared(program,event,new RuleVariables(),false);
    }

    @Override public SharedSession openSharedSession() {
        var variables = new RuleVariables();
        return (program,event) -> runShared(program,event,variables,true);
    }

    private void runShared(List<?> program,ScriptEvent event,RuleVariables variables,boolean session) {
        if (!org.bukkit.Bukkit.isPrimaryThread()) throw new IllegalStateException("Run ScriptBlocks on the server thread.");
        var actor = event.value("player",org.bukkit.entity.Player.class).orElse(null);
        if (playerScripts == null) throw new IllegalStateException("No shared script engine is installed.");
        var rules = compileShared(program,event.context(),event.eventId());
        playerScripts.runShared(actor,rules,event.values(),variables,session,(rule,current,text) -> {
            var binding = requireBinding(rule.type(),event.context(),event.eventId());
            dispatch(binding,event,rule.args(),current,text);
        });
    }

    List<dev.stemcraft.api.service.rules.RuleBlock> compileShared(List<?> program, ScriptContext context, String eventId) {
        Objects.requireNonNull(context);
        Objects.requireNonNull(eventId);
        var eventValues = new LinkedHashMap<String,String>();
        context.capabilities().forEach(name -> eventValues.put(name,switch(name) { case "items" -> "item"; case "blocks" -> "block"; default -> name; }));
        return ConsumableScriptBlocks.sharedBody(program,eventValues,(id,args) -> validate(id,context,eventId,args));
    }

    private record Binding(String id, String label, List<ScriptInput> inputs, ScriptAction action) { }

    @Override
    public boolean register(ScriptAction action) {
        Objects.requireNonNull(action, "action");
        String id = action.id();
        if (id == null || !ACTION_ID.matcher(id).matches())
            throw new IllegalArgumentException("Script action IDs must be namespaced lowercase IDs, such as example:wave.");
        if (registered.containsKey(id)) return false;
        String label = action.label();
        if (label == null || label.isBlank() || label.length() > 80)
            throw invalid(id, "action label must contain 1 to 80 characters");
        List<ScriptInput> raw = action.inputs();
        if (raw == null || raw.size() > MAX_INPUTS)
            throw invalid(id, "no more than " + MAX_INPUTS + " inputs are allowed");
        var inputIds = new HashSet<String>();
        for (ScriptInput input : raw) {
            if (input == null || !inputIds.add(input.id())) throw invalid(id, "input IDs must be unique");
        }
        return registered.putIfAbsent(id, new Binding(id, label, List.copyOf(raw), action)) == null;
    }

    @Override
    public boolean unregister(ScriptAction action) {
        Objects.requireNonNull(action, "action");
        String id = action.id();
        if (id == null) return false;
        var binding = registered.get(id);
        return binding != null && binding.action() == action && registered.remove(id, binding);
    }

    void clear() {
        registered.clear();
    }

    @Override
    public List<ScriptAction> actions(ScriptContext context, String eventId) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(eventId, "eventId");
        return orderedBindings().stream()
            .filter(binding -> binding.action().supports(context, eventId))
            .map(Binding::action).toList();
    }

    @Override
    public void validate(String id, ScriptContext context, String eventId, Map<String, ?> args) {
        checkedArgs(requireBinding(id, context, eventId), args);
    }

    @Override
    public void execute(String id, ScriptEvent event, Map<String, ?> args) {
        Objects.requireNonNull(event, "event");
        var binding = requireBinding(id, event.context(), event.eventId());
        dispatch(binding,event,args,event.value("player",org.bukkit.entity.Player.class).orElse(null),
            value -> value instanceof String text ? text : null);
    }

    @Override
    public List<Map<String, Object>> catalogue(ScriptContext context, Map<String, String> eventIdsToBlocklyContexts) {
        Objects.requireNonNull(context, "context");
        var eventContexts = Map.copyOf(eventIdsToBlocklyContexts);
        return orderedBindings().stream().map(binding -> {
            var contexts = eventContexts.entrySet().stream()
                .filter(entry -> !entry.getKey().isBlank() && !entry.getValue().isBlank()
                    && binding.action().supports(context, entry.getKey()))
                .map(Map.Entry::getValue).distinct().sorted().toList();
            if (contexts.isEmpty()) return null;
            List<Map<String, Object>> fields = binding.inputs().stream()
                .map(input -> Map.<String, Object>of(
                    "id", input.id(), "label", input.label(), "kind", switch (input.kind()) {
                        case LITERAL -> "text"; case NPC -> "action-npc"; case PLAYER -> "action-player"; case MESSAGE -> "action-message";
                    }, "initial", ""))
                .toList();
            return Map.<String, Object>of("id", binding.id(), "label", binding.label(), "category", "action",
                "contexts", contexts, "fields", fields);
        }).filter(Objects::nonNull).toList();
    }

    @Override
    public WebViewField workspace(String name, Object program, List<Map<String, Object>> catalogue,
                                  Map<String, Object> options) {
        return RuleWorkspace.field(name, program == null ? List.of() : program, catalogue, options);
    }

    private List<Binding> orderedBindings() {
        return registered.values().stream().sorted(Comparator.comparing(Binding::id)).toList();
    }

    private Binding requireBinding(String id, ScriptContext context, String eventId) {
        var binding = id == null ? null : registered.get(id);
        if (binding == null) throw invalid(id, "unregistered action");
        if (context == null || eventId == null || !binding.action().supports(context, eventId))
            throw invalid(id, "this action is not available for this target and event");
        return binding;
    }

    private static void dispatch(Binding binding, ScriptEvent event, Map<String,?> args,
                                 org.bukkit.entity.Player current, java.util.function.Function<Object,String> text) {
        var checked = checkedArgs(binding,args);
        Map<String,Object> resolved = new LinkedHashMap<>();
        for (ScriptInput input : binding.inputs()) {
            Object value = checked.get(input.id());
            if (value == null) continue;
            Object actual = switch (input.kind()) {
                case LITERAL -> value;
                case NPC -> event.values().get("npc");
                case PLAYER -> "player".equals(value) ? current : event.values().get("player");
                case MESSAGE -> text.apply(value);
            };
            if (actual == null || input.kind() == ScriptInput.Kind.MESSAGE &&
                (((String) actual).isBlank() || ((String) actual).length() > input.maxLength())) return;
            resolved.put(input.id(),actual);
        }
        binding.action().run(event,Map.copyOf(resolved));
    }

    private static Map<String, Object> checkedArgs(Binding binding, Map<String, ?> args) {
        if (args == null) throw invalid(binding.id(), "expected an argument map");
        for (Object key : args.keySet()) {
            if (binding.inputs().stream().noneMatch(input -> input.id().equals(key)))
                throw invalid(binding.id(), "unknown argument " + key);
        }
        boolean legacy = binding.inputs().stream().anyMatch(input -> input.kind()==ScriptInput.Kind.MESSAGE && args.get(input.id()) instanceof String)
            && binding.inputs().stream().noneMatch(input -> (input.kind()==ScriptInput.Kind.NPC || input.kind()==ScriptInput.Kind.PLAYER) && args.containsKey(input.id()));
        Map<String, Object> result = new LinkedHashMap<>();
        for (ScriptInput input : binding.inputs()) {
            Object value = args.get(input.id());
            if (value == null && legacy && input.kind()==ScriptInput.Kind.NPC) value="npc";
            if (value == null && legacy && input.kind()==ScriptInput.Kind.PLAYER) value="owner";
            if (value == null) {
                if (input.required() || args.containsKey(input.id())) throw invalid(binding.id(), "missing argument " + input.id());
                continue;
            }
            if (input.kind()==ScriptInput.Kind.NPC || input.kind()==ScriptInput.Kind.PLAYER) {
                boolean valid = input.kind()==ScriptInput.Kind.NPC ? "npc".equals(value) : "player".equals(value) || "owner".equals(value);
                if (!valid) throw invalid(binding.id(),"connect "+input.label());
                result.put(input.id(),value);
            } else if (input.kind()==ScriptInput.Kind.MESSAGE && value instanceof Map<?,?>) {
                result.put(input.id(),RuleExpressions.textOperand(value));
            } else if (value instanceof String literal && literal.length() <= input.maxLength() &&
                       (!input.required() || !literal.isBlank())) {
                result.put(input.id(),literal);
            } else {
                throw invalid(binding.id(),input.id()+" must be "+(input.required() ? "non-blank " : "")+
                    "text, at most "+input.maxLength()+" characters");
            }
        }
        return Map.copyOf(result);
    }

    private static IllegalArgumentException invalid(String id, String reason) {
        return new IllegalArgumentException("Script action " + id + ": " + reason + ".");
    }
}

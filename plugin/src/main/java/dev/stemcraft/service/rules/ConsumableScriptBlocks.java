package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.editor.WebViewField;
import dev.stemcraft.api.service.rules.RuleBlock;
import dev.stemcraft.api.service.rules.ScriptWorkspaceNotes;
import dev.stemcraft.api.service.rules.ScriptWorkspaceLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The serialized block language and its editor metadata. It accepts data, never arbitrary code. */
final class ConsumableScriptBlocks {
    static final String PROGRAM = "rule-program";
    static final String AURA = "healing-aura";
    static final String ORE = "double-ore-drops";
    private static final String MARK = "visual-rule";
    private static final String LEGACY_MARK = "workshop-rule";
    private static final String TRIGGER = "on-consume";
    private static final int MAX_BLOCKS = 24;
    static final int MAX_DEPTH = 6;
    static final String ACTIVE = "active-for";
    private static final Set<String> BLOCK_CATEGORIES = Set.of("#ore", "#logs", "#leaves", "#stone", "#sand", "#soil", "#wool");
    private static final List<String> TOOL_CHOICES = List.of("#any", "#hand", "#pickaxe", "#shovel", "#axe", "#hoe", "#shears", "#sword");
    private static final Set<String> LEGACY_PALETTE = Set.of("repeat", "on-mine", "if-ore", "if-block-matches", "if-player-hurt", "for-each-nearby-player", "when-block-break");

    enum Context { CONSUME, ACTIVE, TIMER, TARGET, MINING, EXPLOSION, ITEM_DROPS, WALK, DAMAGE }
    private record Field(String id, String label, int min, int max, Object initial) {
        boolean isNumber() { return initial instanceof Number; }
    }
    private record Block(String id, String label, String category, Set<Context> contexts, Context children, List<Field> fields) { }

    static int cap(RuleBlock event, int duration) {
        return Math.min(duration, ((Number) event.args().getOrDefault("legacy-cap", duration)).intValue());
    }

    private static Field num(String id, String label, int min, int max, int initial) {
        return new Field(id, label, min, max, initial);
    }
    private static final Set<Context> PEOPLE = Set.of(Context.CONSUME, Context.TIMER, Context.TARGET, Context.MINING, Context.EXPLOSION, Context.ITEM_DROPS, Context.WALK, Context.DAMAGE);
    private static final List<Block> BLOCKS = List.of(
        new Block(ACTIVE, "Script stays active for", "event", Set.of(Context.CONSUME), Context.ACTIVE,
            List.of(num("seconds", "seconds", 1, 60, 30))),
        new Block("when-started", "consumes this item", "event", Set.of(Context.ACTIVE), Context.TIMER, List.of()),
        new Block("when-ended", "When scripts stop", "event", Set.of(Context.ACTIVE), Context.TIMER, List.of()),
        new Block("while-active", "While scripts are active", "event", Set.of(Context.ACTIVE), Context.TIMER,
            List.of(num("every", "Every (seconds)", 1, 60, 1))),
        new Block("when-block-break", "When a player breaks a block", "event", Set.of(Context.ACTIVE), Context.MINING,
            List.of()),
        new Block("on-walk", "When a player walks", "event", Set.of(Context.ACTIVE), Context.WALK, List.of()),
        new Block("on-damage", "When a player takes damage", "event", Set.of(Context.ACTIVE), Context.DAMAGE, List.of()),
        new Block("on-explosion", "When a nearby explosion breaks blocks", "event", Set.of(Context.ACTIVE), Context.EXPLOSION, List.of()),
        new Block("on-item-drops", "When a player breaks a block", "event", Set.of(Context.ACTIVE), Context.ITEM_DROPS, List.of()),
        new Block("if-expression", "if", "control", PEOPLE, Context.TARGET,
            List.of(new Field("test", "Condition", 0, 0, Map.of("op","is","source","block","value","gravel")))),
        new Block("if-block-matches", "If the broken block matches", "condition", Set.of(Context.MINING), Context.MINING,
            List.of(new Field("mode", "Match", 0, 4, "any"), new Field("matches", "Block types or categories", 1, 6, List.of("gravel")))),
        new Block("repeat", "Repeat on a timer", "control", Set.of(Context.CONSUME), Context.TIMER,
            List.of(num("seconds", "Run for (seconds)", 1, 60, 30), num("every", "Every (seconds)", 1, 60, 1))),
        new Block("for-each-nearby-player", "for each other player within", "target", PEOPLE, Context.TARGET,
            List.of(num("radius", "Within (blocks)", 1, 12, 5))),
        new Block(RuleVariables.SET, "set variable", "variable", PEOPLE, null,
            List.of(new Field("variable-name","",0,24,"score"), new Field("variable-value","to",0,0,""))),
        new Block(RuleVariables.UNSET, "unset", "variable", PEOPLE, null,
            List.of(new Field("variable-name","",0,24,"score"))),
        // Keep the original saved IDs so existing scripts work without an on-disk rewrite.
        new Block("set-player-list", "set list", "list", PEOPLE, null,
            List.of(new Field("name","List",0,24,"nearby"), new Field("list","Player list",0,0,Map.of()))),
        new Block("for-each-player", "for each entry in", "list", PEOPLE, Context.TARGET,
            List.of(new Field("list","Player list",0,0,Map.of()))),
        new Block("if-player-hurt", "if player is missing hearts", "condition", PEOPLE, Context.TARGET,
            List.of()),
        new Block("heal", "heal", "target", PEOPLE, null,
            List.of(num("hearts", "Hearts", 1, 4, 1),new Field("who","Player",0,0,"current"))),
        new Block(RuleLoopCount.ACTION, "repeat", "control", PEOPLE, Context.TARGET,
            List.of(num("times","Times",1,RuleLoopCount.MAX,6))),
        new Block("spawn-mob", "spawn", "world", PEOPLE, null, List.of(
            new Field("mob","Mob",1,40,"chicken"),new Field("position","Position",0,0,Map.of("kind","owner")))),
        new Block("give-effect", "give effect", "target", PEOPLE, null, List.of(
            new Field("effect","Effect",1,40,"speed"),num("level","Level",1,3,1),
            num("duration","Duration",1,30,10))),
        new Block("set-player-air", "set remaining air of", "target", PEOPLE, null, List.of(
            new Field("who","Player",0,0,"owner"), num("amount","Air ticks",0,Integer.MAX_VALUE,300))),
        new Block("set-player-food", "set food level of", "target", PEOPLE, null, List.of(
            new Field("who","Player",0,0,"owner"), num("amount","Food points",0,20,20))),
        new Block(RulePlayerFire.ACTION, "set", "target", PEOPLE, null, List.of(
            new Field("who","Player",0,0,"owner"), num("amount","Seconds",0,RulePlayerFire.MAX_SECONDS,5))),
        new Block("plant-flower", "plant", "world", PEOPLE, null, List.of(
            new Field("flower","Flower",1,40,"poppy"),new Field("position","Position",0,0,Map.of()))),
        new Block("cancel-hit", "cancel incoming damage", "action", Set.of(Context.DAMAGE), null, List.of()),
        new Block("deal-damage", "deal", "action", Set.of(Context.DAMAGE), null, List.of(
            new Field("hearts","Damage",0,0,Map.of()),new Field("entity","Entity",0,0,Map.of()))),
        new Block("set-stack-amount", "set amount of", "items", PEOPLE, null,
            List.of(new Field("stack","",0,0,""),new Field("amount","to",0,64,0))),
        new Block("clear-list", "clear", "list", PEOPLE, null,
            List.of(new Field("list","",0,0,Map.of()))),
        new Block("scale-entry-count", "multiply stack size by", "list", PEOPLE, null,
            List.of(num("factor","Multiplier",2,3,2),new Field("stack","Stack",0,0,"entry-item"))),
        new Block("add-player-to-list", "add player", "list", PEOPLE, null,
            List.of(new Field("player-name","Player name",1,16,"current"), new Field("name","List",0,24,"team"))),
        new Block("remove-player-from-list", "remove player", "list", PEOPLE, null,
            List.of(new Field("player-name","Player name",1,16,"current"), new Field("name","List",0,24,"team"))),
        new Block("tell", "say", "action", PEOPLE, null,
            List.of(new Field("recipients","Player or list",0,0,Map.of("kind","player")), new Field("message","Message",1,80,"Hello!"),
                new Field("message-type","Style",0,16,"info"))),
        new Block("say", "say", "action", PEOPLE, null,
            List.of(new Field("message", "Message", 1, 80, "Power activated!"))),
        new Block("on-mine", "Whenever you mine a block", "control", Set.of(Context.CONSUME), Context.MINING,
            List.of(num("seconds", "For (seconds)", 1, 60, 30))),
        new Block("if-ore", "If the block is ore", "condition", Set.of(Context.MINING), Context.MINING, List.of()),
        new Block("multiply-drops", "multiply block drops by", "world", Set.of(Context.MINING,Context.ITEM_DROPS), null,
            List.of(num("factor", "by", 2, 3, 2))));

    private ConsumableScriptBlocks() { }

    private static boolean inheritsContext(Block block) {
        return Set.of("for-each-nearby-player", "for-each-player", "if-player-hurt", "if-expression",
            "if-ore", "if-block-matches", "repeat-times").contains(block.id());
    }

    private static final Map<String,Map<String,String>> EVENT_VALUES = Map.of(
        "on-explosion",Map.of("blocks","Blocks"),"on-item-drops",Map.of("block","Block","tool","Tool","items","Drops"),
        "on-walk",Map.of("from","previous location","to","new location"),
        "on-damage",Map.of("damager","Damager","damage","Damage"));
    private static Map<String,String> consumableEventValues(String block) {
        if (!Set.of("when-started","when-ended","while-active","when-block-break","on-walk","on-damage",
            "on-explosion","on-item-drops").contains(block)) return Map.of();
        var fields = new LinkedHashMap<>(EVENT_VALUES.getOrDefault(block,Map.of()));
        fields.put("player","player");
        return Map.copyOf(fields);
    }

    private static final String MINING_VALUE_WARNING = "This value needs ‘When a player breaks a block’.";
    private static final String NEARBY = "for-each-nearby-player";
    private static boolean playerLoop(String kind) { return NEARBY.equals(kind) || "for-each-player".equals(kind); }
    private static final String NEARBY_NESTING = "Put player loops side by side, not inside one another.";

    private static String contextWarning(Block block) {
        if (block.contexts().equals(Set.of(Context.DAMAGE))) return "This block needs ‘When a player takes damage’.";
        if (block.contexts().equals(Set.of(Context.WALK))) return "Use this under ‘When a player walks’.";
        if ("multiply-drops".equals(block.id()))
            return "There are no block drops here. Move this under ‘When a player breaks a block’.";
        if (block.contexts().equals(Set.of(Context.MINING)))
            return "This needs the broken block or tool. Move it under ‘When a player breaks a block’.";
        return "“" + block.label() + "” does not work under this event.";
    }

    static final class InvalidContext extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        InvalidContext(String message) { super(message); }
    }

    static boolean legacy(String id) { return AURA.equals(id) || ORE.equals(id); }

    static WebViewField editor(Object rawAbilities) {
        return editor(rawAbilities,"drinks this item");
    }

    static List<Map<String,Object>> catalogue(String consumeLabel) {
        var contexts = PEOPLE.stream().map(Context::name).sorted().toList();
        var actions = new java.util.ArrayList<>(RuleMobActions.catalogue(contexts));
        actions.addAll(RuleSignals.catalogue(contexts));
        actions.addAll(RuleInventory.catalogue(contexts));
        actions.addAll(RuleWorldActions.catalogue(contexts));
        actions.add(RuleMobSpawns.customBlock(contexts));
        return java.util.stream.Stream.concat(actions.stream(),
            BLOCKS.stream().filter(block -> !LEGACY_PALETTE.contains(block.id())).<Map<String, Object>>map(block -> Map.of(
            "id", block.id(), "label", "when-started".equals(block.id()) ? consumeLabel : block.label(), "category", block.category(),
            "contexts", block.contexts().stream().map(Context::name).sorted().toList(),
            "children", block.children() == null ? "" : block.children().name(),
            "event-values", consumableEventValues(block.id()),
            "inherits-context", inheritsContext(block), "context-warning", contextWarning(block),
            "nested-warning", playerLoop(block.id()) ? NEARBY_NESTING : "",
            "fields", block.fields().stream().map(f -> Map.of("id", f.id(), "label", switch (f.id()) { case "level" -> "level"; case "duration" -> "for"; case "name" -> switch (block.id()) {
                    case "add-player-to-list" -> "to list";
                    case "remove-player-from-list" -> "from list";
                    default -> "";
                }; default -> ""; },
                "suffix", switch (f.id()) { case "every","duration" -> "sec"; case "times" -> "times"; case "radius" -> "blocks"; case "hearts" -> "♥"; default -> ""; },
                "min", f.min(), "max", f.max(), "kind", switch (f.id()) { case "mode" -> "logic"; case "matches" -> "matches";
                    case "position" -> "position"; case "flower" -> "action-message"; case "entity" -> "entity"; case "stack" -> "mutable-stack"; case "amount","times" -> "number-value";
                    case "mob","effect" -> "action-message"; case "who" -> "heal-target"; case "hearts" -> "number-value"; case "message" -> "say-value";
                    case "variable-name" -> "variable-name"; case "variable-value" -> "variable-value"; case "name" -> "list-name"; case "list" -> "player-list"; case "recipients" -> "recipients"; case "tool" -> "tool"; case "block" -> "block"; case "test" -> "expression"; default -> f.isNumber() ? "number" : "text"; }, "initial", f.initial())).toList()))
            .map(ConsumableScriptBlocks::withEventHeading)).toList();
    }

    // References in braces display the same draggable chips as event-values.
    static Map<String, Object> withEventHeading(Map<String, Object> block) {
        List<String> parts = switch ((String) block.get("id")) {
            case "when-started" -> List.of("When", "{player}", consumeVerb((String) block.get("label")));
            case "when-ended" -> List.of("When scripts stop for", "{player}");
            case "while-active" -> List.of("Every", "[[every]]", "[[unit]]", "while scripts are active for", "{player}");
            case "on-walk" -> List.of("When", "{player}", "walks from", "{from}", "to", "{to}");
            case "on-damage" -> List.of("When", "{player}", "is hurt");
            case "on-explosion" -> List.of("When an explosion near", "{player}", "breaks", "{blocks}");
            case "on-item-drops" -> List.of("When", "{player}", "breaks", "{block}");
            default -> List.of();
        };
        if ("while-active".equals(block.get("id"))) {
            var timer = new LinkedHashMap<>(block);
            timer.put("fields",RuleInterval.fields("every",1,"seconds"));
            return eventHeading(timer,parts);
        }
        return eventHeading(block, parts);
    }

    static int repeatTicks(RuleBlock hat) {
        return RuleInterval.ticks(hat.number("every"),hat.args().getOrDefault("unit","seconds"));
    }

    private static String consumeVerb(String label) {
        return switch (label) {
            case "eats this item", "when you eat this item" -> "eats this item";
            case "drinks this item", "when you drink this item" -> "drinks this item";
            default -> "consumes this item";
        };
    }

    static Map<String, Object> eventHeading(Map<String, Object> block, List<String> parts) {
        if (parts.isEmpty()) return block;
        var heading = new LinkedHashMap<>(block);
        heading.put("event-heading", parts);
        return Map.copyOf(heading);
    }

    static List<Map<String,Object>> reporters() {
        var reporters = new java.util.ArrayList<>(RuleMobCounts.catalogue());
        reporters.addAll(List.of(
                    Map.of("id",RuleExpressions.STOPWATCH_SECONDS,"label","stopwatch seconds","kind","number","category","math",
                        "tooltip","Save this value at the start, then subtract it from a new reading to measure elapsed seconds."),
                    Map.of("id","entry-material","label","material of","kind","text","category","list",
                        "tooltip","Connect a location, block or item stack to read its Minecraft material ID."),
                    Map.of("id","entry-count","label","amount of","kind","number","category","list",
                        "tooltip","Connect an item stack to count the items in that stack."),
                    Map.of("id","entry-block","label","current block","kind","block-object","category","list","entry-types",List.of("block"),
                        "warning","Use the block from a loop over blocks."),
                    Map.of("id","entry-item","label","current item stack","kind","item-object","category","list","entry-types",List.of("item"),
                        "warning","Use the item stack from a loop over items."),
                    Map.of("id","player-health","label","player health","kind","number","category","target","tooltip","Current player’s health in hearts.","entry-types",List.of("player")),
                    Map.of("id","player-max-health","label","player max health","kind","number","category","target","tooltip","Current player’s maximum health in hearts.","entry-types",List.of("player")),
                    Map.of("id","player-air","label","air ticks of","kind","number","category","target"),
                    Map.of("id","player-max-air","label","maximum air ticks of","kind","number","category","target"),
                    Map.of("id","player-food","label","food level of","kind","number","category","target"),
                    Map.of("id","player-max-food","label","maximum food level of","kind","number","category","target")));
        return List.copyOf(reporters);
    }

    static List<Map<String,Object>> sharedCatalogue(String branchContext) {
        return catalogue("consumes this item").stream()
            .filter(block -> !"event".equals(block.get("category")) && !"repeat".equals(block.get("id"))
                && !"on-mine".equals(block.get("id")))
            .map(block -> {
                var definition = new LinkedHashMap<>(block);
                if (((List<?>) block.get("contexts")).contains(Context.TIMER.name())) {
                    definition.put("contexts",List.of(branchContext));
                }
                return Map.copyOf(definition);
            }).toList();
    }

    static WebViewField editor(Object rawAbilities,String consumeLabel) {
        return RuleWorkspace.field("rule-script", editable(visibleRules(rawAbilities)), catalogue(consumeLabel),
            Map.of("root-type", ACTIVE, "root-context", Context.ACTIVE.name(),
                "root-default", Map.of("type", ACTIVE, "seconds", 30),
                "workspace-context", Map.of("targetKind", "consumable", "extensionsEnabled", false, "proceduresEnabled", true),
                "reporters", reporters(),
                "max-blocks", MAX_BLOCKS, "max-depth", MAX_DEPTH,
                "tool-choices", TOOL_CHOICES, "block-choices", Map.of(
                    "categories", BLOCK_CATEGORIES.stream().sorted().toList(),
                    "examples", List.of("gravel", "stone", "sand", "dirt", "diamond_ore", "iron_ore", "oak_log", "oak_leaves"))));
    }

    static List<Map<String, Object>> starter(String kind) {
        var program = editable(legacyBlocks(kind, Map.of("seconds", 30, "radius", 5, "hearts", 1)));
        if (ORE.equals(kind)) return List.of(withChildren(ACTIVE, Map.of("seconds", 30), List.of(
            withChildren("on-item-drops", Map.of(), List.of(
                withChildren("if-expression", Map.of("test", combine("or", List.of("gravel","#ore"))),
                    List.of(withChildren("for-each-player",Map.of("list",Map.of("kind","event-list","name","items")),
                        List.of(Map.of("type","set-stack-amount","stack","entry-item","amount",
                            Map.of("reporter","arithmetic","operator","multiply",
                                "left",Map.of("reporter","entry-count","object","entry-item"),"right",2)))))))))));
        if (AURA.equals(kind)) return List.of(withChildren(ACTIVE,Map.of("seconds",30),List.of(
            withChildren("while-active",Map.of("every",1),List.of(
                Map.of("type","set-player-list","name","nearby","list",Map.of("kind","players-in-range","radius",5,
                    "position",Map.of("kind","owner"),"exclude-owner",true)),
                withChildren("for-each-player",Map.of("list",Map.of("kind","list","name","nearby")),List.of(
                    withChildren("if-expression",Map.of("test",missingHealth()),List.of(
                        Map.of("type","heal","hearts",1))))))))));
        return program;
    }

    private static Map<String,Object> missingHealth() {
        return Map.of("op","number-compare","relation","lt",
            "left",Map.of("reporter","player-health"),"right",Map.of("reporter","player-max-health"));
    }

    /** Displays old programs without changing their saved rules or runtime before the user saves. */
    private static List<Map<String, Object>> editable(List<Map<String, Object>> rows) {
        if (rows.size() == 1 && ACTIVE.equals(rows.getFirst().get("type"))) {
            var root = rows.getFirst();
            var fields = new LinkedHashMap<String, Object>();
            fields.put("seconds", root.get("seconds"));
            if (root.containsKey(ScriptWorkspaceNotes.KEY)) fields.put(ScriptWorkspaceNotes.KEY, root.get(ScriptWorkspaceNotes.KEY));
            if (root.containsKey(ScriptWorkspaceLayout.KEY)) fields.put(ScriptWorkspaceLayout.KEY, root.get(ScriptWorkspaceLayout.KEY));
            if (root.containsKey(ScriptProcedures.DEFINITIONS)) fields.put(ScriptProcedures.DEFINITIONS, root.get(ScriptProcedures.DEFINITIONS));
            return List.of(withChildren(ACTIVE, fields, migrateChildren(root)));
        }
        List<Map<String, Object>> hats = new ArrayList<>();
        List<Map<String, Object>> immediate = new ArrayList<>();
        int duration = rows.stream().map(row -> row.get("seconds")).filter(Number.class::isInstance)
            .mapToInt(raw -> ((Number) raw).intValue()).max().orElse(30);
        for (Map<String, Object> row : rows) {
            String kind = String.valueOf(row.get("type"));
            if ("repeat".equals(kind) || "on-mine".equals(kind)) {
                if (!immediate.isEmpty()) {
                    hats.add(withChildren("when-started", Map.of(), migrateChildren(Map.of("children",List.copyOf(immediate)))));
                    immediate.clear();
                }
                int original = ((Number) row.get("seconds")).intValue();
                Map<String, Object> args = new LinkedHashMap<>();
                if (original < duration) args.put("legacy-cap", original);
                if ("repeat".equals(kind)) args.put("every", row.get("every"));
                hats.add(withChildren("repeat".equals(kind) ? "while-active" : "on-item-drops", args, migrateChildren(row)));
            } else if (ACTIVE.equals(kind)) {
                hats.addAll(migrateChildren(row));
            } else immediate.add(row);
        }
        if (!immediate.isEmpty()) hats.add(withChildren("when-started", Map.of(), migrateChildren(Map.of("children",List.copyOf(immediate)))));
        return List.of(withChildren(ACTIVE, Map.of("seconds", duration), hats));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> migrateChildren(Map<String, Object> row) {
        return ((List<Map<String, Object>>) row.getOrDefault("children", List.of())).stream().map(child -> {
            if (NEARBY.equals(child.get("type")))
                return withChildren("for-each-player", Map.of("list",Map.of("kind","players-in-range","radius",child.get("radius"),
                    "exclude-owner",true,"position",Map.of("kind","owner"))),migrateChildren(child));
            if ("if-player-hurt".equals(child.get("type")))
                return withChildren("if-expression", Map.of("test",missingHealth()), migrateChildren(child));
            if ("if-ore".equals(child.get("type")))
                return withChildren("if-expression", Map.of("test", compare("#ore")), migrateChildren(child));
            if ("if-block-matches".equals(child.get("type"))) {
                List<?> matches = (List<?>) child.get("matches");
                return withChildren("if-expression", Map.of("test", combine("all".equals(child.get("mode")) ? "and" : "or",
                    matches.stream().map(String::valueOf).toList())), migrateChildren(child));
            }
            var copy = new LinkedHashMap<>(child);
            if (child.containsKey("children")) copy.put("children", migrateChildren(child));
            if ("when-block-break".equals(copy.get("type")) || "on-item-drops".equals(copy.get("type"))) {
                copy.put("type","on-item-drops");
                var conditions = new ArrayList<Map<String, Object>>();
                for (String source : List.of("block", "tool")) {
                    Object selector = copy.remove(source);
                    if (selector instanceof String value && !value.equals("#any"))
                        conditions.add(compare(source, value));
                }
                if (!conditions.isEmpty()) {
                    Map<String, Object> test = conditions.size() == 1 ? conditions.getFirst()
                        : Map.of("op", "and", "left", conditions.getFirst(), "right", conditions.getLast());
                    var body = (List<Map<String, Object>>) copy.getOrDefault("children", List.of());
                    // Fuse with an existing single guard when it fits the expression bound.
                    if (body.size() == 1 && "if-expression".equals(body.getFirst().get("type"))
                        && expressionDepth(body.getFirst().get("test")) < 7) {
                        var guard = new LinkedHashMap<>(body.getFirst());
                        guard.put("test", Map.of("op", "and", "left", test, "right", guard.get("test")));
                        copy.put("children", List.of(guard));
                    } else copy.put("children", List.of(withChildren("if-expression", Map.of("test", test), body)));
                }
            }
            return (Map<String, Object>) copy;
        }).toList();
    }

    static String duration(Object abilities) {
        return String.valueOf(editable(visibleRules(abilities)).getFirst().get("seconds"));
    }

    static void saveEditor(Map<String, Object> item, Object blocks, Object duration) {
        Object program = blocks == null ? editable(visibleRules(item.get("abilities"))) : blocks;
        if (duration != null) {
            if (!(program instanceof List<?> rows) || rows.size() != 1 || !(rows.getFirst() instanceof Map<?, ?> root)
                || !ACTIVE.equals(root.get("type"))) throw new IllegalArgumentException("Reload the item before setting its script duration.");
            Map<String,Object> updated = new LinkedHashMap<>();
            root.forEach((key,value) -> updated.put(String.valueOf(key), value));
            updated.put("seconds", whole(duration, "Duration", 1, 60));
            // Once a user explicitly chooses the lifetime, all event hats share it.
            if (updated.get("children") instanceof List<?> hats) updated.put("children", hats.stream().map(hat -> {
                if (!(hat instanceof Map<?,?> map)) return hat;
                Map<Object,Object> copy = new LinkedHashMap<>(map);
                copy.remove("legacy-cap");
                return copy;
            }).toList());
            program = List.of(updated);
        }
        write(item, validate(program, false));
    }

    private static Map<String,Object> compare(String value) { return compare("block", value); }

    private static Map<String,Object> compare(String source, String value) {
        return Map.of("op",value.startsWith("#") ? "category":"is","source",source,"value",value);
    }

    private static int expressionDepth(Object expression) {
        if (!(expression instanceof Map<?,?> expr)) return 0;
        return 1 + Math.max(expressionDepth(expr.get("left")), expressionDepth(expr.get("right")));
    }

    private static Map<String,Object> combine(String op, List<String> values) {
        Map<String,Object> result = compare(values.getFirst());
        for (int i=1; i<values.size(); i++) result = Map.of("op",op,"left",result,"right",compare(values.get(i)));
        return result;
    }

    private static Map<String,Object> expression(Object raw, Context context, boolean checkContext) {
        return RuleExpressions.normalize(raw, (op,source,value) -> {
            if ("number-compare".equals(op)) {
                if (!Set.of("player-health","player-max-health","player-air","player-max-air","player-food","player-max-food","entry-count","damage","applied-damage","world-time").contains(source))
                    throw new IllegalArgumentException("Choose a number value.");
                return source;
            }
            if (checkContext && ((Set.of("event-block","event-tool").contains(source) && context != Context.ITEM_DROPS)
                || (context != Context.MINING && context != Context.ITEM_DROPS && Set.of("block","tool").contains(source))))
                throw new InvalidContext(MINING_VALUE_WARNING);
            Set<String> categories = switch (source) {
                case "block", "event-block", "entry-material" -> BLOCK_CATEGORIES;
                case "tool", "event-tool" -> Set.copyOf(TOOL_CHOICES);
                default -> throw new IllegalArgumentException("Choose block broken or tool used.");
            };
            if (TypedProcedures.isAlias(value)) return String.valueOf(value);
            String material = selector(value, categories, source);
            if (material.startsWith("#") != "category".equals(op)) throw new IllegalArgumentException(
                "Use “is” for a specific material and “in category” for a category.");
            return material;
        });
    }

    private static Object normalizeMessage(Object raw, Context context, boolean checkContext) {
        if (raw instanceof String text && !text.isBlank() && text.length() <= 100) return text;
        if (!(raw instanceof Map<?,?> message)) throw new IllegalArgumentException("Type a message or connect a value to say.");
        String kind = String.valueOf(message.get("kind"));
        if (RuleVariables.GET.equals(kind) || RuleVariables.TYPE.equals(kind))
            return Map.of("kind",kind,"name",RuleVariables.name(message.get("name")));
        Object input = message.get("value");
        Object value = switch (kind) {
            case "mob-reference" -> RuleMobActions.reference(input);
            case "number" -> RuleExpressions.numberOperand(input, (op,reporter,ignored) -> {
                if (!Set.of("damage","applied-damage","entry-count","player-health","player-max-health","player-air","player-max-air","player-food","player-max-food","world-time").contains(reporter))
                    throw new IllegalArgumentException("Choose a number value.");
                return reporter;
            });
            case "position" -> RulePositions.normalize(input);
            case "condition" -> expression(input,context,checkContext);
            case "list-value" -> RuleListValues.normalize(input);
            case "text" -> RuleExpressions.textOperand(input);
            case "object" -> {
                Object source = input instanceof Map<?,?> object ? object.get("kind") : input;
                if (!(source instanceof String id) || !Set.of("block","tool","player","owner","damager").contains(id))
                    throw new IllegalArgumentException("Choose an object to say.");
                yield Map.of("kind",id,"property","name");
            }
            case "entry-material" -> Map.of("reporter","entry-material");
            case "category", "literal" -> {
                if (!(input instanceof String text) || text.isBlank() || text.length() > 80)
                    throw new IllegalArgumentException("Choose a short Minecraft ID or category.");
                yield text;
            }
            default -> throw new IllegalArgumentException("Choose a value to say.");
        };
        return Map.of("kind",kind,"value",value);
    }

    static boolean test(Map<?,?> expr, String broken, String held) {
        return test(expr,broken,held,ignored -> Double.NaN);
    }

    static boolean test(Map<?,?> expr, String broken, String held, RuleExpressions.NumberLookup numbers) {
        return test(expr,broken,held,"",numbers);
    }

    static boolean test(Map<?,?> expr, String broken, String held, String entryMaterial, RuleExpressions.NumberLookup numbers) {
        return test(expr,broken,held,entryMaterial,"",numbers);
    }

    static boolean test(Map<?,?> expr,String broken,String held,String entryMaterial,String damager,RuleExpressions.NumberLookup numbers) {
        return test(expr,broken,held,entryMaterial,damager,numbers,(property,object) -> null,position -> null);
    }

    static boolean test(Map<?,?> expr,String broken,String held,String entryMaterial,String damager,
                        RuleExpressions.NumberLookup numbers, RuleExpressions.ObjectTextLookup objects,
                        java.util.function.Function<Map<?,?>,RulePositions.Point> positions) {
        return RuleExpressions.test(expr, (op,source,value) -> "entity-kind".equals(op) ? damager.equals(value)
            : matches(TypedProcedures.isAlias(value) ? objects.value(RuleVariables.GET,String.valueOf(value).substring(9)) : String.valueOf(value), switch (source) {
                case "tool", "event-tool" -> held;
                case "entry-material" -> entryMaterial;
                default -> broken;
            }), numbers, objects, positions);
    }

    private static Map<String, Object> withChildren(String type, Map<String, Object> fields, List<Map<String, Object>> children) {
        var node = new LinkedHashMap<>(fields);
        node.put("type", type);
        node.put("children", children);
        return node;
    }

    private static List<Map<String, Object>> legacyBlocks(String kind, Map<?, ?> row) {
        int seconds = whole(row.get("seconds"), "Time", 1, 60);
        return switch (kind) {
            case AURA -> {
                int radius = whole(row.get("radius"), "Radius", 1, 10);
                int hearts = whole(row.get("hearts"), "Hearts", 1, 4);
                yield List.of(withChildren("repeat", Map.of("seconds", seconds, "every", 1),
                    List.of(withChildren("for-each-nearby-player", Map.of("radius", radius),
                        List.of(Map.of("type", "heal", "hearts", hearts))))));
            }
            case ORE -> List.of(withChildren("on-mine", Map.of("seconds", seconds), List.of(
                withChildren("if-ore", Map.of(), List.of(Map.of("type", "multiply-drops", "factor", 2))))));
            default -> throw new IllegalArgumentException("Unknown legacy rule.");
        };
    }

    static List<RuleBlock> actionProgram(String kind, Map<?, ?> action) {
        return validate(PROGRAM.equals(kind) ? action.get("blocks") : legacyBlocks(kind, action));
    }

    static List<RuleBlock> validate(Object raw) {
        return validate(raw, true);
    }

    private static List<RuleBlock> validate(Object raw, boolean checkContext) {
        if (!(raw instanceof List<?> roots) || roots.size() != 1
            || !(roots.getFirst() instanceof Map<?, ?> root) || !ACTIVE.equals(root.get("type"))
            || !root.containsKey(ScriptWorkspaceNotes.KEY) && !root.containsKey(ScriptWorkspaceLayout.KEY))
            return validateWithProcedures(raw, checkContext);

        // Notes, drafts, and stack positions are editor-only and never reach the compiler.
        var executable = new LinkedHashMap<>(root);
        var rawNotes = executable.remove(ScriptWorkspaceNotes.KEY);
        var rawLayout = executable.remove(ScriptWorkspaceLayout.KEY);
        var program = validateWithProcedures(List.of(executable), checkContext);
        if (checkContext) return program;
        var notes = root.containsKey(ScriptWorkspaceNotes.KEY) ? ScriptWorkspaceNotes.normalize(rawNotes) : List.of();
        var layout = root.containsKey(ScriptWorkspaceLayout.KEY) ? ScriptWorkspaceLayout.normalize(rawLayout) : Map.of();
        if (notes.isEmpty() && layout.isEmpty()) return program;
        var authored = program.getFirst();
        var args = new LinkedHashMap<>(authored.args());
        if (!notes.isEmpty()) args.put(ScriptWorkspaceNotes.KEY, notes);
        if (!layout.isEmpty()) args.put(ScriptWorkspaceLayout.KEY, layout);
        return List.of(new RuleBlock(authored.type(), args, authored.children(), authored.otherwise()));
    }

    private static List<RuleBlock> validateWithProcedures(Object raw, boolean checkContext) {
        TypedProcedures.rejectInternal(raw);
        if (raw instanceof List<?> roots && roots.size() == 1 && roots.getFirst() instanceof Map<?, ?> root
            && ACTIVE.equals(root.get("type")) && root.containsKey(ScriptProcedures.DEFINITIONS)) {
            if (TypedProcedures.applicable(root)) {
                var typed = TypedProcedures.compile(root);
                var compiled = validateProgram(typed.blocks(),checkContext);
                if (checkContext) return compiled;
                return List.of(new RuleBlock(ACTIVE,typed.authoredArgs(),authoredRows(typed.authoredChildren())));
            }
            var definitions = ScriptProcedures.read(root.get(ScriptProcedures.DEFINITIONS));
            var work = new int[1];
            var savedDefinitions = new ArrayList<Map<String, Object>>();
            for (var definition : definitions) {
                var body = check(definition.body(), Context.TIMER, 3, work, false, false);
                checkProcedureBody(body);
                savedDefinitions.add(Map.of("id", definition.id(), "name", definition.name(),
                    ScriptProcedures.CHILDREN, body.stream().map(RuleBlock::serialize).toList()));
            }
            var authored = check(raw, Context.CONSUME, 1, work, false, false).getFirst();
            var expanded = validateProgram(ScriptProcedures.expand(roots, definitions, MAX_BLOCKS, MAX_DEPTH), checkContext);
            if (checkContext) return expanded;
            var args = new LinkedHashMap<>(authored.args());
            if (!savedDefinitions.isEmpty()) args.put(ScriptProcedures.DEFINITIONS, List.copyOf(savedDefinitions));
            return List.of(new RuleBlock(authored.type(), args, authored.children(), authored.otherwise()));
        }
        return validateProgram(raw, checkContext);
    }

    private static List<RuleBlock> authoredRows(List<?> rows) {
        var result = new ArrayList<RuleBlock>();
        for (Object raw : rows) {
            if (!(raw instanceof Map<?, ?> row)) throw new IllegalArgumentException("Choose a block.");
            var args = new LinkedHashMap<String,Object>();
            row.forEach((key,value) -> { if (!Set.of("type","children","otherwise").contains(key))
                args.put(String.valueOf(key),value); });
            var children = row.get("children") instanceof List<?> list ? authoredRows(list) : List.<RuleBlock>of();
            var otherwise = row.get("otherwise") instanceof List<?> list ? authoredRows(list) : List.<RuleBlock>of();
            result.add(new RuleBlock(String.valueOf(row.get("type")),args,children,otherwise));
        }
        return List.copyOf(result);
    }

    // Spawn-result reporters identify one exact lexical spawn block. Until they
    // have per-call IDs, disallow defining that block in a reusable procedure.
    private static void checkProcedureBody(List<RuleBlock> blocks) {
        for (var block : blocks) {
            if ((RuleMobSpawns.isSpawn(block.type()) || Set.of("repeat", "on-mine").contains(block.type())))
                throw new IllegalArgumentException("My Blocks cannot contain a spawn block or start another event.");
            checkProcedureBody(block.children());
            checkProcedureBody(block.otherwise());
        }
    }

    private static List<RuleBlock> validateProgram(Object raw, boolean checkContext) {
        var program = check(raw, Context.CONSUME, 1, new int[] { 0 }, checkContext, false);
        if (hasProcedureCalls(program)) throw new IllegalArgumentException("Choose a My Block that still exists.");
        if (program.stream().anyMatch(node -> ACTIVE.equals(node.type())) && program.size() != 1)
            throw new IllegalArgumentException("A consumable script can have only one duration.");
        if (program.size() == 1 && ACTIVE.equals(program.getFirst().type())) {
            var lifetime = program.getFirst();
            for (RuleBlock hat : lifetime.children())
                if ("while-active".equals(hat.type()) && repeatTicks(hat) > cap(hat,lifetime.number("seconds")) * 20)
                    throw new IllegalArgumentException("The repeat interval must fit inside the script duration.");
        }
        if (checkContext) checkTypes(program,Map.of("player","player"),new LinkedHashMap<>(),null);
        return program;
    }

    private static boolean hasProcedureCalls(List<RuleBlock> blocks) {
        return blocks.stream().anyMatch(block -> ScriptProcedures.CALL.equals(block.type())
            || hasProcedureCalls(block.children()) || hasProcedureCalls(block.otherwise()));
    }

    private static String listType(Map<?,?> value, Map<String,String> event, Map<String,String> locals) {
        String name = String.valueOf(value.get("name"));
        return switch (String.valueOf(value.get("kind"))) {
            case "list", "variable" -> locals.getOrDefault(name,"unknown");
            case "world-list" -> "world";
            case RuleListValues.SPLIT, RuleListValues.EFFECTS -> "text";
            case "mobs-in-range" -> "mob";
            case "event-list" -> {
                String type = event.get(name);
                if (type == null) throw new InvalidContext("“" + name + "” is not available from this event.");
                yield type;
            }
            default -> "player";
        };
    }

    private static void checkTypes(List<RuleBlock> blocks, Map<String,String> event, Map<String,String> locals, String entry) {
        for (RuleBlock block : blocks) {
            String kind = block.type(), childEntry = entry;
            Map<String,String> childEvent = event;
            if (EVENT_VALUES.containsKey(kind)) {
                childEvent = new LinkedHashMap<>();
                childEvent.put("player","player");
                for (String name : EVENT_VALUES.get(kind).keySet()) childEvent.put(name,switch(name) {
                    case "items" -> "item"; case "blocks" -> "block"; default -> name;
                });
                // Previously saved loops over this event can still read their one-entry list.
                if ("on-item-drops".equals(kind)) childEvent.put("blocks","block");
            }
            if ("set-player-list".equals(kind) || "for-each-player".equals(kind)) {
                String type = listType((Map<?,?>)block.args().get("list"),event,locals);
                if ("set-player-list".equals(kind)) locals.put(block.text("name"),type);
                else childEntry = type;
            } else if (NEARBY.equals(kind)) childEntry = "player";
            if ("scale-entry-count".equals(kind) && !"item".equals(entry)
                || "set-stack-amount".equals(kind) && !"item".equals(entry) && !"unknown".equals(entry))
                throw new InvalidContext("Item count needs a loop over items.");
            if (RuleInventory.DROP.equals(kind) && !event.containsKey("items"))
                throw new InvalidContext("Use Add to pending drops under an event with drops.");
            if (RuleInventory.TAKE.equals(kind) && !event.containsKey("opened-container"))
                throw new InvalidContext("Use Take from opened container under the Container opened event.");
            if ("clear-list".equals(kind)) listType((Map<?,?>)block.args().get("list"),event,locals);
            if ("heal".equals(kind) && block.args().get("who") instanceof String ref && !Set.of("owner","current").contains(ref))
                checkMobReference(ref,event,entry);
            for (String field : List.of("subject","mount")) {
                if (block.args().get(field) instanceof String ref) checkMobReference(ref,event,entry);
            }
            for (Object input : block.args().values()) {
                checkEventValues(input,event);
                checkEntryValues(input,entry);
                if (input instanceof TypedProcedures.CheckedOperand operand) checkProcedureValues(operand,event,locals,entry);
                if (input instanceof TypedProcedures.CheckedCall call)
                    call.arguments().values().forEach(argument -> checkProcedureValues(argument,event,locals,entry));
                if (TypedProcedures.EXEC_EVAL.equals(kind) && input instanceof List<?> bindings)
                    for (Object raw : bindings) if (raw instanceof TypedProcedures.CheckedBinding binding)
                        checkProcedureValues(binding.call(),event,locals,entry);
            }
            if ("tell".equals(kind) && block.args().get("recipients") instanceof Map<?,?> recipients
                && !Set.of("player","owner","named-player").contains(recipients.get("kind"))) listType(recipients,event,locals);
            if (("say".equals(kind) || "tell".equals(kind)) && block.args().get("message") instanceof Map<?,?> message) {
                if ("list-value".equals(message.get("kind"))) listType((Map<?,?>)message.get("value"),event,locals);
            }
            // A declaration inside a conditional or loop is not guaranteed to run.
            checkTypes(block.children(),childEvent,new LinkedHashMap<>(locals),childEntry);
            checkTypes(block.otherwise(),childEvent,new LinkedHashMap<>(locals),childEntry);
        }
    }

    private static void checkProcedureValues(TypedProcedures.CheckedCall call,Map<String,String> event,
                                             Map<String,String> locals,String entry) {
        for (var value : call.arguments().values()) checkProcedureValues(value,event,locals,entry);
        checkTypes(call.body(),event,new LinkedHashMap<>(locals),entry);
    }

    private static void checkProcedureValues(TypedProcedures.CheckedOperand operand,Map<String,String> event,
                                             Map<String,String> locals,String entry) {
        checkEventValues(operand.expression(),event);
        checkEntryValues(operand.expression(),entry);
        if (operand.expression() instanceof Map<?, ?> map) {
            if ("mob-reference".equals(map.get("kind"))) checkMobReference(String.valueOf(map.get("value")),event,entry);
            if ("list-value".equals(map.get("kind"))) listType((Map<?, ?>)map.get("value"),event,locals);
            if (Set.of("block-reference","item-reference").contains(map.get("kind"))) {
                String chip = String.valueOf(map.get("value"));
                if (Set.of("block","tool").contains(chip) && !event.containsKey(chip))
                    throw new InvalidContext("This event does not provide that item or block.");
                if ("entry-block".equals(chip) && !Set.of("block","unknown").contains(String.valueOf(entry))
                    || "entry-item".equals(chip) && !Set.of("item","unknown").contains(String.valueOf(entry)))
                    throw new InvalidContext("Use this My Block inside a loop over the matching blocks or items.");
            }
        }
        for (var binding : operand.bindings()) checkProcedureValues(binding.call(),event,locals,entry);
    }

    private static void checkMobReference(String ref, Map<String,String> event, String entry) {
        if ((Set.of("mob","target","damager").contains(ref) && !event.containsKey(ref))
            || ("owner".equals(ref) && !event.containsKey("player")))
            throw new InvalidContext("This event does not provide that entity chip.");
        if ("entry-mob".equals(ref) && !"mob".equals(entry) && !"unknown".equals(entry))
            throw new InvalidContext("Connect the mob from a loop over mobs.");
    }

    private static void checkEventValues(Object raw,Map<String,String> event) {
        if (!(raw instanceof Map<?,?> value)) return;
        String kind=String.valueOf(value.get("kind"));
        if ("owner".equals(kind) && !event.containsKey("player"))
            throw new InvalidContext("This event does not provide a player chip.");
        if ("location".equals(kind) && !event.containsKey(kind))
            throw new InvalidContext("This event does not provide a location chip.");
        if ("mob".equals(kind) && Set.of("name","type").contains(String.valueOf(value.get("property"))) && !event.containsKey("mob"))
            throw new InvalidContext("This event does not provide a mob chip.");
        if ("location-of".equals(kind)) {
            String object=String.valueOf(value.get("object"));
            String chip="owner".equals(object) ? "player" : object;
            if (Set.of("player","npc","block","tool","damager","mob").contains(chip)
                && !"player".equals(object) && !event.containsKey(chip))
                throw new InvalidContext("This event does not supply the object for Location of.");
        }
        if ("tool".equals(value.get("object")) && !event.containsKey("tool"))
            throw new InvalidContext("Connect a tool supplied by this event.");
        if ((kind.startsWith("held-") && kind.endsWith("-owner") ||
            String.valueOf(value.get("object")).matches("held-(main|off)-owner")) && !event.containsKey("player"))
            throw new InvalidContext("Connect a player supplied by this event.");
        if ("slime-size".equals(value.get("reporter")) && value.get("subject") instanceof String ref)
            checkMobReference(ref,event,"unknown");
        if (Set.of("npc","npc-location").contains(kind) && !event.containsKey("npc"))
            throw new InvalidContext("Connect an NPC supplied by this event.");
        if ((Set.of("from","to","damager").contains(kind) && !event.containsKey(kind))
            || (Set.of("block","tool").contains(kind) && value.containsKey("property") && !event.containsKey(kind))
            || ("event".equals(value.get("property")) && Set.of("cause","reply").contains(kind) && !event.containsKey(kind))
            || (Set.of("damage","applied-damage").contains(String.valueOf(value.get("reporter"))) && !event.containsKey(value.get("reporter"))))
            throw new InvalidContext("That value is only available under the event it came from.");
        if ((Set.of("world-of-event-player","held-item-of-event-player").contains(String.valueOf(value.get("property"))) || "owner".equals(value.get("player"))) && !event.containsKey("player"))
            throw new InvalidContext("Use a player from this event, or connect Current player.");
        for (Object child : value.values()) checkEventValues(child,event);
    }

    private static void checkEntryValues(Object tree, String entry) {
        if (!(tree instanceof Map<?,?> node)) return;
        String reporter = String.valueOf(node.containsKey("reporter") ? node.get("reporter") : node.get("source"));
        if ((String.valueOf(node.get("property")).startsWith("entry-world:") || Boolean.TRUE.equals(node.get("world-entry")))
            && !"world".equals(entry) && !"unknown".equals(entry))
            throw new InvalidContext("Use this world inside a loop over worlds.");
        String object = String.valueOf(node.containsKey("object") ? node.get("object") : node.get("kind"));
        if ("legacy-entry".equals(object) && !"block".equals(entry) && !"item".equals(entry))
            throw new InvalidContext("Connect a block or item stack from a loop.");
        if ("entry-block".equals(object) && !"block".equals(entry))
            throw new InvalidContext("Connect a block from a loop over blocks.");
        if ("entry-item".equals(object) && !"item".equals(entry) && !"unknown".equals(entry))
            throw new InvalidContext("Connect an item stack from a loop over items.");
        if ("entry-material".equals(reporter) && !node.containsKey("object") && !"block".equals(entry) && !"item".equals(entry))
            throw new InvalidContext("Entry material needs a loop over blocks or items.");
        if ("entry-count".equals(reporter) && !node.containsKey("object") && !"item".equals(entry))
            throw new InvalidContext("Item count needs a loop over items.");
        if (Set.of("player-health","player-max-health","player-air","player-max-air","player-food","player-max-food").contains(reporter) && entry != null && !"player".equals(entry) && !"unknown".equals(entry))
            throw new InvalidContext("This value needs a player, not a block or item.");
        for (Object child : node.values()) checkEntryValues(child,entry);
    }

    static void checkAttachmentValues(List<RuleBlock> blocks, Map<String,String> eventValues) {
        checkTypes(blocks,eventValues,new LinkedHashMap<>(),null);
    }

    static List<RuleBlock> checkAttachmentBody(Object raw, boolean damage, int[] count) {
        return checkAttachmentBody(raw, damage, false, count);
    }

    static List<RuleBlock> checkAttachmentBody(Object raw, boolean damage, boolean walking, int[] count) {
        return check(raw, walking ? Context.WALK : damage ? Context.DAMAGE : Context.TIMER, 3, count, true, false);
    }

    static List<RuleBlock> checkWaitingArmourBody(Object raw, boolean walking, int[] count) {
        return check(raw, walking ? Context.WALK : Context.TIMER, 3, count, true, false, null, true);
    }

    static List<RuleBlock> sharedBody(List<?> raw, Map<String,String> eventValues, java.util.function.BiConsumer<String, Map<String, Object>> extension) {
        var blocks = check(raw, Context.TIMER, 3, new int[1], true, false, extension);
        checkTypes(blocks,eventValues,new LinkedHashMap<>(),null);
        return blocks;
    }

    private static List<RuleBlock> check(Object raw, Context context, int depth, int[] count, boolean checkContext, boolean nearbyAncestor) {
        return check(raw, context, depth, count, checkContext, nearbyAncestor, null);
    }

    private static List<RuleBlock> check(Object raw, Context context, int depth, int[] count, boolean checkContext,
                                         boolean nearbyAncestor, java.util.function.BiConsumer<String, Map<String,Object>> extension) {
        return check(raw, context, depth, count, checkContext, nearbyAncestor, extension, false);
    }

    private static List<RuleBlock> check(Object raw, Context context, int depth, int[] count, boolean checkContext,
                                         boolean nearbyAncestor, java.util.function.BiConsumer<String, Map<String,Object>> extension,
                                         boolean allowWait) {
        if (!(raw instanceof List<?> rows))
            throw new IllegalArgumentException("Add blocks using the Rules editor.");
        if (rows.isEmpty()) return List.of();
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("There are too many layers of blocks.");
        List<RuleBlock> result = new ArrayList<>();
        for (Object rawRow : rows) {
            if (++count[0] > MAX_BLOCKS) throw new IllegalArgumentException("Use at most " + MAX_BLOCKS + " blocks.");
            if (rawRow instanceof TypedProcedures.Call call) {
                if (context == Context.ACTIVE || depth < 3)
                    throw new IllegalArgumentException("Put a My Block call inside an event or definition.");
                var checked = checkProcedureCall(call,context,depth,count,checkContext,nearbyAncestor);
                result.add(new RuleBlock(TypedProcedures.EXEC_CALL,Map.of("call",checked),checked.body()));
                continue;
            }
            if (rawRow instanceof TypedProcedures.Returns returns) {
                var value = checkProcedureOperand(returns.value(),context,depth,count,checkContext,nearbyAncestor);
                result.add(new RuleBlock(TypedProcedures.EXEC_RETURN,Map.of("value",value),List.of()));
                continue;
            }
            if (rawRow instanceof TypedProcedures.Eval eval) {
                if (context == Context.ACTIVE || depth < 3)
                    throw new IllegalArgumentException("Connect My Block values inside an event or definition.");
                var bindings = checkProcedureBindings(eval.bindings(),context,depth,count,checkContext,nearbyAncestor);
                --count[0]; // Wrappers are implementation details, not authored statement blocks.
                var body = check(List.of(eval.block()),context,depth,count,checkContext,nearbyAncestor,extension,allowWait);
                result.add(new RuleBlock(TypedProcedures.EXEC_EVAL,Map.of("bindings",bindings),body));
                continue;
            }
            if (!(rawRow instanceof Map<?, ?> row) || !(row.get("type") instanceof String kind))
                throw new IllegalArgumentException("Choose a block.");
            if (ScriptProcedures.CALL.equals(kind)) {
                if (checkContext || context == Context.ACTIVE || depth < 3
                    || row.containsKey("children") || row.containsKey("otherwise"))
                    throw new IllegalArgumentException("Put a My Block call inside an event or a definition.");
                result.add(new RuleBlock(kind, Map.of(ScriptProcedures.ID, ScriptProcedures.identifier(row.get(ScriptProcedures.ID))), List.of()));
                continue;
            }
            if (RuleWait.ACTION.equals(kind)) {
                if (!allowWait) throw new InvalidContext("Wait works in armour walk or wear events, not here.");
                if (row.containsKey("children") || row.containsKey("otherwise"))
                    throw new IllegalArgumentException("Connect the next block below Wait.");
                String unit = RuleWait.unit(row.get("unit"));
                Object amount = RuleExpressions.numberOperand(row.get("amount"), (op, reporter, input) -> reporter);
                if (amount instanceof Number literal) RuleWait.delay(literal.doubleValue(), unit);
                result.add(new RuleBlock(kind, Map.of("amount", amount, "unit", unit), List.of()));
                continue;
            }
            if (extension != null && kind.indexOf(':') >= 0) {
                var fields = new LinkedHashMap<String,Object>();
                for (var field : row.entrySet()) {
                    if (!(field.getKey() instanceof String id)) throw new IllegalArgumentException("Invalid extension field.");
                    if (!"type".equals(id)) fields.put(id,field.getValue());
                }
                extension.accept(kind,fields);
                result.add(new RuleBlock(kind,fields,List.of()));
                continue;
            }
            if (extension != null && Set.of(ACTIVE,"repeat","on-mine").contains(kind))
                throw new InvalidContext("Events are supplied by this editor, not by action blocks.");
            if (RuleMobActions.ACTIONS.contains(kind)) {
                if (!PEOPLE.contains(context)) throw new InvalidContext("Put this action under an event.");
                result.add(new RuleBlock(kind,RuleMobActions.validate(kind,row,false),List.of()));
                continue;
            }
            if (RuleMobSpawns.CUSTOM.equals(kind)) {
                if (!PEOPLE.contains(context)) throw new InvalidContext("Put Spawn Custom Mob under an event.");
                result.add(new RuleBlock(kind,RuleMobSpawns.validateCustom(row,false),List.of()));
                continue;
            }
            if (RuleInventory.ACTIONS.contains(kind)) {
                if (!PEOPLE.contains(context)) throw new InvalidContext("Put this action under an event.");
                result.add(new RuleBlock(kind,RuleInventory.validate(kind,row),List.of()));
                continue;
            }
            if (RuleWorldActions.ACTIONS.contains(kind)) {
                if (!PEOPLE.contains(context)) throw new InvalidContext("Put this action under an event.");
                result.add(new RuleBlock(kind,RuleWorldActions.validate(kind,row,false),List.of()));
                continue;
            }
            if (RuleSignals.ACTIONS.contains(kind)) {
                if (!PEOPLE.contains(context)) throw new InvalidContext("Put this action under an event.");
                result.add(new RuleBlock(kind,RuleSignals.validate(kind,row,false),List.of()));
                continue;
            }
            Block block = BLOCKS.stream().filter(b -> b.id().equals(kind)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown block: " + kind));
            boolean event = block.contexts().contains(Context.ACTIVE);
            if (event != (context == Context.ACTIVE))
                throw new IllegalArgumentException("Event blocks go at the top of their own stack.");
            if ((checkContext || depth == 1) && !block.contexts().contains(context))
                throw new InvalidContext(contextWarning(block));
            if (checkContext && nearbyAncestor && playerLoop(kind))
                throw new InvalidContext(NEARBY_NESTING);
            Map<String, Object> args = new LinkedHashMap<>();
            for (Field field : block.fields()) {
                Object value = row.get(field.id());
                if ("stack".equals(field.id())) {
                    if (("set-stack-amount".equals(kind) || value != null) && !"entry-item".equals(value))
                        throw new InvalidContext("Only a dropped stack from a loop over items can be changed.");
                    args.put("stack","entry-item");
                } else if ("list".equals(field.id())) args.put(field.id(),
                    "clear-list".equals(kind) ? RuleListValues.clearSource(value) : RuleListValues.normalize(value));
                else if ("amount".equals(field.id())) {
                    var amount = RuleExpressions.numberOperand(value,(op,reporter,input) -> {
                        if (!Set.of("damage","applied-damage","entry-count","player-health","player-max-health","player-air","player-max-air","player-food","player-max-food","world-time").contains(reporter))
                            throw new IllegalArgumentException("Connect a number or an amount block.");
                        return reporter;
                    });
                    if ("set-stack-amount".equals(kind) && amount instanceof Number n && (n.doubleValue() < 0 || n.doubleValue() != Math.rint(n.doubleValue())))
                        throw new IllegalArgumentException("Enter a non-negative whole amount.");
                    args.put("amount",amount);
                }
                else if ("variable-name".equals(field.id())) args.put(field.id(),RuleVariables.name(value));
                else if ("variable-value".equals(field.id())) args.put(field.id(),normalizeMessage(value,context,checkContext));
                else if ("name".equals(field.id())) args.put(field.id(),RuleListValues.name(value));
                else if ("player-name".equals(field.id())) {
                    if (!(value instanceof String text) || !text.strip().matches("[a-zA-Z0-9_]{1,16}"))
                        throw new IllegalArgumentException("Enter a Minecraft player name, or current.");
                    args.put(field.id(), text.strip());
                } else if ("recipients".equals(field.id())) {
                    args.put("recipients", RuleListValues.messageRecipients(value,false));
                } else if ("message-type".equals(field.id())) {
                    Object style = value == null ? "info" : value;
                    if (!List.of("info","success","warning","error").contains(style))
                        throw new IllegalArgumentException("Choose a message style.");
                    args.put("message-type",style);
                }
                else if ("matches".equals(field.id())) {
                    if (!(value instanceof List<?> list) || list.isEmpty() || list.size() > 6)
                        throw new IllegalArgumentException("Choose one to six block types or categories.");
                    args.put(field.id(), list.stream().map(v -> selector(v, BLOCK_CATEGORIES, "block")).toList());
                } else if ("who".equals(field.id())) {
                    if (value == null) value = "current";
                    if (!Set.of("owner","current").contains(value) && !TypedProcedures.isAlias(value)) {
                        if (!"heal".equals(kind)) throw new IllegalArgumentException("Choose me or the current target.");
                        value = RuleMobActions.reference(value);
                    }
                    args.put("who",value);
                } else if ("mob".equals(field.id())) {
                    args.put(field.id(),RuleMobSpawns.vanillaSource(value,false));
                } else if (RuleLoopCount.ACTION.equals(kind) && "times".equals(field.id())) {
                    args.put(field.id(),RuleLoopCount.source(value,false));
                } else if ("give-effect".equals(kind) && Set.of("level","duration").contains(field.id())) {
                    args.put(field.id(),RuleEffectNames.numberSource(value,false,field.min(),field.max()));
                } else if ("effect".equals(field.id())) {
                    args.put(field.id(),RuleEffectNames.source(value,false));
                } else if ("flower".equals(field.id())) {
                    args.put(field.id(),RuleFlowers.source(value,false,false));
                } else if ("position".equals(field.id())) {
                    args.put(field.id(),RulePositions.normalize(value));
                } else if ("entity".equals(field.id())) {
                    if (!(value instanceof Map<?,?> entity) || !"damager".equals(entity.get("kind")))
                        throw new IllegalArgumentException("Connect an entity, such as Damager.");
                    args.put(field.id(),Map.of("kind","damager"));
                } else if ("hearts".equals(field.id()) && Set.of("heal","deal-damage").contains(kind)) {
                    var amount = RuleExpressions.numberOperand(value,(op,reporter,input) -> {
                        if (!Set.of("damage","applied-damage","entry-count","player-health","player-max-health","player-air","player-max-air","player-food","player-max-food","world-time").contains(reporter))
                            throw new IllegalArgumentException("Connect a number, such as Damage.");
                        return reporter;
                    });
                    if (amount instanceof Number n && n.doubleValue() <= 0)
                        throw new IllegalArgumentException("Use more than zero hearts.");
                    args.put("hearts",amount);
                } else if ("message".equals(field.id())) {
                    args.put(field.id(), normalizeMessage(value,context,checkContext));
                } else if ("test".equals(field.id())) {
                    args.put(field.id(), expression(value,context,checkContext));
                } else if ("block".equals(field.id())) {
                    var allowed = new java.util.HashSet<>(BLOCK_CATEGORIES);
                    allowed.add("#any");
                    args.put(field.id(), selector(value == null ? "#any" : value, allowed, "block"));
                } else if ("tool".equals(field.id())) {
                    args.put(field.id(), selector(value, Set.copyOf(TOOL_CHOICES), "tool"));
                } else if ("mode".equals(field.id())) {
                    if (!"any".equals(value) && !"all".equals(value))
                        throw new IllegalArgumentException("Choose AND or OR for the block check.");
                    args.put(field.id(), value);
                } else if ("while-active".equals(kind) && "every".equals(field.id()) && row.containsKey("unit")) {
                    var unit = row.get("unit");
                    RuleInterval.ticks(value,unit);
                    args.put("every",((Number)value).intValue());
                    args.put("unit",unit);
                } else if (field.isNumber()) args.put(field.id(), whole(value, field.label(), field.min(), field.max()));
                else if (value instanceof String str && !str.isBlank() && str.length() <= field.max())
                    args.put(field.id(), str);
                else throw new IllegalArgumentException(field.label() + " must have 1 to " + field.max() + " characters.");
            }
            // Older packs can still execute without being saved through the editor first.
            if ("when-block-break".equals(kind) || "on-item-drops".equals(kind)) {
                var blocks = new java.util.HashSet<>(BLOCK_CATEGORIES);
                blocks.add("#any");
                if (row.containsKey("block")) args.put("block", selector(row.get("block"), blocks, "block"));
                if (row.containsKey("tool")) args.put("tool", selector(row.get("tool"), Set.copyOf(TOOL_CHOICES), "tool"));
            }
            if (row.containsKey("legacy-cap") && ("while-active".equals(kind) || "when-block-break".equals(kind) || "on-item-drops".equals(kind)))
                args.put("legacy-cap", whole(row.get("legacy-cap"), "Original script duration", 1, 60));
            if ("repeat".equals(kind) && ((int) args.get("every")) > ((int) args.get("seconds")))
                throw new IllegalArgumentException("The timer must run for at least one full repeat.");
            Object children = row.containsKey("children") ? row.get("children") : List.of();
            List<RuleBlock> nested = List.of();
            if (block.children() != null) {
                nested = check(children, inheritsContext(block) ? context : block.children(), depth + 1, count, checkContext, nearbyAncestor || playerLoop(kind), extension, allowWait);
                if (nested.isEmpty() && !(row.get("otherwise") instanceof List<?> alternate && !alternate.isEmpty()) && !event && !ACTIVE.equals(kind)) throw new IllegalArgumentException("Add at least one block inside “" + block.label() + "”.");
            } else if (!(children instanceof List<?> list) || !list.isEmpty()) {
                throw new IllegalArgumentException("“" + block.label() + "” does not take blocks inside it.");
            }
            List<RuleBlock> otherwise = List.of();
            if (row.containsKey("otherwise")) {
                if (!"if-expression".equals(kind)) throw new IllegalArgumentException("Only If supports Else.");
                otherwise = check(row.get("otherwise"), context, depth + 1, count, checkContext, nearbyAncestor, extension, allowWait);
            }
            if ("spawn-mob".equals(kind) && row.containsKey("result"))
                args.put("result",RuleMobActions.spawnId(row.get("result")));
            result.add(new RuleBlock(kind, args, nested, otherwise));
        }
        return List.copyOf(result);
    }

    private static TypedProcedures.CheckedCall checkProcedureCall(TypedProcedures.Call call, Context context, int depth,
                                                                   int[] count, boolean contextChecks, boolean nearby) {
        var args = new LinkedHashMap<String,TypedProcedures.CheckedOperand>();
        call.arguments().forEach((name,operand) -> args.put(name,
            checkProcedureOperand(operand,context,depth,count,contextChecks,nearby)));
        var body = check(call.body(),context,depth,count,contextChecks,nearby);
        return new TypedProcedures.CheckedCall(call.result(),java.util.Collections.unmodifiableMap(args),body);
    }

    private static List<TypedProcedures.CheckedBinding> checkProcedureBindings(List<TypedProcedures.Binding> bindings, Context context,
                                                                               int depth,int[] count,boolean contextChecks,boolean nearby) {
        var result = new ArrayList<TypedProcedures.CheckedBinding>();
        for (var binding : bindings) result.add(new TypedProcedures.CheckedBinding(binding.name(),
            checkProcedureCall(binding.call(),context,depth,count,contextChecks,nearby)));
        return List.copyOf(result);
    }

    private static TypedProcedures.CheckedOperand checkProcedureOperand(TypedProcedures.Operand operand,Context context,int depth,
                                                                        int[] count,boolean contextChecks,boolean nearby) {
        var source = operand.expression();
        Object normalized;
        if (source instanceof Map<?, ?> map && Set.of("item-reference","world","material","block-reference","block-at").contains(String.valueOf(map.get("kind"))))
            normalized = TypedProcedures.objectOperand(map);
        else normalized = normalizeMessage(source,context,contextChecks);
        String inferred = TypedProcedures.inferType(normalized);
        if (inferred != null && !TypedProcedures.compatible(operand.type(),inferred))
            throw new IllegalArgumentException("This input needs " + operand.type() + ", not " + inferred + ".");
        return new TypedProcedures.CheckedOperand(operand.type(),normalized,
            checkProcedureBindings(operand.bindings(),context,depth,count,contextChecks,nearby));
    }

    private static String selector(Object raw, Set<String> categories, String noun) {
        if (!(raw instanceof String input)) throw new IllegalArgumentException("Choose a " + noun + " or category.");
        String value = input.strip().toLowerCase(java.util.Locale.ROOT).replaceFirst("^minecraft:", "")
            .replace(' ', '_');
        if (categories.contains(value)) return value;
        try { return org.bukkit.Material.valueOf(value.toUpperCase(java.util.Locale.ROOT)).name().toLowerCase(java.util.Locale.ROOT); }
        catch (IllegalArgumentException bad) { throw new IllegalArgumentException("Unknown " + noun + ": " + value); }
    }

    static boolean matches(String selector, String material) {
        if (selector == null || material == null) return false;
        if ("#any".equals(selector)) return true;
        String id = material.toLowerCase(java.util.Locale.ROOT);
        return switch (selector) {
            case "#ore" -> id.endsWith("_ore") || id.equals("ancient_debris");
            case "#logs" -> id.endsWith("_log") || id.endsWith("_wood") || id.endsWith("_stem") || id.endsWith("_hyphae");
            case "#leaves" -> id.endsWith("_leaves");
            case "#stone" -> Set.of("stone", "deepslate", "cobblestone", "cobbled_deepslate", "granite", "diorite", "andesite", "tuff", "calcite", "basalt", "blackstone").contains(id);
            case "#sand" -> id.equals("sand") || id.equals("red_sand") || id.equals("soul_sand");
            case "#soil" -> Set.of("dirt", "grass_block", "coarse_dirt", "rooted_dirt", "podzol", "mud", "mycelium", "farmland").contains(id);
            case "#wool" -> id.endsWith("_wool");
            case "#hand" -> id.equals("air");
            case "#shears" -> id.equals("shears");
            case "#pickaxe", "#axe", "#hoe", "#shovel", "#sword" -> id.endsWith("_" + selector.substring(1));
            default -> selector.equals(id);
        };
    }

    private static int whole(Object raw, String label, int min, int max) {
        if (!(raw instanceof Number number) || number.doubleValue() != number.intValue()
            || number.intValue() < min || number.intValue() > max) {
            throw new IllegalArgumentException(label + " must be a whole number between " + min + " and " + max + ".");
        }
        return number.intValue();
    }

    static void save(Map<String, Object> item, Object raw) {
        validate(raw);
        write(item, validate(raw, false));
    }

    private static void write(Map<String, Object> item, List<RuleBlock> nodes) {
        Map<String, Object> abilities = new LinkedHashMap<>();
        if (item.get("abilities") instanceof Map<?, ?> existing)
            existing.forEach((key, value) -> abilities.put(String.valueOf(key), value));
        List<Object> consume = new ArrayList<>(entries(abilities.get(TRIGGER)));
        consume.removeIf(ConsumableScriptBlocks::managed);
        if (!nodes.isEmpty()) consume.add(Map.of(MARK, true, "actions", List.of(Map.of(
            "type", PROGRAM, "blocks", nodes.stream().map(RuleBlock::serialize).toList()))));
        if (consume.isEmpty()) abilities.remove(TRIGGER); else abilities.put(TRIGGER, consume);
        if (abilities.isEmpty()) item.remove("abilities"); else item.put("abilities", abilities);
    }

    private static List<Map<String, Object>> visibleRules(Object raw) {
        if (!(raw instanceof Map<?, ?> abilities)) return List.of();
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object entry : entries(abilities.get(TRIGGER))) {
            if (!managed(entry) || !(entry instanceof Map<?, ?> rule)) continue;
            for (Object action : entries(rule.get("actions"))) {
                if (action instanceof Map<?, ?> row && row.get("type") instanceof String kind) {
                    var nodes = PROGRAM.equals(kind) ? validate(row.get("blocks"), false) : actionProgram(kind, row);
                    nodes.forEach(node -> result.add(node.serialize()));
                }
            }
        }
        return result;
    }

    private static boolean managed(Object raw) {
        if (!(raw instanceof Map<?, ?> row) || !(Boolean.TRUE.equals(row.get(MARK)) || Boolean.TRUE.equals(row.get(LEGACY_MARK)))) return false;
        return row.get("actions") instanceof List<?> actions && actions.size() == 1
            && actions.getFirst() instanceof Map<?, ?> action && action.get("type") instanceof String id
            && (legacy(id) || PROGRAM.equals(id));
    }

    private static List<?> entries(Object raw) {
        return raw instanceof List<?> list ? list : raw == null ? List.of() : List.of(raw);
    }
}

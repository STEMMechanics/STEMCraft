package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.editor.WebViewField;
import dev.stemcraft.api.service.rules.ScriptBlocks;
import dev.stemcraft.api.service.rules.ScriptContext;
import dev.stemcraft.api.service.rules.ScriptHat;
import dev.stemcraft.api.service.rules.ScriptWorkspaceNotes;
import dev.stemcraft.api.service.rules.ScriptWorkspaceLayout;
import dev.stemcraft.feature.ItemScriptBlocksFeature;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Visual workspace adapter for the native scriptblocks list used by ordinary custom items. */
public final class ItemUseScriptEditor {
    public static final String FIELD = "item-use-script";
    public static final String NOTES = "scriptblocks-editor-notes";
    public static final String LAYOUT = "scriptblocks-editor-layout";
    private static final String ROOT = "item-events";
    private static final String CONTEXT = "ITEM_EVENT";
    private static final String USE = "item-use";
    private static final String START = "item-hold-start";
    private static final String REPEAT = "item-while-held";
    private static final String CARRIED = "item-while-carried";
    private static final List<String> MESSAGE_TYPES = List.of("info", "success", "warning", "error");
    private static final String ONCE = "run-once";
    private static final String THROTTLE = "run-after-cooldown";
    private static final List<String> PASSIVE = List.of(REPEAT, CARRIED);
    private static final String PROJECTILE_LAUNCH = "item-projectile-launch";
    private static final String PROJECTILE_IMPACT = "item-projectile-impact";
    private static final String BLOCK_DROPS = "item-block-drops";
    private static final String DROPPED_SETTLED = "item-dropped-settled";
    private static final List<String> ANY = List.of(USE, REPEAT, CARRIED, PROJECTILE_LAUNCH, PROJECTILE_IMPACT, BLOCK_DROPS, DROPPED_SETTLED);
    private static final List<ScriptHat> ITEM_HATS = List.of(
        event(USE, "When", "uses this item"),
        event(REPEAT, "While", "holds this item"),
        event(CARRIED, "While", "carries this item"),
        new ScriptHat(PROJECTILE_LAUNCH,"When","launches this item",PROJECTILE_LAUNCH,
            Map.of("player","player","tool","projectile item","location","launch location"),Set.of(ScriptContext.ITEM)),
        new ScriptHat(PROJECTILE_IMPACT,"When a projectile from this item hits","",PROJECTILE_IMPACT,
            Map.of("player","shooter","tool","projectile item","location","impact location","block","hit block"),Set.of(ScriptContext.ITEM)),
        new ScriptHat(BLOCK_DROPS,"When","breaks a block with this item",BLOCK_DROPS,
            Map.of("player","player","tool","tool","location","broken location","block","broken block"),Set.of(ScriptContext.ITEM)),
        new ScriptHat(DROPPED_SETTLED,"When this dropped item lands","",DROPPED_SETTLED,
            Map.of("player","who dropped it","tool","dropped stack","location","landing location"),Set.of(ScriptContext.ITEM))
    );
    private static final Map<String, String> PLAYER = Map.of("player", "event.player");

    private ItemUseScriptEditor() { }

    /** The owner is the written item; the player is supplied separately by each event. */
    public static ScriptContext context(String itemId) {
        return new ScriptContext(ScriptContext.ITEM, itemId, Set.of("player"));
    }

    public static WebViewField editor(Object nativeScript, Object holdPolicy) {
        return editor(nativeScript, holdPolicy, "item", ScriptBlocks.UNAVAILABLE);
    }

    public static WebViewField editor(Object nativeScript, Object holdPolicy, String itemId, ScriptBlocks extensions) {
        return editor(nativeScript, holdPolicy, itemId, extensions, null);
    }

    public static WebViewField editor(Object nativeScript, Object holdPolicy, String itemId, ScriptBlocks extensions, Object editorNotes) {
        return editor(nativeScript, holdPolicy, itemId, extensions, editorNotes, null);
    }

    public static WebViewField editor(Object nativeScript, Object holdPolicy, String itemId, ScriptBlocks extensions,
                                      Object editorNotes, Object editorLayout) {
        ScriptContext context = context(itemId);
        Object visual;
        try {
            if (nativeScript != null) {
                ItemScriptBlocksFeature.validateScriptBlocks(nativeScript, itemId);
                validateExtensions(list(nativeScript), context, extensions);
            }
            boolean legacyCarried = holdPolicy instanceof Map<?, ?> policy && "carried".equals(policy.get("scope"));
            var notes = editorNotes == null ? List.<Map<String,Object>>of() : ScriptWorkspaceNotes.normalize(editorNotes);
            var layout = editorLayout == null ? Map.of() : ScriptWorkspaceLayout.normalize(editorLayout);
            if (notes.isEmpty() && layout.isEmpty() && nativeScript == null) visual = List.of();
            else {
                var root = new LinkedHashMap<String,Object>();
                root.put("type", ROOT);
                root.put("children", nativeScript == null ? List.of() : visualEvents(list(nativeScript), legacyCarried));
                if (!notes.isEmpty()) root.put(ScriptWorkspaceNotes.KEY, notes);
                if (!layout.isEmpty()) root.put(ScriptWorkspaceLayout.KEY, layout);
                visual = List.of(root);
            }
        } catch (IllegalArgumentException unsupported) {
            // Preserve script definitions that this visual profile cannot faithfully edit.
            return WebViewField.readOnlyText("item-use-script-status", "ScriptBlocks",
                "This existing script can’t be edited visually. Its original rules will be preserved.");
        }
        List<Map<String, Object>> catalogue = new ArrayList<>(extensions.eventCatalogue(context, CONTEXT, ITEM_HATS).stream()
            .map(ItemUseScriptEditor::repeatHeading).toList());
        catalogue.addAll(RuleMobActions.catalogue(ANY));
        catalogue.addAll(RuleSignals.catalogue(ANY));
        catalogue.addAll(RuleWorldActions.catalogue(ANY));
        catalogue.add(RuleRoundScore.descriptor());
        catalogue.add(RuleMobSpawns.customBlock(ANY));
        catalogue.addAll(List.of(
            block("if-expression", "if", "control", ANY, List.of(Map.of("id","test","kind","expression")), true),
            block(RuleLoopCount.ACTION, "repeat", "control", ANY,
                List.of(Map.of("id","times","kind","number-value","initial",6)), true),
            block(RuleWait.ACTION, "wait", "control", List.of(USE), List.of(
                Map.of("id","amount","kind","number-value","initial",1),
                choice("unit", "", "seconds", List.of("seconds","ticks"))), false),
            block(ONCE, "debounce", "control", PASSIVE, List.of(), true),
            block(THROTTLE, "run at most once", "control", PASSIVE,
                List.of(Map.of("id","seconds","label","every","kind","number","min",.25,"max",60,"initial",2,"suffix","seconds","precision",.05)), true),
            block("tell", "say", "action", ANY, List.of(choice("message-type", "as", "info", MESSAGE_TYPES),
                Map.of("id","recipients","kind","recipients"), Map.of("id","message","kind","say-value")), false),
            block(RuleVariables.SET, "set variable", "variable", ANY, List.of(
                Map.of("id","variable-name","kind","variable-name","initial","score"),
                Map.of("id","variable-value","kind","variable-value")), false),
            block(RuleVariables.UNSET, "unset", "variable", ANY, List.of(
                Map.of("id","variable-name","kind","variable-name","initial","score")), false),
            block("set-player-list", "set list", "list", ANY, List.of(
                Map.of("id","name","kind","list-name","initial","team"), Map.of("id","list","kind","player-list")), false),
            block("for-each-world", "for each entry in", "list", ANY,
                List.of(Map.of("id","list","kind","player-list")), true),
            block("spawn-mob", "spawn", "mobs", ANY,
                List.of(Map.of("id","mob","kind","action-message","label","","initial","chicken"),
                    Map.of("id","position","kind","position")), false),
            block("heal","heal","target",ANY,List.of(Map.of("id","who","kind","heal-target"),
                Map.of("id","hearts","kind","number-value")),false),
            block("clear-list", "clear", "list", ANY, List.of(Map.of("id","list","kind","player-list")), false),
            block("set-stack-amount", "set amount of", "items", ANY, List.of(Map.of("id","stack","kind","mutable-stack"),
                Map.of("id","amount","kind","number-value")), false),
            playerLevelSetter("set-player-air","set remaining air of",300), playerLevelSetter("set-player-food","set food level of",20),
            playerLevelSetter(RulePlayerFire.ACTION,"set",5),
            listChange("add-player-to-list","add player","to list"),
            listChange("remove-player-from-list","remove player","from list"),
            dropWrite("replace-drops","replace drops with"), dropWrite("add-to-drops","add to drops"),
            block("clear-drops","clear drops","drops",List.of(BLOCK_DROPS),List.of(),false),
            block("change-drop-material","change drops of","drops",List.of(BLOCK_DROPS),List.of(
                Map.of("id","material","kind","text","label","","initial","minecraft:cobblestone"),
                Map.of("id","new-material","kind","text","label","to","initial","minecraft:clay_ball")),false),
            block("move-dropped-item","move this dropped item","items",List.of(DROPPED_SETTLED),
                List.of(Map.of("id","position","kind","position")),false),
            block("pull-player","pull the event player","target",ANY,List.of(
                Map.of("id","position","kind","position"),Map.of("id","speed","kind","number-value","initial",1)),false),
            block("teleport", "teleport", "action", List.of(USE), List.of(eventPlayer(), Map.of("id","position","kind","position")), false),
            block("effect", "give effect", "target", ANY, List.of(eventPlayer(), Map.of("id","effect","label","","kind","action-message","initial","minecraft:speed"),
                number("duration-ticks", "for", 1, 1200, 30, "ticks"), number("amplifier", "amplifier", 0, 4, 0, "")), false)
        ));
        return RuleWorkspace.field(FIELD, visual, catalogue, Map.of("root-type", ROOT, "root-context", CONTEXT,
            "root-default", Map.of("type", ROOT), "max-blocks", 128, "max-depth", 16, "item-use-editor", "true",
            "workspace-context", context, "reporters", ConsumableScriptBlocks.reporters().stream()
                .filter(row -> Set.of("entry-material","entry-count","entry-item","player-health","player-max-health",RuleExpressions.STOPWATCH_SECONDS).contains(row.get("id")) || RulePlayerLevels.REPORTERS.contains(row.get("id"))
                    || RuleMobCounts.REPORTERS.contains(row.get("id"))).toList(), "instructions", "Add an event, then snap the actions underneath."));
    }

    private static Map<String,Object> repeatHeading(Map<String,Object> hat) {
        if (!(hat.get("id") instanceof String id) || !repeats(id)) return hat;
        var descriptor = new LinkedHashMap<>(hat);
        descriptor.remove("event-suffix");
        descriptor.put("fields",RuleInterval.fields("interval",5,"ticks"));
        return ConsumableScriptBlocks.eventHeading(descriptor,List.of(
            "Every","[[interval]]","[[unit]]","while","{player}",
            REPEAT.equals(id) ? "holds this item" : "carries this item"));
    }

    private static boolean repeats(String type) { return REPEAT.equals(type) || CARRIED.equals(type); }

    public static void save(Map<String, Object> item, Object raw, String itemId) {
        save(item, raw, itemId, ScriptBlocks.UNAVAILABLE);
    }

    public static void save(Map<String, Object> item, Object raw, String itemId, ScriptBlocks extensions) {
        var notes = ScriptWorkspaceNotes.fromWorkspace(raw);
        var layout = ScriptWorkspaceLayout.fromWorkspace(raw);
        var program = toNative(raw);
        validateExtensions(program, context(itemId), extensions);
        if (program.isEmpty()) item.remove("scriptblocks");
        else {
            ItemScriptBlocksFeature.validateScriptBlocks(program, itemId);
            item.put("scriptblocks", program);
        }
        if (notes.isEmpty()) item.remove(NOTES);
        else item.put(NOTES, notes);
        if (layout.isEmpty()) item.remove(LAYOUT);
        else item.put(LAYOUT, layout);
        // Edited scripts use separate held/carried hats; the old global scope
        // would otherwise relabel and retarget newly added held events.
        if (item.get("item-hold") instanceof Map<?, ?> legacy && legacy.containsKey("scope")) {
            Map<String,Object> other = new LinkedHashMap<>();
            legacy.forEach((key,value) -> { if (!"scope".equals(key)) other.put(String.valueOf(key),value); });
            if (other.isEmpty()) item.remove("item-hold"); else item.put("item-hold",other);
        }
    }

    public static List<Map<String, Object>> toNative(Object raw) {
        List<?> roots = list(raw);
        if (roots.isEmpty()) return List.of();
        if (roots.size() != 1 || !ROOT.equals(map(roots.getFirst()).get("type")))
            throw invalid("Open the item script in ScriptBlocks before saving.");
        List<Map<String,Object>> events = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        for (Object value : list(map(roots.getFirst()).get("children"))) {
            Map<?, ?> event = map(value);
            String type = string(event.get("type"));
            if (ITEM_HATS.stream().noneMatch(hat -> hat.id().equals(type)))
                throw invalid("Choose one of this item’s Events blocks.");
            if (!seen.add(type)) throw invalid("Use each item event only once.");
            List<Map<String,Object>> body = nativeBlocks(event.get("children"), type, false, 0, new int[]{0});
            if (body.isEmpty()) continue;
            Map<String,Object> entry = new LinkedHashMap<>();
            entry.put("event",type);
            if (repeats(type)) entry.put("interval-ticks", RuleInterval.ticks(
                event.containsKey("interval") ? event.get("interval") : 5,
                event.containsKey("unit") ? event.get("unit") : "ticks"));
            entry.put("do",body);
            events.add(entry);
        }
        return events;
    }

    private static List<Map<String,Object>> visualEvents(List<?> events, boolean legacyCarried) {
        var hats = new LinkedHashMap<String,List<Map<String,Object>>>();
        var cadences = new LinkedHashMap<String,Integer>();
        for (Object raw : events) {
            var event = map(raw);
            String type = string(event.get("event"));
            if (!START.equals(type) && !ANY.contains(type)) throw invalid("Unsupported item event.");
            var body = visualBlocks(event.get("do"),0);
            if (body.isEmpty()) continue;
            String canonical = START.equals(type) || REPEAT.equals(type) ? (legacyCarried ? CARRIED : REPEAT) : type;
            var combined = hats.computeIfAbsent(canonical, ignored -> new ArrayList<>());
            if (START.equals(type)) combined.addFirst(Map.of("type",ONCE,"children",body));
            else if (repeats(type)) {
                int ticks = event.containsKey("interval-ticks") ? whole(event.get("interval-ticks"),1,1200) : 20;
                if (cadences.putIfAbsent(canonical,ticks) != null)
                    throw invalid("This legacy script has two repeating events sharing one scope.");
                combined.addAll(body);
            } else combined.addAll(body);
        }
        return hats.entrySet().stream().<Map<String,Object>>map(e -> {
            var row = new LinkedHashMap<String,Object>(Map.of("type",e.getKey(),"children",e.getValue()));
            if (repeats(e.getKey())) {
                int ticks = cadences.getOrDefault(e.getKey(),5);
                boolean seconds = ticks % 20 == 0;
                row.put("interval",seconds ? ticks / 20 : ticks);
                row.put("unit",seconds ? "seconds" : "ticks");
            }
            return row;
        }).toList();
    }

    private static List<Map<String,Object>> visualBlocks(Object raw, int depth) {
        if (depth > 16) throw invalid("The item script is too deeply nested.");
        return list(raw).stream().map(value -> {
            var row = map(value);
            if (row.containsKey("extension")) {
                var extension = map(row.get("extension"));
                var visual = extensionArguments(map(extension.get("args")));
                visual.put("type", string(extension.get("id")));
                return visual;
            }
            if (row.containsKey(RuleWait.ACTION)) {
                var wait = map(row.get(RuleWait.ACTION));
                return Map.<String,Object>of("type",RuleWait.ACTION,"amount",RuleExpressions.basicNumber(wait.get("amount")),
                    "unit",RuleWait.unit(wait.get("unit")));
            }
            if (row.containsKey("once"))
                return Map.<String,Object>of("type",ONCE,"children",visualBlocks(row.get("once"),depth+1));
            if (row.containsKey("throttle")) {
                var guard = map(row.get("throttle"));
                return Map.<String,Object>of("type",THROTTLE,"seconds",whole(guard.get("ticks"),5,1200) / 20.0,
                    "children",visualBlocks(guard.get("do"),depth+1));
            }
            if (row.containsKey(RuleLoopCount.ACTION)) {
                var loop = map(row.get(RuleLoopCount.ACTION));
                return Map.<String,Object>of("type",RuleLoopCount.ACTION,
                    "times",RuleLoopCount.source(loop.get("times"),true),
                    "children",visualBlocks(loop.get("do"),depth+1));
            }
            if (row.containsKey("if")) {
                var condition = map(row.get("if"));
                if (condition.containsKey("has-respawn-point"))
                    checkPlayer(map(condition.get("has-respawn-point")));
                Map<String,Object> visual = new LinkedHashMap<>();
                visual.put("type","if-expression");
                visual.put("test", condition.containsKey("mob-exists") ? Map.of("op","mob-exists","subject",RuleMobActions.reference(condition.get("mob-exists")))
                    : condition.containsKey(RuleVariables.IS_UNSET)
                    ? Map.of("op",RuleVariables.IS_UNSET,"name",RuleVariables.name(condition.get(RuleVariables.IS_UNSET)))
                    : condition.containsKey("variable")
                    ? Map.of("op","variable-truth","name",RuleVariables.name(condition.get("variable")))
                    : condition.containsKey("text-equals") ? RuleExpressions.basicTextCompare(condition.get("text-equals"))
                    : condition.containsKey("random-chance") ? Map.of("op","random-chance","percent",
                        RuleExpressions.basicNumber(condition.get("random-chance")))
                    : condition.containsKey("number-compare") ? RuleExpressions.basicNumberCompare(condition.get("number-compare"))
                    : condition.get("boolean") instanceof Boolean flag ? Map.of("op","boolean","value",flag)
                    : condition.containsKey(RuleExpressions.CAN_PLAYER_STAND) ? Map.of("op",RuleExpressions.CAN_PLAYER_STAND,
                        "position",RulePositions.normalizeItemLocation(condition.get(RuleExpressions.CAN_PLAYER_STAND)))
                    : condition.containsKey(RuleExpressions.LOCATION_SOLID) ? Map.of("op",RuleExpressions.LOCATION_SOLID,
                        "position",RulePositions.normalizeItemLocation(condition.get(RuleExpressions.LOCATION_SOLID)))
                    : condition.containsKey("drop-location-clear") ? Map.<String,Object>of("op","drop-location-clear",
                        "position",RulePositions.normalizeItemLocation(condition.get("drop-location-clear")))
                    : condition.get("position-compare") instanceof Map<?,?> positions ? RulePositions.normalizeItemComparison(positions)
                    : condition.containsKey("list-membership") ? RuleListValues.membership(map(condition.get("list-membership")),true)
                    : condition.containsKey(RuleExpressions.HAS_EFFECT) ? RuleExpressions.itemHasEffect(map(condition.get(RuleExpressions.HAS_EFFECT)))
                    : condition.containsKey("is-player-crouching") ? Map.of("op","is-player-crouching","player",
                        RuleExpressions.itemCrouchPlayer(condition.get("is-player-crouching")))
                    : condition.containsKey("is-player-online") ? Map.of("op","is-player-online","name",
                        RuleExpressions.basicOnlineNameOperand(condition.get("is-player-online")))
                    : Map.of("op","has-respawn-point"));
                visual.put("children",visualBlocks(row.get("then"),depth+1));
                if (row.containsKey("else")) visual.put("otherwise",visualBlocks(row.get("else"),depth+1));
                return visual;
            }
            if (row.containsKey("clear-drops")) return Map.<String,Object>of("type","clear-drops");
            if (row.containsKey("change-drop-material")) {
                var drop=map(row.get("change-drop-material"));
                return Map.<String,Object>of("type","change-drop-material","material",string(drop.get("material")),
                    "new-material",string(drop.get("new-material")));
            }
            for(String action : List.of("replace-drops","add-to-drops")) if (row.containsKey(action)) {
                var drop = map(row.get(action));
                return Map.<String,Object>of("type",action,"material",string(drop.get("material")),"amount",
                    RuleExpressions.basicNumber(drop.get("amount")));
            }
            if (row.containsKey("move-dropped-item"))
                return Map.<String,Object>of("type","move-dropped-item","position",
                    RulePositions.normalizeItemLocation(map(row.get("move-dropped-item")).get("position")));
            if (row.containsKey("pull-player")) {
                var pull = map(row.get("pull-player"));
                return Map.<String,Object>of("type","pull-player","position",RulePositions.normalizeItemLocation(pull.get("position")),
                    "speed",RuleExpressions.basicNumber(pull.get("speed")));
            }
            if (row.containsKey("teleport")) {
                var teleport = map(row.get("teleport"));
                checkPlayer(teleport);
                checkPlayer(map(map(teleport.get("to")).get("respawn-point")));
                return Map.<String,Object>of("type","teleport","position",Map.of("kind","respawn-point"));
            }
            if (row.containsKey(RuleVariables.UNSET))
                return Map.<String,Object>of("type",RuleVariables.UNSET,"variable-name",RuleVariables.name(row.get(RuleVariables.UNSET)));
            if (row.containsKey(RuleVariables.SET)) {
                var setter = map(row.get(RuleVariables.SET));
                return Map.<String,Object>of("type",RuleVariables.SET,"variable-name",RuleVariables.name(setter.get("name")),
                    "variable-value",setter.get("value"));
            }
            if (row.containsKey("tell")) {
                var tell = map(row.get("tell"));
                if (!tell.containsKey("recipients")) checkPlayer(tell);
                return Map.<String,Object>of("type","tell","message",tell.get("message"),"message-type",
                    tell.containsKey("type") ? string(tell.get("type")).toLowerCase(java.util.Locale.ROOT) : "info",
                    "recipients",tell.containsKey("recipients") ? RuleListValues.messageRecipients(tell.get("recipients"),true) : Map.of("kind","player"));
            }
            for (String key : List.of("set-player-list","add-player-to-list","remove-player-from-list")) {
                if (!row.containsKey(key)) continue;
                var inputs = map(row.get(key));
                String name = RuleListValues.name(inputs.get("name"));
                return "set-player-list".equals(key)
                    ? Map.<String,Object>of("type",key,"name",name,"list",RuleListValues.basicSource(inputs.get("list")))
                    : Map.<String,Object>of("type",key,"name",name,"player-name",string(inputs.get("player-name")));
            }
            if (row.containsKey("heal")) {
                var inputs = map(row.get("heal"));
                return Map.<String,Object>of("type","heal","who",healPlayer(inputs.get("player")),
                    "hearts",RuleExpressions.basicNumber(inputs.get("hearts")));
            }
            for (String setter : RulePlayerLevels.SETTERS) if (row.containsKey(setter)) {
                var inputs = map(row.get(setter));
                String who = "event.player".equals(inputs.get("player")) ? "owner" : healPlayer(inputs.get("player"));
                return Map.<String,Object>of("type",setter,"who",who,"amount",RuleExpressions.basicNumber(inputs.get("amount")));
            }
            if (row.containsKey("clear-list"))
                return Map.<String,Object>of("type","clear-list","list",RuleListValues.clearSource(row.get("clear-list")));
            if (row.containsKey("for-each-world")) {
                var loop = map(row.get("for-each-world"));
                return Map.<String,Object>of("type","for-each-world","list",RuleListValues.basicSource(loop.get("list")),
                    "children",visualBlocks(loop.get("do"),depth+1));
            }
            for (String action : RuleMobActions.ACTIONS) if (row.containsKey(action)) {
                var visual = new LinkedHashMap<>(RuleMobActions.validate(action,map(row.get(action)),true));
                visual.put("type",action);
                return Map.copyOf(visual);
            }
            if (row.containsKey(RuleRoundScore.ACTION)) {
                var score = new LinkedHashMap<>(RuleRoundScore.arguments(map(row.get(RuleRoundScore.ACTION))));
                score.put("type",RuleRoundScore.ACTION);
                return score;
            }
            for (String action : RuleWorldActions.ACTIONS) if (row.containsKey(action)) {
                var visual = new LinkedHashMap<>(RuleWorldActions.validate(action,map(row.get(action)),true));
                visual.put("type",action);
                return Map.copyOf(visual);
            }
            for (String action : RuleSignals.ACTIONS) if (row.containsKey(action)) {
                var visual = new LinkedHashMap<>(RuleSignals.validate(action,map(row.get(action)),true));
                visual.put("type",action);
                return Map.copyOf(visual);
            }
            if (row.containsKey(RuleMobSpawns.CUSTOM)) {
                var visual = new LinkedHashMap<>(RuleMobSpawns.validateCustom(map(row.get(RuleMobSpawns.CUSTOM)),true));
                visual.put("type",RuleMobSpawns.CUSTOM);
                return Map.copyOf(visual);
            }
            if (row.containsKey("spawn-mob")) {
                var spawn = map(row.get("spawn-mob"));
                var visual = new LinkedHashMap<String,Object>(Map.of("type","spawn-mob","mob",spawn.get("mob"),"position",spawn.get("position")));
                if (spawn.containsKey("result")) visual.put("result",RuleMobActions.spawnId(spawn.get("result")));
                return Map.copyOf(visual);
            }
            if (row.containsKey("effect")) {
                var effect = map(row.get("effect"));
                checkPlayer(effect);
                return Map.<String,Object>of("type","effect","effect",RuleEffectNames.source(effect.get("id"),true),
                    "duration-ticks",RuleEffectNames.numberSource(effect.get("duration-ticks"),true,1,1200),
                    "amplifier",RuleEffectNames.numberSource(effect.get("amplifier"),true,0,4));
            }
            throw invalid("Unsupported item action.");
        }).toList();
    }

    private static List<Map<String,Object>> nativeBlocks(Object raw, String event, boolean guardedOnce, int depth, int[] count) {
        if (depth > 16) throw invalid("The item script is too deeply nested.");
        return list(raw).stream().map(value -> {
            if (++count[0] > 128) throw invalid("Use at most 128 blocks.");
            Map<?,?> node = map(value);
            String type = string(node.get("type"));
            if ("tell".equals(type) && repeats(event) && !guardedOnce)
                throw invalid("Put Tell inside Debounce to avoid repeating chat.");
            if ("teleport".equals(type) && !USE.equals(event))
                throw invalid("Teleport can only run when the item is used.");
            return switch (type) {
                case RuleWait.ACTION -> {
                    if (!USE.equals(event)) throw invalid("Wait can only run when the item is used.");
                    yield Map.<String,Object>of(RuleWait.ACTION,Map.of("amount",RuleExpressions.basicNumber(node.get("amount")),
                        "unit",RuleWait.unit(node.get("unit"))));
                }
                case ONCE -> {
                    if (!repeats(event)) throw invalid("Debounce belongs inside a holding or carrying event.");
                    yield Map.<String,Object>of("once",nativeBlocks(node.get("children"),event,true,depth+1,count));
                }
                case THROTTLE -> {
                    if (!repeats(event)) throw invalid("Run at most once belongs inside a holding or carrying event.");
                    Object seconds = node.get("seconds");
                    if (!(seconds instanceof Number number) || !Double.isFinite(number.doubleValue()))
                        throw invalid("Enter a delay in seconds.");
                    double rawTicks = number.doubleValue() * 20.0;
                    long ticks = Math.round(rawTicks);
                    if (ticks < 5 || ticks > 1200 || Math.abs(rawTicks - ticks) > .000001)
                        throw invalid("Use a delay from 0.25 to 60 seconds.");
                    yield Map.<String,Object>of("throttle",Map.of("ticks",(int) ticks,
                        "do",nativeBlocks(node.get("children"),event,guardedOnce,depth+1,count)));
                }
                case RuleLoopCount.ACTION -> Map.<String,Object>of(RuleLoopCount.ACTION,Map.of(
                    "times",RuleLoopCount.source(node.get("times"),true),
                    "do",nativeBlocks(node.get("children"),event,guardedOnce,depth+1,count)));
                case "if-expression" -> {
                    var condition = map(node.get("test"));
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("if",switch (String.valueOf(condition.get("op"))) {
                        case "mob-exists" -> Map.of("mob-exists",RuleMobActions.reference(condition.get("subject")));
                        case "has-respawn-point" -> Map.of("has-respawn-point",PLAYER);
                        case RuleExpressions.CAN_PLAYER_STAND -> Map.of(RuleExpressions.CAN_PLAYER_STAND,
                            RulePositions.normalizeItemLocation(condition.get("position")));
                        case RuleExpressions.LOCATION_SOLID -> Map.of(RuleExpressions.LOCATION_SOLID,
                            RulePositions.normalizeItemLocation(condition.get("position")));
                        case "drop-location-clear" -> Map.of("drop-location-clear",RulePositions.normalizeItemLocation(condition.get("position")));
                        case "position-compare" -> Map.of("position-compare",RulePositions.normalizeItemComparison(condition));
                        case RuleVariables.IS_UNSET -> Map.of(RuleVariables.IS_UNSET,RuleVariables.name(condition.get("name")));
                        case "variable-truth" -> Map.of("variable",RuleVariables.name(condition.get("name")));
                        case "random-chance" -> Map.of("random-chance",RuleExpressions.basicNumber(condition.get("percent")));
                        case "number-compare" -> Map.of("number-compare",RuleExpressions.basicNumberCompare(condition));
                        case "text-equals" -> Map.of("text-equals",RuleExpressions.basicTextCompare(condition));
                        case "boolean" -> {
                            if (!(condition.get("value") instanceof Boolean flag)) throw invalid("Choose a Boolean value.");
                            yield Map.of("boolean",flag);
                        }
                        case RuleListValues.CONTAINS_TEXT, RuleListValues.ANY_IN, RuleListValues.ALL_IN ->
                            Map.of("list-membership",RuleListValues.membership(condition,true));
                        case RuleExpressions.HAS_EFFECT -> {
                            var expression = RuleExpressions.itemHasEffect(condition);
                            yield Map.of(RuleExpressions.HAS_EFFECT,Map.of("player",expression.get("player"),"effect",expression.get("effect")));
                        }
                        case "is-player-crouching" -> Map.of("is-player-crouching",
                            RuleExpressions.itemCrouchPlayer(condition.get("player")));
                        case "is-player-online" -> Map.of("is-player-online",
                            RuleExpressions.basicOnlineNameOperand(condition.get("name")));
                        default -> throw invalid("Connect a comparison, respawn-point check, online player check, or Boolean to If.");
                    });
                    result.put("then",nativeBlocks(node.get("children"),event,guardedOnce,depth+1,count));
                    if (node.containsKey("otherwise")) {
                        var otherwise = nativeBlocks(node.get("otherwise"),event,guardedOnce,depth+1,count);
                        if (!otherwise.isEmpty()) result.put("else",otherwise);
                    }
                    yield result;
                }
                case "clear-drops" -> Map.<String,Object>of(type,Map.of());
                case "change-drop-material" -> Map.<String,Object>of(type,Map.of("material",string(node.get("material")),
                    "new-material",string(node.get("new-material"))));
                case "replace-drops", "add-to-drops" -> {
                    if (!BLOCK_DROPS.equals(event)) throw invalid("Put this block under the custom tool’s block-drop event.");
                    yield Map.<String,Object>of(type,Map.of("material",string(node.get("material")),
                        "amount",RuleExpressions.basicNumber(node.get("amount"))));
                }
                case "move-dropped-item" -> Map.<String,Object>of(type,Map.of("position",
                    RulePositions.normalizeItemLocation(node.get("position"))));
                case "pull-player" -> Map.<String,Object>of(type,Map.of("position",RulePositions.normalizeItemLocation(node.get("position")),
                    "speed",RuleExpressions.basicNumber(node.get("speed"))));
                case "teleport" -> {
                    if (!"respawn-point".equals(map(node.get("position")).get("kind")))
                        throw invalid("Connect the player’s respawn point to Teleport.");
                    yield Map.<String,Object>of("teleport",Map.of("player","event.player","to",Map.of("respawn-point",PLAYER)));
                }
                case RuleVariables.UNSET -> Map.<String,Object>of(type,RuleVariables.name(node.get("variable-name")));
                case RuleVariables.SET -> Map.<String,Object>of(type,Map.of("name",RuleVariables.name(node.get("variable-name")),
                    "value",RuleVariables.basicOperand(node.get("variable-value"))));
                case "tell" -> {
                    String level = string(node.get("message-type"));
                    if (!MESSAGE_TYPES.contains(level)) throw invalid("Choose a message type.");
                    Map<String,Object> tell = new LinkedHashMap<>();
                    if (node.get("recipients") == null || Set.of("player","owner").contains(map(node.get("recipients")).get("kind")))
                        tell.putAll(PLAYER);
                    else tell.put("recipients",RuleListValues.messageRecipients(node.get("recipients"),true));
                    if (!"info".equals(level)) tell.put("type",level);
                    Object message = node.get("message");
                    tell.put("message",message instanceof String ? string(message) : RuleVariables.basicOperand(message));
                    yield Map.<String,Object>of("tell",tell);
                }
                case "set-player-list" -> Map.<String,Object>of(type,Map.of("name",RuleListValues.name(node.get("name")),
                    "list",RuleListValues.basicSource(node.get("list"))));
                case "add-player-to-list", "remove-player-from-list" -> Map.<String,Object>of(type, Map.of(
                    "name",RuleListValues.name(node.get("name")),"player-name",string(node.get("player-name"))));
                case "heal" -> Map.<String,Object>of(type,Map.of("player",healPlayer(node.get("who")),
                    "hearts",RuleExpressions.basicNumber(node.get("hearts"))));
                case "set-player-air", "set-player-food", RulePlayerFire.ACTION -> Map.<String,Object>of(type,Map.of(
                    "player","owner".equals(healPlayer(node.get("who"))) ? PLAYER.get("player") : "current",
                    "amount",RuleExpressions.basicNumber(node.get("amount"))));
                case "clear-list" -> Map.<String,Object>of(type,RuleListValues.clearSource(node.get("list")));
                case "set-stack-amount" -> throw invalid("Connect a writable stack from an event’s Drops list.");
                case "for-each-world" -> Map.<String,Object>of(type,Map.of("list",RuleListValues.basicSource(node.get("list")),
                    "do",nativeBlocks(node.get("children"),event,guardedOnce,depth+1,count)));
                case RuleMobSpawns.CUSTOM -> Map.<String,Object>of(type,RuleMobSpawns.validateCustom(node,true));
                case "spawn-mob" -> {
                    var args = new LinkedHashMap<String,Object>(Map.of("mob",RuleMobSpawns.vanillaSource(node.get("mob"),true),
                        "position",RulePositions.normalizeItemLocation(node.get("position"))));
                    if (node.containsKey("result")) args.put("result",RuleMobActions.spawnId(node.get("result")));
                    yield Map.<String,Object>of(type,Map.copyOf(args));
                }
                case "effect" -> {
                    Object effect = RuleEffectNames.source(node.get("effect"),true);
                    yield Map.<String,Object>of("effect",Map.of("player","event.player","id",effect,
                        "duration-ticks",RuleEffectNames.numberSource(node.get("duration-ticks"),true,1,USE.equals(event) ? 1200 : 60),
                        "amplifier",RuleEffectNames.numberSource(node.get("amplifier"),true,0,4)));
                }
                case RuleRoundScore.ACTION -> {
                    RuleRoundScore.requireEvent(event);
                    yield Map.<String,Object>of(type,RuleRoundScore.arguments(node));
                }
                default -> {
                    if (RuleMobActions.ACTIONS.contains(type)) yield Map.<String,Object>of(type,RuleMobActions.validate(type,node,true));
                    if (RuleWorldActions.ACTIONS.contains(type)) yield Map.<String,Object>of(type,RuleWorldActions.validate(type,node,true));
                    if (RuleSignals.ACTIONS.contains(type)) yield Map.<String,Object>of(type,RuleSignals.validate(type,node,true));
                    if (!type.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) throw invalid("Unknown item action: " + type + ".");
                    yield Map.<String,Object>of("extension", Map.of("id", type, "args", extensionArguments(node)));
                }
            };
        }).toList();
    }

    private static Map<String,Object> extensionArguments(Map<?,?> values) {
        var result = new LinkedHashMap<String,Object>();
        for (var entry : values.entrySet()) {
            if (!(entry.getKey() instanceof String key)) throw invalid("Invalid extension argument.");
            if (!"type".equals(key)) result.put(key, entry.getValue());
        }
        return result;
    }

    private static void validateExtensions(List<?> program, ScriptContext context, ScriptBlocks extensions) {
        for (Object event : program) {
            Map<?,?> row = map(event);
            validateExtensions(list(row.get("do")), context, string(row.get("event")), extensions);
        }
    }

    private static void validateExtensions(List<?> statements, ScriptContext context, String event, ScriptBlocks extensions) {
        for (Object statement : statements) {
            Map<?,?> node = map(statement);
            if (node.containsKey("extension")) {
                var action = map(node.get("extension"));
                extensions.validate(string(action.get("id")),context,event,extensionArguments(map(action.get("args"))));
            }
            for (String branch : List.of("then","else","once")) {
                if (node.containsKey(branch)) validateExtensions(list(node.get(branch)),context,event,extensions);
            }
            if (node.containsKey("throttle"))
                validateExtensions(list(map(node.get("throttle")).get("do")),context,event,extensions);
        }
    }

    private static ScriptHat event(String id, String label, String suffix) {
        return new ScriptHat(id, label, suffix, id, Map.of("player", "player"), Set.of(ScriptContext.ITEM));
    }
    private static String healPlayer(Object player) {
        if ("owner".equals(player)) return "owner";
        if ("current".equals(player)) return "current";
        throw invalid("Connect the item event player or the current player in a loop.");
    }

    private static Map<String,Object> dropWrite(String id,String label) {
        return block(id,label,"drops",List.of(BLOCK_DROPS),List.of(
            Map.of("id","material","kind","text","label","item","initial","minecraft:emerald","min",1,"max",80),
            Map.of("id","amount","kind","number-value","initial",1)),false);
    }

    private static Map<String,Object> playerLevelSetter(String id,String label,int initial) {
        return block(id,label,"target",ANY,List.of(Map.of("id","who","kind","heal-target"),
            Map.of("id","amount","kind","number-value","initial",initial)),false);
    }

    private static Map<String,Object> listChange(String id, String title, String direction) {
        return block(id,title,"list",ANY,List.of(Map.of("id","player-name","kind","text","initial","current"),
            Map.of("id","name","kind","list-name","label",direction,"initial","team")),false);
    }

    private static Map<String,Object> eventPlayer() { return Map.of("id","player","kind","event-player"); }

    private static Map<String,Object> block(String id, String label, String category, List<String> contexts,
                                             List<Map<String,Object>> fields, boolean children) {
        Map<String,Object> value = new LinkedHashMap<>(Map.of("id",id,"label",label,"category",category,
            "contexts",contexts,"fields",fields));
        if (children) {
            value.put("children", "inherit");
            value.put("inherits-context",true);
            if ("if-expression".equals(id)) value.put("else-socket",true);
        }
        if (RuleWait.ACTION.equals(id)) value.put("context-warning","Use Wait under When player uses this item.");
        if ("teleport".equals(id)) value.put("context-warning","Teleport runs only when a player uses the item.");
        if (ONCE.equals(id) || THROTTLE.equals(id))
            value.put("context-warning","Use this block under a holding or carrying event.");
        if ("tell".equals(id)) value.put("once-for-repeating",true);
        return value;
    }
    private static Map<String,Object> number(String id, String label, int min, int max, int initial, String suffix) {
        return Map.of("id",id,"label",label,"kind","number","min",min,"max",max,"initial",initial,"suffix",suffix);
    }
    private static Map<String,Object> choice(String id, String label, String initial, List<String> values) {
        return Map.of("id",id,"label",label,"kind","choice","initial",initial,"choices",values);
    }
    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
    private static String string(Object value) {
        if (value instanceof String text && !text.isBlank() && text.length() <= 512) return text;
        throw invalid("Enter text (up to 512 characters).");
    }
    private static int whole(Object value, int min, int max) {
        if (value instanceof Number n && Double.compare(n.doubleValue(),n.intValue()) == 0
            && n.intValue() >= min && n.intValue() <= max) return n.intValue();
        throw invalid("Enter a whole number from " + min + " to " + max + ".");
    }
    private static List<?> list(Object value) {
        if (value instanceof List<?> entries) return entries;
        throw invalid("Expected connected blocks.");
    }
    private static Map<?,?> map(Object value) {
        if (value instanceof Map<?,?> fields) return fields;
        throw invalid("Expected named block inputs.");
    }
    private static void checkPlayer(Map<?,?> fields) {
        if (!"event.player".equals(fields.get("player"))) throw invalid("Unsupported item event player.");
    }
}

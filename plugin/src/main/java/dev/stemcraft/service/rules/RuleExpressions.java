package dev.stemcraft.service.rules;

import java.util.Map;

/** Bounded, composable boolean operators shared by rule domains. */
public final class RuleExpressions {
    public static final String HAS_EFFECT = "has-effect";
    public static final String PLAYER_NAME = "player-name";
    public static final String CAN_PLAYER_STAND = "can-player-stand";
    public static final String LOCATION_SOLID = "location-is-solid";
    private static final int MAX_DEPTH = 7;
    private RuleExpressions() { }

    @FunctionalInterface interface ValueNormalizer {
        Object normalize(String op, String reporter, Object input);
    }
    public static boolean isSolid(org.bukkit.block.Block block) {
        return block != null && block.getType().isSolid();
    }

    @FunctionalInterface public interface NumberLookup {
        double value(Map<?,?> reporter);
    }
    @FunctionalInterface public interface ObjectTextLookup {
        String value(String property, String object);

        default String blockAt(String property, Map<?,?> position) { return null; }
        default String randomText(Map<?,?> list) { return ""; }
        default boolean solidAt(Map<?,?> position) { return false; }
        default boolean hasEffect(String player,String name) { return false; }
        default java.util.List<?> listEntries(Map<?,?> source) { return java.util.List.of(); }
    }

    public static ObjectTextLookup withBlockAt(ObjectTextLookup existing,
            java.util.function.Function<Map<?,?>,org.bukkit.block.Block> blocks) {
        return withBlockAt(existing,blocks,existing::randomText);
    }

    public static ObjectTextLookup withBlockAt(ObjectTextLookup existing,
            java.util.function.Function<Map<?,?>,org.bukkit.block.Block> blocks,
            java.util.function.Function<Map<?,?>,String> randomTexts) {
        return withBlockAt(existing,blocks,randomTexts,existing::hasEffect);
    }

    static ObjectTextLookup withBlockAt(ObjectTextLookup existing,
            java.util.function.Function<Map<?,?>,org.bukkit.block.Block> blocks,
            java.util.function.Function<Map<?,?>,String> randomTexts,
            java.util.function.BiPredicate<String,String> playerEffects) {
        return withBlockAt(existing,blocks,randomTexts,playerEffects,existing::listEntries);
    }

    static ObjectTextLookup withBlockAt(ObjectTextLookup existing,
            java.util.function.Function<Map<?,?>,org.bukkit.block.Block> blocks,
            java.util.function.Function<Map<?,?>,String> randomTexts,
            java.util.function.BiPredicate<String,String> playerEffects,
            java.util.function.Function<Map<?,?>,? extends java.util.List<?>> lists) {
        return new ObjectTextLookup() {
            @Override public java.util.List<?> listEntries(Map<?,?> source) { return lists.apply(source); }
            @Override public boolean hasEffect(String player,String name) { return playerEffects.test(player,name); }
            @Override public String randomText(Map<?,?> list) { return randomTexts.apply(list); }
            @Override public String value(String property, String object) { return existing.value(property,object); }

            @Override public boolean solidAt(Map<?,?> position) { return isSolid(blocks.apply(position)); }

            @Override public String blockAt(String property, Map<?,?> position) {
                var block = blocks.apply(position);
                if (block == null) return null;
                return "type".equals(property) ? "block" : block.getType().getKey().toString();
            }
        };
    }

    private static Map<String,Object> blockText(Map<?,?> query, boolean basic) {
        Object property = query.get("property");
        if (!java.util.Set.of("material-of","name","type","block-value").contains(String.valueOf(property)))
            throw new IllegalArgumentException("Choose the material, name or type of the block.");
        var position = numericPosition(query.get("position"),basic);
        if ("material-of".equals(property) && Boolean.TRUE.equals(query.get("direct-location")))
            return Map.of("property",property,"kind","block-at","position",position,"direct-location",true);
        return Map.of("property",property,"kind","block-at","position",position);
    }

    private static String blockTextValue(Map<?,?> query,ObjectTextLookup objects) {
        return objects.blockAt(String.valueOf(query.get("property")),(Map<?,?>)query.get("position"));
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
        if ("variable-truth".equals(op) || RuleVariables.IS_UNSET.equals(op)) return Map.of("op",op,"name",RuleVariables.name(expr.get("name")));
        if ("random-chance".equals(op)) return Map.of("op",op,"percent",numberOperand(expr.get("percent"),values,depth+1));
        if ("boolean".equals(op) && expr.get("value") instanceof Boolean literal) return Map.of("op",op,"value",literal);
        if ("not".equals(op)) return Map.of("op",op,"left",normalize(expr.get("left"),values,depth + 1));
        if ("drop-location-clear".equals(op) || LOCATION_SOLID.equals(op) || CAN_PLAYER_STAND.equals(op)) return Map.of("op",op,"position",RulePositions.normalize(expr.get("position")));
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
            return Map.of("op",op,"relation",expr.containsKey("relation") ? equality(expr.get("relation")) : "eq","left",textOperand(expr.get("left"),values,1),"right",textOperand(expr.get("right"),values,1));
        }
        if (RuleListValues.membershipOp(op))
            return RuleListValues.membership(expr,false,value -> textOperand(value,values,depth+1));
        if (HAS_EFFECT.equals(op)) return Map.of("op",op,"player",requiredPlayer(expr.get("player"),true,"Has Effect"),
            "effect",textOperand(expr.get("effect"),values,depth+1));
        if ("is-player-crouching".equals(op)) return Map.of("op",op,"player",crouchPlayer(expr.get("player"),true));
        if ("is-player-online".equals(op)) return Map.of("op",op,"name",textOperand(expr.get("name"),values,depth+1));
        if ("has-item".equals(op)) return Map.of("op",op,"material",itemId(expr.get("material")),
            "player", playerSource(expr));
        if ("mob-exists".equals(op)) return Map.of("op",op,"subject",RuleMobActions.reference(expr.get("subject")));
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
        if (TypedProcedures.isAlias(id) || id.matches("stemcraft:[a-z0-9_][a-z0-9_-]{0,63}")) return id;
        if (id.startsWith("minecraft:")) id = id.substring("minecraft:".length());
        var material = id.matches("[a-z0-9_]{1,64}") ? org.bukkit.Material.getMaterial(id.toUpperCase(java.util.Locale.ROOT)) : null;
        if (material == null || !material.isItem() || material.isAir() || material.isLegacy())
            throw new IllegalArgumentException("Use an item ID such as apple or stemcraft:apple_pie.");
        return id;
    }

    private static final java.util.Set<String> ITEM_OBJECTS = java.util.Set.of("tool", "entry-item",
        "held-main", "held-off", "held-main-owner", "held-off-owner");

    static String materialSource(Object raw, boolean itemOnly) {
        if (raw instanceof String source && (TypedProcedures.isAlias(source) || ITEM_OBJECTS.contains(source) ||
            !itemOnly && ("block".equals(source) || "entry-block".equals(source) || "legacy-entry".equals(source)))) return source;
        throw new IllegalArgumentException(itemOnly ? "Connect an item stack." : "Connect a block or item stack.");
    }

    /** The same text operators in item-use scripts, without event-specific world/object queries. */
    public static Object basicTextOperand(Object raw) {
        return basicTextOperand(raw, 1);
    }

    static Object basicTextOperand(Object raw, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("Use at most seven nested text and maths blocks.");
        if (raw instanceof String literal && literal.length() <= 512) return literal;
        if (raw instanceof Map<?,?> query) {
            if (RuleListValues.RANDOM_TEXT.equals(query.get("text-op"))) return Map.of("text-op",RuleListValues.RANDOM_TEXT,
                "list",RuleListValues.textSource(query.get("list"),true,value -> basicTextOperand(value,depth+1)));
            if (query.get("text-op") instanceof String id && RuleTextOperations.TEXT.contains(id))
                return RuleTextOperations.normalize(query,id,false,
                    value -> basicTextOperand(value,depth+1),value -> basicNumber(value,depth+1));
            Object property = query.get("property"), kind = query.get("kind");
            if ("block-at".equals(kind)) return blockText(query,true);
            if (PLAYER_NAME.equals(property) || ("name".equals(property) && ("player".equals(kind) || "owner".equals(kind))))
                return Map.of("property",PLAYER_NAME,"kind",itemTeamPlayer(kind));
            if (RulePlayerData.TEAM.equals(property))
                return Map.of("property",property,"kind",itemTeamPlayer(kind));
            if (property instanceof String id && id.startsWith(RulePlayerData.ROUND_TEAM))
                return Map.of("property",RulePlayerData.ROUND_TEAM+RulePlayerData.key(id.substring(RulePlayerData.ROUND_TEAM.length())),
                    "kind",itemTeamPlayer(kind));
            if (("custom-mob-id".equals(property) || "mob-tag".equals(property))) return Map.of("property",property,"kind",RuleMobActions.reference(kind));
            if (("material-of".equals(property) || "material".equals(property) || "name".equals(property)) &&
                ("block".equals(kind) || "tool".equals(kind))) return Map.of("property",property,"kind",kind);
            if (("world".equals(property) || "world-of-event-player".equals(property))
                && java.util.Set.of("name","dimension","weather","biome").contains(String.valueOf(kind)))
                return Map.of("property",property,"kind",kind);
            if (java.util.Set.of("named-world:name","named-world:dimension","named-world:weather").contains(String.valueOf(property)))
                return Map.of("property",property,"kind",worldOperand(kind,v -> basicTextOperand(v,depth+1)));
            if (java.util.Set.of("entry-world:name","entry-world:dimension","entry-world:weather").contains(String.valueOf(property)))
                return Map.of("property",property,"kind","world");
            if (RuleVariables.GET.equals(property) || RuleVariables.TYPE.equals(property))
                return Map.of("property",property,"kind",RuleVariables.name(query.get("kind")));
        }
        throw new IllegalArgumentException("Connect text, a text block, or a variable (up to 512 characters).");
    }

    private static String itemTeamPlayer(Object input) {
        if ("player".equals(input) || "owner".equals(input)) return (String)input;
        throw new IllegalArgumentException("Connect the event player or current player.");
    }

    public static String basicTextValue(Object raw, RuleVariables variables,
                                        java.util.function.ToDoubleFunction<Object> numbers) {
        return basicTextValue(raw,variables,numbers,(property,object) -> null);
    }

    public static String basicTextValue(Object raw, RuleVariables variables, java.util.function.ToDoubleFunction<Object> numbers,
                                        ObjectTextLookup extra) {
        if (raw instanceof String literal) return literal;
        if (!(raw instanceof Map<?,?> query)) return null;
        if (RuleListValues.RANDOM_TEXT.equals(query.get("text-op"))) return extra.randomText((Map<?,?>)query.get("list"));
        if (query.get("text-op") instanceof String id && RuleTextOperations.TEXT.contains(id))
            return RuleTextOperations.text(query,id,value -> basicTextValue(value,variables,numbers,extra),numbers);
        if (query.get("property") instanceof String property && property.startsWith("named-world:")) {
            String world = worldValue(query.get("kind"),value -> basicTextValue(value,variables,numbers,extra));
            return world == null ? null : extra.value(property,world);
        }
        if (!(query.get("kind") instanceof String name)) return null;
        if ("block-at".equals(name)) return blockTextValue(query,extra);
        if (RuleVariables.GET.equals(query.get("property"))) return variables.textValue(name);
        if (RuleVariables.TYPE.equals(query.get("property"))) return variables.type(name);
        return extra.value(String.valueOf(query.get("property")),name);
    }

    public static Object basicOnlineNameOperand(Object raw) {
        if (raw instanceof String literal && literal.length() > 24)
            throw new IllegalArgumentException("Enter a Minecraft player name.");
        return basicTextOperand(raw);
    }

    public static Map<String,Object> basicTextCompare(Object raw) {
        if (!(raw instanceof Map<?,?> expression) || !"text-equals".equals(expression.get("op")))
            throw new IllegalArgumentException("Connect a text comparison.");
        return Map.of("op","text-equals","relation",expression.containsKey("relation") ? equality(expression.get("relation")) : "eq",
            "left",basicTextOperand(expression.get("left")),"right",basicTextOperand(expression.get("right")));
    }

    public static boolean testBasicTextCompare(Map<?,?> expression, RuleVariables variables,
                                               java.util.function.ToDoubleFunction<Object> numbers) {
        String left = basicTextValue(expression.get("left"),variables,numbers);
        String right = basicTextValue(expression.get("right"),variables,numbers);
        return left != null && right != null && (left.equals(right) != "ne".equals(expression.get("relation")));
    }

    static Object textOperand(Object raw) {
        return textOperand(raw,(op,reporter,ignored) -> {
            if (!java.util.Set.of("damage","applied-damage","entry-count","player-health","player-max-health","player-air","player-max-air","player-food","player-max-food","world-time").contains(reporter))
                throw new IllegalArgumentException("Choose a number value.");
            return reporter;
        },1);
    }

    private static Object textOperand(Object raw, ValueNormalizer values, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("Use at most seven nested text and maths blocks.");
        if (raw instanceof Map<?,?> query && RuleListValues.RANDOM_TEXT.equals(query.get("text-op")))
            return Map.of("text-op",RuleListValues.RANDOM_TEXT,
                "list",RuleListValues.textSource(query.get("list"),false,value -> textOperand(value,values,depth+1)));
        if (raw instanceof Map<?,?> query && query.get("text-op") instanceof String id && RuleTextOperations.TEXT.contains(id))
            return RuleTextOperations.normalize(query,id,false,v -> textOperand(v,values,depth+1),v -> numberOperand(v,values,depth+1));
        if (raw instanceof Map<?,?> query) {
            Object property = query.get("property"), kind = query.get("kind");
            if ("block-at".equals(kind)) return blockText(query,false);
            if (PLAYER_NAME.equals(property))
                return Map.of("property",property,"kind",playerSource(Map.of("player",kind == null ? "" : kind)));
            if (RulePlayerData.TEAM.equals(property))
                return Map.of("property",property,"kind",playerSource(Map.of("player",kind == null ? "" : kind)));
            if (property instanceof String id)
                for (String prefix : java.util.List.of(RulePlayerData.PROGRESS,RulePlayerData.ROUND_TEAM))
                    if (id.startsWith(prefix))
                        return Map.of("property",prefix+RulePlayerData.key(id.substring(prefix.length())),
                            "kind",playerSource(Map.of("player",kind == null ? "" : kind)));
            if (("custom-mob-id".equals(property) || "mob-tag".equals(property))) return Map.of("property",property,"kind",RuleMobActions.reference(kind));
            if (("material-of".equals(property) || "material".equals(property) || "name".equals(property)) &&
                ("block".equals(kind) || "tool".equals(kind))) return Map.of("property",property,"kind",kind);
            if (RuleVariables.GET.equals(property) || RuleVariables.TYPE.equals(property))
                return Map.of("property",property,"kind",RuleVariables.name(kind));
            if ("material-of".equals(property)) return Map.of("property",property,"kind",materialSource(kind,false));
            if ("event".equals(property) && ("cause".equals(kind) || "reply".equals(kind)))
                return Map.of("property",property,"kind",kind);
            if (("held-item".equals(property) || "held-item-of-event-player".equals(property)) && ("main".equals(kind) || "off".equals(kind)))
                return Map.of("property",property,"kind",kind);
            if ("world".equals(property) && kind instanceof String id && java.util.Set.of("name","dimension","biome","weather").contains(id))
                return Map.of("property",property,"kind",kind);
            if (property instanceof String queryKind && java.util.Set.of("entry-world:name","entry-world:dimension","entry-world:weather").contains(queryKind))
                return Map.of("property",property,"kind","world");
            if (property instanceof String queryKind && java.util.Set.of("named-world:name","named-world:dimension","named-world:weather").contains(queryKind))
                return Map.of("property",property,"kind",worldOperand(kind,v -> textOperand(v,values,depth+1)));
            if (property instanceof String queryKind && java.util.Set.of("world-of-player:name","world-of-player:dimension",
                "world-of-player:weather","world-of-player:biome").contains(queryKind) && TypedProcedures.isAlias(kind))
                return Map.of("property",property,"kind",kind);
        }
        if (raw instanceof String text && text.length() <= 100) return text;
        if (raw instanceof Map<?,?> value && value.get("property") instanceof String property
            && java.util.Set.of("name","type").contains(property)
            && value.get("kind") instanceof String kind && (TypedProcedures.isAlias(kind) || java.util.Set.of("block","tool","player","owner","damager","npc","mob").contains(kind)))
            return Map.of("property",property,"kind",kind);
        throw new IllegalArgumentException("Connect text, a name or a type to both sides of the text comparison.");
    }

    static String textValue(Object operand, ObjectTextLookup objects) {
        return textValue(operand,objects,ignored -> Double.NaN);
    }

    static String textValue(Object operand, ObjectTextLookup objects, NumberLookup numbers) {
        if (operand instanceof String text) return text;
        var value = (Map<?,?>) operand;
        if (RuleListValues.RANDOM_TEXT.equals(value.get("text-op"))) return objects.randomText((Map<?,?>)value.get("list"));
        if (value.get("text-op") instanceof String id && RuleTextOperations.TEXT.contains(id))
            return RuleTextOperations.text(value,id,v -> textValue(v,objects,numbers),v -> numberValue(v,numbers,objects));
        if ("block-at".equals(value.get("kind"))) return blockTextValue(value,objects);
        if (value.get("property") instanceof String property && property.startsWith("named-world:")) {
            String world = worldValue(value.get("kind"),input -> textValue(input,objects,numbers));
            return world == null ? null : objects.value(property,world);
        }
        return objects.value(String.valueOf(value.get("property")),String.valueOf(value.get("kind")));
    }

    static Object worldOperand(Object raw, java.util.function.Function<Object,Object> text) {
        if (raw instanceof Map<?,?> dynamic && dynamic.containsKey("text"))
            return Map.of("text",text.apply(dynamic.get("text")));
        if (raw instanceof String literal && validWorldName(literal.strip())) return literal.strip();
        throw new IllegalArgumentException("Enter a loaded Minecraft world name or connect a Text block.");
    }

    public static String worldValue(Object raw, java.util.function.Function<Object,String> text) {
        String value = raw instanceof Map<?,?> dynamic ? text.apply(dynamic.get("text"))
            : raw instanceof String literal ? literal : null;
        if (value == null) return null;
        value = value.strip();
        return validWorldName(value) ? value : null;
    }

    private static boolean validWorldName(String value) {
        return value.matches("[a-zA-Z0-9_.:/-]{1,100}");
    }

    public static String itemCrouchPlayer(Object input) {
        return crouchPlayer(input,false);
    }

    public static Map<String,Object> itemHasEffect(Map<?,?> condition) {
        return Map.of("op",HAS_EFFECT,"player",requiredPlayer(condition.get("player"),false,"Has Effect"),
            "effect",basicTextOperand(condition.get("effect")));
    }

    private static String crouchPlayer(Object input,boolean allowParameter) {
        return requiredPlayer(input,allowParameter,"Is Crouching");
    }

    static String requiredPlayer(Object input,boolean allowParameter,String block) {
        if ("owner".equals(input) || "player".equals(input) || (allowParameter && TypedProcedures.isAlias(input)))
            return (String)input;
        throw new IllegalArgumentException("Connect a player to " + block + ".");
    }

    private static String playerSource(Map<?,?> raw) {
        if (!raw.containsKey("player") || "player".equals(raw.get("player"))) return "player";
        if ("owner".equals(raw.get("player"))) return "owner";
        if (TypedProcedures.isAlias(raw.get("player"))) return (String)raw.get("player");
        throw new IllegalArgumentException("Connect a player.");
    }

    static Object numberOperand(Object raw, ValueNormalizer values) { return numberOperand(raw, values, 1); }

    private static Object mobCountTypeOperand(Object value,ValueNormalizer values,int depth,boolean basic) {
        if (value instanceof String text) return RuleMobCounts.normalizeType(text);
        return basic ? basicTextOperand(value,depth) : textOperand(value,values,depth);
    }

    private static Object numberOperand(Object raw, ValueNormalizer values, int depth) {
        return numberOperand(raw,values,depth,false);
    }

    static final String STOPWATCH_SECONDS = "stopwatch-seconds";
    private static final long STOPWATCH_START = System.nanoTime();

    private static Object numberOperand(Object raw, ValueNormalizer values, int depth, boolean basic) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("Use at most seven nested maths blocks.");
        if (raw instanceof Number n && Double.isFinite(n.doubleValue()) && Math.abs(n.doubleValue()) <= 100000)
            return n.doubleValue();
        if (raw instanceof Map<?,?> reporter && reporter.get("reporter") instanceof String id) {
            if (RuleVariables.GET.equals(id)) return Map.of("reporter",id,"name",RuleVariables.name(reporter.get("name")));
            if (RuleMobCounts.TYPE_LIST.equals(id))
                return Map.of("reporter",id,"mob-type",mobCountTypeOperand(reporter.get("mob-type"),values,depth+1,basic),
                    "list",basic ? RuleListValues.basicSource(reporter.get("list")) : RuleListValues.normalize(reporter.get("list")));
            if (RuleMobCounts.RANGE.equals(id) || RuleMobCounts.TYPE_RANGE.equals(id)) {
                var position = numericPosition(reporter.get("position"),basic);
                var radius = numberOperand(reporter.get("radius"),values,depth+1,basic);
                if (radius instanceof Number n && (n.doubleValue() < 0 || n.doubleValue() > 32))
                    throw new IllegalArgumentException("Choose a mob count range between 0 and 32 blocks.");
                return RuleMobCounts.RANGE.equals(id) ? Map.of("reporter",id,"position",position,"radius",radius)
                    : Map.of("reporter",id,"position",position,"radius",radius,"mob-type",mobCountTypeOperand(reporter.get("mob-type"),values,depth+1,basic));
            }
            if ("slime-size".equals(id))
                return Map.of("reporter",id,"subject",RuleMobActions.reference(reporter.get("subject")));
            if (STOPWATCH_SECONDS.equals(id)) return Map.of("reporter",id);
            if (RuleTextOperations.NUMBER.contains(id))
                return RuleTextOperations.normalize(reporter,id,true,
                    v -> basic ? basicTextOperand(v,depth+1) : textOperand(v,values,depth+1),
                    v -> numberOperand(v,values,depth+1,basic));
            if (basic && !java.util.Set.of("round","sqrt","arithmetic","random-integer","distance","coordinate","world-time","entry-count","player-health","player-max-health","player-air","player-max-air","player-food","player-max-food").contains(id))
                throw new IllegalArgumentException("Connect a number or a maths block.");
            if ("world-time".equals(id) && Boolean.TRUE.equals(reporter.get("world-entry")))
                return Map.of("reporter",id,"world-entry",true);
            if ("world-time".equals(id) && reporter.containsKey("world"))
                return Map.of("reporter",id,"world",worldOperand(reporter.get("world"),
                    v -> basic ? basicTextOperand(v,depth+1) : textOperand(v,values,depth+1)));
            if ("world-time".equals(id) && reporter.containsKey("player"))
                return Map.of("reporter",id,"player",playerSource(reporter));
            if (basic && "entry-count".equals(id) &&
                !java.util.Set.of("held-main","held-main-owner","held-off","held-off-owner","tool").contains(String.valueOf(reporter.get("object"))))
                throw new IllegalArgumentException("Connect an item in a player’s hand.");
            if ("entry-count".equals(id) && reporter.containsKey("object"))
                return Map.of("reporter",id,"object",materialSource(reporter.get("object"),true));
            if ("item-count".equals(id)) return Map.of("reporter",id,"material",itemId(reporter.get("material")),"player",playerSource(reporter));
            if (RulePlayerLevels.REPORTERS.contains(id)) {
                Object player = playerSource(reporter);
                if (basic && !java.util.Set.of("player","owner","current").contains(player))
                    throw new IllegalArgumentException("Connect the player from this event.");
                return Map.of("reporter",id,"player",player);
            }
            if (java.util.Set.of("player-health","player-max-health").contains(id) && reporter.containsKey("player"))
                return Map.of("reporter",basic ? id : values.normalize("number-compare",id,null),"player",playerSource(reporter));
            if ("sqrt".equals(id))
                return Map.of("reporter",id,"value",numberOperand(reporter.get("value"),values,depth+1,basic));
            if ("round".equals(id)) {
                String mode = String.valueOf(reporter.get("mode"));
                if (!java.util.Set.of("nearest","up","down").contains(mode)) throw new IllegalArgumentException("Choose a rounding mode.");
                return Map.of("reporter",id,"mode",mode,"value",numberOperand(reporter.get("value"),values,depth+1,basic));
            }
            if ("arithmetic".equals(id)) {
                String operator = String.valueOf(reporter.get("operator"));
                if (!java.util.Set.of("add","subtract","multiply","divide","remainder").contains(operator))
                    throw new IllegalArgumentException("Choose a maths operator.");
                return Map.of("reporter",id,"operator",operator,"left",numberOperand(reporter.get("left"),values,depth+1,basic),
                    "right",numberOperand(reporter.get("right"),values,depth+1,basic));
            }
            if ("random-integer".equals(id)) return Map.of("reporter",id,
                "left",numberOperand(reporter.get("left"),values,depth+1,basic),
                "right",numberOperand(reporter.get("right"),values,depth+1,basic));
            if ("distance".equals(id)) return Map.of("reporter",id,"left",numericPosition(reporter.get("left"),basic),
                "right",numericPosition(reporter.get("right"),basic));
            if ("coordinate".equals(id)) return Map.of("reporter",id,
                "axis",RulePositions.axis(reporter.get("axis")),"position",numericPosition(reporter.get("position"),basic));
            return Map.of("reporter", values.normalize("number-compare", id, null));
        }
        throw new IllegalArgumentException("Put a number or a number value on both sides of the comparison.");
    }

    static double numberValue(Object operand, NumberLookup numbers) {
        return numberValue(operand,numbers,(property,object) -> null);
    }

    static double numberValue(Object operand, NumberLookup numbers, ObjectTextLookup objects) {
        if (operand instanceof Number n) return n.doubleValue();
        var reporter = (Map<?,?>) operand;
        if (STOPWATCH_SECONDS.equals(reporter.get("reporter")))
            return (System.nanoTime() - STOPWATCH_START) / 1_000_000_000.0;
        if (reporter.get("reporter") instanceof String id && RuleTextOperations.NUMBER.contains(id))
            return RuleTextOperations.number(reporter,id,v -> textValue(v,objects,numbers));
        if ("sqrt".equals(reporter.get("reporter")))
            return Math.sqrt(numberValue(reporter.get("value"),numbers,objects));
        if ("round".equals(reporter.get("reporter"))) {
            double value = numberValue(reporter.get("value"),numbers,objects);
            return switch (String.valueOf(reporter.get("mode"))) {
                case "up" -> Math.ceil(value);
                case "down" -> Math.floor(value);
                default -> Math.abs(value) >= 0x1.0p52 ? value : Math.floor(value + 0.5);
            };
        }
        if ("arithmetic".equals(reporter.get("reporter"))) {
            double left = numberValue(reporter.get("left"),numbers,objects), right = numberValue(reporter.get("right"),numbers,objects);
            double result = switch (String.valueOf(reporter.get("operator"))) {
                case "add" -> left + right;
                case "subtract" -> left - right;
                case "multiply" -> left * right;
                case "divide" -> left / right;
                default -> left % right;
            };
            return Double.isFinite(result) ? result : Double.NaN;
        }
        if ("random-integer".equals(reporter.get("reporter"))) {
            double first = numberValue(reporter.get("left"),numbers,objects);
            double last = numberValue(reporter.get("right"),numbers,objects);
            // The sockets accept expressions, so check the evaluated values too.
            if (!Double.isFinite(first) || !Double.isFinite(last) || Math.abs(first) > 100_000 || Math.abs(last) > 100_000
                || first != Math.rint(first) || last != Math.rint(last)) return Double.NaN;
            int min = (int)Math.min(first,last), max = (int)Math.max(first,last);
            return java.util.concurrent.ThreadLocalRandom.current().nextInt(min,max+1);
        }
        return numbers.value(reporter);
    }

    private static Object numericPosition(Object raw,boolean basic) {
        return basic ? RulePositions.normalizeItemLocation(raw) : RulePositions.normalize(raw);
    }

    public static Object basicNumber(Object raw) { return basicNumber(raw,1); }

    static Object basicNumber(Object raw,int depth) {
        return numberOperand(raw,(op,id,input) -> { throw new IllegalArgumentException("Connect a number or a maths block."); },
            depth, true);
    }

    public static Map<String,Object> basicNumberCompare(Object raw) {
        if (!(raw instanceof Map<?,?> expression)
            || !"number-compare".equals(expression.get("op"))
            || !(expression.get("relation") instanceof String relation)
            || !java.util.Set.of("lt","lte","eq","ne","gte","gt").contains(relation))
            throw new IllegalArgumentException("Choose a number comparison.");
        return Map.of("op","number-compare","relation",relation,
            "left",basicNumber(expression.get("left")),"right",basicNumber(expression.get("right")));
    }

    public static double basicNumberValue(Object operand, RuleVariables variables,
                                          java.util.function.Function<Map<?,?>, RulePositions.Point> positions) {
        return basicNumberValue(operand,variables,positions,ignored -> Double.NaN,(property,object) -> null);
    }

    public static double basicNumberValue(Object operand, RuleVariables variables,
                                          java.util.function.Function<Map<?,?>, RulePositions.Point> positions,
                                          NumberLookup extraNumbers,ObjectTextLookup extraText) {
        return numberValue(operand,value -> (java.util.Set.of("world-time","entry-count","player-health","player-max-health").contains(value.get("reporter")) || RulePlayerLevels.REPORTERS.contains(value.get("reporter")) || RuleMobCounts.REPORTERS.contains(value.get("reporter")))
            ? extraNumbers.value(value) : basicReporter(value,variables,positions),
            basicObjects(variables,extraText));
    }

    public static boolean testBasicNumberCompare(Map<?,?> expression, RuleVariables variables,
                                                 java.util.function.Function<Map<?,?>, RulePositions.Point> positions) {
        return testBasicNumberCompare(expression,variables,positions,ignored -> Double.NaN,(property,object) -> null);
    }

    public static boolean testBasicNumberCompare(Map<?,?> expression, RuleVariables variables,
                                                 java.util.function.Function<Map<?,?>, RulePositions.Point> positions,
                                                 NumberLookup extraNumbers,ObjectTextLookup extraText) {
        return numeric(expression,value -> (java.util.Set.of("world-time","entry-count","player-health","player-max-health").contains(value.get("reporter")) || RulePlayerLevels.REPORTERS.contains(value.get("reporter")) || RuleMobCounts.REPORTERS.contains(value.get("reporter")))
            ? extraNumbers.value(value) : basicReporter(value,variables,positions),
            basicObjects(variables,extraText));
    }

    private static ObjectTextLookup basicObjects(RuleVariables variables,ObjectTextLookup extra) {
        return new ObjectTextLookup() {
            @Override public String value(String property,String object) {
                return switch (property) {
                    case RuleVariables.GET -> variables.textValue(object);
                    case RuleVariables.TYPE -> variables.type(object);
                    default -> extra.value(property,object);
                };
            }

            @Override public String randomText(Map<?,?> list) { return extra.randomText(list); }
            @Override public boolean solidAt(Map<?,?> position) { return extra.solidAt(position); }
            @Override public boolean hasEffect(String player,String name) { return extra.hasEffect(player,name); }
            @Override public java.util.List<?> listEntries(Map<?,?> source) { return extra.listEntries(source); }
            @Override public String blockAt(String property,Map<?,?> position) { return extra.blockAt(property,position); }
        };
    }

    private static double basicReporter(Map<?,?> value, RuleVariables variables,
                                        java.util.function.Function<Map<?,?>, RulePositions.Point> positions) {
        return switch (String.valueOf(value.get("reporter"))) {
            case RuleVariables.GET -> variables.number((String)value.get("name"));
            case "coordinate" -> {
                var point=positions.apply((Map<?,?>)value.get("position"));
                yield point == null ? Double.NaN : point.coordinate((String)value.get("axis"));
            }
            case "distance" -> {
                var left=positions.apply((Map<?,?>)value.get("left"));
                var right=positions.apply((Map<?,?>)value.get("right"));
                yield left == null || right == null || !left.sameWorld(right) ? Double.NaN :
                    Math.hypot(Math.hypot(left.x()-right.x(),left.y()-right.y()),left.z()-right.z());
            }
            default -> Double.NaN;
        };
    }

    private static boolean numeric(Map<?,?> expr, NumberLookup numbers, ObjectTextLookup objects) {
        double left = numberValue(expr.get("left"),numbers,objects), right = numberValue(expr.get("right"),numbers,objects);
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

    /** Roll anew for each evaluation. Unset/non-numeric input is false. */
    public static boolean randomChance(double percent) {
        return Double.isFinite(percent) && percent > 0
            && (percent >= 100 || java.util.concurrent.ThreadLocalRandom.current().nextDouble(100) < percent);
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
            case "boolean" -> Boolean.TRUE.equals(expr.get("value"));
            case "mob-exists" -> "true".equals(objects.value("mob-exists",(String)expr.get("subject")));
            case RuleVariables.IS_UNSET -> "true".equals(objects.value(RuleVariables.IS_UNSET,String.valueOf(expr.get("name"))));
            case "variable-truth" -> "true".equals(objects.value("variable-boolean",String.valueOf(expr.get("name"))));
            case "not" -> !test((Map<?, ?>) expr.get("left"),comparison,numbers,objects,positions);
            case CAN_PLAYER_STAND -> RulePositions.canPlayerStand(positions.apply((Map<?,?>)expr.get("position")));
            case LOCATION_SOLID -> objects.solidAt((Map<?,?>)expr.get("position"));
            case "drop-location-clear" -> RuleWorldActions.isClearForDrop(null,positions.apply((Map<?,?>)expr.get("position")));
            case "position-compare" -> {
                var left = positions.apply((Map<?,?>)expr.get("left"));
                var right = positions.apply((Map<?,?>)expr.get("right"));
                yield left != null && right != null && (left.samePosition(right) != "ne".equals(expr.get("relation")));
            }
            case "text-equals" -> {
                String left = textValue(expr.get("left"),objects,numbers), right = textValue(expr.get("right"),objects,numbers);
                yield left != null && right != null && (left.equals(right) != "ne".equals(expr.get("relation")));
            }
            case "number-compare" -> numeric(expr,numbers,objects);
            case "random-chance" -> randomChance(numberValue(expr.get("percent"),numbers,objects));
            case "is-player-online" -> {
                String name = textValue(expr.get("name"),objects,numbers);
                yield name != null && "true".equals(objects.value("player-online",name));
            }
            case RuleListValues.CONTAINS_TEXT, RuleListValues.ANY_IN, RuleListValues.ALL_IN ->
                RuleListValues.testMembership(expr,value -> textValue(value,objects,numbers),objects::listEntries,java.util.function.Function.identity());
            case HAS_EFFECT -> objects.hasEffect((String)expr.get("player"),textValue(expr.get("effect"),objects,numbers));
            case "is-player-crouching" -> "true".equals(objects.value(op,(String)expr.get("player")));
            case "has-item" -> numbers.value(Map.of("reporter","item-count","material",expr.get("material"),"player",expr.containsKey("player") ? expr.get("player") : "player")) > 0;
            default -> comparison.compare(op, String.valueOf(expr.get("source")), expr.get("value"));
        };
    }
}

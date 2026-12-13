package dev.stemcraft.feature;

import dev.stemcraft.service.rules.RuleListValues;
import dev.stemcraft.service.rules.RuleLoopCount;
import dev.stemcraft.service.rules.RuleMobCounts;
import dev.stemcraft.service.rules.RulePlayerData;
import dev.stemcraft.service.rules.RulePlayerFire;
import dev.stemcraft.service.rules.RuleVariables;
import dev.stemcraft.service.rules.RulePositions;
import dev.stemcraft.service.rules.RuleMobSpawns;
import dev.stemcraft.service.rules.RuleMobActions;
import dev.stemcraft.service.rules.RuleSignals;
import dev.stemcraft.service.rules.RuleRoundScore;
import dev.stemcraft.service.rules.RuleWorldActions;
import dev.stemcraft.service.rules.RuleWorlds;
import org.bukkit.World;
import dev.stemcraft.service.rules.RuleEffectNames;
import dev.stemcraft.service.rules.RuleExpressions;
import org.bukkit.Location;
import org.bukkit.Registry;
import org.bukkit.potion.PotionEffectType;

import dev.stemcraft.service.rules.RuleWait;

import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

/** Typed, bounded ScriptBlocks profile for server-side custom item use. */
final class ItemScriptProgram {
    enum Trigger {
        USE("item-use"), HOLD_START("item-hold-start"), WHILE_HELD("item-while-held"), WHILE_CARRIED("item-while-carried"), PROJECTILE_LAUNCH("item-projectile-launch"), PROJECTILE_IMPACT("item-projectile-impact"), BLOCK_DROPS("item-block-drops"), DROPPED_SETTLED("item-dropped-settled");
        final String id;
        Trigger(String id) { this.id = id; }
        boolean repeats() { return this == WHILE_HELD || this == WHILE_CARRIED; }
    }

    record EventProgram(ItemScriptProgram program, int intervalTicks) { }

    enum MessageType { INFO, SUCCESS, WARNING, ERROR }

    interface Context {
        Location respawnPoint();
        default void defer(int ticks, Runnable resume) { throw new IllegalStateException("Wait is unavailable here."); }
        default Location playerLocation() { return null; }
        default Location eventLocation() { return null; }
        default void pull(RulePositions.Point point,double speed) {}
        default org.bukkit.inventory.ItemStack projectileItem() { return null; }
        default org.bukkit.block.Block impactBlock() { return null; }
        default org.bukkit.Material eventBlockMaterial() { return impactBlock() == null ? null : impactBlock().getType(); }
        default void writeDrop(org.bukkit.Material material,int amount,boolean replace) {}
        default void clearDrops() {}
        default void changeDropMaterial(org.bukkit.Material from,org.bukkit.Material to) {}
        default void moveDropped(RulePositions.Point point) {}
        boolean teleport(Location location);
        void tell(MessageType type, String message);
        default String playerName() { return null; }
        default World loadedWorld(String name) { return null; }
        default List<World> loadedWorlds() { return List.of(); }
        default void spawnMob(String mob, RulePositions.Point point) { }
        default org.bukkit.entity.Entity spawnMobResult(String mob, RulePositions.Point point) { spawnMob(mob,point); return null; }
        default org.bukkit.entity.Player player() { return null; }
        default double heldAmount(boolean offHand) { return Double.NaN; }
        default List<String> onlinePlayers() { return List.of(); }
        default org.bukkit.entity.Player onlinePlayer(String name) { return null; }
        default List<org.bukkit.entity.Player> nearbyPlayers(RulePositions.Point at,int radius,boolean excludeOwner) { return List.of(); }
        default void tellPlayers(MessageType type, String message, Set<String> names) { }
        void effect(PotionEffectType effect, int durationTicks, int amplifier);
        default void extension(String id, Map<String,Object> args) {
            throw new IllegalArgumentException("ScriptBlocks extension is unavailable: " + id);
        }
    }

    static final class GuardState {
        private final Set<String> entered = new HashSet<>();
        private final Map<String, Long> nextAt = new HashMap<>();

        boolean once(String path) {
            return entered.add(path);
        }

        boolean throttle(String path, long tick, int ticks) {
            Long next = nextAt.get(path);
            if (next != null && tick < next) return false;
            nextAt.put(path, tick + ticks);
            return true;
        }
    }

    private static final class Stack {
        private final ArrayDeque<Runnable> next = new ArrayDeque<>();
        private int delay;
        private int waits;

        private void pause(int ticks) {
            if (++waits > 12) throw new IllegalStateException("A stack can pause at most 12 times.");
            delay = ticks;
        }

        private void drain(Context ctx) {
            while (!next.isEmpty()) {
                next.removeFirst().run();
                if (delay != 0) {
                    int ticks = delay;
                    delay = 0;
                    if (!next.isEmpty()) ctx.defer(ticks, () -> drain(ctx));
                    return;
                }
            }
        }
    }

    private record Frame(GuardState guards, long tick, Map<String,List<Object>> lists, RuleVariables variables,
                         World loopWorld, org.bukkit.entity.Entity loopMob, org.bukkit.entity.Player loopPlayer, Map<String,org.bukkit.entity.Entity> spawned, int[] steps, Stack stack) { }

    private static org.bukkit.entity.Entity entity(String ref,Context ctx,Frame frame) {
        if (ref.startsWith("spawn:")) return frame.spawned().get(ref.substring(6));
        return switch (ref) {
            case "owner", "player" -> ctx.player();
            case "entry-mob" -> frame.loopMob();
            case "spawned-mob" -> frame.spawned().get("");
            default -> {
                var variable = ref.startsWith("variable:") ? frame.variables().get(ref.substring(9)) : null;
                yield variable != null && variable.type() == RuleVariables.Type.MOB ? (org.bukkit.entity.Entity)variable.data() : null;
            }
        };
    }

    @FunctionalInterface private interface Statement {
        void run(Context ctx, Frame frame);
    }

    private final List<Statement> statements;

    private ItemScriptProgram(List<Statement> statements) {
        this.statements = statements;
    }

    static Map<Trigger, EventProgram> compileEvents(Object source, String path) {
        if (!(source instanceof List<?> events) || events.size() > Trigger.values().length) {
            throw invalid(path, "expected at most one of each item event");
        }
        var compiled = new EnumMap<Trigger, EventProgram>(Trigger.class);
        int[] count = new int[1];
        for (int i = 0; i < events.size(); i++) {
            String at = path + "[" + i + "]";
            Map<?, ?> event = map(events.get(i), at);
            keys(event, at, Set.of("event", "do", "interval-ticks"));
            Trigger trigger = null;
            for (Trigger candidate : Trigger.values()) {
                if (candidate.id.equals(event.get("event"))) trigger = candidate;
            }
            if (trigger == null) throw invalid(at + ".event", "expected an item event");
            if (compiled.containsKey(trigger)) throw invalid(at + ".event", "duplicate " + trigger.id + " event");
            if (!trigger.repeats() && event.containsKey("interval-ticks"))
                throw invalid(at + ".interval-ticks", "only supported by repeating held/carried events");
            int interval = event.containsKey("interval-ticks")
                ? rangedInt(event.get("interval-ticks"), at + ".interval-ticks", 1, 1200) : 20;
            var statements = blocks(event.get("do"), at + ".do", 0, count, trigger, false);
            compiled.put(trigger, new EventProgram(new ItemScriptProgram(statements), interval));
        }
        return Map.copyOf(compiled);
    }

    void run(Context ctx) {
        run(ctx, new GuardState(), 0L);
    }

    void run(Context ctx, GuardState guards, long tick) {
        Stack stack = new Stack();
        run(statements, ctx, new Frame(guards, tick, new HashMap<>(), new RuleVariables(), null, null, null,
            new HashMap<>(), new int[]{1024}, stack));
        stack.drain(ctx);
    }

    private static void run(List<Statement> branch, Context ctx, Frame frame) {
        for (int i = branch.size() - 1; i >= 0; i--) {
            Statement statement = branch.get(i);
            frame.stack().next.addFirst(() -> statement.run(ctx, frame));
        }
    }

    private static void repeat(List<Statement> body, Context ctx, Frame frame, int remaining) {
        if (remaining <= 0 || frame.steps()[0] <= 0 || body.isEmpty()) return;
        if (remaining > 1) frame.stack().next.addFirst(() -> repeat(body, ctx, frame, remaining - 1));
        run(body, ctx, frame);
    }

    private static void forEach(List<Statement> body, Context ctx, Frame frame, java.util.Iterator<Object> entries) {
        if (!entries.hasNext()) return;
        if (--frame.steps()[0] < 0) throw new IllegalStateException("Script exceeded its per-event step limit.");
        Object entry = entries.next();
        if (entries.hasNext()) frame.stack().next.addFirst(() -> {
            try {
                forEach(body, ctx, frame, entries);
            } catch (ScriptFailure failure) {
                throw failure;
            } catch (RuntimeException failure) {
                throw new ScriptFailure("for each entry", failure);
            }
        });
        var player = entry instanceof org.bukkit.entity.Player member ? member
            : entry instanceof String name ? ctx.onlinePlayer(name) : null;
        if (entry instanceof World || entry instanceof org.bukkit.entity.Entity || player != null)
            run(body, ctx, new Frame(frame.guards(), frame.tick(), frame.lists(), frame.variables(),
                entry instanceof World world ? world : frame.loopWorld(),
                entry instanceof org.bukkit.entity.Entity mob && player == null ? mob : frame.loopMob(),
                player == null ? frame.loopPlayer() : player, frame.spawned(), frame.steps(), frame.stack()));
    }

    private static List<Statement> blocks(Object raw, String path, int depth, int[] count, Trigger trigger, boolean underOnce) {
        if (!(raw instanceof List<?> list)) throw invalid(path, "expected a list of blocks");
        if (depth > 16 || list.size() > 128) throw invalid(path, "script is too large");
        return IntStream.range(0, list.size()).mapToObj(i -> {
            String at = path + "[" + i + "]";
            if (++count[0] > 128) throw invalid(at, "script has more than 128 blocks");
            Map<?, ?> block = map(list.get(i), at);
            Statement statement = compileBlock(block, at, depth, count, trigger, underOnce);
            return (Statement) (ctx, frame) -> {
                try {
                    if (--frame.steps()[0] < 0) throw new IllegalStateException("Script exceeded its per-event step limit.");
                    statement.run(ctx, frame);
                } catch (ScriptFailure failure) {
                    throw failure;
                } catch (RuntimeException failure) {
                    throw new ScriptFailure(at, failure);
                }
            };
        }).toList();
    }

    private static List<Object> list(Map<?,?> source, Context ctx, Frame frame) {
        return switch ((String) source.get("kind")) {
            case RuleListValues.EFFECTS -> new java.util.ArrayList<>(RulePlayerData.activeEffects(
                selectedPlayer("player".equals(source.get("player")) ? "current" : "owner",ctx,frame))
                .stream().map(RuleListValues.TextEntry::new).toList());
            case RuleListValues.SPLIT -> new java.util.ArrayList<>(RuleListValues.split(
                textValue(source.get("text"),ctx,frame),textValue(source.get("separator"),ctx,frame)).stream()
                .map(RuleListValues.TextEntry::new).toList());
            case "online-players" -> new java.util.ArrayList<>(ctx.onlinePlayers());
            case "world-list" -> new java.util.ArrayList<>(ctx.loadedWorlds());
            case "mobs-in-range" -> new java.util.ArrayList<>(RuleMobActions.nearby(ctx.player(),
                location((Map<?,?>)source.get("position"),ctx,frame),RuleListValues.resolveMobRadius(source.get("radius"),
                    value -> numberValue(value,ctx,frame),value -> textValue(value,ctx,frame))));
            case "players-in-range" -> {
                int range = RuleListValues.boundedPlayerRadius(numberValue(source.get("radius"),ctx,frame));
                yield range == 0 ? new java.util.ArrayList<>() : new java.util.ArrayList<>(ctx.nearbyPlayers(
                    location((Map<?,?>)source.get("position"),ctx,frame),range,Boolean.TRUE.equals(source.get("exclude-owner"))));
            }
            case "players-in-world" -> {
                var selected = selectedPlayer("player".equals(source.get("player")) ? "current" : "owner",ctx,frame);
                var world = Boolean.TRUE.equals(source.get("world-entry")) ? frame.loopWorld()
                    : source.containsKey("world") ? namedWorld(source.get("world"),ctx,frame)
                    : selected == null ? playerWorld(ctx) : selected.getWorld();
                yield new java.util.ArrayList<>(RuleWorlds.players(world));
            }
            case "empty-list" -> new java.util.ArrayList<>();
            case RuleVariables.GET -> {
                var selected = frame.variables().get((String)source.get("name"));
                if (selected == null) yield List.of();
                if (selected.type() == RuleVariables.Type.PLAYER) yield List.of(selected.data());
                if (selected.type() != RuleVariables.Type.LIST) yield List.of();
                yield new java.util.ArrayList<>((List<?>)selected.data());
            }
            default -> new java.util.ArrayList<>(frame.lists().getOrDefault(source.get("name"),List.of()));
        };
    }

    private static RulePositions.Point location(Map<?,?> value,Context ctx,Frame frame) {
        return RulePositions.locate(value,source -> switch (source) {
            case "respawn-point" -> RulePositions.Point.of(ctx.respawnPoint());
            case "location" -> RulePositions.Point.of(ctx.eventLocation());
            case "object:block" -> ctx.impactBlock() == null ? null : RulePositions.Point.of(ctx.impactBlock().getLocation());
            case "object:tool" -> RulePositions.Point.of(ctx.eventLocation());
            case "player", "owner", "object:player", "object:owner" -> RulePositions.Point.of(ctx.playerLocation());
            case "object:spawned-mob", "object:entry-mob" -> {
                var target = entity(source.substring(7),ctx,frame);
                yield RuleMobActions.exists(target) ? RulePositions.Point.of(target.getLocation()) : null;
            }
            default -> {
                if (source.startsWith("object:variable:") || source.startsWith("object:spawn:")) {
                    var mob=entity(source.substring(7),ctx,frame);
                    yield RuleMobActions.exists(mob) ? RulePositions.Point.of(mob.getLocation()) : null;
                }
                yield source.startsWith("variable:") ? frame.variables().location(source.substring(9)) : null;
            }
        },(selected,steps) -> RulePositions.inFront(ctx.playerLocation(),steps),raw -> numberValue(raw,ctx,frame));
    }

    @SuppressWarnings("unchecked")
    private static RuleVariables.Value variableValue(Map<String,Object> value,Context ctx,Frame frame) {
        Object input = value.get("value");
        return switch (String.valueOf(value.get("kind"))) {
            case RuleVariables.GET -> frame.variables().get((String)value.get("name"));
            case RuleVariables.TYPE -> RuleVariables.text(frame.variables().type((String)value.get("name")));
            case "mob-reference" -> RuleVariables.mob(entity((String)input,ctx,frame));
            case "text" -> RuleVariables.text(textValue(input,ctx,frame));
            case "number" -> RuleVariables.number(numberValue(input,ctx,frame));
            case "position" -> RuleVariables.location(location((Map<?,?>)input,ctx,frame));
            case "object" -> RuleVariables.player(ctx.playerName(),ctx.playerName());
            case "list-value" -> RuleVariables.list(List.copyOf(list((Map<String,Object>)input,ctx,frame)));
            case "condition" -> {
                var condition = (Map<?,?>)input;
                yield RuleVariables.bool(switch (String.valueOf(condition.get("op"))) {
                    case RuleExpressions.CAN_PLAYER_STAND -> RulePositions.canPlayerStand(location((Map<?,?>)condition.get("position"),ctx,frame));
                    case RuleExpressions.LOCATION_SOLID -> RuleExpressions.isSolid(RuleWorldActions.blockAt(
                        ctx.player(),location((Map<?,?>)condition.get("position"),ctx,frame)));
                    case "position-compare" -> RulePositions.compare(condition,valueMap -> location(valueMap,ctx,frame));
                    case "boolean" -> Boolean.TRUE.equals(condition.get("value"));
                    case RuleVariables.IS_UNSET -> frame.variables().isUnset((String)condition.get("name"));
                    case "variable-truth" -> frame.variables().truth((String)condition.get("name"));
                    case "random-chance" -> RuleExpressions.randomChance(numberValue(condition.get("percent"),ctx,frame));
                    case "number-compare" -> numberCompare(condition,ctx,frame);
                    case "text-equals" -> textCompare(condition,ctx,frame);
                    case RuleListValues.CONTAINS_TEXT, RuleListValues.ANY_IN, RuleListValues.ALL_IN -> listMembership(condition,ctx,frame);
                    case RuleExpressions.HAS_EFFECT -> hasEffect(condition,ctx,frame);
                    case "is-player-crouching" -> isCrouching(condition.get("player"),ctx,frame);
                    case "is-player-online" -> playerOnline(ctx,textValue(condition.get("name"),ctx,frame));
                    default -> ctx.respawnPoint() != null;
                });
            }
            default -> null;
        };
    }

    private static String textValue(Object input, Context ctx, Frame frame) {
        return RuleExpressions.basicTextValue(input,frame.variables(),number -> numberValue(number,ctx,frame),
            worldObjects(ctx,frame));
    }

    private static RuleExpressions.ObjectTextLookup worldObjects(Context ctx,Frame frame) {
        return RuleExpressions.withBlockAt((property,object) -> worldText(property,object,ctx,frame),
            value -> RuleWorldActions.blockAt(ctx.player(),location(value,ctx,frame)),
            source -> RuleListValues.randomText(list(source,ctx,frame).stream()
                .filter(RuleListValues.TextEntry.class::isInstance).map(RuleListValues.TextEntry.class::cast)
                .map(RuleListValues.TextEntry::text).toList()));
    }

    private static World namedWorld(Object source,Context ctx,Frame frame) {
        String name = RuleExpressions.worldValue(source,value -> textValue(value,ctx,frame));
        return name == null ? null : ctx.loadedWorld(name);
    }

    private static World playerWorld(Context ctx) {
        var location = ctx.playerLocation();
        return location == null ? null : location.getWorld();
    }

    private static String worldText(String property,String object,Context ctx,Frame frame) {
        if (RuleExpressions.PLAYER_NAME.equals(property)) {
            if ("player".equals(object) && frame.loopPlayer() != null) return frame.loopPlayer().getName();
            return ctx.playerName();
        }
        if ("name".equals(property) || "material-of".equals(property) || "material".equals(property)) {
            if ("block".equals(object)) return ctx.eventBlockMaterial() == null ? null : ctx.eventBlockMaterial().getKey().toString();
            if ("tool".equals(object)) return ctx.projectileItem() == null ? null : ctx.projectileItem().getType().getKey().toString();
        }
        // A current-player chip means the iterated player in a list loop; the event chip still means the holder.
        if (RulePlayerData.TEAM.equals(property) || property.startsWith(RulePlayerData.ROUND_TEAM)) {
            var player = selectedPlayer("player".equals(object) ? "current" : "owner",ctx,frame);
            if (RulePlayerData.TEAM.equals(property)) return RulePlayerData.team(player);
            return RulePlayerData.roundTeam(player,property.substring(RulePlayerData.ROUND_TEAM.length()));
        }
        if ("mob-tag".equals(property)) return RuleMobActions.tagOf(entity(object,ctx,frame));
        if ("custom-mob-id".equals(property)) return RuleMobSpawns.customIdOf(entity(object,ctx,frame));
        if (property.startsWith("named-world:")) return RuleWorlds.text(ctx.loadedWorld(object),property.substring(12));
        if (property.startsWith("entry-world:")) return RuleWorlds.text(frame.loopWorld(),property.substring(12));
        if (!"world".equals(property) && !"world-of-event-player".equals(property)) return null;
        if ("biome".equals(object)) {
            var at = ctx.playerLocation();
            return at == null || !at.isWorldLoaded() ? null : at.getBlock().getBiome().getKey().asString();
        }
        return RuleWorlds.text(playerWorld(ctx),object);
    }

    private static org.bukkit.entity.Player selectedPlayer(Object source,Context ctx,Frame frame) {
        return "current".equals(source) && frame.loopPlayer() != null ? frame.loopPlayer() : ctx.player();
    }

    private static double extraNumber(Map<?,?> source, Context ctx, Frame frame) {
        String reporter = String.valueOf(source.get("reporter"));
        if (RuleMobCounts.TYPE_LIST.equals(reporter))
            return RuleMobCounts.inList(list((Map<?,?>)source.get("list"),ctx,frame),textValue(source.get("mob-type"),ctx,frame));
        if (RuleMobCounts.RANGE.equals(reporter) || RuleMobCounts.TYPE_RANGE.equals(reporter)) {
            var point = location((Map<?,?>)source.get("position"),ctx,frame);
            double radius = numberValue(source.get("radius"),ctx,frame);
            return RuleMobCounts.RANGE.equals(reporter) ? RuleMobCounts.nearby(ctx.player(),point,radius,null)
                : RuleMobCounts.nearbyByType(ctx.player(),point,radius,textValue(source.get("mob-type"),ctx,frame));
        }
        if ("player-health".equals(reporter) || "player-max-health".equals(reporter)) {
            var player = selectedPlayer(source.get("player"),ctx,frame);
            if (player == null) return Double.NaN;
            if ("player-health".equals(reporter)) return player.getHealth() / 2.0;
            var max = player.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
            return max == null ? Double.NaN : max.getValue() / 2.0;
        }
        if (dev.stemcraft.service.rules.RulePlayerLevels.REPORTERS.contains(reporter))
            return dev.stemcraft.service.rules.RulePlayerLevels.read(reporter,selectedPlayer(source.get("player"),ctx,frame));
        if ("entry-count".equals(source.get("reporter"))) {
            return switch (String.valueOf(source.get("object"))) {
                case "held-main", "held-main-owner" -> ctx.heldAmount(false);
                case "held-off", "held-off-owner" -> ctx.heldAmount(true);
                case "tool" -> ctx.projectileItem() == null ? Double.NaN : ctx.projectileItem().getAmount();
                default -> Double.NaN;
            };
        }
        World world = Boolean.TRUE.equals(source.get("world-entry")) ? frame.loopWorld()
            : source.containsKey("world") ? namedWorld(source.get("world"),ctx,frame) : playerWorld(ctx);
        return world == null ? Double.NaN : world.getTime();
    }

    private static double numberValue(Object number,Context ctx,Frame frame) {
        return RuleExpressions.basicNumberValue(number,frame.variables(),p -> location(p,ctx,frame),
            source -> extraNumber(source,ctx,frame),worldObjects(ctx,frame));
    }

    private static boolean numberCompare(Map<?,?> condition,Context ctx,Frame frame) {
        return RuleExpressions.testBasicNumberCompare(condition,frame.variables(),p -> location(p,ctx,frame),
            source -> extraNumber(source,ctx,frame),worldObjects(ctx,frame));
    }

    private static boolean textCompare(Map<?,?> comparison,Context ctx,Frame frame) {
        String left = textValue(comparison.get("left"),ctx,frame), right = textValue(comparison.get("right"),ctx,frame);
        return left != null && right != null && (left.equals(right) != "ne".equals(comparison.get("relation")));
    }

    private static boolean listMembership(Map<?,?> condition,Context ctx,Frame frame) {
        return RuleListValues.testMembership(condition,value -> textValue(value,ctx,frame),
            source -> list(source,ctx,frame),RuleListValues::comparisonKey);
    }

    private static boolean hasEffect(Map<?,?> condition,Context ctx,Frame frame) {
        var player = selectedPlayer("player".equals(condition.get("player")) ? "current" : "owner",ctx,frame);
        return RulePlayerData.hasEffect(player,textValue(condition.get("effect"),ctx,frame));
    }

    private static boolean isCrouching(Object reference,Context ctx,Frame frame) {
        return RulePlayerData.isCrouching(selectedPlayer("player".equals(reference) ? "current" : "owner",ctx,frame));
    }

    private static boolean playerOnline(Context ctx,String name) {
        if (name == null) return false;
        String who = name.strip();
        return who.matches("[a-zA-Z0-9_]{1,16}")
            && ctx.onlinePlayers().stream().anyMatch(who::equalsIgnoreCase);
    }

    private static Statement compileBlock(Map<?, ?> block, String at, int depth, int[] count, Trigger trigger,
                                          boolean underOnce) {
        if (block.containsKey(RuleWait.ACTION)) {
            if (trigger != Trigger.USE) throw invalid(at, "Wait can only run when the item is used.");
            keys(block, at, Set.of(RuleWait.ACTION));
            var args = map(block.get(RuleWait.ACTION), at);
            keys(args, at, Set.of("amount", "unit"));
            Object amount = RuleExpressions.basicNumber(args.get("amount"));
            String unit = RuleWait.unit(args.get("unit"));
            if (amount instanceof Number literal) RuleWait.delay(literal.doubleValue(), unit);
            return (ctx, frame) -> frame.stack().pause(RuleWait.delay(numberValue(amount, ctx, frame), unit));
        }
        if (block.containsKey("once")) {
            keys(block, at, Set.of("once"));
            var body = blocks(block.get("once"), at + ".once", depth + 1, count, trigger, true);
            return (ctx, frame) -> {
                if (frame.guards().once(at)) run(body, ctx, frame);
            };
        }
        if (block.containsKey("throttle")) {
            keys(block, at, Set.of("throttle"));
            String throttlePath = at + ".throttle";
            Map<?, ?> args = map(block.get("throttle"), throttlePath);
            keys(args, throttlePath, Set.of("ticks", "do"));
            int ticks = rangedInt(args.get("ticks"), throttlePath + ".ticks", 5, 1200);
            var body = blocks(args.get("do"), throttlePath + ".do", depth + 1, count, trigger, underOnce);
            return (ctx, frame) -> {
                if (frame.guards().throttle(at, frame.tick(), ticks)) run(body, ctx, frame);
            };
        }
        if (block.containsKey(RuleVariables.UNSET)) {
            keys(block,at,Set.of(RuleVariables.UNSET));
            String name = RuleVariables.name(block.get(RuleVariables.UNSET));
            return (ctx,frame) -> frame.variables().unset(name);
        }
        if (block.containsKey(RuleVariables.SET)) {
            keys(block,at,Set.of(RuleVariables.SET));
            var args = map(block.get(RuleVariables.SET),at);
            keys(args,at,Set.of("name","value"));
            String name = RuleVariables.name(args.get("name"));
            var value = RuleVariables.basicOperand(args.get("value"));
            return (ctx,frame) -> frame.variables().set(name,variableValue(value,ctx,frame));
        }
        if (block.containsKey(RuleLoopCount.ACTION)) {
            keys(block,at,Set.of(RuleLoopCount.ACTION));
            var args = map(block.get(RuleLoopCount.ACTION),at);
            keys(args,at,Set.of("times","do"));
            Object times = RuleLoopCount.source(args.get("times"),true);
            var body = blocks(args.get("do"),at + ".do",depth+1,count,trigger,underOnce);
            return (ctx,frame) -> {
                int iterations = RuleLoopCount.iterations(numberValue(times,ctx,frame));
                repeat(body, ctx, frame, iterations);
            };
        }
        if (block.containsKey("if")) {
            keys(block, at, Set.of("if", "then", "else"));
            Map<?, ?> condition = map(block.get("if"), at + ".if");
            java.util.function.BiPredicate<Context,Frame> test;
            if (condition.containsKey("mob-exists")) {
                keys(condition,at + ".if",Set.of("mob-exists"));
                String subject = RuleMobActions.reference(condition.get("mob-exists"));
                test = (ctx,frame) -> RuleMobActions.exists(entity(subject,ctx,frame));
            } else if (condition.containsKey(RuleExpressions.CAN_PLAYER_STAND)) {
                keys(condition,at + ".if",Set.of(RuleExpressions.CAN_PLAYER_STAND));
                var point = RulePositions.normalizeItemLocation(condition.get(RuleExpressions.CAN_PLAYER_STAND));
                test = (ctx,frame) -> RulePositions.canPlayerStand(location(point,ctx,frame));
            } else if (condition.containsKey(RuleExpressions.LOCATION_SOLID)) {
                keys(condition,at + ".if",Set.of(RuleExpressions.LOCATION_SOLID));
                var point = RulePositions.normalizeItemLocation(condition.get(RuleExpressions.LOCATION_SOLID));
                test = (ctx,frame) -> RuleExpressions.isSolid(RuleWorldActions.blockAt(ctx.player(),location(point,ctx,frame)));
            } else if (condition.containsKey("drop-location-clear")) {
                keys(condition,at + ".if",Set.of("drop-location-clear"));
                var point = RulePositions.normalizeItemLocation(condition.get("drop-location-clear"));
                test = (ctx,frame) -> RuleWorldActions.isClearForDrop(ctx.player(),location(point,ctx,frame));
            } else if (condition.get("position-compare") instanceof Map<?,?> rawLocations) {
                keys(condition,at + ".if",Set.of("position-compare"));
                var locations = RulePositions.normalizeItemComparison(rawLocations);
                test = (ctx,frame) -> RulePositions.compare(locations,value -> location(value,ctx,frame));
            } else if (condition.containsKey(RuleVariables.IS_UNSET)) {
                keys(condition,at + ".if",Set.of(RuleVariables.IS_UNSET));
                String name = RuleVariables.name(condition.get(RuleVariables.IS_UNSET));
                test = (ctx,frame) -> frame.variables().isUnset(name);
            } else if (condition.containsKey("variable")) {
                keys(condition,at + ".if",Set.of("variable"));
                String name = RuleVariables.name(condition.get("variable"));
                test = (ctx,frame) -> frame.variables().truth(name);
            } else if (condition.containsKey("list-membership")) {
                keys(condition,at + ".if",Set.of("list-membership"));
                var expression = RuleListValues.membership(map(condition.get("list-membership"),at + ".if.list-membership"),true);
                test = (ctx,frame) -> listMembership(expression,ctx,frame);
            } else if (condition.containsKey(RuleExpressions.HAS_EFFECT)) {
                keys(condition,at + ".if",Set.of(RuleExpressions.HAS_EFFECT));
                var expression = RuleExpressions.itemHasEffect(map(condition.get(RuleExpressions.HAS_EFFECT),at + ".if.has-effect"));
                test = (ctx,frame) -> hasEffect(expression,ctx,frame);
            } else if (condition.containsKey("is-player-crouching")) {
                keys(condition,at + ".if",Set.of("is-player-crouching"));
                String player = RuleExpressions.itemCrouchPlayer(condition.get("is-player-crouching"));
                test = (ctx,frame) -> isCrouching(player,ctx,frame);
            } else if (condition.containsKey("is-player-online")) {
                keys(condition,at + ".if",Set.of("is-player-online"));
                Object name = RuleExpressions.basicOnlineNameOperand(condition.get("is-player-online"));
                test = (ctx,frame) -> playerOnline(ctx,textValue(name,ctx,frame));
            } else if (condition.containsKey("text-equals")) {
                keys(condition,at + ".if",Set.of("text-equals"));
                var comparison = RuleExpressions.basicTextCompare(condition.get("text-equals"));
                test = (ctx,frame) -> textCompare(comparison,ctx,frame);
            } else if (condition.containsKey("random-chance")) {
                keys(condition,at + ".if",Set.of("random-chance"));
                var percent = RuleExpressions.basicNumber(condition.get("random-chance"));
                test = (ctx,frame) -> RuleExpressions.randomChance(numberValue(percent,ctx,frame));
            } else if (condition.containsKey("number-compare")) {
                keys(condition,at + ".if",Set.of("number-compare"));
                var comparison=RuleExpressions.basicNumberCompare(condition.get("number-compare"));
                test = (ctx,frame) -> numberCompare(comparison,ctx,frame);
            } else if (condition.get("boolean") instanceof Boolean flag) {
                keys(condition,at + ".if",Set.of("boolean"));
                test = (ctx,frame) -> flag;
            } else {
                keys(condition, at + ".if", Set.of("has-respawn-point"));
                checkedPlayerMap(condition.get("has-respawn-point"), at + ".if.has-respawn-point");
                test = (ctx,frame) -> ctx.respawnPoint() != null;
            }
            var yes = blocks(block.get("then"), at + ".then", depth + 1, count, trigger, underOnce);
            var no = block.containsKey("else") ? blocks(block.get("else"), at + ".else", depth + 1, count, trigger, underOnce)
                : List.<Statement>of();
            return (ctx, frame) -> run(test.test(ctx,frame) ? yes : no, ctx, frame);
        }
        if (block.containsKey("clear-drops")) {
            if (trigger != Trigger.BLOCK_DROPS) throw invalid(at,"use this block under the custom tool's block-drop event");
            keys(block,at,Set.of("clear-drops"));
            keys(map(block.get("clear-drops"),at),at,Set.of());
            return (ctx,frame) -> ctx.clearDrops();
        }
        if (block.containsKey("change-drop-material")) {
            if (trigger != Trigger.BLOCK_DROPS) throw invalid(at,"use this block under the custom tool's block-drop event");
            keys(block,at,Set.of("change-drop-material"));
            var args=map(block.get("change-drop-material"),at);
            keys(args,at,Set.of("material","new-material"));
            var from=dropMaterial(args.get("material"),at+".material");
            var to=dropMaterial(args.get("new-material"),at+".new-material");
            return (ctx,frame) -> ctx.changeDropMaterial(from,to);
        }
        for (String action : List.of("replace-drops","add-to-drops")) if (block.containsKey(action)) {
            if (trigger != Trigger.BLOCK_DROPS) throw invalid(at,"use this block under the custom tool's block-drop event");
            keys(block,at,Set.of(action));
            var args=map(block.get(action),at);
            keys(args,at,Set.of("material","amount"));
            var material=dropMaterial(args.get("material"),at+".material");
            var amount=RuleExpressions.basicNumber(args.get("amount"));
            return (ctx,frame) -> {
                double quantity=numberValue(amount,ctx,frame);
                if (!Double.isFinite(quantity) || quantity != Math.rint(quantity) || quantity < 1 || quantity > 64)
                    throw invalid(at+".amount","choose a whole drop amount from 1 to 64");
                ctx.writeDrop(material,(int)quantity,"replace-drops".equals(action));
            };
        }
        if (block.containsKey("move-dropped-item")) {
            if (trigger != Trigger.DROPPED_SETTLED) throw invalid(at,"use this block when the custom dropped item lands");
            keys(block,at,Set.of("move-dropped-item"));
            var args=map(block.get("move-dropped-item"),at);
            keys(args,at,Set.of("position"));
            var source=RulePositions.normalizeItemLocation(args.get("position"));
            return (ctx,frame) -> {
                var point=location(source,ctx,frame);
                if (point != null) ctx.moveDropped(point);
            };
        }
        if (block.containsKey("pull-player")) {
            keys(block,at,Set.of("pull-player"));
            var args = map(block.get("pull-player"),at);
            keys(args,at,Set.of("position","speed"));
            var point = RulePositions.normalizeItemLocation(args.get("position"));
            var speed = RuleExpressions.basicNumber(args.get("speed"));
            return (ctx,frame) -> {
                double value = numberValue(speed,ctx,frame);
                var target = location(point,ctx,frame);
                if (target != null && Double.isFinite(value) && value > 0) ctx.pull(target,value);
            };
        }
        if (block.containsKey("teleport")) {
            if (trigger != Trigger.USE) throw invalid(at, "teleport is only supported after using the item");
            keys(block, at, Set.of("teleport"));
            Map<?, ?> args = map(block.get("teleport"), at + ".teleport");
            keys(args, at + ".teleport", Set.of("player", "to"));
            player(args.get("player"), at + ".teleport.player");
            Map<?, ?> to = map(args.get("to"), at + ".teleport.to");
            keys(to, at + ".teleport.to", Set.of("respawn-point"));
            checkedPlayerMap(to.get("respawn-point"), at + ".teleport.to.respawn-point");
            return (ctx, frame) -> {
                Location target = ctx.respawnPoint();
                if (target == null || !ctx.teleport(target)) {
                    throw new ScriptFailure(at, null);
                }
            };
        }
        if (block.containsKey("tell")) {
            if (trigger.repeats() && !underOnce) {
                throw invalid(at, "tell is not supported by a repeating held/carried event outside a once block");
            }
            keys(block, at, Set.of("tell"));
            Map<?, ?> args = map(block.get("tell"), at + ".tell");
            keys(args, at + ".tell", Set.of("player", "recipients", "type", "message"));
            var recipients = args.containsKey("recipients") ? RuleListValues.messageRecipients(args.get("recipients"),true) : null;
            if (recipients == null || args.containsKey("player")) player(args.get("player"), at + ".tell.player");
            if (recipients != null && args.containsKey("player")) throw invalid(at, "choose a player or a list, not both");
            Object rawType = args.containsKey("type") ? args.get("type") : "info";
            MessageType type;
            try {
                type = MessageType.valueOf(string(rawType, at + ".tell.type").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException exception) {
                throw invalid(at + ".tell.type", "expected info, success, warning or error; got " + rawType);
            }
            Object message = args.get("message");
            String literal = message instanceof String ? string(message, at + ".tell.message") : null;
            var operand = literal == null ? RuleVariables.basicOperand(message) : null;
            return (ctx, frame) -> {
                String text = literal == null ? RuleVariables.display(variableValue(operand,ctx,frame)) : literal;
                if (text == null) text = "(no value)";
                if (recipients == null) ctx.tell(type,text);
                else if ("named-player".equals(recipients.get("kind"))) {
                    String name = textValue(recipients.get("name"),ctx,frame);
                    if (name != null && !name.isBlank()) ctx.tellPlayers(type,text,Set.of(name.strip()));
                } else ctx.tellPlayers(type,text,list(recipients,ctx,frame).stream()
                    .map(value -> value instanceof org.bukkit.entity.Player player ? player.getName()
                        : value instanceof String name ? name : null).filter(java.util.Objects::nonNull)
                    .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new)));
            };
        }
        if (block.containsKey("set-player-list")) {
            keys(block,at,Set.of("set-player-list"));
            var args = map(block.get("set-player-list"),at);
            keys(args,at,Set.of("name","list"));
            String name = RuleListValues.name(args.get("name"));
            var source = RuleListValues.basicSource(args.get("list"));
            return (ctx,frame) -> frame.lists().put(name,list(source,ctx,frame));
        }
        if (block.containsKey("clear-list")) {
            keys(block,at,Set.of("clear-list"));
            var source = RuleListValues.clearSource(block.get("clear-list"));
            String kind = String.valueOf(source.get("kind"));
            if ("event-list".equals(kind)) throw invalid(at,"this event has no Drops list");
            String name = String.valueOf(source.get("name"));
            return (ctx,frame) -> {
                if ("list".equals(kind)) frame.lists().put(name,new java.util.ArrayList<>());
                else {
                    var value = frame.variables().get(name);
                    if (value != null && value.type() == RuleVariables.Type.LIST)
                        frame.variables().set(name,RuleVariables.list(List.of()));
                }
            };
        }
        if (block.containsKey("for-each-world")) {
            keys(block,at,Set.of("for-each-world"));
            var args = map(block.get("for-each-world"),at);
            keys(args,at,Set.of("list","do"));
            var source = RuleListValues.basicSource(args.get("list"));
            var body = blocks(args.get("do"),at + ".do",depth+1,count,trigger,underOnce);
            return (ctx, frame) -> forEach(body, ctx, frame, new java.util.ArrayList<>(list(source, ctx, frame)).iterator());
        }
        for (String action : RuleMobActions.ACTIONS) if (block.containsKey(action)) {
            keys(block,at,Set.of(action));
            var args = RuleMobActions.validate(action,map(block.get(action),at),true);
            return (ctx,frame) -> RuleMobActions.run(action,args,key -> entity(key,ctx,frame),
                args.get("position") instanceof Map<?,?> pos ? location(pos,ctx,frame) : null,
                key -> ctx.player() == null ? null : key.startsWith("held-off") ? ctx.player().getInventory().getItemInOffHand() : ctx.player().getInventory().getItemInMainHand(),
                ctx.player(),raw -> textValue(raw,ctx,frame),raw -> numberValue(raw,ctx,frame));
        }
        for (String action : RuleWorldActions.ACTIONS) if (block.containsKey(action)) {
            keys(block,at,Set.of(action));
            var args = RuleWorldActions.validate(action,map(block.get(action),at),true);
            if (dev.stemcraft.service.rules.RulePlayerMovement.ACTION.equals(action)) {
                var atPoint = (Map<?,?>)args.get("position");
                String playerRef = "player".equals(args.get("player")) ? "current" : "owner";
                return (ctx,frame) -> dev.stemcraft.service.rules.RulePlayerMovement.start(ctx.player(),
                    selectedPlayer(playerRef,ctx,frame),location(atPoint,ctx,frame));
            }
            return (ctx,frame) -> RuleWorldActions.run(action,args,ctx.player(),
                args.get("position") instanceof Map<?,?> pos ? location(pos,ctx,frame) : null,
                ctx.player() == null ? null : ctx.player().getWorld().getUID(),
                raw -> numberValue(raw,ctx,frame),raw -> textValue(raw,ctx,frame));
        }
        for (String action : RuleSignals.ACTIONS) if (block.containsKey(action)) {
            keys(block,at,Set.of(action));
            var args = RuleSignals.validate(action,map(block.get(action),at),true);
            return (ctx,frame) -> RuleSignals.run(action,args,ctx.player(),
                location((Map<?,?>)args.get("position"),ctx,frame),raw -> textValue(raw,ctx,frame));
        }
        if (block.containsKey(RuleMobSpawns.CUSTOM)) {
            keys(block,at,Set.of(RuleMobSpawns.CUSTOM));
            var args = RuleMobSpawns.validateCustom(map(block.get(RuleMobSpawns.CUSTOM),at),true);
            return (ctx,frame) -> {
                var point = location((Map<?,?>)args.get("position"),ctx,frame);
                String mob = RuleMobSpawns.resolvedCustomId(textValue(args.get("custom-id"),ctx,frame));
                var spawned = point == null || mob == null ? null : ctx.spawnMobResult(mob,point);
                frame.spawned().put("",spawned);
                if (args.get("result") instanceof String id) frame.spawned().put(id,spawned);
            };
        }
        if (block.containsKey("spawn-mob")) {
            keys(block,at,Set.of("spawn-mob"));
            var args = map(block.get("spawn-mob"),at);
            keys(args,at,Set.of("mob","position","result"));
            String result = args.containsKey("result") ? RuleMobActions.spawnId(args.get("result")) : "";
            Object mobSource = RuleMobSpawns.vanillaSource(args.get("mob"),true);
            var atPosition = RulePositions.normalizeItemLocation(args.get("position"));
            return (ctx,frame) -> {
                var point = location(atPosition,ctx,frame);
                String mob = RuleMobSpawns.vanillaId(textValue(mobSource,ctx,frame));
                var spawned = point == null || mob == null ? null : ctx.spawnMobResult(mob,point);
                frame.spawned().put("",spawned);
                frame.spawned().put(result,spawned);
            };
        }
        for (String action : List.of("add-player-to-list","remove-player-from-list")) {
            if (!block.containsKey(action)) continue;
            keys(block,at,Set.of(action));
            var args = map(block.get(action),at);
            keys(args,at,Set.of("name","player-name"));
            String name = RuleListValues.name(args.get("name"));
            String input = string(args.get("player-name"),at + ".player-name");
            if (!input.matches("[a-zA-Z0-9_]{1,16}")) throw invalid(at,"enter a Minecraft player name or current");
            boolean add = "add-player-to-list".equals(action);
            return (ctx,frame) -> {
                String player = "current".equalsIgnoreCase(input) ? ctx.playerName() : input;
                if (player == null) return;
                var values = frame.lists().computeIfAbsent(name,ignored -> new java.util.ArrayList<>());
                if (add && values.stream().noneMatch(value -> value instanceof String nameValue && player.equalsIgnoreCase(nameValue)))
                    ctx.onlinePlayers().stream().filter(player::equalsIgnoreCase).findFirst().ifPresent(values::add);
                else if (!add) values.removeIf(value -> value instanceof String nameValue && player.equalsIgnoreCase(nameValue));
            };
        }
        if (block.containsKey("heal")) {
            keys(block,at,Set.of("heal"));
            var args = map(block.get("heal"),at);
            keys(args,at,Set.of("player","hearts"));
            String source = string(args.get("player"),at);
            if (!Set.of("owner","current").contains(source)) throw invalid(at,"choose the item event player or current player");
            var hearts = RuleExpressions.basicNumber(args.get("hearts"));
            return (ctx,frame) -> {
                var player = selectedPlayer(source,ctx,frame);
                if (player == null || !player.isOnline() || player.isDead() ||
                    player.getGameMode() == org.bukkit.GameMode.SPECTATOR) return;
                double value = numberValue(hearts,ctx,frame);
                var max = player.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
                if (Double.isFinite(value) && value > 0 && max != null && player.getHealth() < max.getValue())
                    player.setHealth(Math.min(max.getValue(),player.getHealth() + Math.min(10,value) * 2));
            };
        }
        for (String setter : dev.stemcraft.service.rules.RulePlayerLevels.SETTERS) if (block.containsKey(setter)) {
            keys(block,at,Set.of(setter));
            var args = map(block.get(setter),at+"."+setter);
            keys(args,at,Set.of("player","amount"));
            Object source = args.get("player");
            if (!"current".equals(source) && !"owner".equals(source)) player(source,at);
            var amount = RuleExpressions.basicNumber(args.get("amount"));
            if (RulePlayerFire.ACTION.equals(setter))
                return (ctx,frame) -> RulePlayerFire.ignite(ctx.player(),selectedPlayer(source,ctx,frame),numberValue(amount,ctx,frame));
            return (ctx,frame) -> dev.stemcraft.service.rules.RulePlayerLevels.write(setter,selectedPlayer(source,ctx,frame),numberValue(amount,ctx,frame));
        }
        if (block.containsKey("effect")) {
            keys(block, at, Set.of("effect"));
            Map<?, ?> args = map(block.get("effect"), at + ".effect");
            keys(args, at + ".effect", Set.of("player", "id", "duration-ticks", "amplifier"));
            player(args.get("player"), at + ".effect.player");
            Object effectName = RuleEffectNames.source(args.get("id"),true);
            PotionEffectType literal = null;
            if (effectName instanceof String name) {
                literal = Registry.MOB_EFFECT.get(RuleEffectNames.itemKey(name));
                if (literal == null) throw invalid(at + ".effect.id", "unknown potion effect");
                if (trigger != Trigger.USE && literal.isInstant())
                    throw invalid(at + ".effect.id", "instant effects are only supported after using the item");
            }
            int maximum = trigger == Trigger.USE ? 1200 : 60;
            Object duration = RuleEffectNames.numberSource(args.get("duration-ticks"),true,1,maximum);
            Object amplifier = RuleEffectNames.numberSource(args.get("amplifier"),true,0,4);
            PotionEffectType namedEffect = literal;
            return (ctx, frame) -> {
                double ticks = numberValue(duration,ctx,frame);
                double strength = numberValue(amplifier,ctx,frame);
                if (!RuleEffectNames.validNumber(ticks,1,maximum) || !RuleEffectNames.validNumber(strength,0,4)) return;
                var effect = namedEffect;
                if (effect == null) {
                    var key = RuleEffectNames.itemKey(textValue(effectName,ctx,frame));
                    effect = key == null ? null : Registry.MOB_EFFECT.get(key);
                }
                if (effect != null && (trigger == Trigger.USE || !effect.isInstant()))
                    ctx.effect(effect,(int)ticks,(int)strength);
            };
        }
        if (block.containsKey(RuleRoundScore.ACTION)) {
            RuleRoundScore.requireEvent(trigger.id);
            keys(block,at,Set.of(RuleRoundScore.ACTION));
            var raw = map(block.get(RuleRoundScore.ACTION),at + "." + RuleRoundScore.ACTION);
            keys(raw,at + "." + RuleRoundScore.ACTION,Set.of("round","amount"));
            var args = RuleRoundScore.arguments(raw);
            return (ctx,frame) -> RuleRoundScore.award(ctx.player(),(String)args.get("round"),
                numberValue(args.get("amount"),ctx,frame));
        }
        if (block.containsKey("extension")) {
            keys(block,at,Set.of("extension"));
            var extension = map(block.get("extension"), at + ".extension");
            keys(extension,at + ".extension",Set.of("id","args"));
            String id = string(extension.get("id"),at + ".extension.id");
            if (!id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"))
                throw invalid(at + ".extension.id", "expected a namespaced block ID");
            var args = new java.util.LinkedHashMap<String,Object>();
            for (var entry : map(extension.get("args"),at + ".extension.args").entrySet()) {
                if (!(entry.getKey() instanceof String key) || !(entry.getValue() instanceof String value) || value.length() > 4096)
                    throw invalid(at + ".extension.args","expected literal text inputs");
                args.put(key,value);
            }
            Map<String,Object> inputs = Map.copyOf(args);
            return (ctx,frame) -> ctx.extension(id,inputs);
        }
        throw invalid(at, "unknown item block");
    }

    private static int rangedInt(Object value, String path, int min, int max) {
        if (!(value instanceof Number number) || number.doubleValue() != number.intValue()
                || number.intValue() < min || number.intValue() > max) {
            throw invalid(path, "expected a whole number from " + min + " to " + max);
        }
        return number.intValue();
    }

    private static void checkedPlayerMap(Object value, String path) {
        Map<?, ?> args = map(value, path);
        keys(args, path, Set.of("player"));
        player(args.get("player"), path + ".player");
    }

    private static org.bukkit.Material dropMaterial(Object value,String path) {
        var material=org.bukkit.Material.matchMaterial(string(value,path));
        if (material == null || !material.isItem() || material.isAir()) throw invalid(path,"choose a Minecraft item");
        return material;
    }

    private static void player(Object value, String path) {
        if (!"event.player".equals(value)) throw invalid(path, "expected the item event player chip (event.player)");
    }

    private static String string(Object value, String path) {
        if (!(value instanceof String text) || text.isBlank() || text.length() > 512) {
            throw invalid(path, "expected non-empty text up to 512 characters");
        }
        return text;
    }

    private static Map<?, ?> map(Object value, String path) {
        if (!(value instanceof Map<?, ?> map)) throw invalid(path, "expected named block inputs");
        return map;
    }

    private static void keys(Map<?, ?> object, String path, Set<String> known) {
        for (Object key : object.keySet()) {
            if (!(key instanceof String name) || !known.contains(name)) {
                throw invalid(path, "unknown field " + key);
            }
        }
    }

    private static IllegalArgumentException invalid(String path, String reason) {
        return new IllegalArgumentException(path + ": " + reason);
    }

    static final class ScriptFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;
        ScriptFailure(String block, Throwable cause) { super(block, cause); }
    }
}

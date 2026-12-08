package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.rules.RuleBlock;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.function.IntConsumer;

/** Interpreter over validated data blocks. The host owns Minecraft operations and scheduling. */
final class ConsumableScriptInterpreter<P> {
    record Entry<P>(P player, String material, java.util.function.IntSupplier count, IntConsumer scale) {
        static <P> Entry<P> player(P player) { return new Entry<>(player,"",null,null); }
        static <P> Entry<P> block(String material) { return new Entry<>(null,material,null,null); }
        double quantity() { return count == null ? Double.NaN : count.getAsInt(); }
    }

    record Damage(String kind, String name, double hearts, Runnable cancel, java.util.function.DoubleConsumer toDamager, String cause) {
        Damage(String kind, String name, double hearts, Runnable cancel, java.util.function.DoubleConsumer toDamager) {
            this(kind,name,hearts,cancel,toDamager,null);
        }
        Damage(String kind, double hearts, Runnable cancel, java.util.function.DoubleConsumer toDamager) {
            this(kind,null,hearts,cancel,toDamager);
        }
    }
    record EventValues<P>(Map<String,List<Entry<P>>> lists, RulePositions.Point from, RulePositions.Point to, Damage damage) { }

    interface Host<P> {
        default int itemCount(P player,String material) { return 0; }
        default String heldItem(P player,String hand) { return null; }
        default String worldText(P player,String property) { return null; }
        default double worldTime(P player) { return Double.NaN; }
        default void bindEnd(P owner,int seconds,List<RuleBlock> children) { }
        default String playerName(P player) { return null; }
        default RulePositions.Point position(P player) { return null; }
        default void spawnMob(P owner,String mob,RulePositions.Point point) { }
        default void giveEffect(P target,String effect,int level,int seconds) { }
        default void plant(P owner,String flower,RulePositions.Point point) { }
        default void bindEvent(P owner, String event, int seconds, List<RuleBlock> children) { }
        default void bindDropEvent(P owner, int seconds, String block, String tool, List<RuleBlock> children) {
            bindEvent(owner,"on-item-drops",seconds,children);
        }
        void timer(P owner, int seconds, int every, List<RuleBlock> children);
        void mining(P owner, int seconds, List<RuleBlock> children);
        default void mining(P owner, int seconds, String tool, List<RuleBlock> children) {
            mining(owner, seconds, children);
        }
        default void mining(P owner, int seconds, String block, String tool, List<RuleBlock> children) {
            mining(owner, seconds, tool, children);
        }
        Iterable<P> nearby(P owner, int radius);
        default Iterable<P> playersNear(P owner, P target, Map<?,?> query) {
            return nearby(owner, ((Number)query.get("radius")).intValue());
        }
        boolean hurt(P player);
        default double health(P player) { return Double.NaN; }
        default double maxHealth(P player) { return Double.NaN; }
        void heal(P player, int hearts);
        default void healExact(P player, double hearts) { heal(player, (int) hearts); }
        void message(P player, String message);
    }

    private final Host<P> host;
    ConsumableScriptInterpreter(Host<P> host) { this.host = host; }

    void run(List<RuleBlock> blocks, P owner, P target, boolean ore, IntConsumer multiplier) {
        run(blocks, owner, target, ore ? "iron_ore" : "", multiplier);
    }

    void run(List<RuleBlock> blocks, P owner, P target, String brokenBlock, IntConsumer multiplier) {
        run(blocks,owner,target,brokenBlock,"",multiplier);
    }

    void run(List<RuleBlock> blocks, P owner, P target, String brokenBlock, String heldTool, IntConsumer multiplier) {
        execute(blocks,owner,target,brokenBlock,heldTool,multiplier,new HashMap<>(),new EventValues<>(Map.of(),null,null,null),null,new int[]{1024});
    }

    void runEvent(List<RuleBlock> blocks, P owner, Map<String,List<Entry<P>>> values) {
        runEvent(blocks,owner,values,"","",ignored -> {});
    }

    void runEvent(List<RuleBlock> blocks, P owner, Map<String,List<Entry<P>>> values, String block, String tool, IntConsumer bulk) {
        execute(blocks,owner,owner,block,tool,bulk,new HashMap<>(),new EventValues<>(values,null,null,null),null,new int[]{1024});
    }

    void runEvent(List<RuleBlock> blocks, P owner, EventValues<P> event) {
        runEvent(blocks,owner,owner,event);
    }

    void runEvent(List<RuleBlock> blocks, P owner, P target, EventValues<P> event) {
        execute(blocks,owner,target,"","",ignored -> {},new HashMap<>(),event,null,new int[]{1024});
    }

    private RulePositions.Point position(Map<?,?> value,P owner,P player,EventValues<P> event) {
        return RulePositions.locate(value,key -> switch (key) {
            case "from" -> event.from();
            case "to" -> event.to();
            case "owner" -> host.position(owner);
            default -> host.position(player);
        });
    }

    private Map<?,?> queryAt(Map<?,?> query,P owner,P target,EventValues<P> event) {
        Map<?,?> pos=(Map<?,?>)query.get("position");
        if (java.util.Set.of("owner","player","coordinates").contains(String.valueOf(pos.get("kind")))) return query;
        var point=position(pos,owner,target,event);
        if (point == null) return null;
        return Map.of("radius",query.get("radius"),"exclude-owner",query.get("exclude-owner"),"position",
            Map.of("kind","coordinates","x",point.x(),"y",point.y(),"z",point.z()));
    }

    private double number(Map<?,?> value,P owner,P target,EventValues<P> event,Entry<P> entry) {
        return switch (String.valueOf(value.get("reporter"))) {
            case "item-count" -> host.itemCount(target,String.valueOf(value.get("material")));
            case "world-time" -> host.worldTime(target);
            case "distance" -> {
                var left = position((Map<?,?>)value.get("left"),owner,target,event);
                var right = position((Map<?,?>)value.get("right"),owner,target,event);
                yield left == null || right == null ? Double.NaN
                    : Math.hypot(Math.hypot(left.x()-right.x(),left.y()-right.y()),left.z()-right.z());
            }
            case "player-health" -> host.health(target);
            case "player-max-health" -> host.maxHealth(target);
            case "entry-count" -> entry == null ? Double.NaN : entry.quantity();
            case "damage", "applied-damage" -> event.damage() == null ? Double.NaN : event.damage().hearts();
            case "coordinate" -> {
                var point=position((Map<?,?>)value.get("position"),owner,target,event);
                yield point == null ? Double.NaN : point.coordinate(String.valueOf(value.get("axis")));
            }
            default -> Double.NaN;
        };
    }

    private String objectText(String property,String object,P target,String brokenBlock,String heldTool,EventValues<P> values) {
        if ("held-item".equals(property)) return host.heldItem(target,object);
        if ("world".equals(property)) return host.worldText(target,object);
        if ("event".equals(property) && "cause".equals(object))
            return values.damage() == null ? null : values.damage().cause();
        boolean type = "type".equals(property);
        return switch (object) {
            case "block" -> brokenBlock == null || brokenBlock.isBlank() ? null
                : type ? "block" : brokenBlock.toLowerCase(java.util.Locale.ROOT);
            case "tool" -> heldTool == null || heldTool.isBlank() ? null
                : type ? "item" : heldTool.toLowerCase(java.util.Locale.ROOT);
            case "player" -> target == null ? null : type ? "player" : host.playerName(target);
            case "damager" -> values.damage() == null ? null : type ? values.damage().kind() : values.damage().name();
            default -> null;
        };
    }

    private List<Entry<P>> list(Map<?,?> query, P owner, P target, Map<String,List<Entry<P>>> lists, EventValues<P> event) {
        return RuleListValues.resolve(query,lists,event.lists(), source -> {
            var located=queryAt(source,owner,target,event);
            if (located == null) return List.of();
            return () -> java.util.stream.StreamSupport.stream(host.playersNear(owner,target,located).spliterator(),false)
                .map(Entry::player).iterator();
        });
    }

    private boolean condition(Map<?,?> value,P owner,P target,String block,String tool,EventValues<P> event,Entry<P> entry) {
        return ConsumableScriptBlocks.test(value,block,tool,entry == null ? "" : entry.material(),event.damage() == null ? "" : event.damage().kind(),
            reporter -> number(reporter,owner,target,event,entry),
            (property,object) -> objectText(property,object,target,block,tool,event),
            pos -> position(pos,owner,target,event));
    }

    private static String numberText(double value) {
        return Double.isFinite(value) ? java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString() : null;
    }

    private String message(Object raw,P owner,P target,String block,String tool,
                           Map<String,List<Entry<P>>> lists,EventValues<P> event,Entry<P> entry) {
        if (raw instanceof String text) return text;
        Map<?,?> value = (Map<?,?>) raw;
        Object input = value.get("value");
        String output = switch (String.valueOf(value.get("kind"))) {
            case "number" -> numberText(RuleExpressions.numberValue(input,r -> number(r,owner,target,event,entry)));
            case "position" -> {
                var point = position((Map<?,?>)input,owner,target,event);
                yield point == null ? null : "x: " + numberText(point.x()) + ", y: " + numberText(point.y()) + ", z: " + numberText(point.z());
            }
            case "condition" -> String.valueOf(condition((Map<?,?>)input,owner,target,block,tool,event,entry));
            case "text", "object" -> RuleExpressions.textValue(input,(property,object) -> objectText(property,object,target,block,tool,event));
            case "entry-material" -> entry == null ? null : entry.material().toLowerCase(java.util.Locale.ROOT);
            case "list-value" -> {
                var entries = list((Map<?,?>)input,owner,target,lists,event);
                var labels = entries.stream().limit(5).map(e -> e.player() != null
                    ? String.valueOf(host.playerName(e.player())) : e.material().toLowerCase(java.util.Locale.ROOT)).toList();
                yield "[" + String.join(", ", labels) + (entries.size() > 5 ? ", …" : "") + "]";
            }
            default -> String.valueOf(input);
        };
        return output == null || output.isBlank() ? "(no value)" : output.length() <= 160 ? output : output.substring(0,159) + "…";
    }

    private void execute(List<RuleBlock> blocks, P owner, P target, String brokenBlock, String heldTool,
                         IntConsumer multiplier, Map<String,List<Entry<P>>> lists, EventValues<P> values, Entry<P> entry,int[] fuel) {
        for (RuleBlock block : blocks) {
            if (fuel[0] <= 0) {
                if (fuel[0]-- == 0) host.message(owner,"ScriptBlocks stopped: too many steps in one event.");
                return;
            }
            fuel[0]--;
            switch (block.type()) {
                case ConsumableScriptBlocks.ACTIVE -> {
                    int duration = block.number("seconds");
                    for (RuleBlock hat : block.children()) {
                        switch (hat.type()) {
                            case "when-started" -> run(hat.children(), owner, target, brokenBlock, heldTool, multiplier);
                            case "when-ended" -> host.bindEnd(owner,duration,hat.children());
                            case "while-active" -> host.timer(owner, ConsumableScriptBlocks.cap(hat,duration), hat.number("every"), hat.children());
                            case "when-block-break" -> host.mining(owner, ConsumableScriptBlocks.cap(hat,duration), String.valueOf(hat.args().getOrDefault("block", "#any")),
                                String.valueOf(hat.args().getOrDefault("tool", "#any")), hat.children());
                            case "on-explosion", "on-walk", "on-damage" -> host.bindEvent(owner,hat.type(),duration,hat.children());
                            case "on-item-drops" -> host.bindDropEvent(owner,ConsumableScriptBlocks.cap(hat,duration),
                                String.valueOf(hat.args().getOrDefault("block","#any")),
                                String.valueOf(hat.args().getOrDefault("tool","#any")),hat.children());
                            default -> throw new IllegalStateException("Uncompiled event: " + hat.type());
                        }
                    }
                }
                case "repeat" -> host.timer(owner, block.number("seconds"), block.number("every"), block.children());
                case "on-mine" -> host.mining(owner, block.number("seconds"), block.children());
                case "set-player-list", "for-each-player" -> {
                    var entries = list((Map<?,?>)block.args().get("list"),owner,target,lists,values);
                    if ("set-player-list".equals(block.type())) lists.put(block.text("name"), entries);
                    else for (Entry<P> element : entries)
                        execute(block.children(),owner,element.player() == null ? target : element.player(),
                            brokenBlock,heldTool,multiplier,lists,values,element,fuel);
                }
                case "repeat-times" -> {
                    for (int i=0;i<block.number("times") && fuel[0]>=0;i++)
                        execute(block.children(),owner,target,brokenBlock,heldTool,multiplier,lists,values,entry,fuel);
                }
                case "spawn-mob" -> {
                    var point=position((Map<?,?>)block.args().get("position"),owner,target,values);
                    if (point != null) host.spawnMob(owner,block.text("mob"),point);
                }
                case "give-effect" -> host.giveEffect(target,block.text("effect"),block.number("level"),block.number("duration"));
                case "plant-flower" -> {
                    var point=position((Map<?,?>)block.args().get("position"),owner,target,values);
                    if (point != null) host.plant(owner,block.text("flower"),point);
                }
                case "cancel-hit" -> { if (values.damage() != null) values.damage().cancel().run(); }
                case "deal-damage" -> {
                    if (values.damage() != null) {
                        double amount=RuleExpressions.numberValue(block.args().get("hearts"),v -> number(v,owner,target,values,entry));
                        if (Double.isFinite(amount) && amount > 0) values.damage().toDamager().accept(amount);
                    }
                }
                case "scale-entry-count" -> {
                    if (entry != null && entry.scale() != null) entry.scale().accept(block.number("factor"));
                }
                case "for-each-nearby-player" -> {
                    for (P nearby : host.nearby(owner, block.number("radius")))
                        execute(block.children(), owner, nearby, brokenBlock, heldTool, multiplier, lists,values,entry,fuel);
                }
                case "if-player-hurt" -> {
                    if (host.hurt(target)) execute(block.children(), owner, target, brokenBlock, heldTool, multiplier, lists,values,entry,fuel);
                }
                case "heal" -> {
                    double hearts = RuleExpressions.numberValue(block.args().get("hearts"),v -> number(v,owner,target,values,entry));
                    if (Double.isFinite(hearts) && hearts > 0)
                        host.healExact("owner".equals(block.args().get("who")) ? owner : target,hearts);
                }
                case "say" -> host.message(target,message(block.args().get("message"),owner,target,brokenBlock,heldTool,lists,values,entry));
                case "if-ore" -> {
                    if (ConsumableScriptBlocks.matches("#ore", brokenBlock)) execute(block.children(), owner, target, brokenBlock, heldTool, multiplier, lists,values,entry,fuel);
                }
                case "if-expression" -> {
                    if (condition((Map<?,?>)block.args().get("test"),owner,target,brokenBlock,heldTool,values,entry))
                        execute(block.children(),owner,target,brokenBlock,heldTool,multiplier,lists,values,entry,fuel);
                }
                case "if-block-matches" -> {
                    List<?> tests = (List<?>) block.args().get("matches");
                    var query = tests.stream().map(String::valueOf);
                    boolean pass = "all".equals(block.text("mode"))
                        ? query.allMatch(test -> ConsumableScriptBlocks.matches(test, brokenBlock))
                        : query.anyMatch(test -> ConsumableScriptBlocks.matches(test, brokenBlock));
                    if (pass) execute(block.children(), owner, target, brokenBlock, heldTool, multiplier, lists,values,entry,fuel);
                }
                case "multiply-drops" -> multiplier.accept(block.number("factor"));
                default -> throw new IllegalStateException("Uncompiled block: " + block.type());
            }
        }
    }
}

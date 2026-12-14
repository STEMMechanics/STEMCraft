package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.rules.RuleBlock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashMap;
import java.util.function.IntConsumer;

/** Interpreter over validated data blocks. The host owns Minecraft operations and scheduling. */
final class ConsumableScriptInterpreter<P> {
    record Entry<P>(P player, String material, java.util.function.IntSupplier count, IntConsumer scale,
                    RulePositions.Point point, String world, IntConsumer setAmount, org.bukkit.entity.Entity mob, String text) {
        Entry(P player,String material,java.util.function.IntSupplier count,IntConsumer scale,RulePositions.Point point,String world,
              IntConsumer setAmount,org.bukkit.entity.Entity mob) {
            this(player,material,count,scale,point,world,setAmount,mob,null);
        }
        static <P> Entry<P> text(String text) { return new Entry<>(null,"",null,null,null,null,null,null,text); }
        Entry(P player,String material,java.util.function.IntSupplier count,IntConsumer scale,RulePositions.Point point,String world,IntConsumer setAmount) {
            this(player,material,count,scale,point,world,setAmount,null);
        }
        Entry(P player,String material,java.util.function.IntSupplier count,IntConsumer scale) {
            this(player,material,count,scale,null,null,null);
        }
        Entry(P player,String material,java.util.function.IntSupplier count,IntConsumer scale,RulePositions.Point point) {
            this(player,material,count,scale,point,null,null);
        }
        static <P> Entry<P> mob(org.bukkit.entity.Entity mob) { return new Entry<>(null,"",null,null,null,null,null,mob); }
        static <P> Entry<P> world(String world) { return new Entry<>(null,"",null,null,null,world,null); }
        static <P> Entry<P> player(P player) { return new Entry<>(player,"",null,null); }
        static <P> Entry<P> block(String material) { return new Entry<>(null,material,null,null); }
        static <P> Entry<P> block(String material,RulePositions.Point point) { return new Entry<>(null,material,null,null,point); }
        double quantity() { return count == null ? Double.NaN : count.getAsInt(); }
    }

    /** A bounded view of pending drops. Clearing it clears the entire event, not just the visible entries. */
    static final class DropList<P> extends java.util.AbstractList<Entry<P>> {
        private final List<Entry<P>> entries = new java.util.ArrayList<>();
        private final Runnable clearDrops;
        private final java.util.function.Consumer<org.bukkit.inventory.ItemStack> appendDrops;
        private final java.util.function.Predicate<org.bukkit.inventory.ItemStack> removeDrops;

        DropList(Runnable clearDrops) { this(clearDrops,null,null); }
        DropList(Runnable clearDrops,java.util.function.Consumer<org.bukkit.inventory.ItemStack> appendDrops,
                java.util.function.Predicate<org.bukkit.inventory.ItemStack> removeDrops) {
            this.clearDrops = clearDrops;
            this.appendDrops = appendDrops;
            this.removeDrops = removeDrops;
        }
        void addDrops(org.bukkit.Material material,int count) {
            if (appendDrops == null || count < 1 || count > 64) return;
            var stack = new org.bukkit.inventory.ItemStack(material);
            int stackLimit = stack.getMaxStackSize();
            if (stackLimit < 1 || size() + (count+stackLimit-1)/stackLimit > 24) return;
            while (count > 0) {
                var drop = stack.clone();
                drop.setAmount(Math.min(stackLimit,count));
                appendDrops.accept(drop);
                add(pendingStack(drop,removeDrops));
                count -= drop.getAmount();
            }
        }
        private static <P> Entry<P> pendingStack(org.bukkit.inventory.ItemStack stack,
                java.util.function.Predicate<org.bukkit.inventory.ItemStack> removable) {
            return new Entry<>(null,stack.getType().getKey().asString(),stack::getAmount,
                factor -> stack.setAmount(Math.min(stack.getMaxStackSize(),stack.getAmount()*factor)),null,null,
                amount -> {
                    if (amount == 0) removable.test(stack);
                    else stack.setAmount(Math.min(stack.getMaxStackSize(),amount));
                });
        }

        @Override public Entry<P> get(int index) { return entries.get(index); }
        @Override public int size() { return entries.size(); }
        @Override public void add(int index, Entry<P> entry) { entries.add(index,entry); modCount++; }
        @Override public Entry<P> remove(int index) {
            var removed = entries.remove(index);
            modCount++;
            return removed;
        }
        @Override public void clear() {
            clearDrops.run();
            entries.clear();
            modCount++;
        }
    }

    record Damage(String kind, String name, double hearts, Runnable cancel, java.util.function.DoubleConsumer toDamager, String cause) {
        Damage(String kind, String name, double hearts, Runnable cancel, java.util.function.DoubleConsumer toDamager) {
            this(kind,name,hearts,cancel,toDamager,null);
        }
        Damage(String kind, double hearts, Runnable cancel, java.util.function.DoubleConsumer toDamager) {
            this(kind,null,hearts,cancel,toDamager);
        }
    }
    record EventValues<P>(Map<String,List<Entry<P>>> lists, RulePositions.Point from, RulePositions.Point to, Damage damage,
                          RuleVariables variables, Map<String,Object> inputs, SpawnResult spawn) {
        EventValues(Map<String,List<Entry<P>>> lists, RulePositions.Point from, RulePositions.Point to, Damage damage,
                    RuleVariables variables, Map<String,Object> inputs) {
            this(lists,from,to,damage,variables,inputs,new SpawnResult());
        }
        EventValues(Map<String,List<Entry<P>>> lists, RulePositions.Point from, RulePositions.Point to, Damage damage) {
            this(lists,from,to,damage,new RuleVariables(),Map.of());
        }

        EventValues<P> newRun(RuleVariables scope) {
            return new EventValues<>(lists,from,to,damage,scope,inputs);
        }
        EventValues<P> withAliases(Map<String,RuleVariables.Value> aliases) {
            return new EventValues<>(lists,from,to,damage,variables.withAliases(aliases),inputs,spawn);
        }

    }

    private static final class SpawnResult {
        org.bukkit.entity.Entity last;
        final Map<String,org.bukkit.entity.Entity> byBlock = new HashMap<>();
    }

    interface Host<P> {
        default int itemCount(P player,String material) { return 0; }
        default String heldItem(P player,String hand) { return null; }
        default org.bukkit.inventory.ItemStack heldStack(P player,String hand) {
            if (!(player instanceof org.bukkit.entity.LivingEntity entity) || entity.getEquipment() == null) return null;
            return "off".equals(hand) ? entity.getEquipment().getItemInOffHand() : entity.getEquipment().getItemInMainHand();
        }
        default String worldText(P player,String property) { return null; }
        default double worldTime(P player) { return Double.NaN; }
        default String namedWorldText(String name, String property) {
            return RuleWorlds.text(RuleWorlds.loaded(name),property);
        }
        default double namedWorldTime(String name) {
            var world = RuleWorlds.loaded(name);
            return world == null ? Double.NaN : world.getTime();
        }
        default void bindEnd(P owner,int seconds,List<RuleBlock> children) { }
        default String playerName(P player) { return null; }
        default Iterable<P> onlinePlayers() { return List.of(); }
        default Iterable<P> playersInWorld(String name) { return List.of(); }
        default Iterable<P> playersInWorldOf(P player) { return List.of(); }
        default Iterable<String> loadedWorldNames() {
            return org.bukkit.Bukkit.getWorlds().stream().map(org.bukkit.World::getName).sorted().toList();
        }
        default void message(P player,String message,String style) { message(player,message); }
        default boolean canMessagePlayer(P player) { return player != null; }
        default void warning(String message) { }
        default RulePositions.Point position(P player) { return null; }
        default void spawnMob(P owner,String mob,RulePositions.Point point) { }
        default org.bukkit.entity.LivingEntity spawnMobResult(P owner,String mob,RulePositions.Point point) {
            if (!(owner instanceof org.bukkit.entity.Entity entity)) { spawnMob(owner,mob,point); return null; }
            return RuleMobSpawns.spawn(entity,entity instanceof org.bukkit.entity.Player player ? player : null,mob,point);
        }
        default void giveEffect(P target,String effect,int level,int seconds) { }
        default void plant(P owner,String flower,RulePositions.Point point) { }
        default void bindEvent(P owner, String event, int seconds, List<RuleBlock> children) { }
        default void bindDropEvent(P owner, int seconds, String block, String tool, List<RuleBlock> children) {
            bindEvent(owner,"on-item-drops",seconds,children);
        }
        void timer(P owner, int seconds, int every, List<RuleBlock> children);
        default void timerTicks(P owner,int seconds,int ticks,List<RuleBlock> children) {
            timer(owner,seconds,(ticks + 19) / 20,children);
        }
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

    private static final int STEP_LIMIT = 1024;
    private static final int STEPS = 0;
    private static final int WARNED_RECIPIENT = 1;
    private static final int WAITS = 2;

    private final Host<P> host;
    @FunctionalInterface interface Extension<P> {
        void run(RuleBlock block, P target, java.util.function.Function<Object,String> text);
    }

    private static final class Paused extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int ticks;
        private final transient java.util.ArrayDeque<Runnable> remaining = new java.util.ArrayDeque<>();
        Paused(int ticks) {
            super(null, null, false, false);
            this.ticks = ticks;
        }
    }

    private final RuleWait.Delay delay;
    private final Extension<P> extensions;

    ConsumableScriptInterpreter(Host<P> host) { this(host, block -> {
        throw new IllegalStateException("Uncompiled block: " + block.type());
    }); }

    ConsumableScriptInterpreter(Host<P> host, RuleWait.Delay delay) {
        this(host, (block,target,text) -> {
            throw new IllegalStateException("Uncompiled block: " + block.type());
        }, delay);
    }

    ConsumableScriptInterpreter(Host<P> host, java.util.function.Consumer<RuleBlock> extensions) {
        this(host,(block,target,text) -> extensions.accept(block));
    }

    ConsumableScriptInterpreter(Host<P> host, Extension<P> extensions) {
        this(host,extensions,null);
    }

    ConsumableScriptInterpreter(Host<P> host, Extension<P> extensions, RuleWait.Delay delay) {
        this.delay = delay;
        this.host = host;
        this.extensions = extensions;
    }

    void run(List<RuleBlock> blocks, P owner, P target, boolean ore, IntConsumer multiplier) {
        run(blocks, owner, target, ore ? "iron_ore" : "", multiplier);
    }

    void run(List<RuleBlock> blocks, P owner, P target, String brokenBlock, IntConsumer multiplier) {
        run(blocks,owner,target,brokenBlock,"",multiplier);
    }

    void run(List<RuleBlock> blocks, P owner, P target, String brokenBlock, String heldTool, IntConsumer multiplier) {
        run(blocks,owner,target,brokenBlock,heldTool,multiplier,new RuleVariables());
    }

    void run(List<RuleBlock> blocks, P owner, P target, String brokenBlock, String heldTool, IntConsumer multiplier,
             RuleVariables scope) {
        executeRoot(blocks,owner,target,brokenBlock,heldTool,multiplier,
            new EventValues<>(Map.of(),null,null,null,scope,Map.of()));
    }

    void runEvent(List<RuleBlock> blocks, P owner, Map<String,List<Entry<P>>> values) {
        runEvent(blocks,owner,values,"","",ignored -> {});
    }

    void runEvent(List<RuleBlock> blocks, P owner, Map<String,List<Entry<P>>> values, String block, String tool, IntConsumer bulk) {
        runEvent(blocks,owner,values,block,tool,bulk,Map.of());
    }

    void runEvent(List<RuleBlock> blocks, P owner, Map<String,List<Entry<P>>> values, String block, String tool,
                  IntConsumer bulk, Map<String,Object> inputs) {
        runEvent(blocks,owner,values,block,tool,bulk,inputs,new RuleVariables());
    }

    void runEvent(List<RuleBlock> blocks, P owner, Map<String,List<Entry<P>>> values, String block, String tool,
                  IntConsumer bulk, Map<String,Object> inputs, RuleVariables scope) {
        executeRoot(blocks,owner,owner,block,tool,bulk,new EventValues<>(values,null,null,null,scope,inputs));
    }

    void runEvent(List<RuleBlock> blocks, P owner, EventValues<P> event) {
        runEvent(blocks,owner,owner,event);
    }

    void runEvent(List<RuleBlock> blocks, P owner, P target, EventValues<P> event) {
        runEvent(blocks,owner,target,event,new RuleVariables());
    }

    void runEvent(List<RuleBlock> blocks, P owner, P target, EventValues<P> event, RuleVariables scope) {
        String material = event.inputs().get("block") instanceof org.bukkit.block.Block block
            ? block.getType().name() : "";
        executeRoot(blocks,owner,target,material,"",ignored -> {},event.newRun(scope));
    }

    private RulePositions.Point position(Map<?,?> value,P owner,P player,EventValues<P> event) {
        return position(value,owner,player,event,null);
    }

    private RulePositions.Point position(Map<?,?> value,P owner,P player,EventValues<P> event,Entry<P> entry) {
        var located = RulePositions.locate(value,key -> switch (key) {
            case "from" -> event.from();
            case "to" -> event.to();
            case "owner", "object:owner" -> host.position(owner);
            case "player", "object:player" -> host.position(player);
            case "object:held-main-owner" -> heldLocation(owner,"main");
            case "object:held-off-owner" -> heldLocation(owner,"off");
            case "object:held-main" -> heldLocation(player,"main");
            case "object:held-off" -> heldLocation(player,"off");
            case "object:entry-block", "object:entry-item" -> entry == null ? null : entry.point();
            case "npc-location", "object:npc" -> eventPoint(event,"npc-location");
            case "object:block" -> eventPoint(event,"block-location");
            case "object:tool" -> eventPoint(event,"tool-location");
            case "object:damager" -> eventPoint(event,"damager-location");
            case "object:mob" -> {
                var mob = entity("mob",owner,player,event,entry);
                yield RuleMobActions.exists(mob) ? RulePositions.Point.of(mob.getLocation()) : eventPoint(event,"mob-location");
            }
            case "object:target", "object:spawned-mob", "object:entry-mob" -> {
                var entity=entity(key.substring(7),owner,player,event,entry);
                yield RuleMobActions.exists(entity) ? RulePositions.Point.of(entity.getLocation()) : null;
            }
            case "location" -> eventPoint(event,"location");
            default -> {
                if (key.startsWith("object:variable:") || key.startsWith("object:spawn:")) {
                    String reference = key.substring(7);
                    Object captured = reference.startsWith("variable:") ? aliasData(event,reference) : null;
                    if (captured instanceof BlockValue object) yield object.point();
                    if (captured instanceof ItemValue object) yield object.point();
                    var mob=entity(reference,owner,player,event,entry);
                    yield RuleMobActions.exists(mob) ? RulePositions.Point.of(mob.getLocation()) : null;
                }
                yield key.startsWith("variable:") ? event.variables().location(key.substring(9)) : null;
            }
        },(selected,steps) -> entity(selected,owner,player,event,entry) instanceof org.bukkit.entity.Player target
            ? RulePositions.inFront(target.getLocation(),steps) : null,
            raw -> RuleExpressions.numberValue(raw,n -> number(n,owner,player,event.lists(),event,entry),
                objectValues(owner,player,"","",event,entry)));
        if (located != null && located.world() == null && event.inputs().get("location") instanceof org.bukkit.Location origin)
            return new RulePositions.Point(located.x(),located.y(),located.z(),origin.getWorld().getUID());
        return located;
    }

    private org.bukkit.entity.Entity entity(String reference,P owner,P target,EventValues<P> event,Entry<P> entry) {
        if (reference.startsWith("spawn:")) return event.spawn().byBlock.get(reference.substring(6));
        Object value = switch (reference) {
            case "player" -> target;
            case "owner" -> owner;
            case "spawned-mob" -> event.spawn().last;
            case "entry-mob" -> entry == null ? null : entry.mob();
            default -> reference.startsWith("variable:") ? aliasData(event,reference) : event.inputs().get(reference);
        };
        return value instanceof org.bukkit.entity.Entity entity ? entity : null;
    }

    private RulePositions.Point heldLocation(P player,String hand) {
        String item = host.heldItem(player,hand);
        return item == null || item.equalsIgnoreCase("air") || item.equalsIgnoreCase("minecraft:air")
            ? null : host.position(player);
    }

    private RulePositions.Point eventPoint(EventValues<P> event,String key) {
        return event.inputs().get(key) instanceof org.bukkit.Location at ? RulePositions.Point.of(at) : null;
    }

    private Map<?,?> queryAt(Map<?,?> query,P owner,P target,Map<String,List<Entry<P>>> lists,EventValues<P> event,Entry<P> entry) {
        int radius=RuleListValues.boundedPlayerRadius(RuleExpressions.numberValue(query.get("radius"),
            raw -> number(raw,owner,target,lists,event,entry),objectValues(owner,target,"","",event,entry,lists)));
        if (radius == 0) return null;
        Map<?,?> pos=(Map<?,?>)query.get("position");
        if (java.util.Set.of("owner","player").contains(String.valueOf(pos.get("kind"))))
            return Map.of("radius",radius,"exclude-owner",query.get("exclude-owner"),"position",pos);
        var point=position(pos,owner,target,event,entry);
        if (point == null) return null;
        var coordinates = new java.util.LinkedHashMap<String,Object>(Map.of("kind","coordinates","x",point.x(),"y",point.y(),"z",point.z()));
        if (point.world() != null) coordinates.put("world",point.world());
        return Map.of("radius",radius,"exclude-owner",query.get("exclude-owner"),"position",Map.copyOf(coordinates));
    }

    private String mobTypeText(Object source,P owner,P target,Map<String,List<Entry<P>>> lists,EventValues<P> event,Entry<P> entry) {
        return RuleExpressions.textValue(source,
            objectValues(owner,target,"","",event,entry,lists),
            value -> number(value,owner,target,lists,event,entry));
    }

    private double number(Map<?,?> value,P owner,P target,Map<String,List<Entry<P>>> lists,EventValues<P> event,Entry<P> entry) {
        P selected = selectPlayer(value.get("player"),owner,target,event);
        return switch (String.valueOf(value.get("reporter"))) {
            case RuleVariables.GET -> event.variables().number((String)value.get("name"));
            case "item-count" -> {
                String material = String.valueOf(value.get("material"));
                if (TypedProcedures.isAlias(material)) {
                    Object supplied = aliasData(event,material);
                    material = supplied instanceof String id ? id : "";
                }
                yield selected == null || material.isEmpty() ? 0 : host.itemCount(selected,material);
            }
            case "world-time" -> Boolean.TRUE.equals(value.get("world-entry"))
                ? entry == null || entry.world() == null ? Double.NaN : host.namedWorldTime(entry.world())
                : value.containsKey("world") ? host.namedWorldTime(worldName(value.get("world"),owner,target,lists,event,entry)) : host.worldTime(selected);
            case "distance" -> {
                var left = position((Map<?,?>)value.get("left"),owner,target,event,entry);
                var right = position((Map<?,?>)value.get("right"),owner,target,event,entry);
                yield left == null || right == null || !left.sameWorld(right) ? Double.NaN
                    : Math.hypot(Math.hypot(left.x()-right.x(),left.y()-right.y()),left.z()-right.z());
            }
            case RuleMobCounts.RANGE, RuleMobCounts.TYPE_RANGE -> {
                var actor = entity("owner",owner,target,event,entry);
                var point = position((Map<?,?>)value.get("position"),owner,target,event,entry);
                double radius = RuleExpressions.numberValue(value.get("radius"),r -> number(r,owner,target,lists,event,entry),
                    objectValues(owner,target,"","",event,entry,lists));
                yield RuleMobCounts.RANGE.equals(value.get("reporter")) ? RuleMobCounts.nearby(actor,point,radius,null)
                    : RuleMobCounts.nearbyByType(actor,point,radius,mobTypeText(value.get("mob-type"),owner,target,lists,event,entry));
            }
            case RuleMobCounts.TYPE_LIST -> RuleMobCounts.inList(
                list((Map<?,?>)value.get("list"),owner,target,lists,event,entry).stream().map(element -> element.mob()).toList(),
                mobTypeText(value.get("mob-type"),owner,target,lists,event,entry));
            case "slime-size" -> entity(String.valueOf(value.get("subject")),owner,target,event,entry)
                instanceof org.bukkit.entity.Slime slime ? slime.getSize() : Double.NaN;
            case "player-health" -> host.health(selected);
            case "player-max-health" -> host.maxHealth(selected);
            case "player-air", "player-max-air", "player-food", "player-max-food" ->
                RulePlayerLevels.read(String.valueOf(value.get("reporter")),selected);
            case "entry-count" -> {
                String object = String.valueOf(value.get("object"));
                if (!value.containsKey("object") || "entry-item".equals(object)) yield entry == null ? Double.NaN : entry.quantity();
                var stack = itemStack(object,owner,target,event);
                yield stack == null ? Double.NaN : stack.getAmount();
            }
            case "damage", "applied-damage" -> event.damage() == null ? Double.NaN : event.damage().hearts();
            case "coordinate" -> {
                var point=position((Map<?,?>)value.get("position"),owner,target,event,entry);
                yield point == null ? Double.NaN : point.coordinate(String.valueOf(value.get("axis")));
            }
            default -> Double.NaN;
        };
    }

    private org.bukkit.inventory.ItemStack itemStack(String object,P owner,P target,EventValues<P> values) {
        if (object.startsWith("variable:"))
            return aliasData(values,object) instanceof ItemValue item ? item.stack() : null;
        if ("tool".equals(object))
            return values.inputs().get("tool-stack") instanceof org.bukkit.inventory.ItemStack stack ? stack : host.heldStack(owner,"main");
        boolean eventPlayer = object.endsWith("-owner");
        return host.heldStack(eventPlayer ? owner : target,object.startsWith("held-off") ? "off" : "main");
    }

    private String materialOf(String object,P owner,P target,String block,String tool,EventValues<P> values,Entry<P> entry) {
        Object referenced = object.startsWith("variable:") ? aliasData(values,object) : null;
        String material = referenced instanceof BlockValue captured ? captured.material() : switch (object) {
            case "block" -> block;
            case "tool" -> tool;
            case "entry-item", "entry-block", "legacy-entry" -> entry == null ? null : entry.material();
            default -> {
                var stack = itemStack(object,owner,target,values);
                yield stack == null ? null : stack.getType().getKey().toString();
            }
        };
        if (material == null || material.isBlank()) return null;
        String id = material.toLowerCase(java.util.Locale.ROOT);
        return id.contains(":") || "legacy-entry".equals(object) ? id : "minecraft:" + id;
    }

    private RuleExpressions.ObjectTextLookup objectValues(P owner,P target,String brokenBlock,String heldTool,
                                                           EventValues<P> event,Entry<P> entry) {
        return objectValues(owner,target,brokenBlock,heldTool,event,entry,Map.of());
    }

    private RuleExpressions.ObjectTextLookup objectValues(P owner,P target,String brokenBlock,String heldTool,
            EventValues<P> event,Entry<P> entry,Map<String,List<Entry<P>>> lists) {
        return RuleExpressions.withBlockAt((property,object) -> objectText(property,object,owner,target,brokenBlock,heldTool,event,entry),
            pos -> RuleWorldActions.blockAt(entity("owner",owner,target,event,entry),position(pos,owner,target,event,entry)),
            source -> RuleListValues.randomText(list(source,owner,target,lists,event,entry).stream()
                .map(Entry::text).filter(java.util.Objects::nonNull).toList()),
            (player,name) -> RulePlayerData.hasEffect(selectPlayer(player,owner,target,event),name),
            source -> list(source,owner,target,lists,event,entry).stream().map(ConsumableScriptInterpreter::entryKey).toList());
    }

    private static Object entryKey(Entry<?> entry) {
        if (entry.text() != null) return RuleListValues.comparisonKey(new RuleListValues.TextEntry(entry.text()));
        if (entry.mob() != null) return Map.entry("mob",RuleListValues.comparisonKey(entry.mob()));
        if (entry.player() != null) return Map.entry("player",RuleListValues.comparisonKey(entry.player()));
        if (entry.world() != null) return Map.entry("world",entry.world());
        if (entry.point() != null) return Map.entry("block",entry.point());
        return entry;
    }

    private String objectText(String property,String object,P owner,P target,String brokenBlock,String heldTool,EventValues<P> values,Entry<P> entry) {
        if ("mob-tag".equals(property)) return RuleMobActions.tagOf(entity(object,owner,target,values,entry));
        if ("custom-mob-id".equals(property)) return RuleMobSpawns.customIdOf(entity(object,owner,target,values,entry));
        if ("mob-exists".equals(property)) return String.valueOf(RuleMobActions.exists(entity(object,owner,target,values,entry)));
        if ("material-of".equals(property)) return materialOf(object,owner,target,brokenBlock,heldTool,values,entry);
        if (RuleVariables.GET.equals(property)) return values.variables().textValue(object);
        if (RuleVariables.TYPE.equals(property)) return values.variables().type(object);
        if (RuleVariables.IS_UNSET.equals(property)) return String.valueOf(values.variables().isUnset(object));
        if ("variable-boolean".equals(property)) return String.valueOf(values.variables().truth(object));
        if (RuleExpressions.PLAYER_NAME.equals(property)) {
            P player = selectPlayer(object,owner,target,values);
            return player == null ? null : host.playerName(player);
        }
        if (RulePlayerData.TEAM.equals(property) || property.startsWith(RulePlayerData.PROGRESS)
            || property.startsWith(RulePlayerData.ROUND_TEAM)) {
            if (!(selectPlayer(object,owner,target,values) instanceof org.bukkit.entity.Player selected)) return "";
            if (RulePlayerData.TEAM.equals(property)) return RulePlayerData.team(selected);
            if (property.startsWith(RulePlayerData.ROUND_TEAM))
                return ScriptGameActions.roundTeam(selected,property.substring(RulePlayerData.ROUND_TEAM.length()));
            return owner instanceof org.bukkit.entity.Player actor && actor.getUniqueId().equals(selected.getUniqueId())
                ? RulePlayerData.progress(selected,property.substring(RulePlayerData.PROGRESS.length())) : "";
        }
        if ("held-item".equals(property)) return host.heldItem(target,object);
        if ("held-item-of-event-player".equals(property)) return host.heldItem(owner,object);
        if ("is-player-crouching".equals(property))
            return String.valueOf(RulePlayerData.isCrouching(selectPlayer(object,owner,target,values)));
        if ("player-online".equals(property)) {
            for (P candidate : host.onlinePlayers()) {
                if (object.equalsIgnoreCase(host.playerName(candidate)) && host.canMessagePlayer(candidate)) return "true";
            }
            return "false";
        }
        if (property.startsWith("entry-world:")) return entry == null || entry.world() == null ? null
            : "name".equals(property.substring(12)) ? entry.world() : host.namedWorldText(entry.world(),property.substring(12));
        if (property.startsWith("named-world:")) return host.namedWorldText(resolveWorld(object,values),property.substring(12));
        if (property.startsWith("world-of-player:")) {
            P selected = selectPlayer(object,owner,target,values);
            return selected == null ? null : host.worldText(selected,property.substring("world-of-player:".length()));
        }
        if ("world".equals(property)) return host.worldText(target,object);
        if ("world-of-event-player".equals(property)) return host.worldText(owner,object);
        if ("event".equals(property) && "reply".equals(object))
            return values.inputs().get("reply") instanceof String reply ? reply : null;
        if ("event".equals(property) && "cause".equals(object))
            return values.damage() == null ? null : values.damage().cause();
        boolean type = "type".equals(property);
        if (TypedProcedures.isAlias(object)) {
            var value = values.variables().get(object.substring(9));
            return value == null ? null : type ? value.type().name().toLowerCase(java.util.Locale.ROOT) : RuleVariables.display(value);
        }
        return switch (object) {
            case "block" -> brokenBlock == null || brokenBlock.isBlank() ? null
                : type ? "block" : brokenBlock.toLowerCase(java.util.Locale.ROOT);
            case "npc" -> type ? "npc" : values.inputs().get("npc-name") instanceof String name ? name : null;
            case "mob" -> type ? "mob" : values.inputs().get("mob-name") instanceof String name ? name : null;
            case "tool" -> heldTool == null || heldTool.isBlank() ? null
                : type ? "item" : heldTool.toLowerCase(java.util.Locale.ROOT);
            case "player" -> target == null ? null : type ? "player" : host.playerName(target);
            case "owner" -> owner == null ? null : type ? "player" : host.playerName(owner);
            case "damager" -> values.damage() == null ? null : type ? values.damage().kind() : values.damage().name();
            default -> null;
        };
    }

    private List<Entry<P>> list(Map<?,?> query, P owner, P target, Map<String,List<Entry<P>>> lists, EventValues<P> event) {
        return list(query,owner,target,lists,event,null);
    }

    @SuppressWarnings("unchecked")
    private List<Entry<P>> list(Map<?,?> query, P owner, P target, Map<String,List<Entry<P>>> lists, EventValues<P> event, Entry<P> entry) {
        if (RuleListValues.EFFECTS.equals(query.get("kind")))
            return RulePlayerData.activeEffects(selectPlayer(query.get("player"),owner,target,event)).stream().map(Entry::<P>text).toList();
        if (RuleListValues.SPLIT.equals(query.get("kind"))) {
            var objects = objectValues(owner,target,"","",event,entry,lists);
            RuleExpressions.NumberLookup numbers = raw -> number(raw,owner,target,lists,event,entry);
            return RuleListValues.split(RuleExpressions.textValue(query.get("text"),objects,numbers),
                RuleExpressions.textValue(query.get("separator"),objects,numbers)).stream().map(Entry::<P>text).toList();
        }
        if (RuleVariables.GET.equals(query.get("kind"))) {
            var variable = event.variables().get((String)query.get("name"));
            if (variable == null) return List.of();
            if (variable.type() == RuleVariables.Type.LIST) return (List<Entry<P>>)variable.data();
            if (variable.type() == RuleVariables.Type.PLAYER) return List.of(Entry.player((P)variable.data()));
            return List.of();
        }
        if ("mobs-in-range".equals(query.get("kind")))
            return RuleMobActions.nearby(entity("owner",owner,target,event,entry),position((Map<?,?>)query.get("position"),owner,target,event,entry),
                RuleListValues.resolveMobRadius(query.get("radius"),
                    input -> RuleExpressions.numberValue(input,raw -> number(raw,owner,target,lists,event,entry),
                        objectValues(owner,target,"","",event,entry,lists)),
                    input -> mobTypeText(input,owner,target,lists,event,entry))).stream().map(Entry::<P>mob).toList();
        if ("players-in-world".equals(query.get("kind"))) {
            Iterable<P> players;
            if (Boolean.TRUE.equals(query.get("world-entry"))) players = host.playersInWorld(entry == null ? null : entry.world());
            else if (query.containsKey("world")) players = host.playersInWorld(worldName(query.get("world"),owner,target,lists,event,entry));
            else players = host.playersInWorldOf(selectPlayer(query.get("player"),owner,target,event));
            return java.util.stream.StreamSupport.stream(players.spliterator(),false).map(Entry::player).toList();
        }
        return RuleListValues.resolve(query,lists,event.lists(), source -> {
            if ("world-list".equals(source.get("kind")))
                return () -> java.util.stream.StreamSupport.stream(host.loadedWorldNames().spliterator(),false)
                    .map(Entry::<P>world).iterator();
            if ("online-players".equals(source.get("kind")))
                return () -> java.util.stream.StreamSupport.stream(host.onlinePlayers().spliterator(),false)
                    .map(Entry::player).iterator();
            var located=queryAt(source,owner,target,lists,event,entry);
            if (located == null) return List.of();
            return () -> java.util.stream.StreamSupport.stream(host.playersNear(owner,target,located).spliterator(),false)
                .map(Entry::player).iterator();
        });
    }

    private boolean condition(Map<?,?> value,P owner,P target,String block,String tool,Map<String,List<Entry<P>>> lists,EventValues<P> event,Entry<P> entry) {
        return ConsumableScriptBlocks.test(value,block,tool,entry == null ? "" : entry.material(),event.damage() == null ? "" : event.damage().kind(),
            reporter -> number(reporter,owner,target,lists,event,entry),
            objectValues(owner,target,block,tool,event,entry,lists),
            pos -> {
                var point = position(pos,owner,target,event,entry);
                var actor = entity("owner",owner,target,event,entry);
                return point == null || point.world() != null || actor == null ? point
                    : new RulePositions.Point(point.x(),point.y(),point.z(),actor.getWorld().getUID());
            });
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
            case RuleVariables.GET -> event.variables().textValue((String)value.get("name"));
            case RuleVariables.TYPE -> event.variables().type((String)value.get("name"));
            case "number" -> numberText(RuleExpressions.numberValue(input,r -> number(r,owner,target,lists,event,entry),
                objectValues(owner,target,block,tool,event,entry,lists)));
            case "position" -> {
                var point = position((Map<?,?>)input,owner,target,event,entry);
                yield point == null ? null : "x: " + numberText(point.x()) + ", y: " + numberText(point.y()) + ", z: " + numberText(point.z());
            }
            case "condition" -> String.valueOf(condition((Map<?,?>)input,owner,target,block,tool,lists,event,entry));
            case "text", "object" -> RuleExpressions.textValue(input,objectValues(owner,target,block,tool,event,entry,lists),
                r -> number(r,owner,target,lists,event,entry));
            case "mob-reference" -> {
                var mob=entity((String)input,owner,target,event,entry);
                yield mob == null ? null : mob.getName();
            }
            case "entry-material" -> entry == null ? null : entry.material().toLowerCase(java.util.Locale.ROOT);
            case "list-value" -> {
                var entries = list((Map<?,?>)input,owner,target,lists,event);
                var labels = entries.stream().limit(5).map(e -> e.player() != null
                    ? String.valueOf(host.playerName(e.player())) : e.world() != null ? e.world()
                    : e.text() != null ? e.text() : e.material().toLowerCase(java.util.Locale.ROOT)).toList();
                yield "[" + String.join(", ", labels) + (entries.size() > 5 ? ", …" : "") + "]";
            }
            default -> String.valueOf(input);
        };
        return output == null || output.isBlank() ? "(no value)" : output.length() <= 160 ? output : output.substring(0,159) + "…";
    }

    private RuleVariables.Value variableValue(Object raw,P owner,P target,String block,String tool,
                                               Map<String,List<Entry<P>>> lists,EventValues<P> event,Entry<P> entry) {
        if (raw instanceof String literal) return RuleVariables.text(literal);
        var value = (Map<?,?>)raw;
        Object input = value.get("value");
        return switch (String.valueOf(value.get("kind"))) {
            case RuleVariables.GET -> event.variables().get((String)value.get("name"));
            case RuleVariables.TYPE -> RuleVariables.text(event.variables().type((String)value.get("name")));
            case "number" -> RuleVariables.number(RuleExpressions.numberValue(input,
                r -> number(r,owner,target,lists,event,entry),
                objectValues(owner,target,block,tool,event,entry,lists)));
            case "position" -> RuleVariables.location(position((Map<?,?>)input,owner,target,event,entry));
            case "condition" -> RuleVariables.bool(condition((Map<?,?>)input,owner,target,block,tool,lists,event,entry));
            case "mob-reference" -> RuleVariables.mob(entity((String)input,owner,target,event,entry));
            case "list-value" -> RuleVariables.list(list((Map<?,?>)input,owner,target,lists,event));
            case "object" -> switch (String.valueOf(((Map<?,?>)input).get("kind"))) {
                case "player" -> target == null ? null : RuleVariables.player(target,host.playerName(target));
                case "owner" -> owner == null ? null : RuleVariables.player(owner,host.playerName(owner));
                default -> RuleVariables.text(message(raw,owner,target,block,tool,lists,event,entry));
            };
            default -> RuleVariables.text(message(raw,owner,target,block,tool,lists,event,entry));
        };
    }

    private record BlockValue(String material, RulePositions.Point point) { }
    private record ItemValue(org.bukkit.inventory.ItemStack stack, RulePositions.Point point) { }

    private static final class MissingMyBlockValue extends RuntimeException {
        private static final long serialVersionUID = 1L;
        MissingMyBlockValue(String message) { super(message,null,false,false); }
    }

    private void executeRoot(List<RuleBlock> blocks,P owner,P target,String block,String tool,
                             IntConsumer multiplier,EventValues<P> values) {
        var pending = new java.util.ArrayDeque<Runnable>();
        pending.add(() -> execute(blocks,owner,target,block,tool,multiplier,new HashMap<>(),values,null,new int[]{STEP_LIMIT,0,0}));
        advance(owner,pending);
    }

    private void advance(P owner, java.util.ArrayDeque<Runnable> pending) {
        try {
            while (!pending.isEmpty()) pending.removeFirst().run();
        } catch (Paused paused) {
            paused.remaining.addAll(pending);
            delay.schedule(paused.ticks,() -> advance(owner,paused.remaining));
        } catch (MissingMyBlockValue missing) {
            String message = "ScriptBlocks stopped: " + missing.getMessage();
            if (host.canMessagePlayer(owner)) host.message(owner,message);
            else host.warning(message);
        }
    }

    private static final class Returned extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final transient RuleVariables.Value value;
        Returned(RuleVariables.Value value) {
            super(null, null, false, false);
            this.value = value;
        }
    }

    private static org.bukkit.inventory.ItemStack snapshotItemEntry(Entry<?> entry) {
        if (entry == null || !(entry.quantity() > 0)) return null;
        var material = org.bukkit.Material.matchMaterial(entry.material());
        return material == null || !material.isItem() || material.isAir() ? null
            : new org.bukkit.inventory.ItemStack(material,(int)entry.quantity());
    }

    private static Object aliasData(EventValues<?> values,String reference) {
        var alias = values.variables().get(reference.substring(9));
        return alias == null ? null : alias.data();
    }

    private String worldName(Object raw,P owner,P target,Map<String,List<Entry<P>>> lists,EventValues<P> values,Entry<P> entry) {
        String name = RuleExpressions.worldValue(raw,value -> mobTypeText(value,owner,target,lists,values,entry));
        return name == null ? null : resolveWorld(name,values);
    }

    private static String resolveWorld(String reference,EventValues<?> values) {
        if (!reference.startsWith("variable:")) return reference;
        Object value = aliasData(values,reference);
        return value instanceof String world ? world : "";
    }

    @SuppressWarnings("unchecked")
    private P selectPlayer(Object reference,P owner,P target,EventValues<P> values) {
        if ("owner".equals(reference)) return owner;
        if (reference instanceof String source && source.startsWith("variable:")) {
            var value = values.variables().get(source.substring(9));
            return value != null && value.type() == RuleVariables.Type.PLAYER ? (P)value.data() : null;
        }
        return target;
    }

    private RuleVariables.Value runProcedure(TypedProcedures.CheckedCall call,P owner,P target,String block,String tool,
                                             IntConsumer multiplier,Map<String,List<Entry<P>>> lists,EventValues<P> values,
                                             Entry<P> entry,int[] fuel) {
        if (fuel[STEPS]-- <= 0) return null;
        var parameters = new HashMap<String,RuleVariables.Value>();
        for (var input : call.arguments().entrySet())
            parameters.put(input.getKey(),procedureOperand(input.getValue(),owner,target,block,tool,multiplier,lists,values,entry,fuel));
        try {
            execute(call.body(),owner,target,block,tool,multiplier,lists,values.withAliases(parameters),entry,fuel);
            if (call.result() != null)
                throw new MissingMyBlockValue("a My Block finished without returning a " + call.result() + ".");
            return null;
        } catch (Returned result) {
            return result.value;
        }
    }

    private EventValues<P> procedureBindings(List<TypedProcedures.CheckedBinding> bindings,P owner,P target,String block,String tool,
                                               IntConsumer multiplier,Map<String,List<Entry<P>>> lists,EventValues<P> values,
                                               Entry<P> entry,int[] fuel) {
        if (bindings.isEmpty()) return values;
        var aliases = new HashMap<String,RuleVariables.Value>();
        for (var binding : bindings) {
            var result = runProcedure(binding.call(),owner,target,block,tool,multiplier,lists,values,entry,fuel);
            if (result == null) throw new MissingMyBlockValue("a My Block did not return a value.");
            aliases.put(binding.name(),result);
        }
        return values.withAliases(aliases);
    }

    private RuleVariables.Value procedureOperand(TypedProcedures.CheckedOperand operand,P owner,P target,String block,String tool,
                                                  IntConsumer multiplier,Map<String,List<Entry<P>>> lists,EventValues<P> values,
                                                  Entry<P> entry,int[] fuel) {
        var scope = procedureBindings(operand.bindings(),owner,target,block,tool,multiplier,lists,values,entry,fuel);
        var raw = operand.expression();
        RuleVariables.Value value;
        if (raw instanceof Map<?,?> node) {
            Object input = node.get("value");
            value = switch (String.valueOf(node.get("kind"))) {
                case "material" -> {
                    String id = RuleExpressions.textValue(input,objectValues(owner,target,block,tool,scope,entry,lists),
                        r -> number(r,owner,target,lists,scope,entry));
                    yield id == null || !id.matches("[a-zA-Z0-9_./:-]{1,80}") ? null
                        : new RuleVariables.Value(RuleVariables.Type.MATERIAL,id,null);
                }
                case "category" -> new RuleVariables.Value(RuleVariables.Type.CATEGORY,input,null);
                case "world" -> {
                    Map<?,?> ref = (Map<?,?>)input;
                    String world = ref.containsKey("world") ? worldName(ref.get("world"),owner,target,lists,scope,entry)
                        : Boolean.TRUE.equals(ref.get("world-entry")) ? entry == null ? null : entry.world()
                        : host.worldText(selectPlayer(ref.get("player"),owner,target,scope),"name");
                    yield world == null ? null : new RuleVariables.Value(RuleVariables.Type.WORLD,world,null);
                }
                case "block-at" -> {
                    var found = RuleWorldActions.blockAt(entity("owner",owner,target,scope,entry),
                        position((Map<?,?>)input,owner,target,scope,entry));
                    if (found == null) yield null;
                    var material = found.getType().getKey().toString();
                    var point = RulePositions.Point.of(found.getLocation());
                    yield new RuleVariables.Value(RuleVariables.Type.BLOCK,new BlockValue(material,point),material);
                }
                case "item-reference", "block-reference" -> {
                    String reference = String.valueOf(input);
                    if (TypedProcedures.isAlias(reference)) yield scope.variables().get(reference.substring(9));
                    if (Set.of("block","entry-block").contains(reference)) {
                        var material = materialOf(reference,owner,target,block,tool,scope,entry);
                        var point = "entry-block".equals(reference) ? entry == null ? null : entry.point() : eventPoint(scope,"block-location");
                        yield material == null ? null : new RuleVariables.Value(RuleVariables.Type.BLOCK,new BlockValue(material,point),material);
                    }
                    var stack = "entry-item".equals(reference) ? snapshotItemEntry(entry) : itemStack(reference,owner,target,scope);
                    var point = switch (reference) {
                        case "entry-item" -> entry == null ? null : entry.point();
                        case "tool" -> eventPoint(scope,"tool-location");
                        default -> host.position(reference.endsWith("-owner") ? owner : target);
                    };
                    yield stack == null ? null : new RuleVariables.Value(RuleVariables.Type.ITEM,
                        new ItemValue(stack.clone(),point),stack.getType().getKey().toString());
                }
                case "mob-reference" -> {
                    var entity = entity(String.valueOf(input),owner,target,scope,entry);
                    if (entity == null) yield null;
                    if (entity instanceof org.bukkit.entity.Player player)
                        yield RuleVariables.player(player,player.getName());
                    yield new RuleVariables.Value(entity instanceof org.bukkit.entity.Mob ? RuleVariables.Type.MOB
                        : RuleVariables.Type.ENTITY,entity,entity.getName());
                }
                default -> variableValue(raw,owner,target,block,tool,lists,scope,entry);
            };
        } else value = variableValue(raw,owner,target,block,tool,lists,scope,entry);
        if (value == null) throw new MissingMyBlockValue("a My Block needed a " + operand.type() + " value, but none was available.");
        String actual = value.type().name().toLowerCase(java.util.Locale.ROOT);
        if (!TypedProcedures.compatible(operand.type(),actual))
            throw new MissingMyBlockValue("a My Block needed " + operand.type() + ", not " + actual + ".");
        return value;
    }

    private static void each(int from, int end, IntConsumer iteration) {
        for (int i = from; i < end; i++) {
            try {
                iteration.accept(i);
            } catch (Paused paused) {
                int next = i + 1;
                if (next < end) paused.remaining.add(() -> each(next,end,iteration));
                throw paused;
            }
        }
    }

    private void execute(List<RuleBlock> blocks, P owner, P target, String brokenBlock, String heldTool,
                         IntConsumer multiplier, Map<String,List<Entry<P>>> lists, EventValues<P> values, Entry<P> entry,int[] fuel) {
        for (int index = 0; index < blocks.size(); index++) {
            RuleBlock block = blocks.get(index);
            try {
            if (fuel[STEPS] <= 0) {
                if (fuel[STEPS]-- == 0) host.message(owner,"ScriptBlocks stopped: too many steps in one event.");
                return;
            }
            fuel[STEPS]--;
            switch (block.type()) {
                case RuleWait.ACTION -> {
                    if (delay == null) throw new IllegalStateException("Wait is unavailable here.");
                    if (++fuel[WAITS] > 12) throw new MissingMyBlockValue("use at most 12 waits in one run.");
                    double amount = RuleExpressions.numberValue(block.args().get("amount"),
                        raw -> number(raw,owner,target,lists,values,entry),
                        objectValues(owner,target,brokenBlock,heldTool,values,entry,lists));
                    int ticks;
                    try { ticks = RuleWait.delay(amount,block.text("unit")); }
                    catch (IllegalArgumentException invalid) { throw new MissingMyBlockValue(invalid.getMessage()); }
                    throw new Paused(ticks);
                }
                case TypedProcedures.EXEC_CALL -> runProcedure((TypedProcedures.CheckedCall)block.args().get("call"),
                    owner,target,brokenBlock,heldTool,multiplier,lists,values,entry,fuel);
                case TypedProcedures.EXEC_RETURN -> throw new Returned(procedureOperand(
                    (TypedProcedures.CheckedOperand)block.args().get("value"),owner,target,brokenBlock,heldTool,
                    multiplier,lists,values,entry,fuel));
                case TypedProcedures.EXEC_EVAL -> {
                    @SuppressWarnings("unchecked")
                    var bindings = (List<TypedProcedures.CheckedBinding>)block.args().get("bindings");
                    execute(block.children(),owner,target,brokenBlock,heldTool,multiplier,lists,
                        procedureBindings(bindings,owner,target,brokenBlock,heldTool,multiplier,lists,values,entry,fuel),entry,fuel);
                }
                case ConsumableScriptBlocks.ACTIVE -> {
                    int duration = block.number("seconds");
                    for (RuleBlock hat : block.children()) {
                        switch (hat.type()) {
                            case "when-started" -> run(hat.children(), owner, target, brokenBlock, heldTool, multiplier, values.variables());
                            case "when-ended" -> host.bindEnd(owner,duration,hat.children());
                            case "while-active" -> host.timerTicks(owner, ConsumableScriptBlocks.cap(hat,duration), ConsumableScriptBlocks.repeatTicks(hat), hat.children());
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
                case RuleVariables.UNSET -> values.variables().unset(block.text("variable-name"));
                case RuleVariables.SET -> values.variables().set(block.text("variable-name"),
                    variableValue(block.args().get("variable-value"),owner,target,brokenBlock,heldTool,lists,values,entry));
                case "set-player-list", "for-each-player" -> {
                    var entries = list((Map<?,?>)block.args().get("list"),owner,target,lists,values);
                    if ("set-player-list".equals(block.type())) lists.put(block.text("name"), entries);
                    else {
                        var snapshot = List.copyOf(entries);
                        each(0,snapshot.size(),i -> {
                            Entry<P> element = snapshot.get(i);
                            execute(block.children(),owner,element.player() == null ? target : element.player(),
                                brokenBlock,heldTool,multiplier,lists,values,element,fuel);
                        });
                    }
                }
                case "clear-list" -> {
                    var source = (Map<?,?>)block.args().get("list");
                    var entries = list(source,owner,target,lists,values);
                    if (entries instanceof DropList<?> drops) drops.clear();
                    else if ("list".equals(source.get("kind"))) lists.put(String.valueOf(source.get("name")),List.of());
                    else if (RuleVariables.GET.equals(source.get("kind"))) {
                        String name = String.valueOf(source.get("name"));
                        var value = values.variables().get(name);
                        if (value != null && value.type() == RuleVariables.Type.LIST)
                            values.variables().set(name,RuleVariables.list(List.of()));
                    }
                }
                case "set-player-air", "set-player-food", RulePlayerFire.ACTION -> {
                    P chosen = selectPlayer(block.args().get("who"),owner,target,values);
                    if (!(chosen instanceof org.bukkit.entity.Player player) || !player.isOnline() || player.isDead()) break;
                    double amount = RuleExpressions.numberValue(block.args().get("amount"),
                        v -> number(v,owner,target,lists,values,entry),
                        objectValues(owner,target,brokenBlock,heldTool,values,entry,lists));
                    if (RulePlayerFire.ACTION.equals(block.type()))
                        RulePlayerFire.ignite(entity("owner",owner,target,values,entry),chosen,amount);
                    else RulePlayerLevels.write(block.type(),chosen,amount);
                }
                case "set-stack-amount" -> {
                    if (entry != null && entry.setAmount() != null) {
                        double amount = RuleExpressions.numberValue(block.args().get("amount"),
                            v -> number(v,owner,target,lists,values,entry),
                            objectValues(owner,target,brokenBlock,heldTool,values,entry,lists));
                        if (!Double.isFinite(amount) || amount < 0 || amount != Math.rint(amount))
                            throw new IllegalArgumentException("Set stack amount needs a non-negative whole number.");
                        entry.setAmount().accept((int)Math.min(Integer.MAX_VALUE,amount));
                    }
                }
                case "add-player-to-list", "remove-player-from-list" -> {
                    String name = block.text("name");
                    String requested = block.text("player-name");
                    String playerName = "current".equalsIgnoreCase(requested) ? host.playerName(target) : requested;
                    if (playerName != null) {
                        var next = new java.util.ArrayList<>(lists.getOrDefault(name,List.of()));
                        var present = next.stream().anyMatch(e -> e.player() != null
                            && playerName.equalsIgnoreCase(host.playerName(e.player())));
                        if ("remove-player-from-list".equals(block.type())) next.removeIf(e -> e.player() != null
                            && playerName.equalsIgnoreCase(host.playerName(e.player())));
                        else if (!present) {
                            for (P candidate : host.onlinePlayers()) {
                                if (!playerName.equalsIgnoreCase(host.playerName(candidate))) continue;
                                next.add(Entry.player(candidate));
                                break;
                            }
                        }
                        lists.put(name,List.copyOf(next));
                    }
                }
                case "tell" -> {
                    var recipients = (Map<?,?>) block.args().get("recipients");
                    List<Entry<P>> targets = switch (String.valueOf(recipients.get("kind"))) {
                        case "player" -> List.of(Entry.player(target));
                        case "owner" -> List.of(Entry.player(owner));
                        case "named-player" -> {
                            String name = mobTypeText(recipients.get("name"),owner,target,lists,values,entry);
                            if (name == null || name.isBlank()) yield List.of();
                            yield java.util.stream.StreamSupport.stream(host.onlinePlayers().spliterator(),false)
                                .filter(candidate -> name.strip().equalsIgnoreCase(host.playerName(candidate)))
                                .limit(1).map(Entry::player).toList();
                        }
                        default -> list(recipients,owner,target,lists,values,entry);
                    };
                    String text = message(block.args().get("message"),owner,target,brokenBlock,heldTool,lists,values,entry);
                    boolean skipped = false;
                    var sent = new java.util.HashSet<P>();
                    for (Entry<P> candidate : targets) {
                        P player = candidate.player();
                        if (!host.canMessagePlayer(player)) skipped = true;
                        else if (sent.add(player)) host.message(player,text,block.text("message-type"));
                    }
                    if (skipped && fuel[WARNED_RECIPIENT]++ == 0) host.warning("ScriptBlocks Say skipped an entry that is not an online player.");
                }
                case RuleLoopCount.ACTION -> {
                    int count = RuleLoopCount.iterations(RuleExpressions.numberValue(block.args().get("times"),
                        operand -> number(operand,owner,target,lists,values,entry),
                        objectValues(owner,target,brokenBlock,heldTool,values,entry,lists)));
                    each(0,count,i -> {
                        if (fuel[STEPS]>=0)
                            execute(block.children(),owner,target,brokenBlock,heldTool,multiplier,lists,values,entry,fuel);
                    });
                }
                case "spawn-mob", RuleMobSpawns.CUSTOM -> {
                    String id = mobTypeText(block.args().get(RuleMobSpawns.CUSTOM.equals(block.type()) ? "custom-id" : "mob"),
                        owner,target,lists,values,entry);
                    String mob = RuleMobSpawns.CUSTOM.equals(block.type()) ? RuleMobSpawns.resolvedCustomId(id) : RuleMobSpawns.vanillaId(id);
                    var point=position((Map<?,?>)block.args().get("position"),owner,target,values,entry);
                    var anchor = owner instanceof org.bukkit.entity.Entity actor ? actor : entity("mob",owner,target,values,entry);
                    values.spawn().last = point == null || mob == null ? null : owner != null ? host.spawnMobResult(owner,mob,point)
                        : anchor != null ? RuleMobSpawns.spawn(anchor,null,mob,point)
                        : RuleMobSpawns.spawnFrom(values.inputs().get("location") instanceof org.bukkit.Location origin ? origin : null,
                            null,mob,point);
                    if (block.args().containsKey("result")) values.spawn().byBlock.put(block.text("result"),values.spawn().last);
                }
                case "teleport-entity", "equip-mob", "clear-mob-slot", "mount-entity", "dismount-entity",
                    "navigate-mob", "glow-mob", "stop-glowing-mob", "baby-mob", "adult-mob", "colour-sheep", "size-slime", "remove-script-mob",
                    "burn-in-sunlight", "no-sunlight-burning", "calm-mob", "wake-mob", "tag-mob", "scale-mob" -> {
                    var point = block.args().get("position") instanceof Map<?,?> pos ? position(pos,owner,target,values,entry) : null;
                    RuleMobActions.run(block.type(),block.args(),key -> entity(key,owner,target,values,entry),point,
                        key -> itemStack(key,owner,target,values),entity("owner",owner,target,values,entry),
                        raw -> RuleExpressions.textValue(raw,objectValues(owner,target,brokenBlock,heldTool,values,entry,lists),
                            n -> number(n,owner,target,lists,values,entry)),
                        raw -> RuleExpressions.numberValue(raw,n -> number(n,owner,target,lists,values,entry),
                            objectValues(owner,target,brokenBlock,heldTool,values,entry,lists)));
                }
                case RuleInventory.DROP -> {
                    double amount = RuleExpressions.numberValue(block.args().get("amount"),
                        n -> number(n,owner,target,lists,values,entry),
                        objectValues(owner,target,brokenBlock,heldTool,values,entry,lists));
                    if (values.lists().get("items") instanceof DropList<?> drops && Double.isFinite(amount) && amount == Math.rint(amount)
                        && amount >= 1 && amount <= 64)
                        drops.addDrops(RuleInventory.material(block.args().get("material")),(int)amount);
                }
                case RuleInventory.GIVE, RuleInventory.EXCHANGE, RuleInventory.TAKE -> {
                    var player = target instanceof org.bukkit.entity.Player selected ? selected : null;
                    boolean success = RuleInventory.run(block.type(),block.args(),player,
                        values.inputs().get("opened-container"),v -> RuleExpressions.numberValue(v,
                            n -> number(n,owner,target,lists,values,entry),
                            objectValues(owner,target,brokenBlock,heldTool,values,entry,lists)));
                    values.variables().set(block.text("result"),RuleVariables.bool(success));
                }
                case RulePlayerMovement.ACTION -> RulePlayerMovement.start(owner,
                    selectPlayer(block.args().get("player"),owner,target,values),
                    position((Map<?,?>)block.args().get("position"),owner,target,values,entry));
                case "place-workshop-block", "flash-lamp", "bounce-player", WorkshopFloor.ACTION, "switch-stage-lamp-on", "switch-stage-lamp-off", RuleWorldActions.PLANT_PLOT, RuleWorldActions.DROP_ITEM, RuleFlames.ACTION -> {
                    var at = block.args().get("position") instanceof Map<?,?> position
                        ? position(position,owner,target,values,entry) : null;
                    var actor = entity("current".equals(block.args().get("who")) ? "player" : "owner",owner,target,values,entry);
                    var origin = eventPoint(values,"location");
                    RuleWorldActions.run(block.type(),block.args(),actor,at,
                        origin != null ? origin.world() : actor == null ? null : actor.getWorld().getUID(),
                         raw -> RuleExpressions.numberValue(raw,n -> number(n,owner,target,lists,values,entry),
                             objectValues(owner,target,brokenBlock,heldTool,values,entry,lists)),
                         raw -> RuleExpressions.textValue(raw,
                             objectValues(owner,target,brokenBlock,heldTool,values,entry,lists),
                             operand -> number(operand,owner,target,lists,values,entry)));
                }
                case "play-sound", "show-particles" -> RuleSignals.run(block.type(), block.args(),
                    entity("owner",owner,target,values,entry),
                    position((Map<?,?>)block.args().get("position"),owner,target,values,entry),
                    raw -> RuleExpressions.textValue(raw,
                        objectValues(owner,target,brokenBlock,heldTool,values,entry,lists),
                        operand -> number(operand,owner,target,lists,values,entry)));
                case "give-effect" -> {
                    var objects = objectValues(owner,target,brokenBlock,heldTool,values,entry,lists);
                    RuleExpressions.NumberLookup numbers = operand -> number(operand,owner,target,lists,values,entry);
                    String effect = RuleEffectNames.sharedName(RuleExpressions.textValue(block.args().get("effect"),objects,numbers));
                    double level = RuleExpressions.numberValue(block.args().get("level"),numbers,objects);
                    double duration = RuleExpressions.numberValue(block.args().get("duration"),numbers,objects);
                    if (effect != null && RuleEffectNames.validNumber(level,1,3) && RuleEffectNames.validNumber(duration,1,30))
                        host.giveEffect(target,effect,(int)level,(int)duration);
                }
                case "plant-flower" -> {
                    var point=position((Map<?,?>)block.args().get("position"),owner,target,values,entry);
                    if (point != null) {
                        String flower = RuleFlowers.id(RuleExpressions.textValue(block.args().get("flower"),
                            objectValues(owner,target,brokenBlock,heldTool,values,entry,lists),
                            raw -> number(raw,owner,target,lists,values,entry)),false);
                        if (flower != null) host.plant(owner,flower,point);
                    }
                }
                case "cancel-hit" -> { if (values.damage() != null) values.damage().cancel().run(); }
                case "deal-damage" -> {
                    if (values.damage() != null) {
                        double amount=RuleExpressions.numberValue(block.args().get("hearts"),v -> number(v,owner,target,lists,values,entry),
                            objectValues(owner,target,brokenBlock,heldTool,values,entry,lists));
                        if (Double.isFinite(amount) && amount > 0) values.damage().toDamager().accept(amount);
                    }
                }
                case "scale-entry-count" -> {
                    if (entry != null && entry.scale() != null) entry.scale().accept(block.number("factor"));
                }
                case "for-each-nearby-player" -> {
                    var players = new java.util.ArrayList<P>();
                    host.nearby(owner,block.number("radius")).forEach(players::add);
                    each(0,players.size(),i -> execute(block.children(),owner,players.get(i),
                        brokenBlock,heldTool,multiplier,lists,values,entry,fuel));
                }
                case "if-player-hurt" -> {
                    if (host.hurt(target)) execute(block.children(), owner, target, brokenBlock, heldTool, multiplier, lists,values,entry,fuel);
                }
                case "heal" -> {
                    double hearts = RuleExpressions.numberValue(block.args().get("hearts"),v -> number(v,owner,target,lists,values,entry),
                            objectValues(owner,target,brokenBlock,heldTool,values,entry,lists));
                    if (!Double.isFinite(hearts) || hearts <= 0) break;
                    String who = block.text("who");
                    if (!Set.of("owner","current").contains(who) &&
                        entity(who,owner,target,values,entry) instanceof org.bukkit.entity.LivingEntity recipient) {
                        RuleMobActions.heal(recipient,hearts);
                    } else if ("owner".equals(who) || "current".equals(who) || TypedProcedures.isAlias(who)) {
                        P recipient = selectPlayer(who,owner,target,values);
                        if (recipient != null) host.healExact(recipient,hearts);
                    }
                }
                case "say" -> host.message(target,message(block.args().get("message"),owner,target,brokenBlock,heldTool,lists,values,entry));
                case "if-ore" -> {
                    if (ConsumableScriptBlocks.matches("#ore", brokenBlock)) execute(block.children(), owner, target, brokenBlock, heldTool, multiplier, lists,values,entry,fuel);
                }
                case "if-expression" -> {
                    var branch = condition((Map<?,?>)block.args().get("test"),owner,target,brokenBlock,heldTool,lists,values,entry)
                        ? block.children() : block.otherwise();
                    execute(branch,owner,target,brokenBlock,heldTool,multiplier,lists,values,entry,fuel);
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
                default -> extensions.run(block,target,raw -> RuleExpressions.textValue(raw,
                    objectValues(owner,target,brokenBlock,heldTool,values,entry,lists),
                    reporter -> number(reporter,owner,target,lists,values,entry)));
            }
            } catch (Paused paused) {
                int next = index + 1;
                if (next < blocks.size()) paused.remaining.add(() -> execute(blocks.subList(next,blocks.size()),
                    owner,target,brokenBlock,heldTool,multiplier,lists,values,entry,fuel));
                throw paused;
            }
        }
    }
}

/*
 * STEMCraft - Minecraft Plugin
 * Copyright (C) 2026 James Collins
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package dev.stemcraft.service.rules;

import dev.stemcraft.service.PlayerGroundContact;

import dev.stemcraft.api.service.rules.RuleBlock;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.editor.WebViewField;
import dev.stemcraft.api.service.rules.ConsumableScripts;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Projectile;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.block.BlockFace;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.EventPriority;
import org.bukkit.block.Block;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Runs consume-triggered ScriptBlocks and owns their timers and event state. */
final class ConsumableScriptProfile implements ConsumableScripts {
    private static final String TASK = "rules:consumables:tick";
    private final STEMCraftAPI api;
    private record Timer(int expires, int next, int step, List<RuleBlock> blocks, Activation scope) { }
    private record EventRule(int expires, String event, String block, String tool, List<RuleBlock> blocks, Activation scope) { }
    private final Map<UUID,List<EventRule>> eventRules = new HashMap<>();
    private record MiningRule(int expires, String block, String tool, List<RuleBlock> blocks, Activation scope) { }
    private record EndRule(int expires, List<RuleBlock> blocks, Activation scope) { }
    private record Activation(UUID owner, UUID world, Object identity, RuleVariables variables, List<EndRule> endings) { }
    private static final int MAX_ACTIVE_RULES = 8;
    private final Map<UUID, List<Timer>> timers = new HashMap<>();
    private final Map<UUID, List<MiningRule>> miningRules = new HashMap<>();
    private final Map<UUID, List<EndRule>> endRules = new HashMap<>();
    private Activation activation;
    private record FlowerBudget(int window,int count) { }
    private final Map<UUID,FlowerBudget> flowers = new HashMap<>();
    private final Map<UUID,Integer> nextWalk = new HashMap<>();
    private boolean returningDamage;
    private final Map<Player, Double> pendingHeals = new HashMap<>();
    private class PlayerHost implements ConsumableScriptInterpreter.Host<Player> {
            public void bindEnd(Player owner, int seconds, List<RuleBlock> children) {
                var current = activation;
                if (current == null || !current.owner().equals(owner.getUniqueId()) || seconds < 1
                    || current.endings().size() >= MAX_ACTIVE_RULES) return;
                current.endings().add(new EndRule(Bukkit.getCurrentTick() + seconds * 20,
                    children, current));
            }
            public void bindEvent(Player owner, String event, int seconds, List<RuleBlock> children) {
                bind(owner,event,seconds,"#any","#any",children);
            }
            public void bindDropEvent(Player owner,int seconds,String block,String tool,List<RuleBlock> children) {
                bind(owner,"on-item-drops",seconds,block,tool,children);
            }
            private void bind(Player owner,String event,int seconds,String block,String tool,List<RuleBlock> children) {
                var scope = activeScope(owner);
                if (scope == null) return;
                var active = eventRules.computeIfAbsent(scope.owner(), ignored -> new ArrayList<>());
                if (active.size() >= MAX_ACTIVE_RULES) active.removeFirst();
                active.add(new EventRule(Bukkit.getCurrentTick() + seconds * 20,event,block,tool,children,scope));
            }
            public void timer(Player owner, int seconds, int every, List<RuleBlock> children) {
                timerTicks(owner,seconds,every * 20,children);
            }
            @Override
            public void timerTicks(Player owner,int seconds,int ticks,List<RuleBlock> children) {
                var scope = activeScope(owner);
                if (scope == null) return;
                int now = Bukkit.getCurrentTick();
                var active = timers.computeIfAbsent(scope.owner(), ignored -> new ArrayList<>());
                if (active.size() >= MAX_ACTIVE_RULES) active.removeFirst();
                active.add(new Timer(now + seconds * 20, now + ticks, ticks, children,scope));
            }
            public void mining(Player owner, int seconds, List<RuleBlock> children) {
                mining(owner, seconds, "#any", children);
            }
            public void mining(Player owner, int seconds, String tool, List<RuleBlock> children) {
                mining(owner,seconds,"#any",tool,children);
            }
            public void mining(Player owner, int seconds, String block, String tool, List<RuleBlock> children) {
                var scope = activeScope(owner);
                if (scope == null) return;
                var active = miningRules.computeIfAbsent(scope.owner(), ignored -> new ArrayList<>());
                if (active.size() >= MAX_ACTIVE_RULES) active.removeFirst();
                active.add(new MiningRule(Bukkit.getCurrentTick() + seconds * 20, block, tool, children,scope));
            }
            public Iterable<Player> nearby(Player owner, int radius) {
                if (!usable(owner)) return List.of();
                Location centre = owner.getLocation();
                return centre.getNearbyPlayers(radius).stream()
                    .filter(other -> !owner.equals(other) && usable(other)
                        && other.getLocation().distanceSquared(centre) <= radius * radius)
                    .limit(24).toList();
            }
            public Iterable<Player> playersNear(Player owner, Player target, Map<?,?> query) {
                Map<?,?> pos = (Map<?,?>)query.get("position");
                Player player = "player".equals(pos.get("kind")) ? target : owner;
                if (!usable(player)) return List.of();
                var world = pos.get("world") instanceof UUID id ? Bukkit.getWorld(id) : owner.getWorld();
                if (world == null) return List.of();
                Location centre = "coordinates".equals(pos.get("kind")) ? new Location(world,
                    ((Number)pos.get("x")).doubleValue(), ((Number)pos.get("y")).doubleValue(),
                    ((Number)pos.get("z")).doubleValue()) : player.getLocation();
                int radius = ((Number)query.get("radius")).intValue();
                boolean exclude = Boolean.TRUE.equals(query.get("exclude-owner"));
                return centre.getNearbyPlayers(radius).stream().filter(other -> usable(other)
                    && (!exclude || !owner.equals(other)) && other.getLocation().distanceSquared(centre) <= radius * radius)
                    .limit(24).toList();
            }
            public String playerName(Player player) { return player == null ? null : player.getName(); }
            public Iterable<Player> onlinePlayers() { return List.copyOf(Bukkit.getOnlinePlayers()); }
            public Iterable<Player> playersInWorld(String name) { return RuleWorlds.players(RuleWorlds.loaded(name)); }
            public Iterable<Player> playersInWorldOf(Player player) { return player == null ? List.of() : RuleWorlds.players(player.getWorld()); }
            public boolean canMessagePlayer(Player player) { return player != null && player.isOnline(); }
            public void warning(String message) { Bukkit.getLogger().warning(message); }
            public int itemCount(Player player, String material) { return inventoryItemCount(player, material); }
            public String heldItem(Player player, String hand) {
                if (!usable(player)) return "minecraft:air";
                var inventory = player.getInventory();
                ItemStack stack = "off".equals(hand) ? inventory.getItemInOffHand() : inventory.getItemInMainHand();
                return itemIdentifier(stack);
            }
            public String worldText(Player player, String property) {
                if (!usable(player)) return "";
                var world = player.getWorld();
                return switch (property) {
                    case "name" -> world.getName();
                    case "dimension" -> switch (world.getEnvironment()) {
                        case NORMAL -> "minecraft:overworld";
                        case NETHER -> "minecraft:the_nether";
                        case THE_END -> "minecraft:the_end";
                        default -> world.getKey().asString();
                    };
                    case "biome" -> player.getLocation().getBlock().getBiome().getKey().asString();
                    case "weather" -> world.isThundering() ? "thunder" : world.hasStorm() ? "rain" : "clear";
                    default -> "";
                };
            }
            public double worldTime(Player player) { return usable(player) ? player.getWorld().getTime() : Double.NaN; }
            public RulePositions.Point position(Player player) { return usable(player) ? point(player.getLocation()) : null; }
            public org.bukkit.entity.LivingEntity spawnMobResult(Player player,String mob,RulePositions.Point point) { return RuleMobSpawns.spawn(player,mob,point); }
            public void giveEffect(Player player,String effect,int level,int seconds) {
                if (!usable(player)) return;
                var type = RuleEffectNames.sharedType(effect);
                if (type != null) player.addPotionEffect(new PotionEffect(type,seconds*20,level-1));
            }
            public void plant(Player player,String flower,RulePositions.Point point) { plantAt(player,flower,point); }
            public double health(Player player) { return usable(player) ? player.getHealth() / 2 : Double.NaN; }
            public double maxHealth(Player player) {
                if (!usable(player)) return Double.NaN;
                var max = player.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
                return max == null ? Double.NaN : max.getValue() / 2;
            }
            public boolean hurt(Player player) {
                var max = player.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
                return usable(player) && max != null && player.getHealth() < max.getValue();
            }
            public void heal(Player player,int hearts) { healExact(player,hearts); }
            public void healExact(Player player,double hearts) {
                if (hurt(player)) pendingHeals.merge(player,hearts,Math::max);
            }
            public void message(Player player, String message) { if (usable(player)) player.sendMessage(Component.text(message)); }
            public void message(Player player,String message,String style) {
                if (!canMessagePlayer(player)) return;
                switch (style) {
                    case "success" -> api.messages().success(player,message);
                    case "warning" -> api.messages().warn(player,message);
                    case "error" -> api.messages().error(player,message);
                    default -> message(player,message);
                }
            }
    }

    private final PlayerHost playerHost = new PlayerHost();
    private final PlayerHost sessionHost = new PlayerHost() {
        @Override public void message(Player player,String message) {
            if (canMessagePlayer(player)) player.sendMessage(Component.text(message));
        }
    };
    private final ConsumableScriptInterpreter<Player> interpreter = new ConsumableScriptInterpreter<>(playerHost);

    void runShared(Player actor, List<RuleBlock> program, Map<String,Object> inputs,
                   RuleVariables variables,boolean session,ConsumableScriptInterpreter.Extension<Player> extensions) {
        if (actor != null && (session ? !actor.isOnline() : !usable(actor))) return;
        var damage = inputs.get("damage") instanceof org.bukkit.event.entity.EntityDamageEvent hit
            ? new ConsumableScriptInterpreter.Damage(
                inputs.get("damager") instanceof Player ? "player" : inputs.containsKey("damager") ? "mob" : "",
                inputs.get("damager") instanceof org.bukkit.entity.Entity entity ? entity.getName() : null,
                hit.getFinalDamage()/2, () -> hit.setCancelled(true), amount -> {},
                hit.getCause().name().toLowerCase(Locale.ROOT)) : null;
        Map<String,List<ConsumableScriptInterpreter.Entry<Player>>> lists = new java.util.HashMap<>();
        if (inputs.get("blocks") instanceof List<?> snapshots) {
            lists.put("blocks",snapshots.stream().filter(RuleWorldActions.BlockSnapshot.class::isInstance)
                .map(RuleWorldActions.BlockSnapshot.class::cast)
                .map(snapshot -> ConsumableScriptInterpreter.Entry.<Player>block(snapshot.material(),point(snapshot.location())))
                .toList());
        }
        if (inputs.get("items") instanceof List<?> raw) {
            @SuppressWarnings("unchecked") var items = (List<org.bukkit.inventory.ItemStack>)raw;
            lists.put("items",stackDrops(items));
        }
        try {
            new ConsumableScriptInterpreter<>(session ? sessionHost : playerHost,extensions).runEvent(program,actor,actor,
                new ConsumableScriptInterpreter.EventValues<>(lists,
                    inputs.get("from") instanceof Location from ? point(from) : null,
                    inputs.get("to") instanceof Location to ? point(to) : null,
                    damage,variables,inputs),variables);
        } finally {
            // Persistent variables must not retain live item mutations past the event.
            if (session) variables.detachEventLists();
        }
    }

    static <P> ConsumableScriptInterpreter.DropList<P> stackDrops(List<org.bukkit.inventory.ItemStack> items) {
        var drops = new ConsumableScriptInterpreter.DropList<P>(items::clear,items::add,
            added -> items.removeIf(candidate -> candidate == added));
        for (var stack : List.copyOf(items)) {
            drops.add(new ConsumableScriptInterpreter.Entry<>(null,stack.getType().getKey().asString(),stack::getAmount,
                factor -> stack.setAmount(Math.min(stack.getMaxStackSize(),stack.getAmount()*factor)),null,null,
                amount -> {
                    boolean pending = items.stream().anyMatch(item -> item == stack);
                    if (!pending) return;
                    if (amount == 0) items.removeIf(item -> item == stack);
                    else stack.setAmount(Math.min(stack.getMaxStackSize(),amount));
                }));
        }
        return drops;
    }

    ConsumableScriptProfile(STEMCraftAPI api) { this.api = api; }

    int inventoryItemCount(Player player, String selection) {
        if (!usable(player) || selection == null) return 0;
        String input = selection.trim().toLowerCase(Locale.ROOT);
        final String identifier;
        if (input.startsWith("stemcraft:")) identifier = customItemIdentifier(input);
        else {
            Material type = Material.matchMaterial(input);
            if (type == null || airMaterial(type)) return 0;
            identifier = type.getKey().asString();
        }
        var inventory = player.getInventory();
        int count = countOf(inventory.getItemInOffHand(), identifier);
        for (ItemStack stack : inventory.getStorageContents()) count += countOf(stack, identifier);
        return count;
    }

    private int countOf(ItemStack stack, String identifier) {
        return stack != null && identifier.equals(itemIdentifier(stack)) ? stack.getAmount() : 0;
    }

    private static String customItemIdentifier(String id) {
        return "stemcraft:" + id.substring(id.indexOf(':') + 1).toLowerCase(Locale.ROOT).replace('-', '_');
    }

    String itemIdentifier(ItemStack stack) {
        if (stack == null || airMaterial(stack.getType())) return "minecraft:air";
        String custom = api.items().getCustomItemId(stack);
        return custom == null ? stack.getType().getKey().asString() : customItemIdentifier(custom);
    }

    private static boolean airMaterial(Material type) {
        return type == Material.AIR || type == Material.CAVE_AIR || type == Material.VOID_AIR;
    }

    void enable() {
        api.events().register(PlayerQuitEvent.class, event -> clearTimedRules(event.getPlayer()));
        api.events().register(PlayerDeathEvent.class, event -> clearTimedRules(event.getEntity()));
        api.events().register(PlayerChangedWorldEvent.class, event -> clearTimedRules(event.getPlayer()));
        api.events().register(PlayerMoveEvent.class,this::onWalk,EventPriority.MONITOR,true);
        api.events().register(EntityDamageByEntityEvent.class,this::onDamage,EventPriority.HIGHEST,true);
        api.events().register(EntityExplodeEvent.class,
            event -> onExplosion(event.getLocation(),event.blockList()),EventPriority.MONITOR,true);
        api.events().register(BlockExplodeEvent.class,
            event -> onExplosion(event.getBlock().getLocation(),event.blockList()),EventPriority.MONITOR,true);
        api.tasks().repeating(TASK, 1L, 1L, this::tickTimedRules);
    }

    void disable() {
        api.tasks().cancel(TASK);
        timers.clear();
        eventRules.clear();
        nextWalk.clear();
        flowers.clear();
        miningRules.clear();
        endRules.clear();
        activation = null;
        pendingHeals.clear();
    }

    @Override public @NotNull String id() { return ID; }
    @Override public @NotNull WebViewField editor(Object abilities) { return ConsumableScriptBlocks.editor(abilities); }
    @Override public @NotNull WebViewField editor(Object abilities, String consumeLabel) {
        return ConsumableScriptBlocks.editor(abilities,consumeLabel);
    }
    @Override public @NotNull String duration(Object abilities) { return ConsumableScriptBlocks.duration(abilities); }
    @Override public void save(Map<String, Object> item, Object blocks, Object duration) {
        ConsumableScriptBlocks.saveEditor(item, blocks, duration);
    }
    @Override public void applyStarter(Map<String, Object> item, String starter) {
        ConsumableScriptBlocks.save(item, ConsumableScriptBlocks.starter(starter));
    }
    @Override public boolean supports(String action) {
        return ConsumableScriptBlocks.PROGRAM.equals(action) || ConsumableScriptBlocks.legacy(action);
    }
    @Override public @NotNull Program<Player> compile(Source source) {
        if (!supports(source.action())) throw new IllegalArgumentException("Unknown consumable ScriptBlocks action: " + source.action());
        List<RuleBlock> blocks;
        try {
            blocks = ConsumableScriptBlocks.actionProgram(source.action(), source.data());
        } catch (ConsumableScriptBlocks.InvalidContext error) {
            // A saved script can contain an editor warning. Never partially execute it.
            return owner -> {
                if (usable(owner)) owner.sendMessage(Component.text("ScriptBlocks stopped: " + error.getMessage()));
            };
        }
        Object identity = source.identity() == null ? blocks : source.identity();
        return owner -> {
            if (!usable(owner)) return;
            var previous = activation;
            var current = new Activation(owner.getUniqueId(), owner.getWorld().getUID(), identity, new RuleVariables(), new ArrayList<>());
            // A repeated use of the same item action renews its effect with fresh variables.
            // Other item actions, even ones with identical blocks, keep their own scopes.
            removeRenewed(timers.get(current.owner()), rule -> rule.scope().identity().equals(identity));
            removeRenewed(eventRules.get(current.owner()), rule -> rule.scope().identity().equals(identity));
            removeRenewed(miningRules.get(current.owner()), rule -> rule.scope().identity().equals(identity));
            removeRenewed(endRules.get(current.owner()), rule -> rule.scope().identity().equals(identity));
            activation = current;
            try {
                interpreter.run(blocks, owner, owner, "", "", ignored -> { }, current.variables());
            } finally {
                activation = previous;
            }
            if (usable(owner) && current.world().equals(owner.getWorld().getUID()) && !current.endings().isEmpty()) {
                var active = endRules.computeIfAbsent(current.owner(), ignored -> new ArrayList<>());
                for (var ending : current.endings()) {
                    if (active.size() >= MAX_ACTIVE_RULES) active.removeFirst();
                    active.add(ending);
                }
            }
            flushHealing();
        };
    }

    private static <T> void removeRenewed(List<T> rules, java.util.function.Predicate<T> matching) {
        if (rules != null) rules.removeIf(matching);
    }

    private Activation activeScope(Player player) {
        var scope = activation;
        return scope != null && scope.owner().equals(player.getUniqueId()) ? scope : null;
    }

    private void clearTimedRules(Player player) {
        timers.remove(player.getUniqueId());
        eventRules.remove(player.getUniqueId());
        nextWalk.remove(player.getUniqueId());
        flowers.remove(player.getUniqueId());
        miningRules.remove(player.getUniqueId());
        endRules.remove(player.getUniqueId());
        if (activation != null && activation.owner().equals(player.getUniqueId())) {
            activation.endings().clear();
            activation = null;
        }
        pendingHeals.remove(player);
    }

    private static boolean usable(Player player) {
        return player != null && player.isOnline() && !player.isDead() && player.getGameMode() != org.bukkit.GameMode.SPECTATOR;
    }

    @Override
    public int blockDropMultiplier(@NotNull Player player, @NotNull Material block, @NotNull Material tool) {
        List<MiningRule> active = miningRules.get(player.getUniqueId());
        if (active == null || !usable(player)) return 1;
        int now = Bukkit.getCurrentTick();
        int[] factor = {1};
        for (MiningRule rule : active) {
            if (rule.expires() - now > 0 && ConsumableScriptBlocks.matches(rule.block(), block.name())
                && ConsumableScriptBlocks.matches(rule.tool(), tool.name()))
                interpreter.run(rule.blocks(), player, player, block.name(), tool.name(),
                    number -> factor[0] = Math.max(factor[0], number), rule.scope().variables());
        }
        return factor[0];
    }

    private static RulePositions.Point point(Location loc) { return RulePositions.Point.of(loc); }

    private void onWalk(PlayerMoveEvent event) {
        Player player=event.getPlayer();
        if (event instanceof PlayerTeleportEvent || !eventRules.containsKey(player.getUniqueId())
            || !event.hasChangedBlock() || !PlayerGroundContact.reportedGrounded(player) || player.isInsideVehicle() || player.isFlying()
            || (event.getFrom().getBlockX()==event.getTo().getBlockX() && event.getFrom().getBlockZ()==event.getTo().getBlockZ())) return;
        int tick=Bukkit.getCurrentTick();
        if (tick-nextWalk.getOrDefault(player.getUniqueId(),tick) < 0) return;
        nextWalk.put(player.getUniqueId(),tick+3);
        runEvent(player,"on-walk",new ConsumableScriptInterpreter.EventValues<>(Map.of(),point(event.getFrom()),point(event.getTo()),null));
    }

    private void plantAt(Player player,String flower,RulePositions.Point point) {
        if (!usable(player) || !point.belongsTo(player.getWorld())) return;
        Location loc = new Location(player.getWorld(),point.x(),point.y(),point.z());
        var world=player.getWorld();
        if (loc.getBlockY() <= world.getMinHeight() || loc.getBlockY() >= world.getMaxHeight()
            || loc.distanceSquared(player.getLocation()) > 256 || !world.isChunkLoaded(loc.getBlockX() >> 4,loc.getBlockZ() >> 4)) return;
        Material material=Material.matchMaterial(flower);
        if (material == null) return;
        Block place=loc.getBlock(), ground=place.getRelative(BlockFace.DOWN);
        if (!place.getType().isAir() || !place.canPlace(material.createBlockData())) return;
        int tick=Bukkit.getCurrentTick();
        var budget=flowers.get(player.getUniqueId());
        int count=budget == null || tick-budget.window() >= 20 ? 0 : budget.count();
        if (count >= 4) return;
        flowers.put(player.getUniqueId(),new FlowerBudget(count == 0 ? tick : budget.window(),count+1));
        BlockPlaceEvent check = new BlockPlaceEvent(place,place.getState(),ground,new ItemStack(material),player,true,EquipmentSlot.HAND);
        Bukkit.getPluginManager().callEvent(check);
        if (!check.isCancelled() && check.canBuild() && place.getType().isAir()) place.setType(material,true);
    }

    private void onDamage(EntityDamageByEntityEvent event) {
        if (returningDamage || !(event.getEntity() instanceof Player wearer)
            || !eventRules.containsKey(wearer.getUniqueId()) || event.getFinalDamage() <= 0) return;
        var raw=event.getDamager();
        if (raw instanceof Projectile projectile && projectile.getShooter() instanceof org.bukkit.entity.Entity shooter) raw=shooter;
        if (!(raw instanceof LivingEntity source) || raw.equals(wearer) || (!(raw instanceof Player) && !(raw instanceof Mob))) return;
        var amount=new double[]{0};
        Component customName = source.customName();
        String name = raw instanceof Player player ? player.getName() : customName == null
            ? source.getType().getKey().getKey()
            : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(customName);
        var values=new ConsumableScriptInterpreter.Damage(raw instanceof Player ? "player" : "mob",name,
            event.getFinalDamage()/2.0, () -> event.setCancelled(true), hearts -> amount[0] = Math.max(amount[0],Math.min(hearts,512)));
        runEvent(wearer,"on-damage",new ConsumableScriptInterpreter.EventValues<>(Map.of(),null,null,values,new RuleVariables(),Map.of("damager-location",source.getLocation(),"damager",source)));
        if (amount[0] > 0) api.tasks().runLater(1L,() -> {
            if (!usable(wearer) || !source.isValid() || source.isDead() || source.getWorld()!=wearer.getWorld()
                || source.getLocation().distanceSquared(wearer.getLocation())>128*128) return;
            returningDamage=true;
            try { source.damage(amount[0]*2,wearer); } finally { returningDamage=false; }
        });
    }

    private void onExplosion(Location centre, List<Block> blocks) {
        if (eventRules.isEmpty() || blocks.isEmpty()) return;
        var snapshots = blocks.stream().limit(24)
            .map(block -> ConsumableScriptInterpreter.Entry.<Player>block(block.getType().name(),point(block.getLocation()))).toList();
        for (Player player : centre.getNearbyPlayers(16)) {
            if (usable(player) && player.getLocation().distanceSquared(centre) <= 256)
                runEvent(player,"on-explosion",Map.of("blocks",snapshots));
        }
    }

    @Override
    public boolean tracksBlockBreak(@NotNull Player player) {
        List<EventRule> rules = eventRules.get(player.getUniqueId());
        if (rules == null || !usable(player)) return false;
        int now = Bukkit.getCurrentTick();
        return rules.stream().anyMatch(rule -> rule.expires() - now > 0 && rule.event().equals("on-item-drops"));
    }

    @Override
    public void blockBrokenWithoutDrops(@NotNull Player player, @NotNull Material block, @NotNull Material tool) {
        blockBrokenWithoutDrops(player,block,tool,null,null);
    }

    @Override
    public void blockBrokenWithoutDrops(@NotNull Player player, @NotNull Material block, @NotNull Material tool,
                                        Location location, ItemStack toolStack) {
        if (tracksBlockBreak(player)) runBreakRules(player,block,tool,List.of(),ignored -> {}, location, toolStack);
    }

    @Override
    public int blockDrops(@NotNull BlockDropItemEvent event, @NotNull Material tool) {
        return blockDrops(event,tool,null);
    }

    @Override
    public int blockDrops(@NotNull BlockDropItemEvent event,@NotNull Material tool,ItemStack toolStack) {
        Player player = event.getPlayer();
        Material block = event.getBlockState().getType();
        int[] bulk = {blockDropMultiplier(player,block,tool)};
        if (!tracksBlockBreak(player)) return bulk[0];
        boolean[] suppressed = {false};
        var items = new ConsumableScriptInterpreter.DropList<Player>(() -> {
            event.getItems().clear();
            suppressed[0] = true;
        });
        for (var item : event.getItems()) {
            java.util.function.IntConsumer setter = amount -> {
                if (!event.getItems().contains(item)) return;
                if (amount == 0) {
                    event.getItems().remove(item);
                    items.removeIf(entry -> entry.setAmount() != null && entry.quantity() == 0);
                } else {
                    var stack = item.getItemStack().clone();
                    stack.setAmount(Math.min(stack.getMaxStackSize(),amount));
                    item.setItemStack(stack);
                }
            };
            items.add(new ConsumableScriptInterpreter.Entry<>(null,item.getItemStack().getType().name(),
                () -> event.getItems().contains(item) ? item.getItemStack().getAmount() : 0,
                factor -> setter.accept(item.getItemStack().getAmount() * factor),point(item.getLocation()),null,setter));
        }
        runBreakRules(player,block,tool,items,n -> bulk[0] = Math.max(bulk[0],n),event.getBlockState().getLocation(),toolStack);
        return suppressed[0] ? 0 : bulk[0];
    }

    private void runBreakRules(Player player, Material block, Material tool, List<ConsumableScriptInterpreter.Entry<Player>> items,
                               java.util.function.IntConsumer bulk, Location location, ItemStack toolStack) {
        var inputs = new java.util.LinkedHashMap<String,Object>();
        if (location != null) inputs.put("block-location",location);
        Location holder = !tool.isAir() ? player.getLocation() : null;
        if (holder != null) inputs.put("tool-location",holder);
        if (toolStack != null) inputs.put("tool-stack",toolStack);
        var values = Map.of("blocks",List.of(ConsumableScriptInterpreter.Entry.<Player>block(block.name(),RulePositions.Point.of(location))),"items",items);
        int now = Bukkit.getCurrentTick();
        for (EventRule rule : List.copyOf(eventRules.getOrDefault(player.getUniqueId(),List.of()))) {
            if (rule.expires() - now > 0 && rule.event().equals("on-item-drops")
                && ConsumableScriptBlocks.matches(rule.block(),block.name()) && ConsumableScriptBlocks.matches(rule.tool(),tool.name())) {
                var scope = rule.scope().variables();
                try {
                    interpreter.runEvent(rule.blocks(),player,values,block.name(),tool.name(),bulk,Map.copyOf(inputs),scope);
                } finally {
                    scope.detachEventLists();
                }
            }
        }
        flushHealing();
    }

    private void runEvent(Player player, String event, Map<String,List<ConsumableScriptInterpreter.Entry<Player>>> values) {
        runEvent(player,event,new ConsumableScriptInterpreter.EventValues<>(values,null,null,null));
    }

    private void runEvent(Player player, String event, ConsumableScriptInterpreter.EventValues<Player> values) {
        List<EventRule> active = eventRules.get(player.getUniqueId());
        if (active == null || !usable(player)) return;
        int now = Bukkit.getCurrentTick();
        for (EventRule rule : List.copyOf(active))
            if (rule.expires() - now > 0 && rule.event().equals(event)) interpreter.runEvent(rule.blocks(),player,player,values,rule.scope().variables());
        flushHealing();
    }

    private void tickTimedRules() {
        if (timers.isEmpty() && miningRules.isEmpty() && eventRules.isEmpty() && endRules.isEmpty()) return;
        int now = Bukkit.getCurrentTick();
        eventRules.values().forEach(list -> list.removeIf(rule -> rule.expires() - now <= 0));
        eventRules.values().removeIf(List::isEmpty);
        miningRules.values().forEach(list -> list.removeIf(rule -> rule.expires() - now <= 0));
        miningRules.values().removeIf(List::isEmpty);
        // Actions may synchronously cancel this or another activation.
        for (UUID playerId : List.copyOf(timers.keySet())) {
            Player owner = Bukkit.getPlayer(playerId);
            var active = timers.get(playerId);
            if (active == null) continue;
            if (!usable(owner)) {
                timers.remove(playerId);
                continue;
            }
            for (Timer timer : List.copyOf(active)) {
                if (timers.get(playerId) != active) break;
                int index = active.indexOf(timer);
                if (index < 0) continue;
                if (timer.expires() - now < 0) active.remove(index);
                else if (timer.next() - now <= 0) {
                    active.set(index, new Timer(timer.expires(), now + timer.step(), timer.step(), timer.blocks(), timer.scope()));
                    interpreter.run(timer.blocks(), owner, owner, "", "", ignored -> { }, timer.scope().variables());
                }
            }
        }
        timers.values().removeIf(List::isEmpty);
        tickEndRules(now);
        flushHealing();
    }

    private void tickEndRules(int now) {
        // Detach expiry work before running actions, which can trigger lifecycle events.
        Map<UUID,List<EndRule>> due = new HashMap<>();
        for (var entry : endRules.entrySet()) {
            entry.getValue().removeIf(rule -> {
                if (rule.expires() - now > 0) return false;
                due.computeIfAbsent(entry.getKey(), ignored -> new ArrayList<>()).add(rule);
                return true;
            });
        }
        endRules.values().removeIf(List::isEmpty);
        for (var entry : due.entrySet()) {
            Player owner = Bukkit.getPlayer(entry.getKey());
            for (var rule : entry.getValue()) {
                if (!usable(owner) || !rule.scope().world().equals(owner.getWorld().getUID())) continue;
                interpreter.run(rule.blocks(), owner, owner, "", "", ignored -> { }, rule.scope().variables());
            }
        }
    }

    private void flushHealing() {
        if (pendingHeals.isEmpty()) return;
        Map<Player, Double> ready = new HashMap<>(pendingHeals);
        pendingHeals.clear();
        ready.forEach((player, hearts) -> {
            var maximum = player.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
            if (maximum == null || !usable(player) || player.getHealth() >= maximum.getValue()) return;
            var event = new org.bukkit.event.entity.EntityRegainHealthEvent(player, hearts * 2D,
                org.bukkit.event.entity.EntityRegainHealthEvent.RegainReason.CUSTOM);
            Bukkit.getPluginManager().callEvent(event);
            if (!event.isCancelled() && event.getAmount() > 0 && Double.isFinite(event.getAmount()) && usable(player))
                player.setHealth(Math.min(maximum.getValue(), player.getHealth() + event.getAmount()));
        });
    }


}

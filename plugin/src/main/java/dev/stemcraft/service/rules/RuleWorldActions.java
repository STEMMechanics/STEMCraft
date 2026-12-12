package dev.stemcraft.service.rules;

import dev.stemcraft.service.PlayerGroundContact;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.TileState;
import org.bukkit.block.data.Lightable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Small, explicitly located and bounded workshop actions. Never load chunks or bypass the world’s build protections. */
public final class RuleWorldActions {
    public static final String DROP_ITEM = "drop-item-at";
    public static final Set<String> ACTIONS = Set.of(RulePlayerMovement.ACTION,"place-workshop-block", "flash-lamp", "bounce-player", "switch-stage-lamp-on", "switch-stage-lamp-off",WorkshopFloor.ACTION,"plant-workshop-plot",DROP_ITEM,RuleFlames.ACTION);
    static final String PLANT_PLOT = "plant-workshop-plot";
    private static final Set<Material> RESTRICTED_PLACEMENTS = Set.of(
        Material.BARRIER, Material.LIGHT, Material.STRUCTURE_VOID, Material.COMMAND_BLOCK,
        Material.CHAIN_COMMAND_BLOCK, Material.REPEATING_COMMAND_BLOCK, Material.STRUCTURE_BLOCK,
        Material.JIGSAW, Material.TNT, Material.SPAWNER, Material.TRIAL_SPAWNER, Material.VAULT);
    private static final Map<UUID,PlacementBudget> drops = new HashMap<>();
    private static int lastDropPrune;
    private static final Map<UUID,PlacementBudget> placements = new HashMap<>();
    private static final Set<Lamp> flashing = new java.util.HashSet<>();
    private static int lastPrune;

    private record PlacementBudget(int window, int count) {}
    private record Lamp(UUID world, int x, int y, int z) {}
    public record BlockSnapshot(String material, Location location) {}
    private RuleWorldActions() {}

    static List<Map<String,Object>> catalogue(List<String> contexts) {
        return List.of(
            descriptor(DROP_ITEM,"drop item","items",contexts,List.of(
                Map.of("id","material","kind","text","label","","initial","cookie"),
                Map.of("id","amount","kind","number-value","label","count","initial",1,"min",1,"max",64),position("at"))),
            descriptor("place-workshop-block","set block","blocks",contexts,List.of(
                Map.of("id","material","label","","kind","action-message","initial","white_wool"),position("at"))),
            descriptor(RulePlayerMovement.ACTION,"move","target",contexts,List.of(
                Map.of("id","player","kind","action-player","label",""),position("toward"))),
            descriptor("flash-lamp","flash redstone lamp","blocks",contexts,List.of(position("at"))),
            descriptor(RuleFlames.ACTION,"leave a flame","blocks",contexts,List.of(position("at"),
                Map.of("id","seconds","kind","number-value","label","for","initial",2,"min",1,"max",RuleFlames.MAX_SECONDS))),
            descriptor(WorkshopFloor.ACTION,"hide wool block","blocks",contexts,List.of(position("at"),
                Map.of("id","seconds","kind","number","label","for","suffix","sec","min",1,"max",20,"initial",5))),
            descriptor(PLANT_PLOT,"plant","blocks",contexts,List.of(
                Map.of("id","flower","label","","kind","action-message","initial","poppy"),
                position("at"))),
            descriptor("switch-stage-lamp-on","light redstone lamp","blocks",contexts,List.of(position("at"))),
            descriptor("switch-stage-lamp-off","turn off redstone lamp","blocks",contexts,List.of(position("at"))),
            descriptor("bounce-player","bounce","target",contexts,List.of(
                Map.of("id","who","kind","heal-target","label","player","initial","current"),
                Map.of("id","height","kind","number","label","strength","min",1,"max",4,"initial",2))));
    }

    private static Map<String,Object> descriptor(String id, String label, String category, List<String> contexts,
                                                 List<Map<String,Object>> fields) {
        return Map.of("id",id,"label",label,"category",category,"contexts",contexts,"children","","fields",fields);
    }

    private static Map<String,Object> position(String label) {
        return Map.of("id","position","kind","position","label",label);
    }

    public static Map<String,Object> validate(String action,Map<?,?> args,boolean ordinary) {
        if ("bounce-player".equals(action)) {
            String who = String.valueOf(args.get("who"));
            if (!(args.get("height") instanceof Number level) || level.doubleValue() != level.intValue()
                || level.intValue() < 1 || level.intValue() > 4 || !Set.of("current","owner").contains(who))
                throw new IllegalArgumentException("Connect a player and choose a bounce strength from 1 to 4.");
            return Map.of("who",who,"height",level.intValue());
        }
        var at = ordinary ? RulePositions.normalizeItemLocation(args.get("position")) : RulePositions.normalize(args.get("position"));
        if (RulePlayerMovement.ACTION.equals(action)) return Map.of("position",at,
            "player",RulePlayerMovement.playerSource(args.get("player"),ordinary));
        if (RuleFlames.ACTION.equals(action)) return Map.of("position",at,
            "seconds",ordinary ? RuleExpressions.basicNumber(args.get("seconds"))
                : RuleExpressions.numberOperand(args.get("seconds"),(op,reporter,input) -> reporter));
        if (DROP_ITEM.equals(action)) return Map.of("position",at,
            "material",dropId(args.get("material")),
            "amount",RuleExpressions.basicNumber(args.get("amount")));
        if (Set.of("flash-lamp","switch-stage-lamp-on","switch-stage-lamp-off").contains(action)) return Map.of("position",at);
        if (PLANT_PLOT.equals(action)) return Map.of("position",at,"flower",RuleFlowers.source(args.get("flower"),ordinary,true));
        if (WorkshopFloor.ACTION.equals(action)) {
            if (!(args.get("seconds") instanceof Number duration) || duration.doubleValue() != duration.intValue()
                || duration.intValue() < 1 || duration.intValue() > 20)
                throw new IllegalArgumentException("A wool block can be hidden for 1 to 20 seconds.");
            return Map.of("position",at,"seconds",duration.intValue());
        }
        if (!"place-workshop-block".equals(action)) throw new IllegalArgumentException("Unknown block action.");
        Object material;
        if (args.get("material") instanceof String literal) {
            material = placementMaterial(literal);
            if (material == null) throw new IllegalArgumentException("Choose a regular Minecraft block, such as white_wool or stone.");
        } else material = ordinary ? RuleExpressions.basicTextOperand(args.get("material"))
            : RuleExpressions.textOperand(args.get("material"));
        return Map.of("position",at,"material",material);
    }

    static String placementMaterial(String raw) {
        if (raw == null || raw.length() > 80) return null;
        String material = raw.strip().toLowerCase(java.util.Locale.ROOT);
        if (material.startsWith("minecraft:")) material = material.substring("minecraft:".length());
        material = material.replace(' ','_');
        var block = Material.matchMaterial(material);
        return block != null && block.isBlock() && block.isItem() && !block.isLegacy()
            && !block.isAir() && block.getHardness() >= 0 && !RESTRICTED_PLACEMENTS.contains(block) ? material : null;
    }

    public static void run(String action, Map<String,Object> args, Entity anchor, RulePositions.Point point) {
        run(action,args,anchor,point,anchor == null ? null : anchor.getWorld().getUID());
    }

    public static void run(String action, Map<String,Object> args, Entity anchor, RulePositions.Point point, UUID eventWorld) {
        run(action,args,anchor,point,eventWorld,value -> value instanceof Number n ? n.doubleValue() : Double.NaN);
    }

    public static void run(String action, Map<String,Object> args, Entity anchor, RulePositions.Point point, UUID eventWorld,
                           java.util.function.ToDoubleFunction<Object> numbers) {
        run(action,args,anchor,point,eventWorld,numbers,value -> value instanceof String literal ? literal : null);
    }

    public static void run(String action, Map<String,Object> args, Entity anchor, RulePositions.Point point, UUID eventWorld,
                           java.util.function.ToDoubleFunction<Object> numbers, java.util.function.Function<Object,String> texts) {
        if ("bounce-player".equals(action)) {
            if (anchor instanceof Player player && eligible(player) && PlayerGroundContact.reportedGrounded(player) && !player.isInsideVehicle()
                && !player.isFlying() && !player.isGliding() && !player.isSwimming()) {
                var velocity = player.getVelocity();
                player.setVelocity(velocity.setY(.26 + .12 * ((Number)args.get("height")).intValue()));
            }
            return;
        }
        var at = RuleMobActions.loadedLocation(anchor,point);
        if (at == null) return;
        if (anchor != null && (!anchor.getWorld().equals(at.getWorld())
            || anchor.getLocation().distanceSquared(at) > 64)) return;
        if (RuleFlames.ACTION.equals(action)) {
            if (anchor instanceof Player player) RuleFlames.leave(player,at,numbers.applyAsDouble(args.get("seconds")));
            return;
        }
        if (DROP_ITEM.equals(action)) {
            if (anchor instanceof Player player && eligible(player) && clearForDrop(at)
                && (player.getGameMode() != GameMode.CREATIVE || player.hasPermission("stemcraft.creative.override.drop_items"))) {
                double amount = numbers.applyAsDouble(args.get("amount"));
                if (Double.isFinite(amount) && amount >= 1 && amount <= 64 && amount == Math.rint(amount))
                    drop(player,at,(String)args.get("material"),(int)amount);
            }
            return;
        }
        if (PLANT_PLOT.equals(action)) {
            String flower = RuleFlowers.id(texts.apply(args.get("flower")),true);
            if (flower != null && anchor instanceof org.bukkit.entity.Mob mob && RuleMobSpawns.owns(mob,mob))
                plantPlot(mob,at.getBlock(),Material.matchMaterial(flower));
            return;
        }
        if ("switch-stage-lamp-on".equals(action) || "switch-stage-lamp-off".equals(action)) {
            if (eventWorld != null && eventWorld.equals(at.getWorld().getUID()))
                setStageLamp(at.getBlock(),"switch-stage-lamp-on".equals(action));
        } else if ("flash-lamp".equals(action)) {
            flash(at.getBlock());
        } else if (anchor instanceof Player player) {
            if (WorkshopFloor.ACTION.equals(action)) {
                if (eligible(player)) WorkshopFloor.hide(player,at.getBlock(),((Number)args.get("seconds")).intValue());
                return;
            }
            if ("place-workshop-block".equals(action)) {
                String material = placementMaterial(texts.apply(args.get("material")));
                if (material != null) place(player,at.getBlock(),Material.matchMaterial(material));
            }
        }
    }

    /** Look up any block, including air, without loading a chunk or changing the world. */
    public static org.bukkit.block.Block blockAt(Entity actor,RulePositions.Point point) {
        var location = RuleMobActions.loadedLocation(actor,point);
        return location == null ? null : location.getBlock();
    }

    public static boolean isClearForDrop(Entity actor,RulePositions.Point point) {
        return clearForDrop(RuleMobActions.loadedLocation(actor,point));
    }

    private static boolean clearForDrop(Location at) {
        return at != null && at.getWorld().getWorldBorder().isInside(at) && at.getBlock().getType().isAir();
    }

    private static String dropId(Object raw) {
        String id = RuleExpressions.itemId(raw);
        if (id.startsWith("stemcraft:")) return id;
        return RuleInventory.material(id).getKey().toString();
    }

    private static void drop(Player player,Location at,String id,int amount) {
        int tick = Bukkit.getCurrentTick();
        if (tick-lastDropPrune >= 200) {
            drops.values().removeIf(budget -> tick-budget.window() >= 40);
            lastDropPrune = tick;
        }
        UUID key = player.getUniqueId();
        var budget = drops.get(key);
        int count = budget == null || tick-budget.window() >= 40 ? 0 : budget.count();
        if (count >= 4) return;
        drops.put(key,new PlacementBudget(count == 0 ? tick : budget.window(),count+1));
        ItemStack stack;
        if (id.startsWith("stemcraft:")) {
            var api = dev.stemcraft.api.STEMCraftAPI.api();
            if (api == null) return;
            stack = api.items().createCustomItem(id);
            if (stack == null || api.items().getAttrib(stack,"destroy-on-drop",Integer.class,0) == 1) return;
        } else {
            stack = new ItemStack(RuleInventory.material(id));
        }
        stack.setAmount(Math.min(amount,stack.getMaxStackSize()));
        // Bukkit's normal ItemSpawnEvent lets protection and cleanup plugins veto this.
        at.getWorld().dropItem(at,stack);
    }

    private static boolean eligible(Player player) {
        return player.isOnline() && !player.isDead() && !player.hasMetadata("NPC")
            && player.getGameMode() != GameMode.SPECTATOR;
    }

    static void place(Player player, Block block, Material material) {
        if (!player.isOnline() || player.isDead() || player.hasMetadata("NPC")
            || material == null || !block.getWorld().getWorldBorder().isInside(block.getLocation())
            || block.getY() <= block.getWorld().getMinHeight()) return;
        var before = block.getState();
        if (before.getType() == material || before instanceof TileState || before.getType().getHardness() < 0) return;
        var data = material.createBlockData();
        if (!block.canPlace(data)) return;
        int tick = Bukkit.getCurrentTick();
        if (tick-lastPrune >= 200) {
            placements.values().removeIf(previous -> tick-previous.window() >= 20);
            lastPrune = tick;
        }
        var budget = placements.get(player.getUniqueId());
        int count = budget == null || tick-budget.window() >= 20 ? 0 : budget.count();
        if (count >= 8) return;
        placements.put(player.getUniqueId(),new PlacementBudget(count == 0 ? tick : budget.window(),count+1));
        var at = block.getLocation();
        var bounds = new org.bukkit.util.BoundingBox(block.getX(),block.getY(),block.getZ(),
            block.getX()+1,block.getY()+1,block.getZ()+1);
        if (material.isSolid() && block.getWorld().getNearbyEntities(bounds,
            candidate -> candidate instanceof org.bukkit.entity.LivingEntity).stream().anyMatch(
                entity -> entity.getBoundingBox().overlaps(bounds))) return;
        // Do not bypass vanilla primary-world spawn protection.
        var worlds = Bukkit.getWorlds();
        if (!player.isOp() && !worlds.isEmpty() && worlds.getFirst().equals(at.getWorld()) && Bukkit.getSpawnRadius() > 0) {
            var spawn = at.getWorld().getSpawnLocation();
            if (Math.max(Math.abs(spawn.getBlockX()-block.getX()),Math.abs(spawn.getBlockZ()-block.getZ())) <= Bukkit.getSpawnRadius()) return;
        }
        var event = new PlacementCheck(block,before,new ItemStack(material),player);
        Bukkit.getPluginManager().callEvent(event);
        if (!event.isCancelled() && event.canBuild() && block.getBlockData().equals(before.getBlockData()) && block.canPlace(data))
            block.setType(material,true);
    }

    private static void plantPlot(org.bukkit.entity.Mob mob,org.bukkit.block.Block plot,Material flower) {
        if (!RuleMobActions.exists(mob) || flower == null || !plot.getType().isAir()
            || plot.getY() <= plot.getWorld().getMinHeight() || !plot.getWorld().getWorldBorder().isInside(plot.getLocation())
            || plot.getRelative(BlockFace.DOWN).getType() != Material.GRASS_BLOCK
            || !plot.canPlace(flower.createBlockData())) return;
        var plugin = Bukkit.getPluginManager().getPlugin("STEMCraft");
        String key = plot.getWorld().getName()+";"+plot.getX()+";"+plot.getY()+";"+plot.getZ();
        if (plugin != null && plugin.isEnabled() && plugin.getConfig().getStringList("scriptblocks.garden-plots").contains(key))
            plot.setType(flower,true);
    }

    /** The protection event is a check, not a player placement event for other ScriptBlocks. */
    public static boolean isPlacementCheck(BlockPlaceEvent event) { return event instanceof PlacementCheck; }

    /** Replacements must also pass the region's block-break rule. */
    public static boolean isReplacementCheck(BlockPlaceEvent event) {
        return isPlacementCheck(event) && !event.getBlockReplacedState().getType().isAir();
    }

    private static final class PlacementCheck extends BlockPlaceEvent {
        PlacementCheck(Block block, org.bukkit.block.BlockState before, ItemStack item, Player player) {
            super(block,before,block.getRelative(BlockFace.DOWN),item,player,true,EquipmentSlot.HAND);
        }
    }

    private static void setStageLamp(org.bukkit.block.Block block, boolean lit) {
        if (block.getType() != Material.REDSTONE_LAMP || !(block.getBlockData() instanceof Lightable data) || data.isLit() == lit)
            return;
        // The server owner opts each exact fixture into clock-driven writes; default is no fixtures.
        var plugin = Bukkit.getPluginManager().getPlugin("STEMCraft");
        if (plugin == null || !plugin.isEnabled()) return;
        String fixture = block.getWorld().getName() + ";" + block.getX() + ";" + block.getY() + ";" + block.getZ();
        if (!plugin.getConfig().getStringList("scriptblocks.stage-lamps").contains(fixture)) return;
        data.setLit(lit);
        block.setBlockData(data,false);
    }

    /** A stage light is a client-side preview; never force redstone updates or mutate a protected build. */
    private static void flash(org.bukkit.block.Block block) {
        if (block.getType() != Material.REDSTONE_LAMP || !(block.getBlockData() instanceof Lightable display)
            || display.isLit() || flashing.size() >= 32) return;
        var plugin = Bukkit.getPluginManager().getPlugin("STEMCraft");
        if (plugin == null || !plugin.isEnabled()) return;
        var key = new Lamp(block.getWorld().getUID(),block.getX(),block.getY(),block.getZ());
        if (!flashing.add(key)) return;
        var at = block.getLocation();
        var viewers = at.getNearbyPlayers(24).stream().limit(32).map(Player::getUniqueId).toList();
        display.setLit(true);
        for (UUID viewer : viewers) {
            var player = Bukkit.getPlayer(viewer);
            if (player != null) player.sendBlockChange(at,display);
        }
        Bukkit.getScheduler().runTaskLater(plugin,() -> {
            flashing.remove(key);
            var world = Bukkit.getWorld(key.world());
            if (world == null || !world.isChunkLoaded(key.x() >> 4,key.z() >> 4)) return;
            var actual = world.getBlockAt(key.x(),key.y(),key.z()).getBlockData();
            for (UUID viewer : viewers) {
                var player = Bukkit.getPlayer(viewer);
                if (player != null && player.getWorld().equals(world) && player.getLocation().distanceSquared(at) <= 1024)
                    player.sendBlockChange(at,actual);
            }
        },20L);
    }
}

package dev.stemcraft.service;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.rules.ScriptHat;
import dev.stemcraft.service.rules.RuleWorldActions;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BellRingEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/** Player interactions that provide an explicit block, location, and actor to scope ScriptBlocks. */
final class WorldInteractionScriptEvents {
    static final String OPEN = "container-opened";
    static final String STEP = "player-stepped";
    static final String BELL = "bell-rung";
    static final String LAND = "player-landed";
    static final String EXPLODE = "world-explosion";
    private static final int MAX_EXPLOSION_SNAPSHOTS = 96;
    static final Set<String> NAMES = Set.of(OPEN, STEP, BELL, LAND);
    private static final String TASK = "scriptblocks:physical-contact";
    private static final Set<String> CONTEXTS = Set.of("minecraft:world","minecraft:server","minecraft:player");

    private final STEMCraftAPI api;
    private final Predicate<String> enabled;
    private final Dispatch dispatch;
    private final Map<UUID,Contact> contacts = new HashMap<>();

    interface Dispatch { void accept(String event, World world, Map<String,Object> values); }
    private record Contact(UUID world, boolean eligible, boolean grounded, Location surface) {}

    WorldInteractionScriptEvents(STEMCraftAPI api, Predicate<String> enabled, Dispatch dispatch) {
        this.api = api;
        this.enabled = enabled;
        this.dispatch = dispatch;
    }

    static List<ScriptHat> append(List<ScriptHat> existing, String body) {
        var hats = new java.util.ArrayList<>(existing);
        hats.add(hat(OPEN,"opens", "container",body));
        hats.add(hat(STEP,"steps on", "block",body));
        hats.add(hat(BELL,"rings", "bell",body));
        hats.add(hat(LAND,"lands on", "block",body));
        hats.add(new ScriptHat(EXPLODE,"When an explosion affects","",body,
            Map.of("blocks","affected blocks","location","blast location"),Set.of("minecraft:world","minecraft:server")));
        return List.copyOf(hats);
    }

    private static ScriptHat hat(String id, String verb, String block, String body) {
        return new ScriptHat(id, "When a player " + verb + " a " + block, "", body,
            Map.of("player", "player", "block",block,"location","location"), CONTEXTS);
    }

    void enable(List<Listener> listeners) {
        listeners.add(api.events().register(BellRingEvent.class,event -> {
            if (enabled.test(BELL) && event.getEntity() instanceof Player player && canParticipate(player))
                fire(BELL,player,event.getBlock());
        },EventPriority.MONITOR,true));
        listeners.add(api.events().register(InventoryOpenEvent.class,event -> {
            if (!enabled.test(OPEN) || !(event.getPlayer() instanceof Player player) || !canParticipate(player)) return;
            var inventory = event.getInventory();
            var holder = inventory.getHolder();
            // Player/admin GUIs, ender chests, and carried inventories are not a world container.
            if (!(holder instanceof Container || holder instanceof DoubleChest)) return;
            var at = inventory.getLocation();
            if (at != null && at.getWorld().equals(player.getWorld()) && at.distanceSquared(player.getLocation()) <= 64)
                fire(OPEN,player,at.getBlock());
        },EventPriority.MONITOR,true));
        listeners.add(api.events().register(org.bukkit.event.entity.EntityExplodeEvent.class,
            event -> explosion(event.getLocation(),event.blockList()),EventPriority.MONITOR,true));
        listeners.add(api.events().register(org.bukkit.event.block.BlockExplodeEvent.class,
            event -> explosion(event.getBlock().getLocation(),event.blockList()),EventPriority.MONITOR,true));
        listeners.add(api.events().register(PlayerQuitEvent.class,event -> contacts.remove(event.getPlayer().getUniqueId()),
            EventPriority.MONITOR,false));
        listeners.add(api.events().register(PlayerTeleportEvent.class,event -> contacts.remove(event.getPlayer().getUniqueId()),
            EventPriority.MONITOR,true));
        api.tasks().repeating(TASK,1L,1L,this::sample);
    }

    void disable() {
        api.tasks().cancel(TASK);
        contacts.clear();
    }

    private static boolean canParticipate(Player player) {
        return player.isOnline() && !player.isDead() && !player.hasMetadata("NPC")
            && player.getGameMode() != GameMode.SPECTATOR;
    }

    private void sample() {
        boolean steps = enabled.test(STEP), landings = enabled.test(LAND);
        if (!steps && !landings) {
            contacts.clear();
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID key = player.getUniqueId();
            if (!canParticipate(player)) {
                contacts.remove(key);
                continue;
            }
            boolean supportedMode = !player.isFlying() && !player.isGliding() && !player.isInsideVehicle() && !player.isSwimming();
            Block surface = supportedMode && PlayerGroundContact.reportedGrounded(player) ? surface(player.getLocation()) : null;
            Contact current = new Contact(player.getWorld().getUID(),supportedMode,surface != null,
                surface == null ? null : surface.getLocation());
            Contact previous = contacts.put(key,current); // cache before running scripts so a script can teleport safely
            if (surface == null || previous == null || !previous.eligible() || !previous.world().equals(current.world())) continue;
            if (!previous.grounded() && landings) fire(LAND,player,surface);
            if (steps && !current.surface().equals(previous.surface()) && player.getWorld().getUID().equals(current.world())
                && contacts.get(key) == current && surface.equals(surface(player.getLocation()))) fire(STEP,player,surface);
        }
    }

    private static Block surface(Location feet) {
        var below = feet.clone().subtract(0,.05,0);
        var world = feet.getWorld();
        if (below.getBlockY() < world.getMinHeight() || !world.isChunkLoaded(below.getBlockX() >> 4,below.getBlockZ() >> 4))
            return null;
        var block = below.getBlock();
        // A thin pressure plate/carpet can be the grounded block above a solid surface.
        return block.getType().isAir() || block.isLiquid() ? null : block;
    }

    private void explosion(Location centre,List<Block> blocks) {
        if (!enabled.test(EXPLODE)) return;
        var snapshots = blocks.stream().limit(MAX_EXPLOSION_SNAPSHOTS)
            .map(block -> new RuleWorldActions.BlockSnapshot(block.getType().name(),block.getLocation())).toList();
        dispatch.accept(EXPLODE,centre.getWorld(),Map.of("location",centre.clone(),"blocks",snapshots));
    }

    private void fire(String event, Player player, Block block) {
        Map<String,Object> values = new HashMap<>(Map.of("player",player,"block",block,
            "block-location",block.getLocation(),"location",block.getLocation()));
        if (OPEN.equals(event)) values.put("opened-container",block);
        dispatch.accept(event,block.getWorld(),Map.copyOf(values));
    }
}

package dev.stemcraft.feature;

import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.model.SCRegion;
import dev.stemcraft.api.service.event.EventHandler;
import dev.stemcraft.service.ProtectionServiceImpl;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class RegionModeBoundaryTest {
    private final World world = mock(World.class);
    private final Player player = mock(Player.class);
    private final STEMCraftAPI api = mock(STEMCraftAPI.class, RETURNS_DEEP_STUBS);
    private final NamedRegions named = mock(NamedRegions.class);
    private final RegionsFeature regions = new RegionsFeature(api, () -> named);
    private final Map<Class<?>, EventHandler<?>> handlers = new HashMap<>();

    @BeforeEach
    void setup() {
        when(world.getName()).thenReturn("survival");
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(api.worlds().getSetting(world, "gamemode")).thenReturn("survival");
        var events = api.events();
        doAnswer(call -> {
            handlers.put(call.getArgument(0), call.getArgument(1));
            return mock(Listener.class);
        }).when(events).register(any(), any(), any(), anyBoolean());
        regions.registerProtectionEvents();
    }

    @Test
    void handEditsAreConfinedToThePlayersModeOnEitherSide() throws Exception {
        addManual("village", 0, 9, 0, "creative");
        where(9, GameMode.CREATIVE);
        var across = new BlockBreakEvent(block(10), player);
        fire(BlockBreakEvent.class, across);
        assertTrue(across.isCancelled());
        var nearby = new BlockBreakEvent(block(8), player);
        fire(BlockBreakEvent.class, nearby);
        assertFalse(nearby.isCancelled());

        Block nearBlock = block(9);
        Block farBlock = block(10);
        var placement = mock(BlockPlaceEvent.class);
        when(placement.getPlayer()).thenReturn(player);
        when(placement.getBlockAgainst()).thenReturn(nearBlock);
        when(placement.getBlockPlaced()).thenReturn(farBlock);
        fire(BlockPlaceEvent.class, placement);
        verify(placement).setCancelled(true);

        var use = mock(PlayerInteractEvent.class);
        when(use.getPlayer()).thenReturn(player);
        when(use.getClickedBlock()).thenReturn(farBlock);
        fire(PlayerInteractEvent.class, use);
        verify(use).setUseInteractedBlock(Event.Result.DENY);
        verify(use).setUseItemInHand(Event.Result.DENY);
        verify(use, never()).setCancelled(true);

        var open = mock(InventoryOpenEvent.class);
        var container = mock(Inventory.class);
        when(container.getType()).thenReturn(InventoryType.CHEST);
        when(container.getLocation()).thenReturn(at(10));
        when(open.getPlayer()).thenReturn(player);
        when(open.getInventory()).thenReturn(container);
        fire(InventoryOpenEvent.class, open);
        verify(open).setCancelled(true);

        where(10, GameMode.SURVIVAL);
        var fromSurvival = new BlockBreakEvent(block(9), player);
        fire(BlockBreakEvent.class, fromSurvival);
        assertTrue(fromSurvival.isCancelled());
        var surviving = new BlockBreakEvent(block(11), player);
        fire(BlockBreakEvent.class, surviving);
        assertFalse(surviving.isCancelled());
    }

    @Test
    void snapshotHonoursModeAndPrecedenceRatherThanRegionIdentity() throws Exception {
        addManual("village", 0, 9, 0, "creative");
        addManual("other-creative", 10, 12, 0, "creative");
        addManual("survival-inset", 4, 5, 10, "survival");
        where(3, GameMode.CREATIVE);
        var captured = regions.captureEditBoundary(player);
        assertTrue(regions.hasEditBoundary(world));
        assertTrue(captured.active());
        assertTrue(captured.supportsAsync());
        assertTrue(captured.allows(10, 65, 0));
        assertFalse(captured.allows(4, 65, 0));
        assertFalse(captured.allows(13, 65, 0));
        assertFalse(captured.allows(at(4)));
        assertTrue(captured.allows(at(10)));
    }

    @Test
    void duringModeTransitionThePreviousGameModeCannotChangeBlocks() throws Exception {
        addManual("village", 0, 9, 0, "creative");
        where(9, GameMode.SURVIVAL);
        var breakInsideWithStaleMode = new BlockBreakEvent(block(8), player);
        fire(BlockBreakEvent.class, breakInsideWithStaleMode);
        assertTrue(breakInsideWithStaleMode.isCancelled());
    }

    @Test
    void namedStructureBoundsAreAvailableToAsyncEditors() throws Exception {
        var village = new NamedRegions.Area("structure:village", "survival", "structure", "village", "Village",
            0, 60, 0, 9, 70, 0, true, 0L, true);
        when(named.findAreaById(village.id())).thenReturn(village);
        when(named.editBoundaryAreas(world)).thenReturn(List.of(village));
        when(named.areasAt(any())).thenAnswer(call -> village.contains(call.getArgument(0)) ? List.of(village) : List.of());
        modeMap("areaFlags").put(village.id(), Map.of("game-mode", "creative"));
        where(8, GameMode.CREATIVE);

        var captured = regions.captureEditBoundary(player);
        assertTrue(captured.active());
        assertTrue(captured.hasAutomaticBoundaries());
        assertTrue(captured.supportsAsync());
        assertTrue(captured.allows(9, 65, 0));
        assertFalse(captured.allows(10, 65, 0));
        assertFalse(captured.allows(at(10)));
    }

    @Test
    void spawnPolicyAllowsSummonsWithoutLettingNaturalOrCustomMobsThrough() throws Exception {
        var workshop = new NamedRegions.Area("structure:workshop", "survival", "structure", "village", "Workshop",
            0, 60, 0, 9, 70, 0, true, 0L, true);
        when(named.areasAt(any())).thenAnswer(call -> workshop.contains(call.getArgument(0))
            ? List.of(workshop) : List.of());
        var flags = modeMap("areaFlags");
        flags.put(workshop.id(), Map.of("mob-spawning", "deny", "natural-spawning", "deny", "command-spawning", "allow"));

        checkSpawn(CreatureSpawnEvent.SpawnReason.NATURAL, 5, true);
        checkSpawn(CreatureSpawnEvent.SpawnReason.COMMAND, 5, false);
        checkSpawn(CreatureSpawnEvent.SpawnReason.CUSTOM, 5, true);
        checkSpawn(CreatureSpawnEvent.SpawnReason.NATURAL, 10, false);

        flags.put(workshop.id(), Map.of("mob-spawning", "deny"));
        checkSpawn(CreatureSpawnEvent.SpawnReason.COMMAND, 5, true);
    }

    private void checkSpawn(CreatureSpawnEvent.SpawnReason reason, int x, boolean cancelled) {
        var spawn = mock(CreatureSpawnEvent.class);
        when(spawn.getLocation()).thenReturn(at(x));
        when(spawn.getSpawnReason()).thenReturn(reason);
        fire(CreatureSpawnEvent.class, spawn);
        verify(spawn, times(cancelled ? 1 : 0)).setCancelled(true);
    }

    @Test
    void creativeEntityUseIsScopedToTheRegionAndDoesNotOverrideOtherProtection() throws Exception {
        var workshop = new NamedRegions.Area("structure:workshop", "survival", "structure", "village", "Workshop",
            0, 60, 0, 9, 70, 0, true, 0L, true);
        when(named.areasAt(any())).thenAnswer(call -> workshop.contains(call.getArgument(0))
            ? List.of(workshop) : List.of());
        var flags = modeMap("areaFlags");

        when(api.protections()).thenReturn(new ProtectionServiceImpl(mock(STEMCraft.class), api));
        regions.registerCreativeEntityExemption();

        // Capture the two listeners, then run them in their registered order.
        @SuppressWarnings("unchecked")
        var regionHandler = (EventHandler<PlayerInteractEntityEvent>) handlers.get(PlayerInteractEntityEvent.class);
        new RestrictCreative(api).onEnable();

        assertTrue(entityClick(5, 5, regionHandler, false).isCancelled());
        flags.put(workshop.id(), Map.of("entity-use", "allow"));
        assertFalse(entityClick(5, 5, regionHandler, false).isCancelled());
        assertTrue(entityClick(5, 10, regionHandler, false).isCancelled());
        assertTrue(entityClick(10, 5, regionHandler, false).isCancelled());
        assertTrue(entityClick(5, 5, regionHandler, true).isCancelled());

        flags.put(workshop.id(), Map.of("entity-use", "allow", "use", "deny"));
        assertTrue(entityClick(5, 5, regionHandler, false).isCancelled());

        flags.put(workshop.id(), Map.of("entity-use", "deny"));
        var minigame = NamespacedKey.fromString("test:minigame");
        api.protections().registerCreativeEntityInteractionExemption(minigame, (actor, entity) -> true);
        assertFalse(entityClick(10, 10, regionHandler, false).isCancelled());
        assertTrue(entityClick(5, 5, regionHandler, false).isCancelled());
        api.protections().unregisterCreativeEntityInteractionExemption(minigame);
        assertTrue(entityClick(10, 10, regionHandler, false).isCancelled());

        when(player.hasPermission("stemcraft.creative.override.interact")).thenReturn(true);
        assertTrue(entityClick(5, 5, regionHandler, false).isCancelled());
        assertFalse(entityClick(10, 10, regionHandler, false).isCancelled());
    }

    private PlayerInteractEntityEvent entityClick(int originX, int targetX,
            EventHandler<PlayerInteractEntityEvent> regionHandler, boolean alreadyCancelled) {
        where(originX, GameMode.CREATIVE);
        var target = mock(Entity.class);
        when(target.getLocation()).thenReturn(at(targetX));
        var event = new PlayerInteractEntityEvent(player, target, EquipmentSlot.HAND);
        event.setCancelled(alreadyCancelled);
        fire(PlayerInteractEntityEvent.class, event);
        if (!event.isCancelled()) regionHandler.handle(event);
        return event;
    }

    private void where(int x, GameMode mode) {
        when(player.getLocation()).thenReturn(at(x));
        when(player.getGameMode()).thenReturn(mode);
    }

    private Location at(int x) { return new Location(world, x, 65, 0); }

    private Block block(int x) {
        Block block = mock(Block.class);
        when(block.getLocation()).thenReturn(at(x));
        return block;
    }

    @SuppressWarnings("unchecked")
    private <T extends Event> void fire(Class<T> type, T event) {
        ((EventHandler<T>) handlers.get(type)).handle(event);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Map<String, String>> modeMap(String name) throws Exception {
        var field = RegionsFeature.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Map<String, Map<String, String>>) field.get(regions);
    }

    @SuppressWarnings("unchecked")
    private void addManual(String id, int minX, int maxX, int priority, String mode) throws Exception {
        RegionGeometry fixture = new RegionGeometry(minX, maxX);
        var type = Class.forName(RegionsFeature.class.getName() + "$ManagedRegion");
        var constructor = type.getDeclaredConstructor(String.class, String.class, String.class, int.class, SCRegion.class);
        constructor.setAccessible(true);
        Object region = constructor.newInstance(id, world.getName(), "", priority, fixture.wrapped);
        var flags = type.getDeclaredField("flags");
        flags.setAccessible(true);
        ((Map<String, String>) flags.get(region)).put("game-mode", mode);
        var stored = RegionsFeature.class.getDeclaredField("regions");
        stored.setAccessible(true);
        ((Map<String, Object>) stored.get(regions)).put(id, region);
    }

    private static final class RegionGeometry {
        final SCRegion wrapped = mock(SCRegion.class);
        RegionGeometry(int minX, int maxX) {
            var cube = new CuboidRegion(BlockVector3.at(minX, 60, 0), BlockVector3.at(maxX, 70, 0));
            when(wrapped.contains(any(Location.class))).thenAnswer(call -> {
                Location position = call.getArgument(0);
                return cube.contains(BlockVector3.at(position.getBlockX(), position.getBlockY(), position.getBlockZ()));
            });
            when(wrapped.getRegion()).thenReturn(cube);
            when(wrapped.copy()).thenReturn(wrapped);
        }
    }
}

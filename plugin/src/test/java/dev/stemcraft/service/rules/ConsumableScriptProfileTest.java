package dev.stemcraft.service.rules;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.event.EventHandler;
import dev.stemcraft.api.service.rules.ConsumableScripts;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ConsumableScriptProfileTest {
    @SuppressWarnings("deprecation") // Exercise the case where the client reports stale ground contact.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true,false})
    void consumingAnItemWithRandomMovementApproachesAnObstructionButDoesNotStepThroughIt(boolean reportedGrounded) {
        var profile = new ConsumableScriptProfile(mock(STEMCraftAPI.class, RETURNS_DEEP_STUBS));
        var owner = owner();
        var world = owner.getWorld();
        var position = new java.util.concurrent.atomic.AtomicReference<>(new org.bukkit.Location(world,.5,64,.5));
        when(owner.getLocation()).thenAnswer(invocation -> position.get().clone());
        when(owner.getVelocity()).thenReturn(new org.bukkit.util.Vector());
        when(owner.getWidth()).thenReturn(.6);
        when(owner.getHeight()).thenReturn(1.8);
        // Consumption can happen before the client sends its next grounded movement packet.
        when(owner.isOnGround()).thenReturn(reportedGrounded);
        var border = mock(org.bukkit.WorldBorder.class);
        when(world.getWorldBorder()).thenReturn(border);
        when(border.isInside(any())).thenReturn(true);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.isChunkLoaded(0,0)).thenReturn(true);
        var air = mock(org.bukkit.block.Block.class);
        when(air.isPassable()).thenReturn(true);
        var wall = mock(org.bukkit.block.Block.class);
        when(world.getBlockAt(anyInt(),anyInt(),anyInt())).thenAnswer(invocation -> {
            int x=invocation.getArgument(0), y=invocation.getArgument(1), z=invocation.getArgument(2);
            if (y >= 64) return x >= 2 ? wall : air;
            var floor = mock(org.bukkit.block.Block.class);
            when(floor.getType()).thenReturn(Material.STONE);
            when(floor.getBoundingBox()).thenReturn(new org.bukkit.util.BoundingBox(x,y,z,x+1,y+1,z+1));
            return floor;
        });
        var plugin = mock(org.bukkit.plugin.Plugin.class);
        when(plugin.isEnabled()).thenReturn(true);
        var manager = mock(org.bukkit.plugin.PluginManager.class);
        when(manager.getPlugin("STEMCraft")).thenReturn(plugin);
        var scheduler = mock(org.bukkit.scheduler.BukkitScheduler.class);
        var task = mock(org.bukkit.scheduler.BukkitTask.class);
        var tick = new java.util.concurrent.atomic.AtomicReference<java.util.function.Consumer<org.bukkit.scheduler.BukkitTask>>();
        doAnswer(invocation -> { tick.set(invocation.getArgument(1)); return null; })
            .when(scheduler).runTaskTimer(eq(plugin),org.mockito.ArgumentMatchers.<java.util.function.Consumer<org.bukkit.scheduler.BukkitTask>>any(),eq(1L),eq(1L));
        // The same structure as the drawer's random whole-number offset, with fixed range endpoints for a reproducible eastward test.
        var offset = Map.of("kind","offset","base",Map.of("kind","location-of","object","owner"),
            "x",Map.of("reporter","random-integer","left",4,"right",4),"y",0,
            "z",Map.of("reporter","random-integer","left",0,"right",0));
        var move = Map.of("type",RulePlayerMovement.ACTION,"player","owner","position",offset);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld(world.getUID())).thenReturn(world);
            bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            profile.compile(variableSource("movement-pie",List.of(Map.of("type","when-started","children",List.of(move))))).run(owner);
            org.junit.jupiter.api.Assertions.assertNotNull(tick.get(),"consumption should start motion");
            try {
                tick.get().accept(task);
                verify(owner).setVelocity(new org.bukkit.util.Vector(.26,0,0));
                position.set(new org.bukkit.Location(world,1.6,64,.5));
                tick.get().accept(task);
                verify(owner,times(1)).setVelocity(any());
                verify(task).cancel();
            } finally {
                when(owner.isSneaking()).thenReturn(true);
                tick.get().accept(task);
            }
        }
    }

    @Test
    void countsCustomAndVanillaStacksSeparatelyAcrossStorageAndOffhand() {
        var api = mock(STEMCraftAPI.class, RETURNS_DEEP_STUBS);
        var profile = new ConsumableScriptProfile(api);
        var owner = owner();
        var inventory = mock(PlayerInventory.class);
        var vanilla = stack(Material.PUMPKIN_PIE, 2);
        var customStorage = stack(Material.PUMPKIN_PIE, 3);
        var customOffhand = stack(Material.PUMPKIN_PIE, 5);
        when(owner.getInventory()).thenReturn(inventory);
        when(inventory.getStorageContents()).thenReturn(new ItemStack[] { vanilla, null, customStorage });
        when(inventory.getItemInOffHand()).thenReturn(customOffhand);
        when(api.items().getCustomItemId(customStorage)).thenReturn("apple-pie");
        when(api.items().getCustomItemId(customOffhand)).thenReturn("apple-pie");

        org.junit.jupiter.api.Assertions.assertEquals(2, profile.inventoryItemCount(owner, "minecraft:pumpkin_pie"));
        org.junit.jupiter.api.Assertions.assertEquals(8, profile.inventoryItemCount(owner, "stemcraft:apple_pie"));
        org.junit.jupiter.api.Assertions.assertEquals(8, profile.inventoryItemCount(owner, "stemcraft:apple-pie"));
        org.junit.jupiter.api.Assertions.assertEquals("minecraft:pumpkin_pie", profile.itemIdentifier(vanilla));
        org.junit.jupiter.api.Assertions.assertEquals("stemcraft:apple_pie", profile.itemIdentifier(customOffhand));
        org.junit.jupiter.api.Assertions.assertEquals("minecraft:air", profile.itemIdentifier(null));
        verify(inventory, never()).getArmorContents();
    }

    @Test
    void endOnlyProgramRenewsAndFiresExactlyOnceAtItsNewNaturalExpiry() {
        var api = mock(STEMCraftAPI.class, RETURNS_DEEP_STUBS);
        var profile = new ConsumableScriptProfile(api);
        var owner = owner();
        var tick = new AtomicInteger(100);
        try (var bukkit = mockStatic(Bukkit.class)) {
            var playerId = owner.getUniqueId();
            bukkit.when(Bukkit::getCurrentTick).thenAnswer(invocation -> tick.get());
            bukkit.when(() -> Bukkit.getPlayer(playerId)).thenReturn(owner);
            Runnable runTick = start(profile, api);
            profile.compile(source()).run(owner);
            tick.set(110);
            // Compiling again still yields the same complete program identity.
            profile.compile(source()).run(owner);
            tick.set(120);
            runTick.run();
            tick.set(129);
            runTick.run();
            verify(owner, never()).sendMessage(Component.text("Done"));
            tick.set(130);
            runTick.run();
            tick.set(131);
            runTick.run();
            verify(owner, times(1)).sendMessage(Component.text("Done"));
        }
    }

    @Test
    void identicalProgramsFromDifferentItemsExpireSeparatelyWhileSameItemRenews() {
        var api = mock(STEMCraftAPI.class, RETURNS_DEEP_STUBS);
        var profile = new ConsumableScriptProfile(api);
        var owner = owner();
        var tick = new AtomicInteger(100);
        try (var bukkit = mockStatic(Bukkit.class)) {
            var playerId = owner.getUniqueId();
            bukkit.when(Bukkit::getCurrentTick).thenAnswer(invocation -> tick.get());
            bukkit.when(() -> Bukkit.getPlayer(playerId)).thenReturn(owner);
            Runnable runTick = start(profile, api);
            var first = new ConsumableScripts.Source(source().action(), source().data(), "first:on-consume:0:actions:0");
            var second = new ConsumableScripts.Source(source().action(), source().data(), "second:on-consume:0:actions:0");
            profile.compile(first).run(owner);
            tick.set(105);
            profile.compile(second).run(owner);
            tick.set(110);
            profile.compile(first).run(owner);
            tick.set(120);
            runTick.run();
            verify(owner, never()).sendMessage(Component.text("Done"));
            tick.set(125);
            runTick.run();
            verify(owner, times(1)).sendMessage(Component.text("Done"));
            tick.set(130);
            runTick.run();
            tick.set(131);
            runTick.run();
            verify(owner, times(2)).sendMessage(Component.text("Done"));
        }
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void changingWorldCancelsNaturalEndEvenIfPlayerReturns() {
        var api = mock(STEMCraftAPI.class, RETURNS_DEEP_STUBS);
        var profile = new ConsumableScriptProfile(api);
        var owner = owner();
        var tick = new AtomicInteger(100);
        try (var bukkit = mockStatic(Bukkit.class)) {
            var playerId = owner.getUniqueId();
            bukkit.when(Bukkit::getCurrentTick).thenAnswer(invocation -> tick.get());
            bukkit.when(() -> Bukkit.getPlayer(playerId)).thenReturn(owner);
            Runnable runTick = start(profile, api);
            profile.compile(source()).run(owner);
            ArgumentCaptor<EventHandler<PlayerChangedWorldEvent>> changed = ArgumentCaptor.forClass((Class)EventHandler.class);
            verify(api.events()).register(eq(PlayerChangedWorldEvent.class), changed.capture());
            changed.getValue().handle(new PlayerChangedWorldEvent(owner, owner.getWorld()));
            tick.set(120);
            runTick.run();
            verify(owner, never()).sendMessage(Component.text("Done"));
        }
    }

    @Test
    void consumableVariablesAreSharedByItsHatsButNotByOtherItemsOrPlayers() {
        var api = mock(STEMCraftAPI.class, RETURNS_DEEP_STUBS);
        var profile = new ConsumableScriptProfile(api);
        var first = owner();
        var second = owner();
        when(first.getName()).thenReturn("First");
        when(second.getName()).thenReturn("Second");
        var firstId = first.getUniqueId();
        var secondId = second.getUniqueId();
        var tick = new AtomicInteger(100);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getCurrentTick).thenAnswer(invocation -> tick.get());
            bukkit.when(() -> Bukkit.getPlayer(firstId)).thenReturn(first);
            bukkit.when(() -> Bukkit.getPlayer(secondId)).thenReturn(second);
            Runnable runTick = start(profile, api);

            var tellEater = Map.of("type", "tell",
                "recipients", Map.of("kind", "variable", "name", "eater"), "message", "Timer");
            var reportEater = Map.of("type", "say", "message", Map.of("kind", "variable-type", "name", "eater"));
            var repeating = Map.of("type", "while-active", "every", 1, "children", List.of(tellEater, reportEater));
            var ending = Map.of("type", "when-ended", "children", List.of(Map.of("type", "tell",
                "recipients", Map.of("kind", "variable", "name", "eater"), "message", "End")));
            var set = Map.of("type", "set-variable", "variable-name", "eater",
                "variable-value", Map.of("kind", "object", "value", Map.of("kind", "owner")));
            var setup = Map.of("type", "when-started", "children", List.of(set));

            var withSetup = profile.compile(variableSource("pie", List.of(repeating, ending, setup)));
            withSetup.run(first);
            withSetup.run(second);
            profile.compile(variableSource("other", List.of(repeating))).run(first);

            tick.set(120);
            runTick.run();
            verify(first, times(1)).sendMessage(Component.text("Timer"));
            verify(second, times(1)).sendMessage(Component.text("Timer"));
            verify(first).sendMessage(Component.text("unset"));
            verify(second, never()).sendMessage(Component.text("unset"));

            // Replacing the same item effect starts a new activation, with no inherited eater.
            profile.compile(variableSource("pie", List.of(repeating, ending))).run(first);
            tick.set(140);
            runTick.run();
            verify(first, times(1)).sendMessage(Component.text("Timer"));
            verify(first, never()).sendMessage(Component.text("End"));
            verify(second, times(1)).sendMessage(Component.text("End"));
        }
    }

    private static ConsumableScripts.Source variableSource(String identity, List<?> hats) {
        return new ConsumableScripts.Source(ConsumableScriptBlocks.PROGRAM, Map.of("blocks", List.of(
            Map.of("type", "active-for", "seconds", 2, "children", hats))), identity);
    }

    private static Player owner() {
        var owner = mock(Player.class);
        var world = mock(World.class);
        when(owner.getUniqueId()).thenReturn(UUID.randomUUID());
        when(owner.getWorld()).thenReturn(world);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(owner.isOnline()).thenReturn(true);
        return owner;
    }

    private static ItemStack stack(Material material, int amount) {
        var stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(material);
        when(stack.getAmount()).thenReturn(amount);
        return stack;
    }

    private static Runnable start(ConsumableScriptProfile profile, STEMCraftAPI api) {
        profile.enable();
        var task = ArgumentCaptor.forClass(Runnable.class);
        verify(api.tasks()).repeating(eq("rules:consumables:tick"), eq(1L), eq(1L), task.capture());
        return task.getValue();
    }

    private static ConsumableScripts.Source source() {
        return new ConsumableScripts.Source(ConsumableScriptBlocks.PROGRAM, Map.of("blocks", List.of(
            Map.of("type", "active-for", "seconds", 1, "children", List.of(
                Map.of("type", "when-ended", "children", List.of(Map.of("type", "say", "message", "Done"))))))));
    }
}

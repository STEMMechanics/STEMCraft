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

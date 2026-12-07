package dev.stemcraft.feature;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigSection;
import dev.stemcraft.api.service.item.ItemService;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;

import static dev.stemcraft.feature.ItemGrantsFeature.Trigger.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItemGrantsFeatureTest {
    private STEMCraftAPI api;
    private PlayerMock player;

    @BeforeEach void setup() {
        var server = MockBukkit.mock();
        server.addSimpleWorld("survival");
        player = server.addPlayer();
        api = mock(STEMCraftAPI.class);
        when(api.items()).thenReturn(mock(ItemService.class));
    }

    @AfterEach void cleanup() { MockBukkit.unmock(); }

    @Test void onceCoversBothEntryPathsAcrossFeatureReloads() {
        var grant = grant("rollout", "once", List.of("login", "world-entry"), List.of("BREAD"), false, "", "");
        at("2027-01-01T00:00:00Z").deliver(player, "hub", LOGIN, grant);
        assertEquals(0, count());
        at("2027-01-01T00:00:00Z").deliver(player, "survival", WORLD_ENTRY, grant);
        assertEquals(1, count());
        player.getInventory().clear();
        at("2027-01-02T00:00:00Z").deliver(player, "survival", LOGIN, grant);
        assertEquals(0, count());
    }

    @Test void choosesOneRewardPerLocalDayOnlyWithinInclusiveWindow() {
        var grant = grant("january", "daily", List.of("login"), List.of("BREAD", "GOLDEN_CARROT"), false,
            "2027-01-01", "2027-01-31");
        at("2026-12-31T13:59:59Z").deliver(player, "survival", LOGIN, grant);
        assertEquals(0, count());
        at("2026-12-31T14:00:00Z").deliver(player, "survival", LOGIN, grant);
        assertEquals(1, count());
        assertTrue(player.getInventory().contains(Material.BREAD)
            || player.getInventory().contains(Material.GOLDEN_CARROT));
        at("2027-01-01T13:59:59Z").deliver(player, "survival", LOGIN, grant);
        assertEquals(1, count());
        at("2027-01-01T14:00:00Z").deliver(player, "survival", LOGIN, grant);
        assertEquals(2, count());
        at("2027-01-31T13:59:59Z").deliver(player, "survival", LOGIN, grant);
        assertEquals(3, count());
        at("2027-01-31T14:00:00Z").deliver(player, "survival", LOGIN, grant);
        assertEquals(3, count());
    }

    @Test void fullInventorySkipsTheRolloutWithoutRetrying() {
        var grant = grant("rollout", "once", List.of(), List.of("BREAD"), true, "", "");
        var storage = player.getInventory().getStorageContents();
        Arrays.setAll(storage, ignored -> new ItemStack(Material.COBBLESTONE, 64));
        player.getInventory().setStorageContents(storage);
        at("2027-01-01T00:00:00Z").deliver(player, "survival", LOGIN, grant);
        assertFalse(player.getInventory().contains(Material.BREAD));
        player.getInventory().clear();
        at("2027-01-02T00:00:00Z").deliver(player, "survival", WORLD_ENTRY, grant);
        assertEquals(0, count());
    }

    @Test void independentRespawnGrantDoesNotDuplicateAnItemAlreadyCarried() {
        var grant = grant("respawn", "every", List.of("respawn"), List.of("BREAD"), true, "", "");
        var feature = at("2027-01-01T00:00:00Z");
        feature.deliver(player, "survival", LOGIN, grant);
        assertEquals(0, count());
        feature.deliver(player, "survival", RESPAWN, grant);
        feature.deliver(player, "survival", RESPAWN, grant);
        assertEquals(1, count());
        player.getInventory().clear();
        feature.deliver(player, "survival", RESPAWN, grant);
        assertEquals(1, count());
    }

    @Test void rejectsInvertedDateRangesAndUnsafeIds() {
        assertThrows(IllegalArgumentException.class, () ->
            grant("invalid", "daily", List.of("login"), List.of("BREAD"), false, "2027-01-02", "2027-01-01"));
        assertThrows(IllegalArgumentException.class, () ->
            grant("invalid.id", "once", List.of(), List.of("BREAD"), false, "", ""));
    }

    private int count() {
        return Arrays.stream(player.getInventory().getStorageContents()).filter(java.util.Objects::nonNull)
            .mapToInt(ItemStack::getAmount).sum();
    }

    private ItemGrantsFeature at(String instant) {
        return new ItemGrantsFeature(api, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
    }

    private static ItemGrantsFeature.Grant grant(String id, String frequency, List<String> triggers,
                                                  List<String> items, boolean ifMissing, String starts, String ends) {
        ConfigSection config = mock(ConfigSection.class);
        when(config.getString("frequency", "once")).thenReturn(frequency);
        when(config.getStringList("triggers")).thenReturn(triggers);
        when(config.getStringList("worlds")).thenReturn(List.of("survival"));
        when(config.getStringList("items")).thenReturn(items);
        when(config.getString("timezone", "Z")).thenReturn("Australia/Brisbane");
        when(config.getString("starts")).thenReturn(starts);
        when(config.getString("ends")).thenReturn(ends);
        when(config.getBoolean("if-missing", false)).thenReturn(ifMissing);
        return ItemGrantsFeature.readGrant(id, config);
    }
}

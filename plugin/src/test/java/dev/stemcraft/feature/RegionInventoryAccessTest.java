package dev.stemcraft.feature;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RegionInventoryAccessTest {
    private final Player player = mock(Player.class);
    private final Location samePosition = new Location(null, 2005, 65, 2541);

    @Test
    void personalCraftingAndCreativeMenusAreNotContainersEvenWithALocation() {
        assertNull(RegionsFeature.protectedContainerLocation(player, inventory(InventoryType.CRAFTING)));
        assertNull(RegionsFeature.protectedContainerLocation(player, inventory(InventoryType.CREATIVE)));

        PlayerInventory ownInventory = mock(PlayerInventory.class);
        when(ownInventory.getType()).thenReturn(InventoryType.PLAYER);
        when(ownInventory.getLocation()).thenReturn(samePosition);
        when(ownInventory.getHolder()).thenReturn(player);
        assertNull(RegionsFeature.protectedContainerLocation(player, ownInventory));
    }

    @Test
    void physicalContainersStillUseTheirLocationForProtection() {
        assertSame(samePosition, RegionsFeature.protectedContainerLocation(player, inventory(InventoryType.CHEST)));
        assertSame(samePosition, RegionsFeature.protectedContainerLocation(player, inventory(InventoryType.WORKBENCH)));

        PlayerInventory otherInventory = mock(PlayerInventory.class);
        when(otherInventory.getType()).thenReturn(InventoryType.PLAYER);
        when(otherInventory.getLocation()).thenReturn(samePosition);
        when(otherInventory.getHolder()).thenReturn(mock(Player.class));
        assertSame(samePosition, RegionsFeature.protectedContainerLocation(player, otherInventory));
    }

    private Inventory inventory(InventoryType type) {
        Inventory inventory = mock(Inventory.class);
        when(inventory.getType()).thenReturn(type);
        when(inventory.getLocation()).thenReturn(samePosition);
        return inventory;
    }
}

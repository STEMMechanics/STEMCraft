package dev.stemcraft.feature.hub;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class HubLoginPlacementTest {
    @Test
    void suppressionExistsOnlyInsideTheExactLoginTeleport() throws Exception {
        var feature = new HubFeature(mock(STEMCraftAPI.class));
        var hub = mock(World.class);
        var other = mock(World.class);
        var spawn = new Location(hub, 0, 64, 0);
        when(hub.getSpawnLocation()).thenReturn(spawn);
        var worldField = HubFeature.class.getDeclaredField("hubWorld");
        worldField.setAccessible(true);
        worldField.set(feature, hub);

        var player = mock(Player.class);
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        when(player.isOnline()).thenReturn(true);
        when(player.teleport(spawn)).thenAnswer(call -> {
            assertTrue(feature.isLoginPlacement(id, hub));
            assertFalse(feature.isLoginPlacement(id, other));
            return false; // A cancelled teleport also releases the marker.
        });

        assertFalse(feature.isLoginPlacement(id, hub));
        feature.placeAtHubOnLogin(player);
        verify(player).teleport(spawn);
        assertFalse(feature.isLoginPlacement(id, hub));
    }
}

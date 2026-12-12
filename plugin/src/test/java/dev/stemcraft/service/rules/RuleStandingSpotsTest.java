package dev.stemcraft.service.rules;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.util.BoundingBox;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuleStandingSpotsTest {
    private static final Map<String,Object> RADIUS = Map.of("reporter","arithmetic","operator","add","left",1d,"right",1d);
    private static final Map<String,Object> BASE = Map.of("kind","location-of","object","owner");

    @Test
    void sameLevelSearchChoosesNearestAndDoesNotReadUnloadedChunks() {
        var world = mock(World.class);
        var id = UUID.randomUUID();
        when(world.getUID()).thenReturn(id);
        when(world.getMaxHeight()).thenReturn(320);
        var border = mock(WorldBorder.class);
        when(world.getWorldBorder()).thenReturn(border);
        when(border.isInside(any())).thenReturn(true);
        when(world.isChunkLoaded(0,0)).thenReturn(true);
        var safeFloor = mock(Block.class);
        when(safeFloor.getType()).thenReturn(Material.STONE);
        when(safeFloor.getBoundingBox()).thenReturn(new BoundingBox(14,63,1,15,64,2));
        var fartherFloor = mock(Block.class);
        when(fartherFloor.getType()).thenReturn(Material.STONE);
        when(fartherFloor.getBoundingBox()).thenReturn(new BoundingBox(13,63,2,14,64,3));
        var lava = mock(Block.class);
        when(lava.getType()).thenReturn(Material.LAVA);
        when(lava.isPassable()).thenReturn(true);
        var air = mock(Block.class);
        when(air.getType()).thenReturn(Material.AIR);
        when(air.isPassable()).thenReturn(true);
        when(world.getBlockAt(anyInt(),anyInt(),anyInt())).thenAnswer(call -> {
            int x=call.getArgument(0), y=call.getArgument(1), z=call.getArgument(2);
            if (y == 63 && x == 14 && z == 1) return safeFloor;
            if (y == 63 && x == 13 && z == 2) return fartherFloor;
            if (y == 64 && x == 15 && z == 2) return lava;
            return air;
        });
        var expression = RulePositions.normalizeItemLocation(Map.of("kind",RuleStandingSpots.KIND,"base",BASE,"radius",RADIUS));
        var origin = new RulePositions.Point(15.5,64,2.5,id);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld(id)).thenReturn(world);
            assertEquals(new RulePositions.Point(14.5,64,1.5,id), RulePositions.locate(expression,
                reference -> "object:owner".equals(reference) ? origin : null, (player,steps) -> null,
                value -> RuleExpressions.numberValue(value, ignored -> Double.NaN)));
            verify(world,never()).getBlockAt(intThat(x -> x >= 16),anyInt(),anyInt());
            assertNull(RuleStandingSpots.find(origin,1));
            assertFalse(RulePositions.canPlayerStand(origin));
            assertTrue(RulePositions.canPlayerStand(new RulePositions.Point(14.5,64,1.5,id)));
            assertFalse(RulePositions.canPlayerStand(new RulePositions.Point(15.8,64,1.5,id)));
            var condition = RuleExpressions.normalize(Map.of("op",RuleExpressions.CAN_PLAYER_STAND,"position",expression),null);
            assertTrue(RuleExpressions.test(condition,(name,comparison,value) -> false,value -> 0,
                (name,value) -> "",position -> new RulePositions.Point(14.5,64,1.5,id)));
            assertNull(RuleStandingSpots.find(origin,7));
            assertNull(RuleStandingSpots.find(new RulePositions.Point(15.5,64,2.5),2));
        }
    }

    @Test
    void literalSearchRadiusIsValidatedAndDynamicNumberRoundTrips() {
        assertEquals(2d, RulePositions.normalize(Map.of("kind",RuleStandingSpots.KIND,"base",BASE,"radius",2)).get("radius"));
        assertEquals(RADIUS, RulePositions.normalize(Map.of("kind",RuleStandingSpots.KIND,"base",BASE,"radius",RADIUS)).get("radius"));
        assertThrows(IllegalArgumentException.class, () -> RulePositions.normalize(Map.of("kind",RuleStandingSpots.KIND,"base",BASE,"radius",99)));
    }
}

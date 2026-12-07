package dev.stemcraft.integration.worldedit;

import com.sk89q.worldedit.extent.Extent;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.world.biome.BiomeType;
import com.sk89q.worldedit.world.block.BlockState;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class WorldEditModeProtectionTest {
    @Test
    void clipsIndividualWritesAndNotifiesOnce() throws Exception {
        Extent backing = mock(Extent.class);
        BlockState stone = mock(BlockState.class);
        BlockVector3 inside = BlockVector3.at(1, 65, 0);
        BlockVector3 outside = BlockVector3.at(2, 65, 0);
        when(backing.setBlock(inside, stone)).thenReturn(true);
        AtomicInteger notices = new AtomicInteger();
        var extent = new WorldEditModeProtection.ClippedExtent(backing, p -> p.x() < 2, notices::incrementAndGet);

        assertFalse(extent.setBlock(outside, stone));
        assertTrue(extent.setBlock(inside, stone));
        assertFalse(extent.setBlock(BlockVector3.at(3, 65, 0), stone));
        verify(backing).setBlock(inside, stone);
        verifyNoMoreInteractions(backing);
        assertEquals(1, notices.get());
    }

    @Test
    void checksEntireBiomeCellIncludingCoordinatesOnOppositeSide() {
        Extent backing = mock(Extent.class);
        BiomeType biome = mock(BiomeType.class);
        BlockVector3 inside = BlockVector3.at(-5, 65, 0);
        when(backing.setBiome(inside, biome)).thenReturn(true);
        var extent = new WorldEditModeProtection.ClippedExtent(backing, p -> p.x() < -2, () -> { });

        assertTrue(extent.setBiome(inside, biome));
        assertFalse(extent.setBiome(BlockVector3.at(-4, 65, 0), biome));
        verify(backing).setBiome(inside, biome);
        verifyNoMoreInteractions(backing);
    }
}

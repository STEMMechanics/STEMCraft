package dev.stemcraft.service.world.journal;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Hopper;
import org.bukkit.block.data.BlockData;
import org.bukkit.event.inventory.HopperInventorySearchEvent;
import org.bukkit.inventory.Inventory;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

final class JournalHopperWitnessTest {
    private final World world=mock(World.class);
    private final Hopper hopper=state(Hopper.class,64,Material.HOPPER);
    private final BlockState source=state(BlockState.class,65,Material.CHEST);
    private final BlockState temporary=state(BlockState.class,65,Material.CHEST);
    private final Inventory initiator=mock(Inventory.class);
    private final HopperInventorySearchEvent search=new HopperInventorySearchEvent(null,
        HopperInventorySearchEvent.ContainerType.SOURCE,block(64,Material.HOPPER),block(65,Material.CHEST));

    JournalHopperWitnessTest() {
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(initiator.getHolder()).thenReturn(hopper);
    }

    @Test void exactPhysicalPullConsumesOneEarlySnapshot() {
        var witness=new JournalHopperWitness();
        witness.search(search,List.of(source),17);
        assertSame(source,witness.take(List.of(temporary),List.of(hopper),initiator,17));
        assertNull(witness.take(List.of(temporary),List.of(hopper),initiator,17));
    }

    @Test void duplicateSearchAndDifferentTickCannotReuseSnapshot() {
        var witness=new JournalHopperWitness();
        witness.search(search,List.of(source),17);
        witness.search(search,List.of(source),17);
        assertNull(witness.take(List.of(temporary),List.of(hopper),initiator,17));
        witness.search(search,List.of(source),18);
        assertNull(witness.take(List.of(temporary),List.of(hopper),initiator,19));
    }

    @Test void mismatchedEndpointAndMultiBlockSourceAreNotProved() {
        var witness=new JournalHopperWitness();
        witness.search(search,List.of(source),17);
        assertNull(witness.take(List.of(state(BlockState.class,66,Material.CHEST)),List.of(hopper),initiator,17));
        witness.search(search,List.of(source,state(BlockState.class,65,Material.CHEST)),18);
        assertNull(witness.take(List.of(temporary),List.of(hopper),initiator,18));
    }

    private <T extends BlockState> T state(Class<T> cls,int y,Material material) {
        T b=mock(cls);
        when(b.getWorld()).thenReturn(world); when(b.getY()).thenReturn(y); when(b.getType()).thenReturn(material);
        var data=mock(BlockData.class);
        when(data.getAsString()).thenReturn(material.getKey().toString());
        when(b.getBlockData()).thenReturn(data);
        return b;
    }

    private Block block(int y,Material material) {
        var b=mock(Block.class);
        when(b.getWorld()).thenReturn(world); when(b.getY()).thenReturn(y); when(b.getType()).thenReturn(material);
        return b;
    }
}

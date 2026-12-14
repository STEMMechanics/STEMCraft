package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class JournalInventoryStateTest {
    @Test void preservesSnapshotExactlyWithoutExposingItAsBlockData() {
        byte[] bytes = {1,2,3,4};
        String encoded = JournalInventoryState.encode("minecraft:chest[facing=north]",bytes);
        assertTrue(JournalInventoryState.hasInventory(encoded));
        var snapshot = JournalInventoryState.decode(encoded);
        assertEquals("minecraft:chest[facing=north]",snapshot.block());
        assertArrayEquals(bytes,snapshot.items());
        assertNull(JournalInventoryState.decode("minecraft:air").items());
    }

    @Test void exactTransfersRemoveFirstInBothDirections() {
        assertEquals(Optional.of(0), JournalInventoryState.orderConservingPair(
            Map.of("iron",3), Map.of("iron",2), Map.of("iron",7), Map.of("iron",8)));
        assertEquals(Optional.of(1), JournalInventoryState.orderConservingPair(
            Map.of("iron",3), Map.of("iron",4), Map.of("iron",7), Map.of("iron",6)));
    }

    @Test void refusesDuplicatesLossesSwapsAndUnrelatedChanges() {
        assertTrue(JournalInventoryState.orderConservingPair(
            Map.of("iron",3), Map.of("iron",2), Map.of("iron",7), Map.of("iron",9)).isEmpty());
        assertTrue(JournalInventoryState.orderConservingPair(
            Map.of("iron",3), Map.of("iron",1), Map.of("iron",7), Map.of("iron",8)).isEmpty());
        assertTrue(JournalInventoryState.orderConservingPair(
            Map.of("iron",1), Map.of("wood",1), Map.of("wood",1), Map.of("iron",1)).isEmpty());
        assertTrue(JournalInventoryState.orderConservingPair(
            Map.of("special iron",1), Map.of(), Map.of("iron",1), Map.of("iron",2)).isEmpty());
    }
}

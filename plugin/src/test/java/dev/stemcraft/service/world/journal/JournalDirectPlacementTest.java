package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;

import static org.bukkit.event.inventory.ClickType.*;
import static org.bukkit.event.inventory.InventoryAction.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

class JournalDirectPlacementTest {
    @Test void limitsQuantityToTheExactNativeClick() {
        assertEquals(15,JournalPlayerTransfer.placementCredit(PLACE_ALL,LEFT,15,61));
        assertEquals(3,JournalPlayerTransfer.placementCredit(PLACE_SOME,LEFT,15,3));
        assertEquals(1,JournalPlayerTransfer.placementCredit(PLACE_ONE,RIGHT,15,61));
        assertEquals(1,JournalPlayerTransfer.placementCredit(PLACE_ONE,RIGHT,15,1));
    }

    @Test void refusesMislabeledOrNonPlacementActions() {
        assertEquals(0,JournalPlayerTransfer.placementCredit(PLACE_ALL,LEFT,15,3));
        assertEquals(0,JournalPlayerTransfer.placementCredit(PLACE_SOME,LEFT,15,61));
        assertEquals(0,JournalPlayerTransfer.placementCredit(PLACE_ONE,RIGHT,15,0));
        assertEquals(0,JournalPlayerTransfer.placementCredit(PLACE_ONE,LEFT,15,61));
        assertEquals(0,JournalPlayerTransfer.placementCredit(PLACE_ALL,RIGHT,15,61));
        assertEquals(0,JournalPlayerTransfer.placementCredit(SWAP_WITH_CURSOR,LEFT,15,61));
    }
}

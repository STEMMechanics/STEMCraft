package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JournalCursorCloseTest {
    private record Stack(String type,String name,int quantity) {}
    private static final Stack INGOT=new Stack("iron","Journal",5);
    private static final Stack GOLD=new Stack("gold",null,9);
    private final Stack[] chest=new Stack[27],afterChest=new Stack[27],player=new Stack[36],afterPlayer=new Stack[36];

    JournalCursorCloseTest() {
        chest[17]=INGOT;
        chest[26]=afterChest[26]=GOLD;
        player[35]=afterPlayer[35]=GOLD;
        afterPlayer[3]=INGOT;
    }

    @Test void oneWholeExactStackInOnePreviouslyEmptyMainSlot() { assertTrue(valid(17)); }
    @Test void acceptsOneMatchingPartialStackWhenExactlyConserved() {
        player[3]=INGOT;
        afterPlayer[3]=new Stack("iron","Journal",10);
        assertTrue(valid(17));
        afterPlayer[3]=new Stack("iron","Journal",11);
        assertFalse(valid(17));
    }
    @Test void refusesToTreatPreviouslyDifferentMetadataAsAConservedMerge() {
        player[3]=new Stack("iron","Other",2);
        afterPlayer[3]=new Stack("iron","Journal",7);
        assertFalse(valid(17));
    }
    @Test void refusesSplitsAndItemLoss() {
        afterPlayer[3]=new Stack("iron","Journal",2);
        assertFalse(valid(17));
        afterPlayer[2]=new Stack("iron","Journal",3);
        assertFalse(valid(17));
    }
    @Test void refusesChangedMetadataExtraSlotOrWrongSelectedChestSlot() {
        assertFalse(valid(26));
        afterPlayer[3]=new Stack("iron","Other",5);
        assertFalse(valid(17));
        afterPlayer[3]=INGOT;
        afterChest[26]=null;
        assertFalse(valid(17));
    }
    private boolean valid(int slot) {
        return JournalPlayerTransfer.exactCursorClose(chest,afterChest,player,afterPlayer,slot,
            (a,b) -> a.type().equals(b.type()) && java.util.Objects.equals(a.name(),b.name()),
            item -> item==null ? 0 : item.quantity());
    }
}

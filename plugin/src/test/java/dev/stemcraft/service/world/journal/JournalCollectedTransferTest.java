package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class JournalCollectedTransferTest {
    private record Stack(String metadata,int count) {}
    private final Stack[] chest=new Stack[27],afterChest=new Stack[27],player=new Stack[36],afterPlayer=new Stack[36];

    JournalCollectedTransferTest() {
        chest[3]=new Stack("Tagged",12);
        chest[11]=new Stack("Tagged",7);
        chest[22]=new Stack("Tagged",13);
        chest[26]=afterChest[26]=new Stack("Not this stack",5);
        player[9]=new Stack("Tagged",60);
        afterPlayer[9]=new Stack("Tagged",64);
        afterPlayer[10]=new Stack("Tagged",28);
    }

    @Test void multiSlotChestDebitAndRecipientSplitConservesExactly() {
        assertEquals(32,JournalPlayerTransfer.collectedAmount(chest,afterChest,3,JournalCollectedTransferTest::similar,JournalCollectedTransferTest::amount));
        assertTrue(valid());
    }
    @Test void changedComponentsAndNewCopiesAreRefused() {
        afterPlayer[10]=new Stack("other",28); assertFalse(valid());
        afterPlayer[10]=new Stack("Tagged",29); assertFalse(valid());
        afterPlayer[10]=new Stack("Tagged",28);
        afterChest[22]=new Stack("other",9); assertFalse(valid());
    }
    @Test void singleSlotAndInterveningMainMovementAreRefused() {
        afterChest[11]=chest[11]; afterChest[22]=chest[22];
        afterPlayer[10]=new Stack("Tagged",8); assertFalse(valid());
        afterChest[11]=afterChest[22]=null;
        afterPlayer[10]=new Stack("Tagged",28);
        player[20]=new Stack("Existing",1); assertFalse(valid());
    }
    @Test void partialDebitIsAllowedOnlyForMatchingStackAndCompleteSourcePickup() {
        afterChest[22]=new Stack("Tagged",2);
        afterPlayer[10]=new Stack("Tagged",26);
        assertTrue(valid());
        afterChest[3]=new Stack("Tagged",1);
        afterPlayer[10]=new Stack("Tagged",25);
        assertFalse(valid());
    }
    private boolean valid() {
        return JournalPlayerTransfer.exactCollectedTransfer(chest,afterChest,player,afterPlayer,3,
            JournalCollectedTransferTest::similar,JournalCollectedTransferTest::amount);
    }
    private static boolean similar(Stack a,Stack b) {return a.metadata().equals(b.metadata());}
    private static int amount(Stack a) {return a==null ? 0 : a.count();}
}

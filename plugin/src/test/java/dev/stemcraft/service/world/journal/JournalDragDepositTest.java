package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class JournalDragDepositTest {
    private record Stack(String metadata,int amount) {}
    private final Stack[] beforePlayer=new Stack[36],afterPlayer=new Stack[36],beforeChest=new Stack[27],afterChest=new Stack[27];

    JournalDragDepositTest() {
        beforePlayer[9]=new Stack("start",15);
        beforePlayer[35]=afterPlayer[35]=new Stack("sentinel",9);
        beforeChest[2]=new Stack("start",3);
        afterChest[2]=new Stack("start",5);
        afterChest[3]=new Stack("start",1);
        afterPlayer[0]=new Stack("start",12);
        beforeChest[26]=afterChest[26]=new Stack("sentinel",7);
    }

    @Test void keyStockCanFillTwoChestSlotsAndReturnExactRemainder() {
        assertTrue(valid());
        afterPlayer[0]=null;
        afterPlayer[9]=new Stack("start",12);
        assertTrue(valid());
    }
    @Test void permitsAnExactSingleSlotCreditWithTheMatchingPlayerDebit() {
        afterChest[2]=new Stack("start",6);
        afterChest[3]=null;
        assertTrue(valid());
        afterPlayer[0]=new Stack("start",13);
        assertFalse(valid());
    }

    @Test void permitsFullDistributionWithoutRemainder() {
        afterChest[2]=new Stack("start",10);
        afterChest[3]=new Stack("start",8);
        afterPlayer[0]=null;
        assertTrue(valid());
    }
    @Test void refusesRemainderMergedIntoExistingPlayerStockOrDropped() {
        beforePlayer[0]=new Stack("start",2);
        afterPlayer[0]=new Stack("start",14);
        assertFalse(valid());
        beforePlayer[0]=null; afterPlayer[0]=null;
        assertFalse(valid());
    }
    @Test void refusesWrongMetadataDuplicatedResidualAndUnrelatedStock() {
        afterChest[3]=new Stack("other",1); assertFalse(valid());
        afterChest[3]=new Stack("start",1); afterPlayer[9]=new Stack("start",12); assertFalse(valid());
        afterPlayer[9]=null; afterChest[26]=null; assertFalse(valid());
    }
    private boolean valid() {
        return JournalPlayerTransfer.exactDragDeposit(beforePlayer,afterPlayer,beforeChest,afterChest,9,
            (a,b)->a.metadata().equals(b.metadata()),s->s==null ? 0 : s.amount());
    }
}

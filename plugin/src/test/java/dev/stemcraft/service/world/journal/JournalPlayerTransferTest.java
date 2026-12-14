package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class JournalPlayerTransferTest {
    private record Stack(String item, String name, int count) {}
    private static final Stack IRON=new Stack("iron","named",5);
    private static final Stack PLAIN=new Stack("iron",null,5);

    @Test void oneClickedStackMaySplitAcrossMatchingRecipientSlots() {
        assertTrue(moves(new Stack[]{IRON,null}, new Stack[]{null,null},
            new Stack[]{new Stack("iron","named",62),null},
            new Stack[]{new Stack("iron","named",64),new Stack("iron","named",3)},0));
    }

    @Test void rejectsDuplicationAndDisappearingItems() {
        assertFalse(moves(new Stack[]{IRON},new Stack[]{null},new Stack[]{null},new Stack[]{new Stack("iron","named",6)},0));
        assertFalse(moves(new Stack[]{IRON},new Stack[]{null},new Stack[]{null},new Stack[]{new Stack("iron","named",4)},0));
    }

    @Test void rejectsOtherSourceSlotsChanging() {
        assertFalse(moves(new Stack[]{IRON,PLAIN},new Stack[]{null,null},new Stack[]{null},new Stack[]{IRON},0));
        assertFalse(moves(new Stack[]{IRON,PLAIN},new Stack[]{null,IRON},new Stack[]{null},new Stack[]{IRON},0));
    }

    @Test void rejectsUnrelatedRecipientMovementAndMetadataSubstitution() {
        assertFalse(moves(new Stack[]{IRON},new Stack[]{null},new Stack[]{null,PLAIN},new Stack[]{IRON,null},0));
        assertFalse(moves(new Stack[]{IRON},new Stack[]{null},new Stack[]{null},new Stack[]{PLAIN},0));
    }

    @Test void acceptsPartialTransferAndRejectsWrongClickedSlot() {
        Stack two=new Stack("iron","named",2),three=new Stack("iron","named",3);
        assertTrue(moves(new Stack[]{IRON,null},new Stack[]{two,null},new Stack[]{null},new Stack[]{three},0));
        assertFalse(moves(new Stack[]{IRON,null},new Stack[]{two,null},new Stack[]{null},new Stack[]{three},1));
    }

    private static boolean moves(Stack[] a,Stack[] b,Stack[] c,Stack[] d,int slot) {
        return JournalPlayerTransfer.movement(a,b,c,d,slot,
            (s,t) -> s.item.equals(t.item) && java.util.Objects.equals(s.name,t.name),
            item -> item==null ? 0 : item.count);
    }
}

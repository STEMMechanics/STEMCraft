package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class JournalHotbarSwapTest {
    record Stack(String type,String display,int count) {}
    private static final Stack CHARM=new Stack("emerald","Named charm",7);
    private static final Stack ORE=new Stack("iron","Tagged ore",2);
    private static final Stack OTHER=new Stack("gold",null,8);
    private final Stack[] p=new Stack[36], q=new Stack[36], c=new Stack[27], d=new Stack[27];
    private static final int HOTBAR=7,CHEST=23,KEY=CHEST*9+HOTBAR;

    JournalHotbarSwapTest() {
        p[HOTBAR]=CHARM; d[CHEST]=CHARM;
        c[CHEST]=ORE; q[HOTBAR]=ORE;
        p[35]=q[35]=OTHER;
    }

    @Test void exactTwoNonemptyStacksSwapWithMetadataPreserved() { assertTrue(valid(KEY)); }
    @Test void refusesWrongSlotAndOffhandIndex() { assertFalse(valid(KEY-1)); assertFalse(valid(-1)); assertFalse(valid(27*9)); }
    @Test void refusesEmptyStacksAndSingleSidedMovement() { p[HOTBAR]=null; d[CHEST]=null; assertFalse(valid(KEY)); }
    @Test void refusesExtraSlotEditAndDifferentMetadata() {
        d[2]=OTHER;
        assertFalse(valid(KEY));
        d[2]=null;
        q[HOTBAR]=new Stack("iron",null,2);
        assertFalse(valid(KEY));
    }
    @Test void refusesExtraCopyAndInexactAmount() {
        q[HOTBAR]=new Stack("iron","Tagged ore",1);
        assertFalse(valid(KEY));
        q[HOTBAR]=ORE;
        d[3]=CHARM;
        assertFalse(valid(KEY));
    }
    private boolean valid(int key) {
        return JournalPlayerTransfer.exactSwap(p,q,c,d,key,item -> item==null ? 0 : item.count());
    }
}

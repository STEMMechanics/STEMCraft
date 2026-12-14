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
    @Test void acceptsExactOneEmptySlotBothDirectionsButRejectsFromNothing() {
        p[HOTBAR]=null; d[CHEST]=null;
        assertTrue(valid(KEY));
        p[HOTBAR]=CHARM; d[CHEST]=CHARM;
        c[CHEST]=null; q[HOTBAR]=null;
        assertTrue(valid(KEY));
        p[HOTBAR]=null; d[CHEST]=null;
        assertFalse(valid(KEY));
    }
    @Test void offhandUsesExactSlotAndVersionWithoutAcceptingLegacyAsOffhand() {
        Stack[] a=new Stack[37], b=new Stack[37];
        for(int i=0;i<36;i++) a[i]=b[i]=p[i];
        a[36]=CHARM; b[36]=ORE;
        assertTrue(JournalPlayerTransfer.exactOffhandSwap(a,b,c,d,CHEST,JournalHotbarSwapTest::size));
        b[7]=ORE;
        assertFalse(JournalPlayerTransfer.exactOffhandSwap(a,b,c,d,CHEST,JournalHotbarSwapTest::size));
        assertFalse(JournalPlayerTransfer.exactOffhandSwap(p,q,c,d,CHEST,JournalHotbarSwapTest::size));
        assertEquals("legacy",JournalPlayerTransfer.checkedPlayerPayload("legacy",false));
        assertEquals("modern",JournalPlayerTransfer.checkedPlayerPayload("v2:modern",true));
        assertThrows(IllegalArgumentException.class,()->JournalPlayerTransfer.checkedPlayerPayload("legacy",true));
        assertThrows(IllegalArgumentException.class,()->JournalPlayerTransfer.checkedPlayerPayload("v2:modern",false));
    }
    private static int size(Stack item) { return item==null ? 0 : item.count(); }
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

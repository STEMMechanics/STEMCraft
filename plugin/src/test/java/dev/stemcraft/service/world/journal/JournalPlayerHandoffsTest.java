package dev.stemcraft.service.world.journal;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class JournalPlayerHandoffsTest {
    private final UUID id=UUID.randomUUID();
    private final JournalPlayerHandoffs<String> handoffs=new JournalPlayerHandoffs<>(2);
    @Test void needsOneAllowedEdgeAndFreshNonceOneTime() {
        var first=handoffs.offer(id,"exact",10,100);
        assertNull(handoffs.join(id,first.toString(),20));
        var next=handoffs.offer(id,"exact",21,100);
        handoffs.preLogin(id,true,22);
        assertEquals("exact",handoffs.join(id,next.toString(),23));
        assertNull(handoffs.join(id,next.toString(),24));
    }
    @Test void refusesIdenticalStorageWithoutMarkerWrongAccountAndDuplicateAdmission() {
        var first=handoffs.offer(id,"exact",10,100);
        handoffs.preLogin(id,true,11);
        assertNull(handoffs.join(UUID.randomUUID(),first.toString(),12));
        assertNull(handoffs.join(id,null,13));
        var next=handoffs.offer(id,"exact",14,100);
        handoffs.preLogin(id,true,15);
        handoffs.preLogin(id,true,16);
        assertNull(handoffs.join(id,next.toString(),17));
    }
    @Test void refusalExpiryAndChestInvalidationNeverRestoreGrant() {
        var first=handoffs.offer(id,"exact",10,100);
        handoffs.preLogin(id,false,11); handoffs.preLogin(id,true,12);
        assertNull(handoffs.join(id,first.toString(),13));
        var second=handoffs.offer(id,"exact",20,100);
        handoffs.preLogin(id,true,21); handoffs.revokeIf(scope -> scope.equals("exact"));
        assertNull(handoffs.join(id,second.toString(),22));
        var third=handoffs.offer(id,"exact",30,100);
        handoffs.preLogin(id,true,31);
        assertNull(handoffs.join(id,third.toString(),101));
    }
    @Test void boundedCapacityDoesNotDiscardAnotherValidAccount() {
        var first=handoffs.offer(id,"exact",10,100);
        assertNotNull(handoffs.offer(UUID.randomUUID(),"other",10,100));
        assertNull(handoffs.offer(UUID.randomUUID(),"excess",10,100));
        handoffs.preLogin(id,true,11);
        assertEquals("exact",handoffs.join(id,first.toString(),12));
    }
}

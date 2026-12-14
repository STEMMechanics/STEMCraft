package dev.stemcraft.service.world.journal;

import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JournalSurvivalPickupAuditTest {
    private final ItemStack source = stack(1, false);

    private ItemStack stack(int amount, boolean sameFamily) {
        var stack = mock(ItemStack.class);
        when(stack.getAmount()).thenReturn(amount);
        if (sameFamily) when(stack.isSimilar(source)).thenReturn(true);
        return stack;
    }

    @Test void findsOneNewOrMergedItemIncludingOffhand() {
        for (int slot : new int[]{1, 8, 40}) {
            var before = new ItemStack[41];
            var after = new ItemStack[41];
            after[slot] = stack(1, true);
            assertEquals(slot, JournalSurvivalPickupAudit.receivingSlot(source, before, after));
            before[slot] = stack(4, true);
            after[slot] = stack(5, true);
            assertEquals(slot, JournalSurvivalPickupAudit.receivingSlot(source, before, after));
        }
    }

    @Test void refusesUnrelatedMutationOrWrongAmount() {
        var before = new ItemStack[41];
        var after = new ItemStack[41];
        after[1] = stack(1, true);
        after[7] = stack(1, false);
        assertEquals(-1, JournalSurvivalPickupAudit.receivingSlot(source, before, after));
        after[7] = null;
        after[1] = stack(2, true);
        assertEquals(-1, JournalSurvivalPickupAudit.receivingSlot(source, before, after));
    }

    @Test void refusesWrongFamilyArmourAndUnknownInventoryShape() {
        var before = new ItemStack[41];
        var after = new ItemStack[41];
        after[0] = stack(1, false);
        assertEquals(-1, JournalSurvivalPickupAudit.receivingSlot(source, before, after));
        after[0] = null;
        after[36] = stack(1, true);
        assertEquals(-1, JournalSurvivalPickupAudit.receivingSlot(source, before, after));
        assertEquals(-1, JournalSurvivalPickupAudit.receivingSlot(source, new ItemStack[40], after));
        var extended = new ItemStack[43];
        extended[40] = stack(1, true);
        assertEquals(40, JournalSurvivalPickupAudit.receivingSlot(source, new ItemStack[43], extended));
        extended[42] = stack(1, false);
        assertEquals(-1, JournalSurvivalPickupAudit.receivingSlot(source, new ItemStack[43], extended));
    }

    @Test void pickupTrailNeedsOneChangedDestinationWithoutSplitting() {
        var before = new ItemStack[27];
        var after = new ItemStack[27];
        assertEquals(-1, JournalPickupTrail.destination(before, after));
        after[2] = stack(4, true);
        assertEquals(2, JournalPickupTrail.destination(before, after));
        before[2] = stack(3, true);
        assertEquals(2, JournalPickupTrail.destination(before, after));
        after[3] = stack(1, true);
        assertEquals(-1, JournalPickupTrail.destination(before, after));
        assertEquals(-1, JournalPickupTrail.destination(before, new ItemStack[36]));
    }

    @Test void acceptsOnlyACompleteStackGoingToOneSlot() {
        var before = new ItemStack[43];
        var after = new ItemStack[43];
        when(source.getAmount()).thenReturn(12);
        before[1] = stack(5,true);
        after[1] = stack(17,true);
        assertEquals(1,JournalSurvivalPickupAudit.receivingSlot(source,before,after));
        after[1] = stack(16,true);
        assertEquals(-1,JournalSurvivalPickupAudit.receivingSlot(source,before,after));
        after[3] = stack(1,true);
        assertEquals(-1,JournalSurvivalPickupAudit.receivingSlot(source,before,after));
    }

    @Test void pickupOriginIsOneUseAndBoundToOriginalEntityWorldAndTime() {
        var audit = new JournalSurvivalPickupAudit();
        var world = UUID.randomUUID();
        var item = UUID.randomUUID();
        var other = UUID.randomUUID();
        var origin = new JournalSurvivalPickupAudit.Origin(world,item,"bytes","action","cause",100);
        audit.track(origin);
        assertNull(audit.take(other,null,101));
        assertEquals(origin,audit.take(item,null,101));
        assertNull(audit.take(item,null,101));
        audit.track(origin);
        audit.clearWorld(world);
        assertNull(audit.take(item,null,102));
        audit.track(origin);
        assertNull(audit.take(item,null,2501));
        audit.track(origin);
        audit.invalidate(item);
        assertNull(audit.take(item,null,104));
    }
}

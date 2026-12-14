package dev.stemcraft.service.world.journal;

import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
}

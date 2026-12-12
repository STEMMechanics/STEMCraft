package dev.stemcraft.service.rules;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuleInventoryTest {
    @Test
    void addingFillsMatchingStackBeforeTakingAFreeSlot() {
        var cookie = mock(ItemStack.class);
        var oldStack = mock(ItemStack.class);
        var newStack = mock(ItemStack.class);
        when(cookie.getMaxStackSize()).thenReturn(64);
        when(cookie.clone()).thenReturn(newStack);
        when(oldStack.isSimilar(cookie)).thenReturn(true);
        when(oldStack.getType()).thenReturn(Material.COOKIE);
        when(oldStack.getAmount()).thenReturn(63);
        when(newStack.getAmount()).thenReturn(2);
        ItemStack[] slots = {oldStack,null};
        assertTrue(RuleInventory.add(slots,cookie,3,64));
        verify(oldStack).setAmount(64);
        verify(newStack).setAmount(2);
        assertSame(newStack,slots[1]);
    }

    @Test
    void fullInventoryDoesNotHaveRoomForDifferentItem() {
        var prize = mock(ItemStack.class);
        var full = mock(ItemStack.class);
        when(prize.getMaxStackSize()).thenReturn(64);
        when(full.getType()).thenReturn(Material.STONE);
        assertFalse(RuleInventory.add(new ItemStack[]{full},prize,1,64));
        verify(full,never()).setAmount(anyInt());
    }

    @Test
    void singleRewardCanOnlyBeRemovedOnce() {
        var reward = mock(ItemStack.class);
        when(reward.isSimilar(reward)).thenReturn(true);
        when(reward.getAmount()).thenReturn(1);
        ItemStack[] stock = {reward};
        assertTrue(RuleInventory.remove(stock,reward,1));
        assertFalse(RuleInventory.remove(stock,reward,1));
        assertNull(stock[0]);
    }
}

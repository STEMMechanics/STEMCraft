package dev.stemcraft.command;

import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.command.Command;
import dev.stemcraft.api.command.CommandContext;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;

class ItemIdCommandTest {
    @Test
    void distinguishesCustomAndVanillaItemsWithoutChangingTheStack() {
        var api = mock(STEMCraftAPI.class, RETURNS_DEEP_STUBS);
        var command = new ItemIdCommand(mock(STEMCraft.class), api);
        var player = mock(Player.class);
        var inventory = mock(PlayerInventory.class);
        var pie = mock(ItemStack.class);
        var plain = mock(ItemStack.class);
        var ctx = mock(CommandContext.class);
        when(ctx.asPlayer()).thenReturn(player);
        when(player.getInventory()).thenReturn(inventory);
        when(inventory.getItemInMainHand()).thenReturn(pie, plain);
        when(pie.getType()).thenReturn(Material.PUMPKIN_PIE);
        when(plain.getType()).thenReturn(Material.PUMPKIN_PIE);
        when(api.items().getCustomItemId(pie)).thenReturn("apple-pie");
        command.onExecute(mock(Command.class), ctx);
        command.onExecute(mock(Command.class), ctx);
        verify(ctx, times(2)).info("Minecraft ID: minecraft:pumpkin_pie");
        verify(ctx).returnInfo("STEMCraft ID: apple-pie");
        verify(ctx).returnInfo("STEMCraft ID: None (not a STEMCraft item)");
        verify(inventory, times(2)).getItemInMainHand();
        verifyNoMoreInteractions(inventory);
    }
}

package dev.stemcraft.service;

import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.rules.ConsumableScripts;
import dev.stemcraft.service.rules.RulesServiceImpl;
import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class LootServiceBreakScriptTest {
    private STEMCraftAPI api;
    private Player player;
    private Block block;
    private BlockBreakEvent event;
    private LootServiceImpl loot;
    private final Location location = new Location(null,1,64,2);

    @BeforeEach void setUp() {
        MockBukkit.mock();
        api = mock(STEMCraftAPI.class,RETURNS_DEEP_STUBS);
        var plugin = mock(STEMCraft.class);
        var rules = new RulesServiceImpl(plugin,api);
        when(api.rules()).thenReturn(rules);
        loot = new LootServiceImpl(plugin,api);
        player = mock(Player.class,RETURNS_DEEP_STUBS);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn("TestMiner");
        when(player.isOnline()).thenReturn(true);
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        var hand = mock(ItemStack.class);
        when(hand.getType()).thenReturn(Material.AIR);
        when(player.getInventory().getItemInMainHand()).thenReturn(hand);
        block = mock(Block.class);
        when(block.getType()).thenReturn(Material.STONE);
        when(block.getLocation()).thenReturn(location);
        event = new BlockBreakEvent(block,player);
        var script = Map.of("blocks",List.of(Map.of("type","active-for","seconds",30,
            "children",List.of(Map.of("type","on-item-drops","children",List.of(Map.of("type","say",
                "message",Map.of("kind","object","value",Map.of("kind","block","property","name")))))))));
        rules.consumables().orElseThrow().compile(new ConsumableScripts.Source("rule-program",script)).run(player);
    }

    @AfterEach void tearDown() { MockBukkit.unmock(); }

    @Test void successfulHandBreakDoesNotRequireDrops() {
        event.setDropItems(false);
        loot.captureBlockBreak(event);
        when(block.getType()).thenReturn(Material.AIR);
        finishTick();
        verify(player).sendMessage(Component.text("stone"));
    }

    @Test void normalDropEventDoesNotAlsoRunFallbackEvenIfItemsAreEmpty() {
        loot.captureBlockBreak(event);
        when(block.getType()).thenReturn(Material.AIR);
        var state = mock(BlockState.class);
        when(state.getLocation()).thenReturn(location);
        when(state.getType()).thenReturn(Material.STONE);
        loot.handleBlockDrops(new BlockDropItemEvent(block,state,player,new ArrayList<>()));
        finishTick();
        verify(player,times(1)).sendMessage(Component.text("stone"));
    }

    @Test void failedBreakDoesNotRunTheFallback() {
        event.setDropItems(false);
        loot.captureBlockBreak(event);
        finishTick();
        verify(player,never()).sendMessage(any(Component.class));
    }

    private void finishTick() {
        var callback = ArgumentCaptor.forClass(Runnable.class);
        verify(api.tasks()).nextTick(callback.capture());
        callback.getValue().run();
    }
}

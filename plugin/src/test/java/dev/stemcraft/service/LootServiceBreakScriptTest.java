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
import org.bukkit.entity.Item;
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

import static org.junit.jupiter.api.Assertions.*;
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

    @Test void aStackCanDoubleAndAnotherCanBeRemovedWithoutCancellingTheBreak() {
        var drops = Map.of("kind","event-list","name","items");
        var amount = Map.of("reporter","entry-count","object","entry-item");
        var ifGravel = Map.of("type","if-expression","test",Map.of("op","is","source","entry-material","value","gravel"),
            "children",List.of(Map.of("type","set-stack-amount","stack","entry-item","amount",0)),
            "otherwise",List.of(Map.of("type","set-stack-amount","stack","entry-item","amount",
                Map.of("reporter","arithmetic","operator","multiply","left",amount,"right",2))));
        activate(List.of(Map.of("type","for-each-player","list",drops,"children",List.of(ifGravel))));
        Item gravel = drop(Material.GRAVEL,3), flint = drop(Material.FLINT,2);
        var result = dropEvent(List.of(gravel,flint));
        loot.handleBlockDrops(result);
        assertEquals(List.of(flint),result.getItems());
        var updated = ArgumentCaptor.forClass(ItemStack.class);
        verify(flint).setItemStack(updated.capture());
        assertEquals(Material.FLINT,updated.getValue().getType());
        assertEquals(4,updated.getValue().getAmount());
        assertFalse(result.isCancelled());
    }

    @Test void clearingAVariableThatHoldsDropsEmptiesTheWholeEvent() {
        var source = Map.of("kind","event-list","name","items");
        activate(List.of(Map.of("type","set-variable","variable-name","loot",
                "variable-value",Map.of("kind","list-value","value",source)),
            Map.of("type","clear-list","list",Map.of("kind","variable","name","loot"))));
        var entries = java.util.stream.IntStream.range(0,30).mapToObj(i -> drop(Material.FLINT,1)).toList();
        var result = dropEvent(entries);
        loot.handleBlockDrops(result);
        assertTrue(result.getItems().isEmpty());
        assertFalse(result.isCancelled());
    }

    private void activate(List<?> blocks) {
        var script = Map.of("blocks",List.of(Map.of("type","active-for","seconds",30,
            "children",List.of(Map.of("type","on-item-drops","children",blocks)))));
        api.rules().consumables().orElseThrow().compile(new ConsumableScripts.Source("rule-program",script)).run(player);
    }

    private Item drop(Material material, int amount) {
        var item = mock(Item.class);
        when(item.getItemStack()).thenReturn(ItemStack.of(material,amount));
        return item;
    }

    private BlockDropItemEvent dropEvent(List<Item> items) {
        var state = mock(BlockState.class);
        when(state.getType()).thenReturn(Material.STONE);
        when(state.getLocation()).thenReturn(location);
        return new BlockDropItemEvent(block,state,player,new ArrayList<>(items));
    }

    private void finishTick() {
        var callback = ArgumentCaptor.forClass(Runnable.class);
        verify(api.tasks()).nextTick(callback.capture());
        callback.getValue().run();
    }
}

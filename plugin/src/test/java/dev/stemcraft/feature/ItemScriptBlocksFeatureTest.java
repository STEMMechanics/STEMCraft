package dev.stemcraft.feature;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.item.ItemService;
import dev.stemcraft.api.service.message.MessageService;
import dev.stemcraft.api.service.task.TaskService;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.type.Bed;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockbukkit.mockbukkit.MockBukkit;

import javax.imageio.ImageIO;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItemScriptBlocksFeatureTest {
    private static final String PACK = "/data-packs/stemcraft-homebound/";
    private static final String ID = "homebound-charm";

    @Test void bundledPackHasValidScriptRecipeAndInventoryTexture() throws Exception {
        var yaml = new YamlConfiguration();
        try (var reader = new InputStreamReader(getClass().getResourceAsStream(PACK + "config.yml"),
                StandardCharsets.UTF_8)) {
            yaml.load(reader);
        }
        var definition = ItemScriptBlocksFeature.compile(yaml.getConfigurationSection("custom-items." + ID), ID);
        assertFalse(definition.deathDrop());
        assertTrue(definition.policy().allows("survival_the_end"));
        assertFalse(definition.policy().allows("hub"));
        assertEquals(3, definition.policy().warmUp());
        assertEquals(60, definition.policy().cooldown());
        assertEquals(List.of("OAK_PLANKS", "RED_WOOL", "COPPER_INGOT"),
            yaml.getStringList("recipes.shapeless.homebound_charm.ingredients"));
        try (var stream = getClass().getResourceAsStream(
                PACK + "contents/stemcraft_homebound/textures/item/homebound_charm.png")) {
            var image = ImageIO.read(stream);
            assertEquals(16, image.getWidth());
            assertEquals(16, image.getHeight());
            assertTrue(image.getColorModel().hasAlpha());
        }
    }

    @Test void validatesBothBranchesAndReportsExactField() throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString(source().replace("type: error", "type: erorr"));
        var error = assertThrows(IllegalArgumentException.class, () ->
            ItemScriptBlocksFeature.compile(yaml.getConfigurationSection("custom-items." + ID), ID));
        assertTrue(error.getMessage().contains("scriptblocks[0].do[0].else[0].tell.type"));
        assertTrue(error.getMessage().contains("erorr"));
    }

    @Test void onlyRunsSelectedBranchAndTreatsMissingBedAsExpected() throws Exception {
        var program = program();
        var context = mock(ItemScriptProgram.Context.class);
        program.run(context);
        verify(context).tell(ItemScriptProgram.MessageType.ERROR, "Set a bed with room beside it in this world first.");
        verify(context, never()).teleport(any());
        var bed = new Location(null, 12, 65, 34);
        when(context.respawnPoint()).thenReturn(bed);
        when(context.teleport(bed)).thenReturn(true);
        program.run(context);
        verify(context).teleport(bed);
        when(context.teleport(bed)).thenReturn(false);
        assertTrue(assertThrows(ItemScriptProgram.ScriptFailure.class, () -> program.run(context))
            .getMessage().contains(".then[0]"));
    }

    @Test void reloadRetainsLastGoodScriptAndPolicyButRespectsPackDisable(@TempDir Path root) throws Exception {
        MockBukkit.mock();
        try {
            var pack = Files.createDirectory(root.resolve("homebound")).resolve("config.yml");
            Files.writeString(pack, source());
            var api = mock(STEMCraftAPI.class);
            var items = mock(ItemService.class);
            when(api.items()).thenReturn(items);
            when(api.messages()).thenReturn(mock(MessageService.class));
            var charm = new ItemStack(Material.AMETHYST_SHARD);
            when(items.getCustomItemId(charm)).thenReturn(ID);
            var feature = new ItemScriptBlocksFeature(api);
            feature.reloadPacks(root);
            assertTrue(feature.suppressDeathDrop(charm));
            assertFalse(feature.suppressDeathDrop(new ItemStack(Material.BREAD)));

            Files.writeString(pack, source().replace("death-drop: false", "death-drop: true")
                .replace("type: error", "type: erorr"));
            feature.reloadPacks(root);
            assertTrue(feature.suppressDeathDrop(charm));
            Files.writeString(pack, "broken: [");
            feature.reloadPacks(root);
            assertTrue(feature.suppressDeathDrop(charm));
            Files.writeString(pack, source().replace("enabled: true", "enabled: false"));
            feature.reloadPacks(root);
            assertFalse(feature.suppressDeathDrop(charm));
        } finally { MockBukkit.unmock(); }
    }

    @Test void warmUpRechecksBedAndOnlySuccessfulTeleportStartsCooldown(@TempDir Path root) throws Exception {
        MockBukkit.mock();
        try {
            var pack = Files.createDirectory(root.resolve("homebound")).resolve("config.yml");
            Files.writeString(pack, source());
            var api = mock(STEMCraftAPI.class);
            var tasks = mock(TaskService.class);
            var items = mock(ItemService.class);
            var messages = mock(MessageService.class);
            when(api.tasks()).thenReturn(tasks);
            when(api.items()).thenReturn(items);
            when(api.messages()).thenReturn(messages);
            var charm = new ItemStack(Material.AMETHYST_SHARD);
            when(items.getCustomItemId(charm)).thenReturn(ID);
            when(items.getItemName(charm)).thenReturn("Homebound Charm");
            var player = mock(Player.class);
            var inventory = mock(PlayerInventory.class);
            var world = mock(World.class);
            when(world.getName()).thenReturn("survival");
            var block = mock(Block.class);
            when(world.getBlockAt(any(Location.class))).thenReturn(block);
            when(player.getUniqueId()).thenReturn(UUID.randomUUID());
            when(player.getWorld()).thenReturn(world);
            when(player.getInventory()).thenReturn(inventory);
            when(inventory.getItemInMainHand()).thenReturn(charm);
            when(player.isOnline()).thenReturn(true);
            var raw = new Location(world, 4, 64, 4);
            var safe = new Location(world, 5.5, 64, 4.5);
            var feature = new ItemScriptBlocksFeature(api);
            feature.reloadPacks(root);
            ArgumentCaptor<Runnable> delayed = ArgumentCaptor.forClass(Runnable.class);

            assertTrue(feature.beginUse(player, charm));
            verify(tasks).runOnceDelay(anyString(), eq(60L), delayed.capture());
            delayed.getValue().run();  // Bed is absent when the warm-up ends.
            verify(player, never()).teleport(any(Location.class), any(PlayerTeleportEvent.TeleportCause.class));
            verify(messages).error(eq(player), contains("Set a bed"), any(Object[].class));

            when(block.getBlockData()).thenReturn(mock(Bed.class));
            when(player.getRespawnLocation(false)).thenReturn(raw);
            when(player.getRespawnLocation()).thenReturn(safe);
            when(player.teleport(safe, PlayerTeleportEvent.TeleportCause.PLUGIN)).thenReturn(false, true);
            assertTrue(feature.beginUse(player, charm));
            verify(tasks, times(2)).runOnceDelay(anyString(), eq(60L), delayed.capture());
            delayed.getValue().run();  // An external plugin vetoes the teleport.
            assertTrue(feature.beginUse(player, charm));
            verify(tasks, times(3)).runOnceDelay(anyString(), eq(60L), delayed.capture());
            delayed.getValue().run();
            verify(player, times(2)).teleport(safe, PlayerTeleportEvent.TeleportCause.PLUGIN);
            assertTrue(feature.beginUse(player, charm));
            verify(tasks, times(3)).runOnceDelay(anyString(), eq(60L), any());
        } finally { MockBukkit.unmock(); }
    }

    private static ItemScriptProgram program() throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString(source());
        return ItemScriptBlocksFeature.compile(yaml.getConfigurationSection("custom-items." + ID), ID).program();
    }

    private static String source() throws Exception {
        try (var stream = ItemScriptBlocksFeatureTest.class.getResourceAsStream(PACK + "config.yml")) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}

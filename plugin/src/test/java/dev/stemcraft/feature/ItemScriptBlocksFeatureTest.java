package dev.stemcraft.feature;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.item.ItemService;
import dev.stemcraft.api.service.message.MessageService;
import dev.stemcraft.api.service.task.TaskService;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItemScriptBlocksFeatureTest {
    private static final String PACK = "/data-packs/stemcraft-homebound/";
    private static final String ID = "homebound-charm";

    @Test
    void itemUseCanEditTheOnlinePlayerListBeforeTellingIt() {
        var source = List.of(Map.of("event","item-use","do",List.of(
            Map.of("set-player-list",Map.of("name","team","list",Map.of("kind","online-players"))),
            Map.of("remove-player-from-list",Map.of("name","team","player-name","current")),
            Map.of("add-player-to-list",Map.of("name","team","player-name","JESS")),
            Map.of("tell",Map.of("recipients",Map.of("kind","list","name","team"),"message","Good game!")))));
        var context = mock(ItemScriptProgram.Context.class);
        when(context.onlinePlayers()).thenReturn(List.of("Alex","Jess","Sam"));
        when(context.playerName()).thenReturn("Alex");
        ItemScriptProgram.compileEvents(source,"test").get(ItemScriptProgram.Trigger.USE).program().run(context);
        verify(context).tellPlayers(ItemScriptProgram.MessageType.INFO,"Good game!",java.util.Set.of("Jess","Sam"));
    }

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
        assertEquals("minecraft:block.note_block.bass", definition.policy().feedback().cooldownSound());
        assertEquals("minecraft:block.amethyst_block.chime", definition.policy().feedback().warmUpSound());
        assertEquals(Particle.END_ROD, definition.policy().feedback().warmUpParticle());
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

    @Test void validatesFeedbackFieldsAndSupportsOmittingEffects() throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString(source());
        var item = yaml.getConfigurationSection("custom-items." + ID);
        item.set("item-use.feedback.warm-up-particle", "BLOCK");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> ItemScriptBlocksFeature.compile(item, ID))
            .getMessage().contains(".feedback.warm-up-particle"));
        item.set("item-use.feedback.warm-up-particle", null);
        item.set("item-use.feedback.warm-up-sound", "NOT A SOUND");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> ItemScriptBlocksFeature.compile(item, ID))
            .getMessage().contains(".feedback.warm-up-sound"));
        item.set("item-use.feedback", null);
        var effects = ItemScriptBlocksFeature.compile(item, ID).policy().feedback();
        assertNull(effects.warmUpSound());
        assertNull(effects.cooldownSound());
        assertNull(effects.warmUpParticle());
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
            when(player.getLocation()).thenAnswer(invocation -> raw.clone());
            var now = new AtomicLong(5_000L);
            var feature = new ItemScriptBlocksFeature(api, now::get);
            feature.reloadPacks(root);
            ArgumentCaptor<Runnable> delayed = ArgumentCaptor.forClass(Runnable.class);

            assertTrue(feature.beginUse(player, charm));
            verify(tasks).runOnceDelay(anyString(), eq(60L), delayed.capture());
            ArgumentCaptor<Runnable> particles = ArgumentCaptor.forClass(Runnable.class);
            verify(tasks).repeating(startsWith("item-scriptblocks:effect:"), eq(10L), eq(10L), particles.capture());
            verify(player).playSound(eq(raw), eq("minecraft:block.amethyst_block.chime"), eq(SoundCategory.PLAYERS), anyFloat(), anyFloat());
            verify(player).spawnParticle(eq(Particle.END_ROD), any(Location.class), eq(6), anyDouble(), anyDouble(), anyDouble(), anyDouble());
            particles.getValue().run();
            delayed.getValue().run();  // Bed is absent when the warm-up ends.
            verify(tasks).cancel(startsWith("item-scriptblocks:effect:"));
            particles.getValue().run(); // A completed cast cannot spawn another particle pulse.
            verify(player, times(2)).spawnParticle(eq(Particle.END_ROD), any(Location.class), eq(6), anyDouble(), anyDouble(), anyDouble(), anyDouble());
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
            assertTrue(feature.beginUse(player, charm));
            assertTrue(feature.beginUse(player, charm));
            verify(messages).warn(eq(player), eq("Wait 60 seconds before using this item again."), any(Object[].class));
            verify(player).playSound(eq(raw), eq("minecraft:block.note_block.bass"), eq(SoundCategory.PLAYERS), anyFloat(), anyFloat());
            now.addAndGet(2_000L);
            assertTrue(feature.beginUse(player, charm));
            verify(messages).warn(eq(player), eq("Wait 58 seconds before using this item again."), any(Object[].class));
            verify(player, times(2)).playSound(eq(raw), eq("minecraft:block.note_block.bass"), eq(SoundCategory.PLAYERS), anyFloat(), anyFloat());
            now.addAndGet(58_000L);
            assertTrue(feature.beginUse(player, charm));
            verify(tasks, times(4)).runOnceDelay(anyString(), eq(60L), any());
        } finally { MockBukkit.unmock(); }
    }

    @Test void rootItemsCanHaveIndependentHeldAndCarriedEventsAndDoNotStack(@TempDir Path root) throws Exception {
        MockBukkit.mock();
        try {
            Path config = root.resolve("config.yml");
            Files.writeString(config, """
                custom-items:
                  green-shard:
                    material: EMERALD
                    scriptblocks:
                      - event: item-hold-start
                        do:
                          - tell: {player: event.player, message: Held now}
                      - event: item-while-held
                        interval-ticks: 10
                        do:
                          - once:
                              - tell: {player: event.player, message: New hold}
                          - effect: {player: event.player, id: minecraft:speed, duration-ticks: 30, amplifier: 0}
                      - event: item-while-carried
                        interval-ticks: 5
                        do:
                          - once:
                              - tell: {player: event.player, message: New carry}
                          - throttle:
                              ticks: 20
                              do:
                                - effect: {player: event.player, id: minecraft:night_vision, duration-ticks: 30, amplifier: 0}
                """);
            var api = mock(STEMCraftAPI.class);
            var items = mock(ItemService.class);
            var messages = mock(MessageService.class);
            when(api.items()).thenReturn(items);
            when(api.messages()).thenReturn(messages);
            var emerald = new ItemStack(Material.EMERALD, 2);
            when(items.getCustomItemId(emerald)).thenReturn("green-shard");
            var player = mock(Player.class);
            var inventory = mock(PlayerInventory.class);
            var world = mock(World.class);
            when(world.getName()).thenReturn("survival");
            when(player.getWorld()).thenReturn(world);
            when(player.getInventory()).thenReturn(inventory);
            when(player.getUniqueId()).thenReturn(UUID.randomUUID());
            when(player.isOnline()).thenReturn(true);
            when(inventory.getStorageContents()).thenReturn(new ItemStack[]{emerald, emerald});
            var feature = new ItemScriptBlocksFeature(api);
            feature.reloadPacks(root.resolve("data-packs"), config, ignored -> true, false);

            feature.advanceHeld(player, 0); // Only carried, with duplicate stacks.
            verify(player).addPotionEffect(argThat(effect -> effect.getType().getKey().getKey().equals("night_vision")));
            verify(messages, never()).info(eq(player), eq("Held now"), any(Object[].class));
            verify(messages, never()).info(eq(player), eq("New hold"), any(Object[].class));
            verify(messages).info(eq(player), eq("New carry"), any(Object[].class));

            when(inventory.getItemInMainHand()).thenReturn(emerald);
            when(inventory.getItemInOffHand()).thenReturn(emerald);
            feature.advanceHeld(player, 5);
            feature.advanceHeld(player, 10);
            feature.advanceHeld(player, 15);
            verify(messages).info(eq(player), eq("Held now"), any(Object[].class));
            verify(messages).info(eq(player), eq("New hold"), any(Object[].class));
            verify(messages).info(eq(player), eq("New carry"), any(Object[].class));
            verify(player, times(2)).addPotionEffect(argThat(effect -> effect.getType().getKey().getKey().equals("speed")));

            when(inventory.getItemInMainHand()).thenReturn(null);
            feature.advanceHeld(player, 20); // Moving to off-hand isn't a second hold start.
            verify(messages).info(eq(player), eq("Held now"), any(Object[].class));
            verify(player, times(2)).addPotionEffect(argThat(effect -> effect.getType().getKey().getKey().equals("night_vision")));

            when(inventory.getItemInOffHand()).thenReturn(null);
            when(inventory.getStorageContents()).thenReturn(new ItemStack[0]);
            feature.advanceHeld(player, 30);
            feature.advanceHeld(player, 40);
            verify(player, times(4)).addPotionEffect(any());

            when(inventory.getItemInMainHand()).thenReturn(emerald);
            feature.advanceHeld(player, 45);
            verify(messages, times(2)).info(eq(player), eq("Held now"), any(Object[].class));
            verify(messages, times(2)).info(eq(player), eq("New hold"), any(Object[].class));
            verify(messages, times(2)).info(eq(player), eq("New carry"), any(Object[].class));
        } finally { MockBukkit.unmock(); }
    }

    @Test void validatesPassiveActionsAndItemUseWithoutLegacyPolicy() throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString("""
            scriptblocks:
              - event: item-use
                do:
                  - tell: {player: event.player, message: Used}
            """);
        var definition = ItemScriptBlocksFeature.compile(yaml, "emerald");
        assertTrue(definition.policy().allows("any_world"));
        var context = mock(ItemScriptProgram.Context.class);
        definition.program().run(context);
        verify(context).tell(ItemScriptProgram.MessageType.INFO, "Used");

        var raw = yaml.getList("scriptblocks");
        var passive = new java.util.ArrayList<java.util.Map<String, Object>>();
        passive.add(java.util.Map.of("event", "item-while-carried", "do",
            ((java.util.Map<?, ?>) raw.getFirst()).get("do")));
        assertTrue(assertThrows(IllegalArgumentException.class, () ->
            ItemScriptBlocksFeature.validateScriptBlocks(passive, "emerald")).getMessage().contains("tell is not supported"));
    }

    @Test void guardsAreReachedIndependentlyAndThrottleRunsImmediatelyThenWaits() throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString("""
            scriptblocks:
              - event: item-while-held
                do:
                  - if: {has-respawn-point: {player: event.player}}
                    then:
                      - once:
                          - tell: {player: event.player, message: Found bed}
                  - throttle:
                      ticks: 25
                      do:
                        - if: {has-respawn-point: {player: event.player}}
                          then: []
                  - throttle:
                      ticks: 10
                      do:
                        - if: {has-respawn-point: {player: event.player}}
                          then: []
            """);
        var compiled = ItemScriptProgram.compileEvents(yaml.get("scriptblocks"), "guards");
        assertEquals(20, compiled.get(ItemScriptProgram.Trigger.WHILE_HELD).intervalTicks());
        var runtime = compiled.get(ItemScriptProgram.Trigger.WHILE_HELD).program();
        var player = mock(ItemScriptProgram.Context.class);
        var guards = new ItemScriptProgram.GuardState();
        runtime.run(player, guards, 0);
        verify(player, times(3)).respawnPoint(); // Outer condition plus both immediate throttles.
        verify(player, never()).tell(any(), any());
        when(player.respawnPoint()).thenReturn(new Location(null, 1, 2, 3));
        runtime.run(player, guards, 5);
        runtime.run(player, guards, 10);
        runtime.run(player, guards, 24);
        runtime.run(player, guards, 25);
        verify(player, times(10)).respawnPoint(); // Only one throttle per due path, no catch-up runs.
        verify(player).tell(ItemScriptProgram.MessageType.INFO, "Found bed");
        runtime.run(player, new ItemScriptProgram.GuardState(), 26);
        verify(player, times(13)).respawnPoint();
        verify(player, times(2)).tell(ItemScriptProgram.MessageType.INFO, "Found bed");
    }

    @Test void throttleValidatesTicksAndDoesNotAlonePermitRepeatingChat() throws Exception {
        var yaml = new YamlConfiguration();
        String source = """
            scriptblocks:
              - event: item-while-carried
                do:
                  - throttle:
                      ticks: 5
                      do:
                        - tell: {player: event.player, message: Again}
            """;
        yaml.loadFromString(source);
        assertTrue(assertThrows(IllegalArgumentException.class,
            () -> ItemScriptBlocksFeature.validateScriptBlocks(yaml.get("scriptblocks"), "emerald"))
            .getMessage().contains("outside a once block"));
        yaml.loadFromString(source.replace("ticks: 5", "ticks: 4.5"));
        assertTrue(assertThrows(IllegalArgumentException.class,
            () -> ItemScriptBlocksFeature.validateScriptBlocks(yaml.get("scriptblocks"), "emerald"))
            .getMessage().contains(".throttle.ticks"));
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
    @Test void registeredExtensionActionUsesTheNativeEventProgram() {
        var source = List.of(Map.of("event","item-use","do", List.of(Map.of("extension",
            Map.of("id","example:nearby_npc","args",Map.of("message","Hello"))))));
        var program = ItemScriptProgram.compileEvents(source,"test").get(ItemScriptProgram.Trigger.USE).program();
        var context = mock(ItemScriptProgram.Context.class);
        program.run(context);
        verify(context).extension("example:nearby_npc",Map.of("message","Hello"));
    }

}

package dev.stemcraft.feature;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigSection;
import dev.stemcraft.api.service.item.ItemService;
import dev.stemcraft.api.service.config.ConfigService;
import dev.stemcraft.api.service.task.TaskService;
import dev.stemcraft.api.service.event.EventHandler;
import dev.stemcraft.api.service.event.EventService;
import org.bukkit.configuration.file.YamlConfiguration;
import org.mockito.ArgumentCaptor;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import dev.stemcraft.api.internal.InstanceHolder;
import dev.stemcraft.api.service.message.MessageService;
import dev.stemcraft.config.ConfigFileImpl;
import dev.stemcraft.service.command.CommandBuilderImpl;
import dev.stemcraft.service.command.CommandImpl;
import dev.stemcraft.service.tabcompletion.TabCompleteServiceImpl;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.Map;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;

import static dev.stemcraft.feature.ItemGrantsFeature.Trigger.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItemGrantsFeatureTest {
    private STEMCraftAPI api;
    private PlayerMock player;

    @BeforeEach void setup() {
        var server = MockBukkit.mock();
        server.addSimpleWorld("survival");
        player = server.addPlayer();
        api = mock(STEMCraftAPI.class);
        when(api.items()).thenReturn(mock(ItemService.class));
    }

    @AfterEach void cleanup() { MockBukkit.unmock(); }

    @Test void onceCoversBothEntryPathsAcrossFeatureReloads() {
        var grant = grant("rollout", "once", List.of("login", "world-entry"), List.of("BREAD"), false, "", "");
        at("2027-01-01T00:00:00Z").deliver(player, "hub", LOGIN, grant);
        assertEquals(0, count());
        at("2027-01-01T00:00:00Z").deliver(player, "survival", WORLD_ENTRY, grant);
        assertEquals(1, count());
        player.getInventory().clear();
        at("2027-01-02T00:00:00Z").deliver(player, "survival", LOGIN, grant);
        assertEquals(0, count());
    }

    @Test void choosesOneRewardPerLocalDayOnlyWithinInclusiveWindow() {
        var grant = grant("january", "daily", List.of("login"), List.of("BREAD", "GOLDEN_CARROT"), false,
            "2027-01-01", "2027-01-31");
        at("2026-12-31T13:59:59Z").deliver(player, "survival", LOGIN, grant);
        assertEquals(0, count());
        at("2026-12-31T14:00:00Z").deliver(player, "survival", LOGIN, grant);
        assertEquals(1, count());
        assertTrue(player.getInventory().contains(Material.BREAD)
            || player.getInventory().contains(Material.GOLDEN_CARROT));
        at("2027-01-01T13:59:59Z").deliver(player, "survival", LOGIN, grant);
        assertEquals(1, count());
        at("2027-01-01T14:00:00Z").deliver(player, "survival", LOGIN, grant);
        assertEquals(2, count());
        at("2027-01-31T13:59:59Z").deliver(player, "survival", LOGIN, grant);
        assertEquals(3, count());
        at("2027-01-31T14:00:00Z").deliver(player, "survival", LOGIN, grant);
        assertEquals(3, count());
    }

    @Test void fullInventorySkipsTheRolloutWithoutRetrying() {
        var grant = grant("rollout", "once", List.of(), List.of("BREAD"), true, "", "");
        var storage = player.getInventory().getStorageContents();
        Arrays.setAll(storage, ignored -> new ItemStack(Material.COBBLESTONE, 64));
        player.getInventory().setStorageContents(storage);
        at("2027-01-01T00:00:00Z").deliver(player, "survival", LOGIN, grant);
        assertFalse(player.getInventory().contains(Material.BREAD));
        player.getInventory().clear();
        at("2027-01-02T00:00:00Z").deliver(player, "survival", WORLD_ENTRY, grant);
        assertEquals(0, count());
    }

    @Test void independentRespawnGrantDoesNotDuplicateAnItemAlreadyCarried() {
        var grant = grant("respawn", "every", List.of("respawn"), List.of("BREAD"), true, "", "");
        var feature = at("2027-01-01T00:00:00Z");
        feature.deliver(player, "survival", LOGIN, grant);
        assertEquals(0, count());
        feature.deliver(player, "survival", RESPAWN, grant);
        feature.deliver(player, "survival", RESPAWN, grant);
        assertEquals(1, count());
        player.getInventory().clear();
        feature.deliver(player, "survival", RESPAWN, grant);
        assertEquals(1, count());
    }

    @Test void rejectsInvertedDateRangesAndUnsafeIds() {
        assertThrows(IllegalArgumentException.class, () ->
            grant("invalid", "daily", List.of("login"), List.of("BREAD"), false, "2027-01-02", "2027-01-01"));
        assertThrows(IllegalArgumentException.class, () ->
            grant("invalid.id", "once", List.of(), List.of("BREAD"), false, "", ""));
    }

    @Test void globAndRegexAreDistinctAndMatchFullWorldNames() {
        ConfigSection config = config("once", List.of("login"), List.of("BREAD"), false, "", "");
        when(config.getStringList("worlds")).thenReturn(List.of("survival*", "regex:extra_[0-9]+"));
        var grant = ItemGrantsFeature.readGrant("worlds", config);
        var date = java.time.LocalDate.of(2027, 1, 1);
        for (String world : List.of("survival", "survival_the_end", "extra_123")) {
            assertTrue(grant.applies(world, LOGIN, date, GameMode.SURVIVAL), world);
        }
        for (String world : List.of("hub", "not_survival", "extra_bad")) {
            assertFalse(grant.applies(world, LOGIN, date, GameMode.SURVIVAL), world);
        }
    }

    @Test void allRewardsHonourQuantityAndSkipZeroRolls() {
        ConfigSection config = config("every", List.of("login"), List.of(
            Map.of("id", "BREAD", "quantity", 4), Map.of("id", "GOLDEN_CARROT", "quantity", "1-3"),
            Map.of("id", "AMETHYST_SHARD", "quantity", "0-0")), false, "", "");
        when(config.getString("selection", "random")).thenReturn("all");
        var grant = ItemGrantsFeature.readGrant("bundle", config);
        player.getInventory().setItem(0, new ItemStack(Material.BREAD, 63));
        at("2027-01-01T00:00:00Z").deliver(player, "survival", LOGIN, grant);
        assertEquals(67, Arrays.stream(player.getInventory().getStorageContents())
            .filter(item -> item != null && item.getType() == Material.BREAD).mapToInt(ItemStack::getAmount).sum());
        assertTrue(count() >= 68 && count() <= 70);
        assertFalse(player.getInventory().contains(Material.AMETHYST_SHARD));
    }

    @Test void bundleIsNotPartiallyGrantedWhenItCannotFit() {
        ConfigSection config = config("once", List.of("login"), List.of(
            Map.of("id", "BREAD", "quantity", 4), Map.of("id", "GOLDEN_CARROT", "quantity", 2)), false, "", "");
        when(config.getString("selection", "random")).thenReturn("all");
        var grant = ItemGrantsFeature.readGrant("bundle", config);
        var storage = player.getInventory().getStorageContents();
        Arrays.setAll(storage, ignored -> new ItemStack(Material.COBBLESTONE, 64));
        storage[0] = null;
        player.getInventory().setStorageContents(storage);
        at("2027-01-01T00:00:00Z").deliver(player, "survival", LOGIN, grant);
        assertNull(player.getInventory().getItem(0));
    }

    private Set<String> suggestions(org.bukkit.command.Command command, String arguments) {
        return new HashSet<>(command.tabComplete(player, "itemgrants", arguments.split(" ", -1)));
    }

    private Set<ClickEvent<?>> drainClicks() {
        Set<ClickEvent<?>> clicks = new HashSet<>();
        for (Component line; (line = player.nextComponentMessage()) != null;) collectClicks(line, clicks);
        return clicks;
    }

    private static void collectClicks(Component component, Set<ClickEvent<?>> clicks) {
        if (component.clickEvent() != null) clicks.add(component.clickEvent());
        component.children().forEach(child -> collectClicks(child, clicks));
    }

    @Test void registeredEditorValidatesAndPersistsFullEdits(@TempDir Path temp) throws Exception {
        var file = temp.resolve("config.yml");
        Files.writeString(file, "item-grants:\n  enabled: true\n");
        var yaml = new ConfigFileImpl();
        assertTrue(yaml.load(file.toFile(), false));
        var configService = mock(ConfigService.class);
        when(api.config()).thenReturn(configService);
        when(configService.load("config.yml")).thenReturn(yaml);
        when(api.messages()).thenReturn(mock(MessageService.class));
        InstanceHolder.set(api);
        try {
            var feature = at("2027-01-01T00:00:00Z");
            var completion = new TabCompleteServiceImpl(null, api);
            when(api.tabComplete()).thenReturn(completion);
            completion.register("world", (viewer, args, current) -> List.of("survival"));
            completion.register("item", (viewer, args, current) -> List.of("minecraft:bread", "stemcraft:homebound_charm"));
            completion.register("player", (viewer, args, current) -> List.of(player.getName()));
            feature.registerCommandCompletions();
            var commands = mock(dev.stemcraft.api.service.command.CommandService.class);
            when(api.commands()).thenReturn(commands);
            when(commands.create("itemgrants")).thenReturn(new CommandBuilderImpl(api, "itemgrants"));
            var plugin = MockBukkit.createMockPlugin();
            var registered = ((CommandImpl) feature.commandBuilder(new ItemGrantsCommand(feature))
                .register(plugin)).getRegisteredBukkitCommand();
            player.setOp(false);
            registered.execute(player, "itemgrants", "create test survival* BREAD 4".split(" "));
            assertFalse(yaml.contains("item-grants.grants.test"));
            assertTrue(registered.tabComplete(player, "itemgrants", new String[]{""}).isEmpty());
            player.addAttachment(plugin, "stemcraft.command.itemgrants", true);
            assertEquals(Set.of("list", "help", "info", "enable", "disable", "delete", "create", "add-item", "set-item",
                "remove-item", "preview", "reset", "global", "set", "unset"), suggestions(registered, ""));
            assertTrue(suggestions(registered, "create test ").contains("survival*"));
            assertEquals(Set.of("stemcraft:homebound_charm"), suggestions(registered, "create test regex:extra_[0-9]+ stem"));
            assertTrue(suggestions(registered, "create test regex:extra_[0-9]+ stemcraft:homebound_charm ").contains("0-3"));
            registered.execute(player, "itemgrants", "create test survival* BREAD 4".split(" "));
            registered.execute(player, "itemgrants", "set test selection all".split(" "));
            registered.execute(player, "itemgrants", "set test worlds survival* regex:extra_[0-9]+".split(" "));
            registered.execute(player, "itemgrants", "add-item test stemcraft:homebound_charm 0-3".split(" "));
            registered.execute(player, "itemgrants", "set-item test 1 GOLDEN_CARROT 2".split(" "));
            registered.execute(player, "itemgrants", "set test starts 2027-01-01".split(" "));
            registered.execute(player, "itemgrants", "set test ends 2026-12-31".split(" "));
            registered.execute(player, "itemgrants", "enable test".split(" "));
            var saved = new ConfigFileImpl();
            assertTrue(saved.load(file.toFile(), false));
            var section = saved.getSection("item-grants.grants.test", false);
            assertTrue(section.getBoolean("enabled", false));
            var grant = ItemGrantsFeature.readGrant("test", section);
            assertEquals(List.of(new ItemGrantsFeature.Reward("GOLDEN_CARROT", 2, 2),
                new ItemGrantsFeature.Reward("stemcraft:homebound_charm", 0, 3)), grant.items());
            assertEquals(ItemGrantsFeature.Selection.ALL, grant.selection());
            assertNull(grant.ends());
            assertTrue(grant.applies("survival_the_end", LOGIN, java.time.LocalDate.of(2027, 1, 1), GameMode.SURVIVAL));
            assertEquals(Set.of("test"), suggestions(registered, "info te"));
            assertEquals(Set.of("once", "daily", "every"), suggestions(registered, "set test frequency "));
            assertEquals(Set.of("starts", "ends", "game-modes"), suggestions(registered, "unset test "));
            assertEquals(Set.of("survival", "creative", "adventure", "spectator"),
                suggestions(registered, "set test game-modes "));
            assertEquals(Set.of("adventure", "spectator"),
                suggestions(registered, "set test game-modes survival creative "));
            registered.execute(player, "itemgrants", "set test game-modes survival adventure".split(" "));
            assertEquals(List.of("survival", "adventure"), yaml.getStringList("item-grants.grants.test.game-modes"));
            registered.execute(player, "itemgrants", "set test game-modes invalid".split(" "));
            assertEquals(List.of("survival", "adventure"), yaml.getStringList("item-grants.grants.test.game-modes"));
            registered.execute(player, "itemgrants", "unset test game-modes".split(" "));
            assertFalse(yaml.contains("item-grants.grants.test.game-modes"));
            assertEquals(Set.of("respawn"), suggestions(registered, "set test triggers login world-entry "));
            assertTrue(suggestions(registered, "set test worlds regex:extra_[0-9]+ ").contains("survival"));
            assertEquals(Set.of("login", "world-entry", "respawn"), suggestions(registered, "preview test " + player.getName() + " "));
            assertEquals(Set.of("1", "2"), suggestions(registered, "set-item test "));
            assertEquals(Set.of("confirm"), suggestions(registered, "delete test "));
            assertTrue(suggestions(registered, "set-item test 1 stemcraft:homebound_charm ").contains("0-3"));

            registered.execute(player, "itemgrants", new String[]{"list", "2147483647"});
            var listLinks = drainClicks();
            assertTrue(listLinks.contains(ClickEvent.runCommand("/itemgrants info test")));
            assertTrue(listLinks.contains(ClickEvent.suggestCommand("/itemgrants create ")));
            registered.execute(player, "itemgrants", new String[]{"info", "test"});
            var detailLinks = drainClicks();
            assertTrue(detailLinks.contains(ClickEvent.runCommand("/itemgrants list")));
            assertTrue(detailLinks.contains(ClickEvent.runCommand("/itemgrants disable test")));
            assertTrue(detailLinks.contains(ClickEvent.suggestCommand("/itemgrants delete test ")));
            assertFalse(detailLinks.contains(ClickEvent.runCommand("/itemgrants delete test confirm")));
            registered.execute(player, "itemgrants", "remove-item test 2".split(" "));
            assertEquals(Set.of("1"), suggestions(registered, "remove-item test "));
            registered.execute(player, "itemgrants", "unset test starts".split(" "));
            assertFalse(yaml.contains("item-grants.grants.test.starts"));
            registered.execute(player, "itemgrants", "delete test".split(" "));
            assertTrue(yaml.contains("item-grants.grants.test"));
            registered.execute(player, "itemgrants", "delete test confirm".split(" "));
            assertFalse(yaml.contains("item-grants.grants.test"));
        } finally {
            InstanceHolder.set(null);
        }
    }

    @Test void shippedAppleExampleIsExplicitlyOff() throws Exception {
        try (var reader = new InputStreamReader(getClass().getResourceAsStream("/config.yml"),
                StandardCharsets.UTF_8)) {
            var yaml = YamlConfiguration.loadConfiguration(reader);
            String root = "item-grants.grants.survival-apples.";
            assertTrue(yaml.contains(root + "enabled"));
            assertFalse(yaml.getBoolean(root + "enabled", true));
            assertEquals(List.of("survival*"), yaml.getStringList(root + "worlds"));
            assertEquals(List.of("login", "world-entry"), yaml.getStringList(root + "triggers"));
            for (String id : List.of("homebound-rollout", "homebound-respawn")) {
                assertEquals(List.of("survival"), yaml.getStringList("item-grants.grants." + id + ".game-modes"));
            }
        }
    }

    @Test void entryWaitsTwoSecondsAndDisabledWinsOverActiveDates(@TempDir Path temp) throws Exception {
        var path = temp.resolve("config.yml");
        Files.writeString(path, """
            item-grants:
              grants:
                test-apples:
                  enabled: false
                  worlds: ["*"]
                  triggers: [login, world-entry]
                  frequency: every
                  starts: "2027-01-01"
                  ends: "2027-01-02"
                  items:
                    - id: APPLE
                      quantity: 3
            """);
        var config = new ConfigFileImpl();
        assertTrue(config.load(path.toFile(), false));
        var configService = mock(ConfigService.class);
        when(api.config()).thenReturn(configService);
        when(configService.load("config.yml")).thenReturn(config);
        var tasks = mock(TaskService.class);
        when(api.tasks()).thenReturn(tasks);
        var feature = at("2027-01-01T00:00:00Z");
        var world = player.getWorld();
        feature.readGrants();
        feature.queue(player, world, LOGIN);
        verifyNoInteractions(tasks);

        config.remove("item-grants.grants.test-apples.enabled");
        feature.readGrants();
        feature.queue(player, world, LOGIN);
        assertEquals(0, count());
        var delayed = ArgumentCaptor.forClass(Runnable.class);
        String key = "item-grants:entry:" + player.getUniqueId();
        verify(tasks).runOnceDelay(eq(key), eq(40L), delayed.capture());
        delayed.getValue().run();
        assertEquals(3, count());

        feature.queue(player, world, WORLD_ENTRY);
        verify(tasks, times(2)).runOnceDelay(eq(key), eq(40L), delayed.capture());
        config.set("item-grants.grants.test-apples.enabled", false);
        feature.readGrants();
        delayed.getValue().run();
        assertEquals(3, count(), "disabling before the task fires prevents a grant");
    }

    @Test void pendingWorldEntryRetriesAfterModeAndInventoryChangeOnlyOnce(@TempDir Path temp) throws Exception {
        var path = temp.resolve("config.yml");
        Files.writeString(path, """
            item-grants:
              grants:
                test-charm:
                  worlds: ["*"]
                  game-modes: [survival]
                  triggers: [login, world-entry]
                  frequency: once
                  items: [BREAD]
                every-entry:
                  worlds: ["*"]
                  triggers: [world-entry]
                  frequency: every
                  items: [APPLE]
            """);
        var config = new ConfigFileImpl();
        assertTrue(config.load(path.toFile(), false));
        var configService = mock(ConfigService.class);
        when(api.config()).thenReturn(configService);
        when(configService.load("config.yml")).thenReturn(config);
        var tasks = mock(TaskService.class);
        when(api.tasks()).thenReturn(tasks);
        var feature = at("2027-01-01T00:00:00Z");
        feature.readGrants();
        var events = mock(EventService.class);
        when(api.events()).thenReturn(events);
        feature.registerEvents();
        ArgumentCaptor<EventHandler<PlayerChangedWorldEvent>> worldEntry = ArgumentCaptor.captor();
        ArgumentCaptor<EventHandler<PlayerGameModeChangeEvent>> modeChanged = ArgumentCaptor.captor();
        verify(events).register(eq(PlayerChangedWorldEvent.class), worldEntry.capture(), eq(EventPriority.MONITOR), eq(true));
        verify(events).register(eq(PlayerGameModeChangeEvent.class), modeChanged.capture(), eq(EventPriority.MONITOR), eq(true));
        var grant = ItemGrantsFeature.readGrant("test-charm", config.getSection("item-grants.grants.test-charm", false));
        var delayed = ArgumentCaptor.forClass(Runnable.class);
        String key = "item-grants:entry:" + player.getUniqueId();

        player.setGameMode(GameMode.SURVIVAL);
        worldEntry.getValue().handle(new PlayerChangedWorldEvent(player, player.getWorld()));
        player.setGameMode(GameMode.CREATIVE);
        verify(tasks).runOnceDelay(eq(key), eq(40L), delayed.capture());
        delayed.getValue().run();
        assertEquals(1, count());
        assertTrue(player.getInventory().contains(Material.APPLE));
        assertNull(player.getPersistentDataContainer().get(grant.key(), PersistentDataType.STRING));

        modeChanged.getValue().handle(new PlayerGameModeChangeEvent(player, GameMode.SURVIVAL, PlayerGameModeChangeEvent.Cause.UNKNOWN, null));
        var afterSwitch = ArgumentCaptor.forClass(Runnable.class);
        verify(tasks).nextTick(afterSwitch.capture());
        assertFalse(player.getInventory().contains(Material.BREAD));
        player.setGameMode(GameMode.SURVIVAL);
        // Emulate the gamemode inventory service loading a different profile.
        player.getInventory().clear();
        afterSwitch.getValue().run();
        assertEquals(1, count());
        assertTrue(player.getInventory().contains(Material.BREAD));
        assertEquals("once", player.getPersistentDataContainer().get(grant.key(), PersistentDataType.STRING));
        modeChanged.getValue().handle(new PlayerGameModeChangeEvent(player, GameMode.CREATIVE, PlayerGameModeChangeEvent.Cause.UNKNOWN, null));
        verify(tasks, times(1)).nextTick(any());

        // A reload invalidates a retry callback which was already queued for this visit.
        player.getPersistentDataContainer().remove(grant.key());
        player.getInventory().clear();
        player.setGameMode(GameMode.CREATIVE);
        worldEntry.getValue().handle(new PlayerChangedWorldEvent(player, player.getWorld()));
        verify(tasks, times(2)).runOnceDelay(eq(key), eq(40L), delayed.capture());
        delayed.getValue().run();
        modeChanged.getValue().handle(new PlayerGameModeChangeEvent(player, GameMode.SURVIVAL, PlayerGameModeChangeEvent.Cause.UNKNOWN, null));
        verify(tasks, times(2)).nextTick(afterSwitch.capture());
        feature.readGrants();
        player.setGameMode(GameMode.SURVIVAL);
        afterSwitch.getValue().run();
        assertFalse(player.getInventory().contains(Material.BREAD));
        assertNull(player.getPersistentDataContainer().get(grant.key(), PersistentDataType.STRING));
    }

    @Test void absentOrEmptyGameModeFilterPreservesOtherGrantsAndInvalidModesAreRejected() {
        ConfigSection config = config("every", List.of("login"), List.of("BREAD"), false, "", "");
        var date = java.time.LocalDate.of(2027, 1, 1);
        assertTrue(ItemGrantsFeature.readGrant("any", config).applies("survival", LOGIN, date, GameMode.CREATIVE));
        when(config.get("game-modes")).thenReturn(List.of());
        assertTrue(ItemGrantsFeature.readGrant("any", config).applies("survival", LOGIN, date, GameMode.CREATIVE));
        for (Object value : List.of("survival", List.of("bad-mode"), List.of(1))) {
            when(config.get("game-modes")).thenReturn(value);
            assertThrows(IllegalArgumentException.class, () -> ItemGrantsFeature.readGrant("invalid", config));
        }
    }

    private int count() {
        return Arrays.stream(player.getInventory().getStorageContents()).filter(java.util.Objects::nonNull)
            .mapToInt(ItemStack::getAmount).sum();
    }

    private ItemGrantsFeature at(String instant) {
        return new ItemGrantsFeature(api, Clock.fixed(Instant.parse(instant), ZoneId.of("Australia/Brisbane")));
    }

    private static ItemGrantsFeature.Grant grant(String id, String frequency, List<String> triggers,
                                                  List<?> items, boolean ifMissing, String starts, String ends) {
        return ItemGrantsFeature.readGrant(id, config(frequency, triggers, items, ifMissing, starts, ends));
    }

    private static ConfigSection config(String frequency, List<String> triggers, List<?> items, boolean ifMissing,
                                        String starts, String ends) {
        ConfigSection config = mock(ConfigSection.class);
        when(config.getString("frequency", "once")).thenReturn(frequency);
        when(config.getStringList("triggers")).thenReturn(triggers);
        when(config.getStringList("worlds")).thenReturn(List.of("survival"));
        doReturn(items).when(config).getList("items");
        when(config.getString("selection", "random")).thenReturn("random");
        when(config.get("starts")).thenReturn(starts);
        when(config.get("ends")).thenReturn(ends);
        when(config.getBoolean("if-missing", false)).thenReturn(ifMissing);
        return config;
    }
}

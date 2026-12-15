package dev.stemcraft.feature;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.internal.InstanceHolder;
import dev.stemcraft.service.command.CommandImpl;
import dev.stemcraft.service.command.CommandBuilderImpl;
import dev.stemcraft.service.tabcompletion.TabCompleteServiceImpl;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AreaChatCommandTest {
    @Test void registeredCommandsPreserveTheTargetsUsedByChatLinks() {
        var server = MockBukkit.mock();
        try {
            var plugin = MockBukkit.createMockPlugin();
            var api = mock(STEMCraftAPI.class, RETURNS_DEEP_STUBS);
            InstanceHolder.set(api);
            when(api.commands().create("area")).thenReturn(new CommandBuilderImpl(api, "area"));
            when(api.commands().create("region")).thenReturn(new CommandBuilderImpl(api, "region"));

            var player = server.addPlayer("RegionAdmin");
            player.addAttachment(plugin, "stemcraft.namedregion.admin", true);
            var seen = new AtomicReference<List<String>>();
            var area = ((CommandImpl) NamedRegions.areaCommandBuilder(api)
                .executor((unused, cmd, ctx) -> seen.set(ctx.args())).register(plugin)).getRegisteredBukkitCommand();
            var region = ((CommandImpl) RegionsFeature.regionCommandBuilder(api)
                .executor((unused, cmd, ctx) -> seen.set(ctx.args())).register(plugin)).getRegisteredBukkitCommand();

            String uuid = "6c40d062-b0ca-38f1-90c8-48bc60c7b001";
            String id = "structure:" + uuid;
            area.execute(player, "area", new String[]{"rename", id, "\"Santa's", "Village\""});
            assertEquals(List.of("rename", id, "Santa's Village"), seen.get());
            area.execute(player, "area", new String[]{"rename", id});
            assertEquals(List.of("rename", id), seen.get()); // Generate name
            area.execute(player, "area", new String[]{"teleport", id});
            assertEquals(List.of("teleport", id), seen.get());
            area.execute(player, "area", new String[]{"info", uuid});
            assertEquals(List.of("info", uuid), seen.get());
            area.execute(player, "area", new String[]{"rename", "~", "New", "Name"});
            assertEquals(List.of("rename", "~", "New", "Name"), seen.get());

            String specificTarget = "area:id:" + id;
            region.execute(player, "region", new String[]{"flag", specificTarget, "build", "deny"});
            assertEquals(List.of("flag", specificTarget, "build", "deny"), seen.get());
            region.execute(player, "region", new String[]{"info", "area:type:village"});
            assertEquals(List.of("info", "area:type:village"), seen.get());
            region.execute(player, "region", new String[]{"select", "manual-region"});
            assertEquals(List.of("select", "manual-region"), seen.get());
            region.execute(player, "rg", new String[]{"priority", "manual-region", "-10"});
            assertEquals(List.of("priority", "manual-region", "-10"), seen.get());
        } finally {
            InstanceHolder.set(null);
            MockBukkit.unmock();
        }
    }

    @Test void registeredRegionCompletesTargetsFlagsAndOnlyRelevantValues() throws Exception {
        var server = MockBukkit.mock();
        try {
            var plugin = MockBukkit.createMockPlugin();
            var api = mock(STEMCraftAPI.class, RETURNS_DEEP_STUBS);
            InstanceHolder.set(api);
            when(api.commands().create("region")).thenReturn(new CommandBuilderImpl(api, "region"));
            when(api.tabComplete()).thenReturn(new TabCompleteServiceImpl(null, api));

            var named = new NamedRegions(api);
            var slugs = NamedRegions.class.getDeclaredField("areaSlugs");
            slugs.setAccessible(true);
            @SuppressWarnings("unchecked")
            var areaSlugs = (Map<String, String>) slugs.get(named);
            for (int i = 0; i < 1100; i++) areaSlugs.put("apple-" + i, "structure:apple-" + i);
            String uuid = "6c40d062-b0ca-38f1-90c8-48bc60c7b001";
            areaSlugs.put("santas-village", "structure:" + uuid);
            new RegionsFeature(api).registerTabCompletion(() -> named);

            var player = server.addPlayer("RegionAdmin");
            var region = ((CommandImpl) RegionsFeature.regionCommandBuilder(api)
                .executor((unused, cmd, ctx) -> {}).register(plugin)).getRegisteredBukkitCommand();

            assertEquals(Set.of("create", "update", "remove", "list", "info", "here",
                "flag", "flags", "priority", "select", "help"), tab(region, player, ""));
            for (String action : List.of("info", "flags", "flag")) {
                assertEquals(Set.of("area:santas-village"), tab(region, player, action + " area:santas"));
                assertEquals(Set.of("area:name:santas-village"), tab(region, player, action + " area:name:santas"));
                assertEquals(Set.of("area:" + uuid), tab(region, player, action + " area:6c40"));
                assertEquals(Set.of("area:id:structure:" + uuid), tab(region, player, action + " area:id:structure:6c40"));
            }
            for (String target : List.of("area:" + uuid, "area:id:structure:" + uuid, "area:name:santas-village",
                    "area:type:village", "~", "manual-region")) {
                var flags = tab(region, player, "flag " + target + " ");
                assertTrue(flags.containsAll(Set.of("game-mode", "weather-lock", "item-drop", "entity-use")));
                assertFalse(flags.contains("gamemode"));
                assertFalse(flags.contains("weather"));
                assertEquals(Set.of("allow", "deny", "unset"), tab(region, player, "flag " + target + " item_drop "));
                assertEquals(Set.of("allow", "deny", "unset"), tab(region, player, "flag " + target + " entity-use "));
                assertEquals(Set.of("survival", "creative", "adventure", "spectator", "unset"),
                    tab(region, player, "flag " + target + " game-mode "));
                assertEquals(Set.of("clear", "rain", "snow", "unset"), tab(region, player, "flag " + target + " weather-lock "));
                assertTrue(tab(region, player, "flag " + target + " unknown ").isEmpty());
            }
            assertTrue(tab(region, player, "game-mode ~ cre").isEmpty());
            assertTrue(tab(region, player, "weather-lock area:type:village r").isEmpty());
            assertEquals(Set.of("0", "10", "100"), tab(region, player, "priority ~ "));
            assertEquals(Set.of("1"), tab(region, player, "list "));
            for (String action : List.of("select", "update", "remove", "priority"))
                assertEquals(Set.of("~"), tab(region, player, action + " "));
            assertTrue(tab(region, server.getConsoleSender(), "flag ~").isEmpty());
        } finally {
            InstanceHolder.set(null);
            MockBukkit.unmock();
        }
    }

    @Test void regionMenusUseCanonicalLinksAndKeepExistingShortcutsWorking() {
        var server = MockBukkit.mock();
        try {
            var plugin = MockBukkit.createMockPlugin();
            var api = mock(STEMCraftAPI.class, RETURNS_DEEP_STUBS);
            InstanceHolder.set(api);
            when(api.commands().create("region")).thenReturn(new CommandBuilderImpl(api, "region"));

            var named = new NamedRegions(api);
            var feature = new RegionsFeature(api, () -> named);
            var region = ((CommandImpl) RegionsFeature.regionCommandBuilder(api)
                .executor((unused, cmd, ctx) -> feature.execute(ctx)).register(plugin)).getRegisteredBukkitCommand();
            server.addSimpleWorld("test");
            var admin = server.addPlayer("RegionAdmin");
            admin.addAttachment(plugin, "stemcraft.region.admin", true);

            region.execute(admin, "region", new String[0]);
            var menu = takeMenu(admin);
            assertTrue(menu.contains(ClickEvent.runCommand("/region here")));
            assertTrue(menu.contains(ClickEvent.suggestCommand("/region flag ")));
            assertFalse(menu.contains(ClickEvent.suggestCommand("/region gamemode ")));

            region.execute(admin, "region", new String[]{"here"});
            assertTrue(PlainTextComponentSerializer.plainText().serialize(admin.nextComponentMessage()).contains("Region here"));
            takeMenu(admin);

            String target = "area:type:village";
            region.execute(admin, "region", new String[]{"gamemode", target, "creative"});
            takeMenu(admin);
            region.execute(admin, "region", new String[]{"flags", target});
            boolean found = false;
            for (Component row; (row = admin.nextComponentMessage()) != null;) {
                if (!PlainTextComponentSerializer.plainText().serialize(row).startsWith("game-mode: creative")) continue;
                var actions = new ArrayList<ClickEvent<?>>();
                collectClicks(row, actions);
                assertTrue(actions.contains(ClickEvent.suggestCommand("/region flag " + target + " game-mode ")));
                found = true;
            }
            assertTrue(found, "Expected the old shortcut to set the canonical flag shown in the menu");

            region.execute(admin, "region", new String[]{"flags", target});
            assertTrue(takeMenu(admin).contains(ClickEvent.runCommand("/region flags " + target + " 2")));
            var visitor = server.addPlayer("RegionVisitor");
            visitor.setOp(false);
            region.execute(visitor, "region", new String[]{"flags", target});
            assertFalse(takeMenu(visitor).stream().anyMatch(click -> click.action() == ClickEvent.Action.SUGGEST_COMMAND));
        } finally {
            InstanceHolder.set(null);
            MockBukkit.unmock();
        }
    }

    private static List<ClickEvent<?>> takeMenu(org.mockbukkit.mockbukkit.entity.PlayerMock player) {
        var actions = new ArrayList<ClickEvent<?>>();
        for (Component row; (row = player.nextComponentMessage()) != null;) collectClicks(row, actions);
        return actions;
    }

    private static void collectClicks(Component component, List<ClickEvent<?>> actions) {
        if (component.clickEvent() != null) actions.add(component.clickEvent());
        component.children().forEach(child -> collectClicks(child, actions));
    }

    private static Set<String> tab(Command command, CommandSender sender, String input) {
        return Set.copyOf(command.tabComplete(sender, "region", input.split(" ", -1)));
    }
}

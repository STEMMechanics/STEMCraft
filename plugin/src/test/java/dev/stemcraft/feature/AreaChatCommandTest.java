package dev.stemcraft.feature;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.internal.InstanceHolder;
import dev.stemcraft.service.command.CommandImpl;
import dev.stemcraft.service.command.CommandBuilderImpl;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
        } finally {
            InstanceHolder.set(null);
            MockBukkit.unmock();
        }
    }
}

package dev.stemcraft.command;

import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.command.Command;
import dev.stemcraft.api.command.CommandContext;
import dev.stemcraft.feature.RegionsFeature;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.Mockito.*;

class PTimeRegionLockTest {
    @Test
    void existingRegionLockRejectsPersonalTimeChanges() {
        var plugin = mock(STEMCraft.class);
        var api = mock(STEMCraftAPI.class);
        var regions = mock(RegionsFeature.class);
        var player = mock(Player.class);
        var location = new Location(null, 0, 64, 0);
        when(player.getLocation()).thenReturn(location);
        when(plugin.feature(RegionsFeature.class)).thenReturn(regions);
        when(regions.locksPlayerTime(location)).thenReturn(true, false);
        var ctx = mock(CommandContext.class);
        when(ctx.getSender()).thenReturn(player);
        when(ctx.args()).thenReturn(List.of("reset"));
        when(ctx.getArg(0)).thenReturn("reset");
        var cmd = mock(Command.class);
        var ptime = new PTimeCommand(plugin, api);

        ptime.onExecute(cmd, ctx);
        verify(cmd).error(player, "PTIME_REGION_LOCKED");
        verify(player, never()).resetPlayerTime();

        ptime.onExecute(cmd, ctx);
        verify(player).resetPlayerTime();
    }
}

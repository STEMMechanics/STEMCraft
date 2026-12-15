package dev.stemcraft.feature;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RegionTimeLockTest {
    @Test
    void timeNamesAndTicksUseMinecraftClock() {
        assertEquals(1000L, RegionTimeLock.parse("day"));
        assertEquals(6000L, RegionTimeLock.parse("noon"));
        assertEquals(13000L, RegionTimeLock.parse("night"));
        assertEquals(18000L, RegionTimeLock.parse("midnight"));
        assertEquals(0L, RegionTimeLock.parse("0"));
        assertEquals(23999L, RegionTimeLock.parse("23999"));
        assertNull(RegionTimeLock.parse("24000"));
        assertNull(RegionTimeLock.parse("-1"));
        assertNull(RegionTimeLock.parse("unset"));
    }

    @Test
    void movingBetweenLocksDoesNotOverwritePreviousClock() {
        var player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.isPlayerTimeRelative()).thenReturn(true);
        when(player.getPlayerTimeOffset()).thenReturn(120L);
        var lock = new RegionTimeLock();
        lock.apply(player, 6000L);
        verify(player).setPlayerTime(6000L, false);

        when(player.isPlayerTimeRelative()).thenReturn(false);
        when(player.getPlayerTimeOffset()).thenReturn(6000L);
        lock.apply(player, 6000L);
        verify(player, times(1)).setPlayerTime(6000L, false);
        lock.apply(player, 18000L);
        verify(player).setPlayerTime(18000L, false);

        when(player.getPlayerTimeOffset()).thenReturn(18000L);
        lock.apply(player, null);
        verify(player).setPlayerTime(120L, true);
    }

    @Test
    void leavingRestoresWorldClockWhenNoPreviousPersonalTime() {
        var player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.isPlayerTimeRelative()).thenReturn(true);
        var lock = new RegionTimeLock();
        lock.apply(player, 1000L);
        when(player.isPlayerTimeRelative()).thenReturn(false);
        when(player.getPlayerTimeOffset()).thenReturn(1000L);
        lock.clear(player);
        verify(player).resetPlayerTime();
    }

}

package dev.stemcraft.service.rules;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ArmourTimerTest {
    @Test
    void legacyAndExplicitHatsKeepTheirOwnCadence() {
        var body = List.of(Map.of("type","say","message","Timer"));
        var root = List.of(Map.of("type","attached-events","children",List.of(
            Map.of("type","armour-worn","children",body),
            Map.of("type","armour-worn","interval",7,"unit","ticks","children",body),
            Map.of("type","armour-worn","interval",2,"unit","seconds","children",body))));
        var program = AttachedScripts.compile(root,AttachedScripts.Profile.ARMOUR);
        assertEquals(List.of(20,7,40),program.armourTimers().stream().map(AttachedScripts.ArmourTimer::period).toList());
        assertFalse(program.armourDue(0));
        assertFalse(program.armourDue(1));
        assertTrue(program.armourDue(7));
        assertTrue(program.armourDue(14));
        assertTrue(program.armourDue(20));
        assertFalse(program.armourDue(22));
        assertTrue(program.armourDue(40));
    }

    @Test
    void eachTickExecutesOnlyTheDueHat() {
        var root = List.of(Map.of("type","attached-events","children",List.of(
            Map.of("type","armour-worn","children",List.of(Map.of("type","say","message","Legacy"))),
            Map.of("type","armour-worn","interval",7,"unit","ticks",
                "children",List.of(Map.of("type","say","message","Ticks"))))));
        var program = AttachedScripts.compile(root,AttachedScripts.Profile.ARMOUR);
        var player = mock(Player.class);
        when(player.isOnline()).thenReturn(true);
        program.tickArmour(player,7);
        verify(player).sendMessage(Component.text("Ticks"));
        verify(player,never()).sendMessage(Component.text("Legacy"));
        program.tickArmour(player,20);
        verify(player).sendMessage(Component.text("Ticks"));
        verify(player).sendMessage(Component.text("Legacy"));
    }

    @Test
    void validatesPositiveWholeIntervalsAndTheirUnits() {
        assertEquals(20,AttachedScripts.armourInterval(Map.of()));
        assertEquals(1,AttachedScripts.armourInterval(Map.of("interval",1,"unit","ticks")));
        assertEquals(1200,AttachedScripts.armourInterval(Map.of("interval",60,"unit","seconds")));
        assertEquals(1200,AttachedScripts.armourInterval(Map.of("interval",1200,"unit","ticks")));
        for (var invalid : List.of(Map.of("interval",0),Map.of("interval",2.5),Map.of("interval",Double.NaN),
            Map.of("interval",61),Map.of("interval",1201,"unit","ticks"),Map.of("unit","minutes")))
            assertThrows(IllegalArgumentException.class, () -> AttachedScripts.armourInterval(invalid));
    }
}

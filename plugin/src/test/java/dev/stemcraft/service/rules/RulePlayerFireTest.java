package dev.stemcraft.service.rules;

import org.bukkit.Bukkit;
import org.bukkit.GameRules;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.*;

class RulePlayerFireTest {
    @Test void armourNumberInputUsesSecondsAndRespectsCancellation() {
        Player player = mock(Player.class);
        when(player.isOnline()).thenReturn(true);
        var rules = List.of(Map.of("type","attached-events","children",List.of(
            Map.of("type","armour-worn","children",List.of(Map.of("type",RulePlayerFire.ACTION,
                "who","owner","amount",2.5))))));
        var script = AttachedScripts.compile(rules,AttachedScripts.Profile.ARMOUR);
        var manager = mock(PluginManager.class);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
            doAnswer(invocation -> {
                ((EntityCombustEvent)invocation.getArgument(0)).setCancelled(true);
                return null;
            }).doNothing().when(manager).callEvent(isA(EntityCombustEvent.class));
            script.run(AttachedScripts.Hat.ARMOUR_WORN,player,null,player,null);
            verify(player,never()).setFireTicks(anyInt());
            script.run(AttachedScripts.Hat.ARMOUR_WORN,player,null,player,null);
            verify(player).setFireTicks(50);
        }
    }

    @Test void attributedFireChecksWorldPvpAndCapsTheApprovedDuration() {
        MockBukkit.mock();
        try {
            Player source = mock(Player.class), target = mock(Player.class);
            World world = mock(World.class);
            when(source.getWorld()).thenReturn(world);
            when(target.getWorld()).thenReturn(world);
            when(target.isOnline()).thenReturn(true);
            var pvpRule = GameRules.PVP;
            when(world.getGameRuleValue(pvpRule)).thenReturn(false);
            var manager = mock(PluginManager.class);
            try (var bukkit = mockStatic(Bukkit.class)) {
                bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
                RulePlayerFire.ignite(source,target,10);
                verifyNoInteractions(manager);
                when(world.getGameRuleValue(pvpRule)).thenReturn(true);
                doAnswer(invocation -> {
                    var event = (EntityCombustByEntityEvent)invocation.getArgument(0);
                    assertSame(source,event.getCombuster());
                    event.setDuration(60.0f);
                    return null;
                }).when(manager).callEvent(isA(EntityCombustByEntityEvent.class));
                RulePlayerFire.ignite(source,target,10);
                verify(target).setFireTicks(600);
                when(target.getFireTicks()).thenReturn(700);
                RulePlayerFire.ignite(source,target,Double.POSITIVE_INFINITY);
                RulePlayerFire.ignite(source,target,30);
                verify(target,times(1)).setFireTicks(anyInt());
            }
        } finally {
            MockBukkit.unmock();
        }
    }
}

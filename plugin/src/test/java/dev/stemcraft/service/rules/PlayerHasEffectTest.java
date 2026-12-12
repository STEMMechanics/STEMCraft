package dev.stemcraft.service.rules;

import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class PlayerHasEffectTest {
    @Test void armourMatchesActiveEffectsAgainstTextLists() {
        MockBukkit.mock();
        try {
            var player = mock(Player.class);
            when(player.isOnline()).thenReturn(true);
            when(player.getMaximumAir()).thenReturn(300);
            when(player.getActivePotionEffects()).thenReturn(List.of(
                new org.bukkit.potion.PotionEffect(PotionEffectType.WITHER,80,0),
                new org.bukkit.potion.PotionEffect(PotionEffectType.SLOWNESS,80,0)));
            var effects = Map.of("kind","player-effects","player","owner");
            var both = Map.of("kind","split-text","text","WITHER|slowness","separator","|");
            var one = Map.of("kind","split-text","text","WITHER|weakness","separator","|");
            var checks = List.of(
                Map.of("op","text-in-list","text","WITHER","list",effects),
                Map.of("op","any-list-items-in","left",one,"right",effects),
                Map.of("op","all-list-items-in","left",both,"right",effects),
                Map.of("op","all-list-items-in","left",one,"right",effects));
            var actions = java.util.stream.IntStream.range(0,checks.size()).mapToObj(i -> Map.of("type","if-expression",
                "test",checks.get(i),"children",List.of(Map.of("type","set-player-air","who","owner","amount",120+i)))).toList();
            var rules = List.of(Map.of("type","attached-events","children",List.of(
                Map.of("type","armour-worn","children",actions))));
            AttachedScripts.compile(rules,AttachedScripts.Profile.ARMOUR)
                .run(AttachedScripts.Hat.ARMOUR_WORN,player,null,player,null);
            verify(player).setRemainingAir(120);
            verify(player).setRemainingAir(121);
            verify(player).setRemainingAir(122);
            verify(player,never()).setRemainingAir(123);
        } finally {
            MockBukkit.unmock();
        }
    }

    @Test void armourChecksExternalStatusEffectsAndSupportsNestedConditions() {
        MockBukkit.mock();
        try {
            var player = mock(Player.class);
            when(player.isOnline()).thenReturn(true);
            when(player.getMaximumAir()).thenReturn(300);
            var condition = Map.of("op","has-effect","player","owner","effect","minecraft:poison");
            var rules = List.of(Map.of("type","attached-events","children",List.of(
                Map.of("type","armour-worn","children",List.of(Map.of("type","if-expression",
                    "test",Map.of("op","not","left",condition),
                    "children",List.of(Map.of("type","set-player-air","who","owner","amount",120))))))));
            var field = AttachedScripts.editor("helm",rules,AttachedScripts.Profile.ARMOUR);
            assertTrue(field.value().contains("has-effect"));
            var script = AttachedScripts.compile(rules,AttachedScripts.Profile.ARMOUR);
            when(player.hasPotionEffect(PotionEffectType.POISON)).thenReturn(true);
            script.run(AttachedScripts.Hat.ARMOUR_WORN,player,null,player,null);
            verify(player,never()).setRemainingAir(anyInt());
            when(player.hasPotionEffect(PotionEffectType.POISON)).thenReturn(false);
            script.run(AttachedScripts.Hat.ARMOUR_WORN,player,null,player,null);
            verify(player).setRemainingAir(120);
        } finally {
            MockBukkit.unmock();
        }
    }
}

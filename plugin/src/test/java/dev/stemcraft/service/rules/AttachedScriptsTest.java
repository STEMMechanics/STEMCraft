package dev.stemcraft.service.rules;

import org.bukkit.Material;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.entity.EntityDamageEvent;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AttachedScriptsTest {
    private static List<?> program(String hat, Map<String,Object> action) {
        return List.of(Map.of("type", "attached-events", "children",
            List.of(Map.of("type", hat, "children", List.of(action)))));
    }

    @Test
    void profileDoesNotAllowAnotherObjectsHatOrCancelAnOutgoingHit() {
        assertEquals(AttachedScripts.Profile.SWORD, AttachedScripts.gearProfile(Material.IRON_SWORD));
        assertEquals(AttachedScripts.Profile.ARMOUR, AttachedScripts.gearProfile(Material.IRON_BOOTS));
        assertNull(AttachedScripts.gearProfile(Material.POTION));
        assertThrows(IllegalArgumentException.class, () -> AttachedScripts.compile(
            program("mob-spawn", Map.of("type", "say", "message", "Hello")), AttachedScripts.Profile.SWORD));
        assertThrows(IllegalArgumentException.class, () -> AttachedScripts.compile(
            program("sword-hit", Map.of("type", "cancel-hit")), AttachedScripts.Profile.SWORD));
    }

    @Test
    void armourScriptCancelsAnIncomingGameplayEventAndOnlyItsOwnHatRuns() {
        var executable = AttachedScripts.compile(program("armour-hurt", Map.of("type", "cancel-hit")), AttachedScripts.Profile.ARMOUR);
        var owner = mock(LivingEntity.class);
        var event = mock(EntityDamageEvent.class);
        when(event.getCause()).thenReturn(EntityDamageEvent.DamageCause.FALL);
        executable.run(AttachedScripts.Hat.SWORD_HIT, owner, null, null, event);
        verifyNoInteractions(event);
        executable.run(AttachedScripts.Hat.ARMOUR_HURT, owner, null, null, event);
        verify(event).setCancelled(true);
        assertFalse(AttachedScripts.running());
    }

    @Test
    void gearCanUseAWhileWornEventButNotIncomingDamageActionsInIt() {
        var executable = AttachedScripts.compile(program("armour-worn", Map.of("type", "say", "message", "Worn")), AttachedScripts.Profile.ARMOUR);
        assertTrue(executable.has(AttachedScripts.Hat.ARMOUR_WORN));
        assertFalse(executable.has(AttachedScripts.Hat.ARMOUR_HURT));
        assertThrows(IllegalArgumentException.class, () -> AttachedScripts.compile(
            program("armour-worn", Map.of("type", "cancel-hit")), AttachedScripts.Profile.ARMOUR));
    }

    @Test
    void swordDamageUsesPostMitigationHealthLostInsteadOfOverkill() {
        assertEquals(1.5, AttachedScripts.appliedDamageHearts(4, 3));
        assertEquals(1, AttachedScripts.appliedDamageHearts(2, 20));
        assertEquals(0, AttachedScripts.appliedDamageHearts(0, 20));
        assertEquals(0, AttachedScripts.appliedDamageHearts(-1, 20));
        assertTrue(AttachedScripts.compile(program("sword-damaged", Map.of("type", "say", "message", "Accepted")),
            AttachedScripts.Profile.SWORD).has(AttachedScripts.Hat.SWORD_DAMAGED));
    }

    @Test
    void gearSaveCanClearItsOwnScriptWithoutTouchingOtherAbilities() {
        var potion = Map.of("type", "sound", "sound", "entity.player.levelup");
        var values = new LinkedHashMap<String,Object>();
        values.put("abilities", Map.of("on-consume", List.of(potion)));
        var program = program("sword-hit", Map.of("type", "say", "message", "Hit!"));
        AttachedScripts.saveGear(values, values.get("abilities"), AttachedScripts.Profile.SWORD, program);
        assertEquals(program, AttachedScripts.gearBlocks(values.get("abilities"), AttachedScripts.Profile.SWORD));
        var abilities = assertInstanceOf(Map.class, values.get("abilities"));
        assertEquals(List.of(potion), abilities.get("on-consume"));
        AttachedScripts.saveGear(values, values.get("abilities"), AttachedScripts.Profile.SWORD, List.of());
        assertEquals(Map.of("on-consume", List.of(potion)), values.get("abilities"));
    }

    @Test
    void mobDefinitionCanCompileSeparateSpawnAndDeathEvents() {
        var program = List.of(Map.of("type", "attached-events", "children", List.of(
            Map.of("type", "mob-spawn", "children", List.of(Map.of("type", "say", "message", "Hello"))),
            Map.of("type", "mob-death", "children", List.of(Map.of("type", "say", "message", "Bye"))))));
        assertEquals(2, AttachedScripts.compile(program, AttachedScripts.Profile.MOB).hats().size());
    }
}

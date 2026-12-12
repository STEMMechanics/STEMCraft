package dev.stemcraft.service.rules;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RulePlayerMovementTest {
    @Test
    void movementUsesFlatBoundedVelocityAndStopsNearTheGoal() {
        var origin = new Location(null,0,64,0);
        assertEquals(new Vector(.26,0,0),RulePlayerMovement.step(origin,new Location(null,4,64,0)));
        assertNull(RulePlayerMovement.step(origin,new Location(null,.2,64,0)));
        assertNull(RulePlayerMovement.step(origin,new Location(null,2,65,0)));
        assertNull(RulePlayerMovement.step(origin,new Location(null,7,64,0)));
    }

    @Test
    void anotherPlayerCannotBeMovedByTheEventActor() {
        var actor = mock(Player.class);
        var other = mock(Player.class);
        when(actor.getUniqueId()).thenReturn(UUID.randomUUID());
        when(other.getUniqueId()).thenReturn(UUID.randomUUID());
        RulePlayerMovement.start(actor,other,new RulePositions.Point(2,64,0));
        verify(actor,never()).setVelocity(any());
        verify(other,never()).setVelocity(any());
        verify(actor,never()).getLocation();
        verify(other,never()).getLocation();
    }

    @Test
    void armourEditorAndOrdinaryItemsRequireExplicitPlayerAndLocation() {
        var position = Map.of("kind","coordinates","x",2,"y",64,"z",0);
        var action = Map.of("type",RulePlayerMovement.ACTION,"player","owner","position",position);
        var script = List.of(Map.of("type","attached-events","children",List.of(Map.of(
            "type","armour-worn","children",List.of(action)))));
        assertTrue(AttachedScripts.compile(script,AttachedScripts.Profile.ARMOUR).has(AttachedScripts.Hat.ARMOUR_WORN));
        var field = AttachedScripts.editor("script",script,AttachedScripts.Profile.ARMOUR);
        assertTrue(field.value().contains(RulePlayerMovement.ACTION));
        assertTrue(field.attributes().get("$catalogue").contains(RulePlayerMovement.ACTION));
        assertThrows(IllegalArgumentException.class,() -> RuleWorldActions.validate(RulePlayerMovement.ACTION,
            Map.of("position",position),true));
        assertEquals("owner",RuleWorldActions.validate(RulePlayerMovement.ACTION,action,true).get("player"));
    }
}

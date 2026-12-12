package dev.stemcraft.service.rules;

import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sheep;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class RuleSheepColourTest {
    private static final String SET_COLOUR = "colour-sheep";

    @Test
    void existingLiteralAndOrdinarySpellingAreAccepted() {
        assertEquals("white",RuleMobActions.validate(SET_COLOUR,
            Map.of("subject","mob","colour","white"),true).get("colour"));
        assertEquals("light_gray",RuleMobActions.validate(SET_COLOUR,
            Map.of("subject","mob","colour"," Light Grey "),false).get("colour"));
        assertThrows(IllegalArgumentException.class,() -> RuleMobActions.validate(SET_COLOUR,
            Map.of("subject","mob","colour","not a colour"),false));
    }

    @Test
    void dynamicColourUsesTextButOnlyChangesAnOwnedSheepForValidInput() {
        var world = mock(World.class);
        var owner = mock(Player.class);
        var sheep = mock(Sheep.class);
        UUID id = UUID.randomUUID();
        when(owner.getUniqueId()).thenReturn(id);
        when(sheep.getScoreboardTags()).thenReturn(Set.of("stemcraft_script_"+id));
        when(sheep.isValid()).thenReturn(true);
        when(owner.getWorld()).thenReturn(world);
        when(sheep.getWorld()).thenReturn(world);
        when(owner.getLocation()).thenReturn(new Location(world,0,70,0));
        when(sheep.getLocation()).thenReturn(new Location(world,2,70,0));
        var expression = Map.of("property","variable","kind","my_colour");
        for (boolean ordinary : new boolean[]{true,false}) {
            var action = RuleMobActions.validate(SET_COLOUR,Map.of("subject","mob","colour",expression),ordinary);
            assertEquals(expression,action.get("colour"));
            RuleMobActions.run(SET_COLOUR,action,key -> sheep,null,key -> null,owner,input -> {
                assertEquals(expression,input);
                return "light blue";
            });
            RuleMobActions.run(SET_COLOUR,action,key -> sheep,null,key -> null,owner,input -> "unknown colour");
        }
        when(sheep.getScoreboardTags()).thenReturn(Set.of());
        var literal = RuleMobActions.validate(SET_COLOUR,Map.of("subject","mob","colour","pink"),true);
        RuleMobActions.run(SET_COLOUR,literal,key -> sheep,null,key -> null,owner);
        verify(sheep,times(2)).setColor(DyeColor.LIGHT_BLUE);
        verify(sheep,never()).setColor(DyeColor.PINK);
    }
}

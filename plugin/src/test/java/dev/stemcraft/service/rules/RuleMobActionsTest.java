package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.rules.RuleBlock;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuleMobActionsTest {
    @Test void eachSpawnChipRefersToItsOwnSpawnAndDoesNotRepeatIt() {
        var zombie = mock(Mob.class);
        var chicken = mock(Mob.class);
        var world = mock(World.class);
        for (var mob : List.of(zombie,chicken)) {
            when(mob.isValid()).thenReturn(true);
            when(mob.getWorld()).thenReturn(world);
        }
        when(zombie.addPassenger(chicken)).thenReturn(true);
        var host = new ConsumableScriptInterpreter.Host<String>() {
            @Override public LivingEntity spawnMobResult(String owner,String type,RulePositions.Point point) {
                return "zombie".equals(type) ? zombie : chicken;
            }
            @Override public void timer(String owner,int seconds,int every,List<RuleBlock> children) {}
            @Override public void mining(String owner,int seconds,List<RuleBlock> children) {}
            @Override public Iterable<String> nearby(String owner,int radius) { return List.of(); }
            @Override public boolean hurt(String player) { return false; }
            @Override public void heal(String player,int hearts) {}
            @Override public void message(String player,String message) {}
        };
        var position = Map.of("kind","coordinates","x",1,"y",64,"z",1);
        var script = ConsumableScriptBlocks.sharedBody(List.of(
            Map.of("type","spawn-mob","mob","zombie","position",position,"result","zombie-id"),
            Map.of("type","spawn-mob","mob","chicken","position",position,"result","chicken-id"),
            Map.of("type","if-expression","test",Map.of("op","mob-exists","subject","spawn:zombie-id"),
                "children",List.of(Map.of("type","mount-entity","subject","spawn:chicken-id","mount","spawn:zombie-id")))),
            Map.of("player","player"),(id,fields) -> fail("Unexpected extension"));
        new ConsumableScriptInterpreter<>(host).runEvent(script,"test",Map.of());
        verify(zombie,times(1)).addPassenger(chicken);
    }

    @Test void deadUnloadedAndFailedSpawnsAreNotUsable() {
        Entity mob = mock(Mob.class);
        assertFalse(RuleMobActions.exists(null));
        assertFalse(RuleMobActions.exists(mob));
        when(mob.isValid()).thenReturn(true);
        assertTrue(RuleMobActions.exists(mob));
        when(mob.isDead()).thenReturn(true);
        assertFalse(RuleMobActions.exists(mob));
    }
}

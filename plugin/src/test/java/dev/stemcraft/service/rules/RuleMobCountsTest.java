package dev.stemcraft.service.rules;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuleMobCountsTest {
    @Test void rangeCountIsSphericalAndNotCappedLikeAnIterableList() {
        var world = mock(World.class);
        var actor = mock(Player.class);
        when(actor.getWorld()).thenReturn(world);
        when(world.getMaxHeight()).thenReturn(256);
        when(world.isChunkLoaded(0,0)).thenReturn(true);
        var mobs = new ArrayList<Entity>();
        for (int i=0;i<30;i++) mobs.add(mob(EntityType.TURTLE,new Location(world,3,64,0)));
        mobs.add(mob(EntityType.CHICKEN,new Location(world,0,68,0)));
        mobs.add(mob(EntityType.TURTLE,new Location(world,4,64,4)));
        var dead = mob(EntityType.TURTLE,new Location(world,0,64,0));
        when(dead.isDead()).thenReturn(true);
        mobs.add(dead);
        mobs.add(actor);
        when(world.getNearbyEntities(any(Location.class),eq(5d),eq(5d),eq(5d),any())).thenAnswer(call ->
            mobs.stream().filter(call.<Predicate<Entity>>getArgument(4)).toList());
        var point = new RulePositions.Point(0,64,0);
        assertEquals(31,RuleMobCounts.nearby(actor,point,5,null));
        assertEquals(30,RuleMobCounts.nearby(actor,point,5,"turtle"));
        assertTrue(Double.isNaN(RuleMobCounts.nearby(actor,null,5,null)));
        assertTrue(Double.isNaN(RuleMobCounts.nearby(actor,point,33,null)));
    }

    @Test void mixedListsCountOnlyMatchingLiveMobs() {
        var turtle = mob(EntityType.TURTLE,null);
        var dead = mob(EntityType.TURTLE,null);
        when(dead.isDead()).thenReturn(true);
        var chicken = mob(EntityType.CHICKEN,null);
        var list = List.of("not a mob",mock(Player.class),turtle,dead,chicken,turtle);
        assertEquals(2,RuleMobCounts.inList(list,"turtle"));
        assertEquals(1,RuleMobCounts.inList(list,"chicken"));
        assertEquals(0,RuleMobCounts.inList(list,"pig"));
    }

    @Test void normalizesExplicitInputsAndIncludesTurtleInSpawnCatalogue() {
        var list = Map.of("kind","list","name","NearSpawn");
        var report = Map.of("reporter",RuleMobCounts.TYPE_LIST,"mob-type","minecraft:turtle","list",list);
        assertEquals(Map.of("reporter",RuleMobCounts.TYPE_LIST,"mob-type","turtle","list",Map.of("kind","list","name","nearspawn")),
            RuleExpressions.basicNumber(report));
        assertThrows(IllegalArgumentException.class,() -> RuleExpressions.basicNumber(Map.of(
            "reporter",RuleMobCounts.TYPE_LIST,"mob-type","item","list",list)));
        assertThrows(IllegalArgumentException.class,() -> RuleExpressions.basicNumber(Map.of(
            "reporter",RuleMobCounts.RANGE,"radius",33,"position",Map.of("kind","owner"))));
        assertTrue(RuleMobSpawns.TYPES.contains("turtle"));
        assertEquals(3,RuleMobCounts.catalogue().size());
    }

    private static Mob mob(EntityType type,Location position) {
        var mob = mock(Mob.class);
        when(mob.isValid()).thenReturn(true);
        when(mob.getType()).thenReturn(type);
        when(mob.getLocation()).thenReturn(position);
        return mob;
    }
}

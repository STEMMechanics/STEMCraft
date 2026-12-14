package dev.stemcraft.service.rules;

import com.google.gson.JsonParser;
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
    void armourWaitResumesNestedLoopsAndThenTheOuterStack() {
        var player = mock(org.bukkit.entity.Player.class);
        when(player.isOnline()).thenReturn(true);
        when(player.getMaximumAir()).thenReturn(240);
        var wait = Map.<String,Object>of("type","wait","amount",
            Map.of("reporter","player-max-air","player","owner"),"unit","ticks");
        var repeat = Map.of("type","repeat-times","times",2,"children",List.of(
            Map.of("type","set-player-air","who","owner","amount",70),wait,
            Map.of("type","set-player-air","who","owner","amount",100)));
        var raw = List.of(Map.of("type","attached-events","children",List.of(
            Map.of("type","armour-walk","children",List.of(repeat,Map.of("type","set-player-air","who","owner","amount",200))))));
        var program = AttachedScripts.compile(raw,AttachedScripts.Profile.ARMOUR);
        var steps = new java.util.ArrayDeque<Runnable>();
        program.walk(player,null,null,(ticks,resume) -> {
            assertEquals(240,ticks);
            steps.add(resume);
        });
        verify(player).setRemainingAir(70);
        verify(player,never()).setRemainingAir(100);
        assertFalse(AttachedScripts.running());
        steps.remove().run();
        verify(player,times(2)).setRemainingAir(70);
        verify(player).setRemainingAir(100);
        verify(player,never()).setRemainingAir(200);
        steps.remove().run();
        verify(player,times(2)).setRemainingAir(100);
        verify(player).setRemainingAir(200);
        assertTrue(steps.isEmpty());
        assertFalse(AttachedScripts.running());
    }

    @Test
    void wornWaitIsBoundedAndCannotRunInAHitCallback() {
        var wait = Map.<String,Object>of("type","wait","amount",0.15,"unit","seconds");
        var player = mock(org.bukkit.entity.Player.class);
        var pending = new java.util.ArrayDeque<Runnable>();
        var script = AttachedScripts.compile(program("armour-worn",wait),AttachedScripts.Profile.ARMOUR);
        script.tickArmour(player,20,stack -> (ticks,resume) -> {
            assertEquals(3,ticks);
            pending.add(resume);
        });
        pending.remove().run();
        assertThrows(IllegalArgumentException.class,() -> AttachedScripts.compile(program("armour-worn",
            Map.of("type","wait","amount",61,"unit","seconds")),AttachedScripts.Profile.ARMOUR));
        for (String hat : List.of("armour-hurt","armour-fire"))
            assertThrows(IllegalArgumentException.class,() -> AttachedScripts.compile(program(hat,wait),AttachedScripts.Profile.ARMOUR));
    }

    @Test
    void pendingArmourWaitsDoNotOverlapAndStopOnUnequip() {
        var waits = new ArmourWaits();
        var owner = java.util.UUID.randomUUID();
        var head = org.bukkit.inventory.EquipmentSlot.HEAD;
        var stack = new Object();
        var wearing = new java.util.concurrent.atomic.AtomicBoolean(true);
        var resumed = new java.util.concurrent.atomic.AtomicInteger();
        var delay = waits.begin(owner,head,stack,wearing::get);
        delay.schedule(2,resumed::incrementAndGet);
        assertNull(waits.begin(owner,head,stack,wearing::get));
        waits.tick(org.junit.jupiter.api.Assertions::fail);
        assertEquals(0,resumed.get());
        waits.tick(org.junit.jupiter.api.Assertions::fail);
        assertEquals(1,resumed.get());
        waits.begin(owner,head,stack,wearing::get).schedule(2,resumed::incrementAndGet);
        wearing.set(false);
        waits.tick(org.junit.jupiter.api.Assertions::fail);
        wearing.set(true);
        waits.tick(org.junit.jupiter.api.Assertions::fail);
        assertEquals(1,resumed.get());
        assertNotNull(waits.begin(owner,head,stack,wearing::get));
    }

    @Test
    void mobHurtCanHealTheZombieOrTheAttackerByExplicitReference() {
        var zombie = mock(LivingEntity.class);
        when(zombie.getLocation()).thenReturn(new org.bukkit.Location(null,0,64,0));
        when(zombie.getType()).thenReturn(org.bukkit.entity.EntityType.ZOMBIE);
        when(zombie.getName()).thenReturn("Zombie");
        var attacker = mock(org.bukkit.entity.Player.class);
        when(attacker.getLocation()).thenReturn(new org.bukkit.Location(null,1,64,0));
        var max = mock(org.bukkit.attribute.AttributeInstance.class);
        when(max.getValue()).thenReturn(20d);
        for (var entity : List.of(zombie,attacker)) {
            when(entity.isValid()).thenReturn(true);
            when(entity.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH)).thenReturn(max);
            when(entity.getHealth()).thenReturn(17d);
        }
        var hit = mock(EntityDamageEvent.class);
        when(hit.getCause()).thenReturn(EntityDamageEvent.DamageCause.ENTITY_ATTACK);
        when(hit.getFinalDamage()).thenReturn(4d);
        var executable = AttachedScripts.compile(program("mob-hurt",
            Map.of("type","heal","who","mob","hearts",Map.of("reporter","damage"))), AttachedScripts.Profile.MOB);
        executable.runMob(AttachedScripts.Hat.MOB_HURT,zombie,attacker,attacker,hit,null,new RuleVariables());
        verify(zombie).setHealth(20d);
        verify(attacker,never()).setHealth(anyDouble());
        var healingAttacker = AttachedScripts.compile(program("mob-hurt",
            Map.of("type","heal","who","damager","hearts",1)), AttachedScripts.Profile.MOB);
        healingAttacker.runMob(AttachedScripts.Hat.MOB_HURT,zombie,attacker,attacker,hit,null,new RuleVariables());
        verify(attacker).setHealth(19d);
        assertThrows(IllegalArgumentException.class,() -> AttachedScripts.compile(program("mob-spawn",
            Map.of("type","heal","who","damager","hearts",1)),AttachedScripts.Profile.MOB));
    }

    @Test
    void armourDamageHatsKeepAdditionalChipsOutOfTheSentence() {
        var catalogue = JsonParser.parseString(AttachedScripts.editor("rules", null, AttachedScripts.Profile.ARMOUR)
            .attributes().get("$catalogue")).getAsJsonArray();
        for (var raw : catalogue) {
            var entry = raw.getAsJsonObject();
            String id = entry.get("id").getAsString();
            if (!List.of("armour-hurt", "armour-fire").contains(id)) continue;
            var heading = entry.getAsJsonArray("event-heading");
            assertEquals("{player}", heading.get(1).getAsString());
            assertEquals(3, heading.size());
            assertFalse(heading.get(2).getAsString().contains("damage"));
            var values = entry.getAsJsonObject("event-values");
            assertTrue(values.has("damage"));
            assertTrue(values.has("damager"));
            assertEquals(id.equals("armour-hurt"), values.has("cause"));
        }
        assertEquals(2, catalogue.asList().stream().filter(raw -> List.of("armour-hurt", "armour-fire")
            .contains(raw.getAsJsonObject().get("id").getAsString())).count());
    }

    @SuppressWarnings("deprecation")
    @Test
    void shieldHatsUseTheirOwnProfileAndExposeActualBlockedDamage() {
        var event=mock(EntityDamageEvent.class);
        when(event.isApplicable(EntityDamageEvent.DamageModifier.BLOCKING)).thenReturn(true);
        when(event.getDamage(EntityDamageEvent.DamageModifier.BLOCKING)).thenReturn(-6D);
        assertEquals(6,AttachedScripts.shieldBlockedDamage(event));
        assertEquals(AttachedScripts.Profile.SHIELD,AttachedScripts.gearProfile(Material.SHIELD));
        var hit=program("shield-hit",Map.of("type","say","message","Shield reacted"));
        assertTrue(AttachedScripts.compile(hit,AttachedScripts.Profile.SHIELD).has(AttachedScripts.Hat.SHIELD_HIT));
        assertThrows(IllegalArgumentException.class,() -> AttachedScripts.compile(hit,AttachedScripts.Profile.ARMOUR));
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
    void walkingArmourCanPlantAtThePreviousLocation() {
        var action = Map.<String,Object>of("type", "plant-flower", "flower", "poppy", "position", Map.of("kind","from"));
        var script = program("armour-walk",action);
        assertTrue(AttachedScripts.compile(script,AttachedScripts.Profile.ARMOUR).has(AttachedScripts.Hat.ARMOUR_WALK));
        assertThrows(IllegalArgumentException.class, () -> AttachedScripts.compile(script,AttachedScripts.Profile.SWORD));
        assertThrows(IllegalArgumentException.class, () -> AttachedScripts.compile(program("armour-worn",action),
            AttachedScripts.Profile.ARMOUR));
        var catalogue = AttachedScripts.editor("test",script,AttachedScripts.Profile.ARMOUR).attributes().get("$catalogue");
        assertTrue(catalogue.contains("armour-walk"));
        assertTrue(catalogue.contains("previous location"));
    }

    @Test
    void playerLevelActionsRunFromAnArmourEvent() {
        var player = mock(org.bukkit.entity.Player.class);
        when(player.isOnline()).thenReturn(true);
        when(player.getMaximumAir()).thenReturn(240);
        when(player.getSaturation()).thenReturn(5F);
        var air = AttachedScripts.compile(program("armour-worn", Map.of("type","set-player-air","who","owner",
            "amount",Map.of("reporter","player-max-air","player","owner"))), AttachedScripts.Profile.ARMOUR);
        var food = AttachedScripts.compile(program("armour-worn", Map.of("type","set-player-food","who","owner","amount",-3)),
            AttachedScripts.Profile.ARMOUR);
        air.run(AttachedScripts.Hat.ARMOUR_WORN,player,null,player,null);
        food.run(AttachedScripts.Hat.ARMOUR_WORN,player,null,player,null);
        verify(player).setRemainingAir(240);
        verify(player).setFoodLevel(0);
        verify(player).setSaturation(0F);
    }

    @Test
    void wornArmourConditionUsesExplicitPlayersCrouchState() {
        var player = mock(org.bukkit.entity.Player.class);
        when(player.isOnline()).thenReturn(true);
        when(player.getMaximumAir()).thenReturn(300);
        var boots = program("armour-worn",Map.of("type","if-expression",
            "test",Map.of("op","is-player-crouching","player","owner"),
            "children",List.of(Map.of("type","set-player-air","who","owner","amount",120))));
        var field = AttachedScripts.editor("boots",boots,AttachedScripts.Profile.ARMOUR);
        assertTrue(field.value().contains("is-player-crouching"));
        var executable = AttachedScripts.compile(boots,AttachedScripts.Profile.ARMOUR);
        executable.run(AttachedScripts.Hat.ARMOUR_WORN,player,null,player,null);
        verify(player,never()).setRemainingAir(anyInt());
        when(player.isSneaking()).thenReturn(true);
        executable.run(AttachedScripts.Hat.ARMOUR_WORN,player,null,player,null);
        verify(player).setRemainingAir(120);
        when(player.isOnline()).thenReturn(false);
        assertFalse(RulePlayerData.isCrouching(player));
        assertFalse(RulePlayerData.isCrouching(null));
        assertThrows(IllegalArgumentException.class, () -> AttachedScripts.compile(program("armour-worn",
            Map.of("type","if-expression","test",Map.of("op","is-player-crouching"),
                "children",List.of(Map.of("type","say","message","No player connected")))),AttachedScripts.Profile.ARMOUR));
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

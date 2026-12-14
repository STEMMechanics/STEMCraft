package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JournalMobRemovalTest {
    @Test void onlyNaturalClockAndGroundContactAreIgnored() {
        String a="{OnGround:0b,Spigot.ticksLived:0,Motion:[0.0d,0.0d,0.0d],id:\"minecraft:cow\",custom:{OnGround:1b}}";
        String b=a.replace("OnGround:0b","OnGround:1b").replace("ticksLived:0","ticksLived:300");
        assertEquals(JournalMobRemoval.stableState(a),JournalMobRemoval.stableState(b));
        assertNotEquals(JournalMobRemoval.stableState(a),JournalMobRemoval.stableState(a.replace("custom:{OnGround:1b}","custom:{OnGround:0b}")));
        assertNotEquals(JournalMobRemoval.stableState(a),JournalMobRemoval.stableState(a.replace("ticksLived:0","ticksLived:\"0\"")));
    }

    @Test void rejectsDuplicateFieldsAndUnterminatedQuotes() {
        assertThrows(IllegalArgumentException.class,() -> JournalMobRemoval.stableState("{OnGround:0b,OnGround:0b}"));
        assertThrows(IllegalArgumentException.class,() -> JournalMobRemoval.stableState("{name:\"unclosed}"));
    }

    @org.junit.jupiter.api.Test void paperRestingTickKeepsSafetyRelevantChanges() {
        var initial = "{Motion:[0.0d,0.0d,0.0d],OnGround:0b,attributes:[{base:10.0d,id:\"minecraft:max_health\"}]}";
        var resting = "{Motion:[0.0d,-0.0784000015258789d,0.0d],OnGround:1b,attributes:[{base:10.0d,id:\"minecraft:max_health\"},{base:0.20000000298023224d,id:\"minecraft:movement_speed\"}]}";
        String origin = JournalMobRemoval.stableState(initial);
        assertEquals(origin,JournalMobRemoval.stableState(resting));
        String insertedFirst=resting.replace("{base:10.0d,id:\"minecraft:max_health\"},{base:0.20000000298023224d,id:\"minecraft:movement_speed\"}",
            "{base:0.20000000298023224d,id:\"minecraft:movement_speed\"},{base:10.0d,id:\"minecraft:max_health\"}");
        assertEquals(origin,JournalMobRemoval.stableState(insertedFirst));
        assertEquals(origin,JournalMobRemoval.stableState(insertedFirst.replace("0.20000000298023224d","0.25d"),true));
        assertNotEquals(origin,JournalMobRemoval.stableState(insertedFirst,true));
        org.junit.jupiter.api.Assertions.assertNotEquals(origin,JournalMobRemoval.stableState(resting.replace("0.20000000298023224d","0.4d")));
        org.junit.jupiter.api.Assertions.assertNotEquals(origin,JournalMobRemoval.stableState(resting.replace("-0.0784000015258789d","-0.5d")));
        org.junit.jupiter.api.Assertions.assertNotEquals(origin,JournalMobRemoval.stableState(resting.replace("OnGround:1b","OnGround:1b,variant:\"minecraft:warm\"")));
    }
}

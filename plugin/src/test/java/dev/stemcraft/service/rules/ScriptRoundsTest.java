package dev.stemcraft.service.rules;

import org.junit.jupiter.api.Test;
import java.util.UUID;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class ScriptRoundsTest {
    @Test
    void onlyTheHostResetsTheirRoundWithoutTouchingOtherRoundsOrWorlds() {
        var rounds = new ScriptRounds<String>();
        UUID world = UUID.randomUUID(), host = UUID.randomUUID(), guest = UUID.randomUUID(), otherHost = UUID.randomUUID();
        var first = new ScriptRounds.Id(world,"lab:red");
        var second = new ScriptRounds.Id(world,"lab:blue");
        var elsewhere = new ScriptRounds.Id(UUID.randomUUID(),"lab:red");
        rounds.open(first,host,"start-a");
        rounds.open(second,otherHost,"start-b");
        rounds.open(elsewhere,otherHost,"start-c");
        rounds.open(first,guest,"fake-start");
        rounds.join(first,guest,"red");
        rounds.join(second,guest,"blue");
        rounds.join(elsewhere,guest,"red");
        rounds.join(first,guest,"blue"); // already Joined: cannot switch team and redirect existing points
        rounds.score(first,guest); rounds.score(first,guest);
        rounds.score(second,guest); rounds.score(elsewhere,guest);
        rounds.score(first,otherHost); // not participating
        assertEquals("red",rounds.team(first,guest));
        assertEquals("blue",rounds.team(second,guest));
        assertEquals("",rounds.team(first,otherHost));
        assertNull(rounds.start(first,guest));
        assertEquals("start-a",rounds.start(first,host));
        assertEquals(Set.of(),rounds.reset(first,guest));
        assertEquals(Set.of(),rounds.reset(first,otherHost)); // a host, but not this host
        assertEquals(Map.of("red",2),rounds.results(first,host).teamScores());
        assertEquals(Set.of(guest),rounds.reset(first,host));
        assertEquals(Set.of(guest),rounds.reset(first,host));
        assertEquals(Map.of(),rounds.results(first,host).playerScores());
        assertEquals(Map.of("blue",1),rounds.results(second,otherHost).teamScores());
        assertEquals(Map.of("red",1),rounds.results(elsewhere,otherHost).teamScores());
    }

    @Test
    void boundedShooterAwardsDoNotScoreForNonMembersOrOtherRounds() {
        var rounds = new ScriptRounds<String>();
        UUID world = UUID.randomUUID(), host = UUID.randomUUID(), shooter = UUID.randomUUID();
        var gallery = new ScriptRounds.Id(world,"lab:gallery");
        var other = new ScriptRounds.Id(world,"lab:other");
        rounds.open(gallery,host,"start");
        rounds.open(other,host,"other");
        rounds.join(gallery,shooter,"red");
        rounds.join(other,shooter,"red");
        rounds.score(gallery,shooter,5);
        rounds.score(gallery,shooter,101);
        rounds.score(gallery,shooter,-1);
        rounds.score(gallery,host,5);
        assertEquals(Map.of(shooter,5),rounds.results(gallery,host).playerScores());
        assertEquals(Map.of(),rounds.results(other,host).playerScores());
        for (int i=0;i<100;i++) rounds.score(gallery,shooter,100);
        assertEquals(Map.of(shooter,9999),rounds.results(gallery,host).playerScores());
    }

    @Test
    void expiredRoundsCannotRetainStateOrHoldOpenSlots() {
        var time = new AtomicLong();
        var rounds = new ScriptRounds<String>(time::get);
        UUID world = UUID.randomUUID(), host = UUID.randomUUID(), guest = UUID.randomUUID();
        var id = new ScriptRounds.Id(world,"lab:old");
        rounds.open(id,host,"start");
        rounds.join(id,guest,"red"); rounds.score(id,guest);
        time.set(TimeUnit.HOURS.toNanos(4));
        assertNull(rounds.results(id,host));
        rounds.open(id,guest,"new");
        assertEquals(Map.of(),rounds.results(id,guest).playerScores());
        assertNull(rounds.start(id,host));
    }
}

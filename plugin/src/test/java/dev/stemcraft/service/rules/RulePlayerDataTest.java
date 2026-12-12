package dev.stemcraft.service.rules;

import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RulePlayerDataTest {
    @Test
    void validKeysAreNamespacedAndCanBeUsedInConditions() {
        assertEquals("museum:tour/stage",RulePlayerData.key("museum:tour/stage"));
        assertThrows(IllegalArgumentException.class,()->RulePlayerData.key("stage"));
        assertThrows(IllegalArgumentException.class,()->RulePlayerData.key("museum:tour with spaces"));
        var profile = Map.of("property","player-progress:museum:tour","kind","owner");
        assertEquals(profile,RuleExpressions.textOperand(profile));
        var mob = Map.of("property","name","kind","mob");
        assertEquals(mob,RuleExpressions.textOperand(mob));
        assertThrows(IllegalArgumentException.class,()->RuleExpressions.textOperand(
            Map.of("property","player-progress:museum:tour","kind","not-a-player")));
    }

    @Test
    void progressBelongsToEachPlayerAndOnlyClearsTheRequestedKey() {
        var server = MockBukkit.mock();
        try {
            var first = server.addPlayer();
            var second = server.addPlayer();
            RulePlayerData.progress(first,"museum:tour","left ending");
            RulePlayerData.progress(first,"reef:visits","three");
            RulePlayerData.progress(second,"museum:tour","right ending");
            assertEquals("left ending",RulePlayerData.progress(first,"museum:tour"));
            assertEquals("right ending",RulePlayerData.progress(second,"museum:tour"));
            RulePlayerData.progress(first,"museum:tour","");
            assertEquals("",RulePlayerData.progress(first,"museum:tour"));
            assertEquals("three",RulePlayerData.progress(first,"reef:visits"));
            assertEquals("right ending",RulePlayerData.progress(second,"museum:tour"));
        } finally { MockBukkit.unmock(); }
    }
}

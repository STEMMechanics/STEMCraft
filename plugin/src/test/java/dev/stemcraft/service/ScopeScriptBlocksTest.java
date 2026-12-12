package dev.stemcraft.service;

import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ScopeScriptBlocksTest {
    private static List<?> workspace(String event,List<?> body) {
        return List.of(Map.of("type","scope-events","children",List.of(Map.of("type",event,"children",body))));
    }

    @Test
    void readsOrderedBodiesOnlyForHatsSupportedInScope() {
        var body = List.of(Map.of("type","say","message","Welcome!"));
        assertEquals(List.of(body),ScopeScriptBlocks.readProgram("server",workspace("player-joined-server",body))
            .get("player-joined-server"));
        assertEquals(List.of(body),ScopeScriptBlocks.readProgram("world",workspace("player-entered-world",body))
            .get("player-entered-world"));
        assertEquals(List.of(body),ScopeScriptBlocks.readProgram("world",workspace("mob-died",body)).get("mob-died"));
        assertThrows(IllegalArgumentException.class,
            () -> ScopeScriptBlocks.readProgram("world",workspace("player-joined-server",body)));
        assertThrows(IllegalArgumentException.class,
            () -> ScopeScriptBlocks.readProgram("server",workspace("item-use",body)));
    }

    @Test
    void sharedPlayerScriptAcceptsPlayerEventsButNotGlobalMobOrItemEvents() {
        var body = List.of(Map.of("type","say","message","Hello"));
        assertEquals(List.of(body),ScopeScriptBlocks.readProgram("player",workspace("player-joined-server",body))
            .get("player-joined-server"));
        assertEquals(List.of(body),ScopeScriptBlocks.readProgram("player",workspace("player-entered-world",body))
            .get("player-entered-world"));
        assertThrows(IllegalArgumentException.class,
            () -> ScopeScriptBlocks.readProgram("player",workspace("mob-spawned",body)));
        assertThrows(IllegalArgumentException.class,
            () -> ScopeScriptBlocks.readProgram("player",workspace("item-use",body)));
    }

    @Test
    void authoringAcceptsWalkingAndExitInPlayerAndWorldScriptsWithoutAnImplicitClockPlayer() {
        var body = List.of(Map.of("type","say","message","Hello"));
        for (String scope : List.of("player","world","server")) {
            assertEquals(List.of(body),ScopeScriptBlocks.readProgram(scope,workspace("player-left-world",body))
                .get("player-left-world"));
            assertEquals(List.of(body),ScopeScriptBlocks.readProgram(scope,workspace("player-walked",body))
                .get("player-walked"));
            assertEquals(List.of(body),ScopeScriptBlocks.readProgram(scope,workspace("player-clicked-block",body))
                .get("player-clicked-block"));
            assertEquals(List.of(body),ScopeScriptBlocks.readProgram(scope,workspace("player-placed-block",body))
                .get("player-placed-block"));
            assertEquals(List.of(body),ScopeScriptBlocks.readProgram(scope,workspace("player-clicked-mob",body))
                .get("player-clicked-mob"));
        }
        assertEquals(java.util.Set.of("player","location","from","to"),ScopeScriptBlocks.playerEventCapabilities("player-walked"));
        assertEquals(java.util.Set.of("player"),ScopeScriptBlocks.playerEventCapabilities("player-left-world"));
        assertEquals(List.of(body),ScopeScriptBlocks.readProgram("world",workspace("world-sunset",body)).get("world-sunset"));
        for (String scope : List.of("player","server"))
            assertThrows(IllegalArgumentException.class,() -> ScopeScriptBlocks.readProgram(scope,workspace("world-sunset",body)));
    }

    @Test
    void scriptBudgetAppliesAcrossEventBranches() {
        var say = Map.of("type","say","message","Hello");
        var branch = Map.of("type","if-expression","children",Collections.nCopies(12,say),
            "otherwise",Collections.nCopies(12,say));
        assertThrows(IllegalArgumentException.class,
            () -> ScopeScriptBlocks.readProgram("world",workspace("mob-spawned",List.of(branch))));
    }

    @Test
    void usesExactWorldIdentityWithoutWildcardMatches() {
        assertTrue(ScopeScriptBlocks.matchesWorld(null,"survival","custom:survival"));
        assertTrue(ScopeScriptBlocks.matchesWorld("survival","survival","custom:survival"));
        assertTrue(ScopeScriptBlocks.matchesWorld("custom:survival","survival","custom:survival"));
        assertFalse(ScopeScriptBlocks.matchesWorld("survival*","survival","custom:survival"));
        assertFalse(ScopeScriptBlocks.matchesWorld("survival","survival_nether","custom:survival_nether"));
    }
}

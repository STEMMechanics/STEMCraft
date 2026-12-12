package dev.stemcraft.service.rules;

import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MobProgramVariablesTest {
    @Test
    void scalarMobVariablesSurviveReloadWithoutSharingStateOrPersistingObjectHandles() {
        var first = new RuleVariables();
        var second = new RuleVariables();
        first.set("arrows",RuleVariables.number(2));
        first.set("colour",RuleVariables.text("blue"));
        first.set("shy",RuleVariables.bool(true));
        first.set("nearby",RuleVariables.list(List.of("do not keep a live list")));
        second.set("arrows",RuleVariables.number(8));

        var reloaded = MobProgramVariables.decode(MobProgramVariables.encode(first));
        var other = MobProgramVariables.decode(MobProgramVariables.encode(second));
        assertEquals(2,reloaded.number("arrows"));
        assertEquals(8,other.number("arrows"));
        assertEquals("blue",reloaded.textValue("colour"));
        assertTrue(reloaded.truth("shy"));
        assertNull(reloaded.get("nearby"));
        assertNull(other.get("colour"));
        assertNull(MobProgramVariables.decode("broken").get("arrows"));
    }

    @Test
    void mobEditorAcceptsLaunchAndPeriodicHatsWithoutAnEventPlayer() {
        var script = List.of(Map.of("type","attached-events","children",List.of(
            Map.of("type","mob-shot-projectile","children",List.of(Map.of("type","set-variable","variable-name","arrows",
                "variable-value",Map.of("kind","number","value",2)))),
            Map.of("type","mob-tick","children",List.of(Map.of("type","set-variable","variable-name","seen",
                "variable-value",Map.of("kind","text","value","yes")))))));
        MockBukkit.mock();
        try {
            var program = AttachedScripts.compile(script,AttachedScripts.Profile.MOB);
            assertTrue(program.has(AttachedScripts.Hat.MOB_SHOT));
            assertTrue(program.has(AttachedScripts.Hat.MOB_TICK));
            assertThrows(IllegalArgumentException.class,() -> AttachedScripts.compile(script,AttachedScripts.Profile.ARMOUR));
        } finally { MockBukkit.unmock(); }
    }
}

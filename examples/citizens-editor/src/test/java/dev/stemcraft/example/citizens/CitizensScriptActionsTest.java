package dev.stemcraft.example.citizens;

import dev.stemcraft.api.service.rules.ScriptAction;
import dev.stemcraft.api.service.rules.ScriptEvent;
import net.citizensnpcs.api.npc.NPC;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.mockito.Mockito.*;

class CitizensScriptActionsTest {
    private static ScriptAction say() {
        return CitizensScriptActions.examples().stream().filter(a -> a.id().equals(CitizensScriptActions.SPEAK))
            .findFirst().orElseThrow();
    }

    private static NPC npc(String name) {
        var npc = mock(NPC.class);
        when(npc.getUniqueId()).thenReturn(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        when(npc.getName()).thenReturn(name);
        when(npc.isSpawned()).thenReturn(true);
        return npc;
    }

    private static Player player() {
        var player = mock(Player.class);
        when(player.isOnline()).thenReturn(true);
        when(player.isValid()).thenReturn(true);
        return player;
    }

    @Test
    void explicitArgsChooseTheSpeakerAndOneListener() {
        var clicked = npc("Guide");
        var speaker = npc("Captain");
        var clicker = player();
        var listener = player();
        var event = new ScriptEvent(CitizensScriptActions.npcContext(clicked),CitizensScriptActions.CLICK,
            Map.of("npc",clicked,"player",clicker));
        say().run(event,Map.of("npc",speaker,"message","Welcome!","player",listener));

        verify(listener).sendMessage(Component.text("Captain: Welcome!"));
        verifyNoInteractions(clicker);
    }

    @Test
    void legacyOnlyFallbackDoesNotMaskAnInvalidExplicitInput() {
        var clicked = npc("Guide");
        var clicker = player();
        var event = new ScriptEvent(CitizensScriptActions.npcContext(clicked),CitizensScriptActions.CLICK,
            Map.of("npc",clicked,"player",clicker));
        say().run(event,Map.of("message","Welcome!"));
        say().run(event,Map.of("npc","not an NPC","player",clicker,"message","Must not show"));
        verify(clicker).sendMessage(Component.text("Guide: Welcome!"));
        verify(clicker,never()).sendMessage(Component.text("Guide: Must not show"));
    }
}

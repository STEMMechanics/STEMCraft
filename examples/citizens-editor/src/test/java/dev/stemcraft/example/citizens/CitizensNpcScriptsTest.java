package dev.stemcraft.example.citizens;

import com.google.gson.Gson;
import dev.stemcraft.api.service.rules.ScriptBlocks;
import dev.stemcraft.api.service.rules.ScriptEvent;
import net.citizensnpcs.api.event.NPCRightClickEvent;
import net.citizensnpcs.api.npc.MetadataStore;
import net.citizensnpcs.api.npc.NPC;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CitizensNpcScriptsTest {
    private static NPC npc() {
        var npc = mock(NPC.class);
        when(npc.getUniqueId()).thenReturn(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        return npc;
    }

    private static Map<String,Object> hat(String id,List<?> body) { return Map.of("type",id,"children",body); }
    private static List<?> root(Map<String,Object> hat) { return List.of(Map.of("type",CitizensNpcScripts.ROOT,"children",List.of(hat))); }

    @Test
    void delegatesUnmodifiedLegacyAndMixedBodiesToSharedValidator() {
        var blocks = mock(ScriptBlocks.class);
        var npc = npc();
        var action = Map.of("type",CitizensScriptActions.SPEAK,"message","Hello");
        var condition = Map.of("type","if-expression","children",List.of(action),"otherwise",List.of(action));
        var mixed = List.of(action,condition);
        assertEquals(List.of(mixed),CitizensNpcScripts.check(blocks,npc,root(hat(CitizensScriptActions.CLICK,mixed))));
        verify(blocks).validateShared(mixed,CitizensScriptActions.npcContext(npc),CitizensScriptActions.CLICK);
        assertThrows(IllegalArgumentException.class, () -> CitizensNpcScripts.check(blocks,npc,root(hat("item-use",mixed))));
    }

    @Test
    void onlyTheMatchingPrivateReplyHatRuns() {
        var blocks = mock(ScriptBlocks.class);
        var npc = npc();
        var player = mock(Player.class);
        var data = mock(MetadataStore.class);
        when(npc.data()).thenReturn(data);
        when(npc.isSpawned()).thenReturn(true);
        when(player.isOnline()).thenReturn(true);
        var click = List.of(Map.of("type",CitizensScriptActions.SPEAK,"message","Start"));
        var answer = List.of(Map.of("type",CitizensScriptActions.SPEAK,"message",Map.of("property","event","kind","reply")));
        var hats = List.of(hat(CitizensScriptActions.CLICK,click),hat(CitizensDialogue.ANSWER,answer));
        when(data.get(CitizensNpcScripts.METADATA)).thenReturn(new Gson().toJson(List.of(
            Map.of("type",CitizensNpcScripts.ROOT,"children",hats))));
        CitizensNpcScripts.dispatch(blocks,npc,player,CitizensDialogue.ANSWER,"Open sesame");
        verify(blocks).runShared(eq(answer),argThat(e -> e.eventId().equals(CitizensDialogue.ANSWER)
            && "Open sesame".equals(e.values().get("reply")) && e.values().get("player") == player));
        verify(blocks,never()).runShared(eq(click),any());
    }

    @Test
    void savedLegacyClickBodyUsesRealNpcAndClickingPlayer() {
        var blocks = mock(ScriptBlocks.class);
        var npc = npc();
        var player = mock(Player.class);
        var data = mock(MetadataStore.class);
        when(npc.data()).thenReturn(data);
        when(npc.isSpawned()).thenReturn(true);
        when(npc.getName()).thenReturn("Guide");
        var stored = new org.bukkit.Location(null,2,3,4);
        when(npc.getStoredLocation()).thenReturn(stored);
        when(player.isOnline()).thenReturn(true);
        var body = List.of(Map.of("type",CitizensScriptActions.SPEAK,"message","Hello"));
        when(data.get(CitizensNpcScripts.METADATA)).thenReturn(new Gson().toJson(root(hat(CitizensScriptActions.CLICK,body))));
        CitizensNpcScripts.dispatch(blocks,new NPCRightClickEvent(npc,player));
        verify(blocks).runShared(body,new ScriptEvent(CitizensScriptActions.npcContext(npc),
            CitizensScriptActions.CLICK,Map.of("player",player,"npc",npc,"npc-name","Guide","npc-location",stored)));
    }
}

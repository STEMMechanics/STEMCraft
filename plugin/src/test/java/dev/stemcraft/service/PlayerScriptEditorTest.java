package dev.stemcraft.service;

import com.google.gson.Gson;
import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.config.ConfigService;
import dev.stemcraft.api.service.editor.EditorWebContext;
import dev.stemcraft.api.service.rules.RulesService;
import dev.stemcraft.api.service.rules.ScriptBlocks;
import dev.stemcraft.api.service.rules.ScriptEvent;
import dev.stemcraft.api.service.web.WebServiceRequest;
import dev.stemcraft.config.ConfigFileImpl;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class PlayerScriptEditorTest {
    @TempDir Path temporary;
    private final Gson json = new Gson();
    private ServerMock bukkit;
    private ConfigFileImpl config;
    private PlayerScriptEditor editor;
    private ScriptBlocks scripts;

    @BeforeEach
    void setUp() {
        bukkit = MockBukkit.mock();
        STEMCraft plugin = mock(STEMCraft.class);
        var api = mock(STEMCraftAPI.class);
        var configuration = mock(ConfigService.class);
        var rules = mock(RulesService.class);
        scripts = mock(ScriptBlocks.class);
        config = new ConfigFileImpl();
        assertTrue(config.load(temporary.toFile(),"player-scripts.yml",true));
        when(plugin.getLogger()).thenReturn(Logger.getLogger("player-scripts-test"));
        when(api.config()).thenReturn(configuration);
        when(configuration.load("player-scripts.yml")).thenReturn(config);
        when(api.rules()).thenReturn(rules);
        when(rules.scriptBlocks()).thenReturn(scripts);
        editor = new PlayerScriptEditor(plugin,api);
    }

    @AfterEach
    void tearDown() {
        if (editor != null) editor.close();
        MockBukkit.unmock();
    }

    @Test
    void currentPermissionAndOnlineIdentityAreRequiredEvenWithALink() {
        var id = UUID.randomUUID();
        Player actor = mock(Player.class);
        when(actor.getUniqueId()).thenReturn(id);
        when(actor.isOnline()).thenReturn(true);
        when(actor.hasPermission(PlayerScriptEditor.PERMISSION)).thenReturn(true);
        assertTrue(PlayerScriptEditor.allows(false,id,actor));
        assertFalse(PlayerScriptEditor.allows(false,null,actor));
        assertFalse(PlayerScriptEditor.allows(false,id,null));
        assertFalse(PlayerScriptEditor.allows(false,UUID.randomUUID(),actor));
        when(actor.hasPermission(PlayerScriptEditor.PERMISSION)).thenReturn(false);
        assertFalse(PlayerScriptEditor.allows(false,id,actor));
        when(actor.hasPermission(PlayerScriptEditor.PERMISSION)).thenReturn(true);
        when(actor.isOnline()).thenReturn(false);
        assertFalse(PlayerScriptEditor.allows(false,id,actor));
    }

    @Test
    void validatedWorkshopSessionDoesNotNeedAMinecraftPlayer() {
        assertTrue(PlayerScriptEditor.allows(true,null,null));
        assertFalse(PlayerScriptEditor.allows(false,null,null));
    }

    @Test
    void profileSaveIsRevisionCheckedAndOnlyRunsForTheSelectedUuid() {
        bukkit.addSimpleWorld("world");
        Player owner = bukkit.addPlayer("One");
        Player other = bukkit.addPlayer("Two");
        var action = List.of(Map.of("type","say","message","Hi"));
        var blocks = List.of(Map.of("type","scope-events","children",List.of(
            Map.of("type","player-joined-server","children",action))));
        var revision = config.revision();
        var request = saveRequest(owner.getUniqueId(),revision,blocks);
        var allowed = new EditorWebContext("local-no-auth",true,Set.of(PlayerScriptEditor.ID));
        assertEquals(403,editor.handle(new EditorWebContext("preview",false),"/scripts/save",request).status());
        assertEquals(200,editor.handle(allowed,"/scripts/save",request).status());
        assertEquals(409,editor.handle(allowed,"/scripts/save",request).status());
        assertTrue(config.contains("players." + owner.getUniqueId() + ".blocks"));
        assertFalse(config.contains("players." + other.getUniqueId() + ".blocks"));

        editor.dispatch("player-joined-server",other,Map.of("player",other));
        editor.dispatch("player-entered-world",owner,Map.of("player",owner));
        editor.dispatch("player-joined-server",owner,Map.of("player",owner));
        var event = ArgumentCaptor.forClass(ScriptEvent.class);
        verify(scripts).runShared(eq(action),event.capture());
        assertEquals("minecraft:player",event.getValue().context().targetKind());
        assertEquals(owner,event.getValue().value("player",Player.class).orElseThrow());
    }

    private WebServiceRequest saveRequest(UUID id,String revision,Object blocks) {
        String path = "/editor/api/players/scripts/save";
        byte[] body = json.toJson(Map.of("player",id.toString(),"revision",revision,"fields",Map.of("blocks",blocks)))
            .getBytes(StandardCharsets.UTF_8);
        return new WebServiceRequest("POST",path,path,Map.of(),Map.of(),body,"127.0.0.1");
    }
}

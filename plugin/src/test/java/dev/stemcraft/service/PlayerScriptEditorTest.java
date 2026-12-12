package dev.stemcraft.service;

import com.google.gson.Gson;
import dev.stemcraft.api.service.editor.EditorWebContext;
import dev.stemcraft.api.service.editor.WebViewField;
import dev.stemcraft.api.service.editor.WebViewForm;
import dev.stemcraft.api.service.editor.WebViewItem;
import dev.stemcraft.api.service.editor.WebViewList;
import dev.stemcraft.api.service.editor.WebViewTabs;
import dev.stemcraft.api.service.web.WebServiceRequest;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PlayerScriptEditorTest {
    private static final String REVISION = "1".repeat(64);
    private static final EditorWebContext EDITABLE = new EditorWebContext("local-no-auth",true,Set.of("players"));
    private final Gson json = new Gson();
    private ServerMock bukkit;
    private SharedPlayerScript script;
    private PlayerScriptEditor editor;

    @BeforeEach
    void setUp() {
        bukkit = MockBukkit.mock();
        script = mock(SharedPlayerScript.class);
        when(script.available()).thenReturn(true);
        when(script.revision()).thenReturn(REVISION);
        when(script.blocks()).thenReturn(List.of());
        when(script.workspace()).thenReturn(WebViewField.readOnlyText("blocks","ScriptBlocks",""));
        editor = new PlayerScriptEditor(script);
    }

    @AfterEach
    void tearDown() {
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
    void playersAreSearchableRowsAndProfilesDoNotContainAWorkspace() {
        bukkit.addSimpleWorld("world");
        Player zed = bukkit.addPlayer("Zed");
        bukkit.addPlayer("Alex");
        var view = editor.view(EDITABLE,viewRequest(Map.of()));
        var tabs = assertInstanceOf(WebViewTabs.class,view.components().getFirst());
        assertEquals(List.of("Players","Player Script"),tabs.tabs().stream().map(WebViewTabs.Tab::label).toList());
        var list = assertInstanceOf(WebViewList.class,view.components().get(1));
        assertTrue(list.searchable());
        assertEquals(List.of("Alex","Zed"),list.items().stream().map(WebViewItem::title).toList());

        var profile = editor.view(EDITABLE,viewRequest(Map.of("player",zed.getUniqueId().toString(),
            "section","scripts")));
        assertEquals("Zed",profile.title());
        assertTrue(profile.components().stream().noneMatch(WebViewForm.class::isInstance));
    }

    @Test
    void sharedScriptRendersWithoutSelectingAPlayerAndSaveHasNoTarget() {
        var view = editor.view(EDITABLE,viewRequest(Map.of("section","scripts")));
        assertTrue(view.writable());
        assertTrue(assertInstanceOf(WebViewTabs.class,view.components().getFirst()).tabs().getLast().active());
        assertTrue(view.components().stream().anyMatch(WebViewForm.class::isInstance));

        var blocks = List.of(Map.of("type","scope-events"));
        var payload = Map.of("revision",REVISION,"fields",Map.of("blocks",blocks));
        var request = saveRequest(payload);
        assertEquals(403,editor.handle(new EditorWebContext("preview",false),"/scripts/save",request).status());
        assertEquals(400,editor.handle(EDITABLE,"/scripts/save",saveRequest(Map.of(
            "revision",REVISION,"fields",Map.of("blocks",blocks),"player",UUID.randomUUID().toString()))).status());
        assertEquals(200,editor.handle(EDITABLE,"/scripts/save",request).status());
        verify(script).save(blocks,REVISION);
    }

    private static WebServiceRequest viewRequest(Map<String,String> query) {
        String path = "/editor/api/players/view";
        return new WebServiceRequest("GET",path,path,query,Map.of(),new byte[0],"127.0.0.1");
    }

    private WebServiceRequest saveRequest(Map<String,?> payload) {
        String path = "/editor/api/players/scripts/save";
        byte[] body = json.toJson(payload).getBytes(StandardCharsets.UTF_8);
        return new WebServiceRequest("POST",path,path,Map.of(),Map.of(),body,"127.0.0.1");
    }
}

package dev.stemcraft.service;

import com.google.gson.Gson;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.service.config.ConfigSaveResult;
import dev.stemcraft.api.service.editor.EditorWebContext;
import dev.stemcraft.api.service.editor.WebViewSidebarItem;
import dev.stemcraft.api.service.web.WebServiceRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ServerSettingsEditorTest {
    private final STEMCraftAPI api = mock(STEMCraftAPI.class, RETURNS_DEEP_STUBS);
    private final ConfigFile file = mock(ConfigFile.class);
    private final ServerSettingsEditor editor = new ServerSettingsEditor(api);
    private final EditorWebContext write = new EditorWebContext("editor",true);
    private final EditorWebContext read = new EditorWebContext("viewer",false);
    private final Gson gson = new Gson();

    @BeforeEach void setup() {
        when(api.config().load("config.yml",false)).thenReturn(file);
        when(file.revision()).thenReturn("test-revision");
    }

    @Test void groupsFocusedPagesAndShowsCorrectTiming() {
        var view = editor.view(write,request("GET",Map.of(),Map.of()));
        assertEquals(List.of("Players","World and survival","Building and displays","Server tools"),
            view.sidebarItems().stream().map(WebViewSidebarItem::group).distinct().toList());
        assertEquals(4,view.components().size());
        var afk = editor.view(write,request("GET",Map.of("section","afk"), Map.of()));
        assertTrue(afk.description().contains("apply live"));
        assertEquals("afk",afk.sidebarItems().stream().filter(WebViewSidebarItem::active).findFirst().orElseThrow().id());
        when(file.contains("survival-qol.tree-felling.enabled")).thenReturn(true);
        var survival = editor.view(write,request("GET",Map.of("section","survival-tools"), Map.of()));
        String json = gson.toJson(survival.toMap());
        assertTrue(survival.description().contains("Restart"));
        assertTrue(json.contains("Fell whole trees"));
        assertFalse(json.contains("afk.enabled"));
    }

    @Test void browsesConfigurationWithoutReadingOrExposingSensitiveValues() {
        when(file.getKeys(false)).thenReturn(Set.of("web-server","database","worlds"));
        when(file.isSection("web-server")).thenReturn(true);
        when(file.getSectionKeys("web-server",true)).thenReturn(Set.of("log-requests","editor","editor.code","editor.auth-type",
            "chat.bearer-token","misc.private-key","ports"));
        when(file.contains("web-server.log-requests")).thenReturn(true);
        var view = editor.view(write,request("GET",Map.of("section","config-index","config-group","web-server"),Map.of()));
        String json = gson.toJson(view.toMap());
        assertFalse(view.writable());
        assertTrue(json.contains("web-server.log-requests"));
        assertTrue(json.contains("Editable in Performance"));
        assertTrue(json.contains("web-server.ports"));
        assertFalse(json.contains("editor.code"));
        assertFalse(json.contains("auth-type"));
        assertFalse(json.contains("bearer-token"));
        assertFalse(json.contains("private-key"));
        verify(file,never()).get(anyString());
        verify(file,never()).getString(anyString());
        assertFalse(ServerSettingsEditor.safeIndexPath("database.jdbc"));
        assertFalse(ServerSettingsEditor.safeIndexPath("worlds.world.region-password"));
    }

    @Test void savesOnlyAValidatedWorldListAtTheOriginalPathAndRevision() {
        when(file.isSection("features.skip_night")).thenReturn(true);
        when(file.saveValuesStrict(Map.of("features.skip_night.worlds",List.of("survival","creative_world")),"test-revision"))
            .thenReturn(ConfigSaveResult.success(true,"next-revision","Saved."));
        var response = save(write,"sleep",Map.of("features.skip_night.worlds",List.of("survival","creative_world")));
        assertEquals(200,response.status(),response.body());
        verify(file).saveValuesStrict(Map.of("features.skip_night.worlds",List.of("survival","creative_world")),"test-revision");
        assertEquals(400,save(write,"sleep",Map.of("features.skip_night.worlds",List.of("survival*"))).status());
        assertEquals(403,save(read,"sleep",Map.of("features.skip_night.worlds",List.of("survival"))).status());
    }

    @Test void canClearTheOptionalServerSubtitleWithoutRewritingTheTitle() {
        when(file.saveValuesStrict(Map.of("motd.text",""),"test-revision"))
            .thenReturn(ConfigSaveResult.success(true,"next-revision","Saved."));
        var response = save(write,"server-list",Map.of("motd.text",""));
        assertEquals(200,response.status(),response.body());
        verify(file).saveValuesStrict(Map.of("motd.text",""),"test-revision");
    }

    @Test void rejectsUnrelatedOrSensitivePathsAndInvalidCoupledLimits() {
        when(file.contains("rebalance_iron_golem.min_drops")).thenReturn(true);
        when(file.contains("rebalance_iron_golem.max_drops")).thenReturn(true);
        when(file.getInt("rebalance_iron_golem.max_drops")).thenReturn(5);
        assertEquals(400,save(write,"mobs",Map.of("rebalance_iron_golem.min_drops",6)).status());
        assertEquals(400,save(write,"performance",Map.of("web-server.editor.code","unsafe")).status());
        assertEquals(400,save(write,"afk",Map.of("skip_night.required",0.5)).status());
        assertEquals(404,save(write,"config-index",Map.of("web-server.log-requests",true)).status());
        verify(file,never()).saveValuesStrict(anyMap(),anyString());
    }

    private dev.stemcraft.api.service.editor.EditorWebResponse save(EditorWebContext context,String page,Map<String,?> fields) {
        return editor.handle(context,"/save",request("POST",Map.of(),Map.of("section",page,"revision","test-revision","fields",fields)));
    }

    private WebServiceRequest request(String method,Map<String,String> query,Map<String,?> payload) {
        return new WebServiceRequest(method,"/editor/api/settings","/editor/api/settings",query,Map.of(),
            gson.toJson(payload).getBytes(StandardCharsets.UTF_8),"127.0.0.1");
    }
}

package dev.stemcraft.service.world;

import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigSection;
import dev.stemcraft.api.service.editor.EditorWebContext;
import dev.stemcraft.api.service.web.WebServiceRequest;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class WorldsEditorTest {
    @Test
    void createNamesCannotAddressPathsOrTemporaryWorlds() {
        assertTrue(WorldsEditor.validNewName("first-world_1"));
        assertFalse(WorldsEditor.validNewName("../world"));
        assertFalse(WorldsEditor.validNewName("A:world"));
        assertFalse(WorldsEditor.validNewName("faweregentempworld"));
    }

    @Test
    void restrictsTimeAndTickSpeedBeforeCallingExistingWorldHandler() {
        assertTrue(WorldsEditor.validSettingValue("time", "midnight always", null));
        assertTrue(WorldsEditor.validSettingValue("time", "23999", null));
        assertFalse(WorldsEditor.validSettingValue("time", "24000", null));
        assertFalse(WorldsEditor.validSettingValue("time", "a typo", null));
        assertFalse(WorldsEditor.validSettingValue("tickspeed", "9999999", null));
        assertTrue(WorldsEditor.validSettingValue("tickspeed", "unset", null));
    }

    @Test
    void protectsPrimaryAndDefaultDimensionsAndWorldsWithPlayers() {
        assertNotNull(WorldsEditor.disableBlock("world_nether", "world", "hub", 0));
        assertNotNull(WorldsEditor.disableBlock("hub_the_end", "world", "hub", 0));
        assertNotNull(WorldsEditor.disableBlock("lab", "world", "hub", 1));
        assertNull(WorldsEditor.disableBlock("lab", "world", "hub", 0));
    }

    @Test
    void disableRequiresWritePermissionTypedNameAndNoPlayersThenUsesSavedUnload() {
        var api = mock(STEMCraftAPI.class);
        var service = mock(WorldServiceImpl.class);
        var editor = new WorldsEditor(mock(STEMCraft.class), api);
        when(api.worlds()).thenReturn(service);
        when(service.worldExists("lab")).thenReturn(true);
        var main = mock(World.class);
        var lab = mock(World.class);
        var player = mock(Player.class);
        when(main.getName()).thenReturn("world");
        when(lab.getName()).thenReturn("lab");
        when(service.getDefaultWorld()).thenReturn(main);
        when(service.unloadWorld("lab", true)).thenReturn(true);
        var writable = new EditorWebContext("edit", true);
        var readOnly = new EditorWebContext("read", false);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld("lab")).thenReturn(lab);
            bukkit.when(Bukkit::getWorlds).thenReturn(List.of(main, lab));
            assertEquals(403, editor.handle(readOnly, "/disable", request("lab")).status());
            assertEquals(400, editor.handle(writable, "/disable", request("wrong")).status());
            when(lab.getPlayers()).thenReturn(List.of(player));
            assertEquals(409, editor.handle(writable, "/disable", request("lab")).status());
            verify(service, never()).unloadWorld(anyString(), anyBoolean());
            when(lab.getPlayers()).thenReturn(List.of());
            assertEquals(200, editor.handle(writable, "/disable", request("lab")).status());
            verify(service).unloadWorld("lab", true);
        }
    }

    @Test
    void savesMultipleSettingsTogetherWithoutReapplyingUnchangedValues() {
        var api = mock(STEMCraftAPI.class);
        var service = mock(WorldServiceImpl.class);
        var config = mock(ConfigSection.class);
        var world = mock(World.class);
        var editor = new WorldsEditor(mock(STEMCraft.class), api);
        when(api.worlds()).thenReturn(service);
        when(service.worldExists("lab")).thenReturn(true);
        when(service.getConfigSection("lab")).thenReturn(config);
        when(service.isSettingRegistered(anyString())).thenReturn(true);
        when(service.getSetting(world, "deny-spawn")).thenReturn("all");
        var context = new EditorWebContext("edit", true);
        String options = """
            {"world":"lab","fields":{"display-name":"Workshop Lab","time":"noon","tickspeed":"5","deny-spawn":"all"}}
            """;
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld("lab")).thenReturn(world);
            assertEquals(403, editor.handle(new EditorWebContext("read", false), "/save-settings", post(options)).status());
            assertEquals(400, editor.handle(context, "/save-settings", post(options.replace("\"5\"", "\"5000\""))).status());
            verifyNoInteractions(config);
            verify(service, never()).setSetting(any(), anyString(), anyString());

            assertEquals(200, editor.handle(context, "/save-settings", post(options)).status());
            verify(config).set("display-name", "Workshop Lab");
            verify(config).save();
            verify(service).setSetting(world, "time", "noon");
            verify(service).setSetting(world, "tickspeed", "5");
            verify(service, never()).setSetting(eq(world), eq("deny-spawn"), anyString());
            verify(service, never()).setStoredGenerator(anyString(), anyString(), anyString());
        }
    }

    @Test
    void unloadedWorldAllowsStoredMetadataButRejectsLiveSettingsWithoutSavingAnything() {
        var api = mock(STEMCraftAPI.class);
        var service = mock(WorldServiceImpl.class);
        var config = mock(ConfigSection.class);
        var editor = new WorldsEditor(mock(STEMCraft.class), api);
        when(api.worlds()).thenReturn(service);
        when(service.worldExists("lab")).thenReturn(true);
        when(service.getConfigSection("lab")).thenReturn(config);
        when(service.isSettingRegistered("gamemode")).thenReturn(true);
        var context = new EditorWebContext("edit", true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld("lab")).thenReturn(null);
            assertEquals(409, editor.handle(context, "/save-settings", post("""
                {"world":"lab","fields":{"display-name":"Lab","gamemode":"creative"}}
                """)).status());
            verifyNoInteractions(config);
            assertEquals(200, editor.handle(context, "/save-settings", post("""
                {"world":"lab","fields":{"display-name":"Lab","generator":"normal","generator-options":""}}
                """)).status());
            verify(service).setStoredGenerator("lab", "normal", "");
            verify(config).set("display-name", "Lab");
            verify(config).save();
        }
    }

    private static WebServiceRequest request(String confirmation) {
        return post("{\"world\":\"lab\",\"confirmation\":\"" + confirmation + "\"}");
    }

    private static WebServiceRequest post(String json) {
        var request = mock(WebServiceRequest.class);
        when(request.method()).thenReturn("POST");
        when(request.body()).thenReturn(json.getBytes(StandardCharsets.UTF_8));
        when(request.bodyAsString()).thenReturn(json);
        return request;
    }
}

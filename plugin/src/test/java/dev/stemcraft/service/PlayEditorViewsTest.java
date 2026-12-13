package dev.stemcraft.service;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.service.editor.*;
import dev.stemcraft.api.service.web.WebServiceRequest;
import dev.stemcraft.minigame.MinigameEditorDefinition;
import dev.stemcraft.minigame.MinigameEditorDefinition.Setting;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PlayEditorViewsTest {
    private static final EditorWebContext READ_ONLY = new EditorWebContext("test-only", false);
    private static final EditorWebContext WRITE = new EditorWebContext("test-only", true);

    @Test
    void cropsOpenWithPlantingHarvestAndAdvancedFields() {
        STEMCraftAPI api = mock(STEMCraftAPI.class, RETURNS_DEEP_STUBS);
        when(api.items().customItemDefinitions()).thenReturn(List.of());
        var packs = mock(ContentPackServiceImpl.class);
        when(packs.editorData("farm", "configs/agriculture.yml")).thenReturn(
            new ContentPackServiceImpl.EditorDataSnapshot("farm", "configs/agriculture.yml", Map.of(
                "agriculture", Map.of("crops", Map.of("wild-rice", Map.of("stages", List.of("WHEAT"), "soil", "FARMLAND")))), "r1"));
        var editor = new AgricultureEditorModule(api, packs, () -> {}, ignored -> List.of(), List::of);
        var query = get(Map.of("pack", "farm", "file", "configs/agriculture.yml", "id", "wild-rice"));
        WebView writable = editor.view(WRITE, query);
        assertEquals("Wild Rice", writable.title());
        WebViewForm form = assertInstanceOf(WebViewForm.class, writable.components().get(1));
        assertEquals(List.of("What players plant", "What players harvest"),
            form.components().stream().filter(WebViewPanel.class::isInstance).map(WebViewPanel.class::cast)
                .map(WebViewPanel::title).toList());
        WebViewAdvanced advanced = assertInstanceOf(WebViewAdvanced.class, form.components().getLast());
        var fields = assertInstanceOf(WebViewFields.class, advanced.children().getFirst());
        assertEquals("WHEAT", fields.fields().stream().filter(f -> f.name().equals("stages")).findFirst().orElseThrow().value());
        assertEquals(1, form.actions().size());
        WebViewForm readOnlyForm = assertInstanceOf(WebViewForm.class, editor.view(READ_ONLY, query).components().get(1));
        assertTrue(readOnlyForm.actions().isEmpty());
    }

    @Test
    void minigameDirectoryShowsPurposeAndRulesHideAdvancedControls() {
        STEMCraftAPI api = mock(STEMCraftAPI.class, RETURNS_DEEP_STUBS);
        ConfigFile config = mock(ConfigFile.class);
        when(config.revision()).thenReturn("r1");
        when(api.minigames().get("boatrace")).thenReturn(null);
        var editor = new MinigameSettingsEditor(api);
        editor.register(new MinigameEditorDefinition("boatrace", "Boat Race", config, List.of(),
            List.of(Setting.integer("lives", "Lives", "Basics", 1, 10, 3),
                Setting.toggle("extra", "Extra settings", "Advanced", false))));
        var directory = editor.view(WRITE, get(Map.of()));
        var cards = assertInstanceOf(WebViewCards.class,
            assertInstanceOf(WebViewPanel.class, directory.components().getFirst()).components().getFirst());
        assertEquals("Boat Race", cards.items().getFirst().title());
        assertTrue(cards.items().getFirst().description().contains("boats"));
        WebView details = editor.view(WRITE, get(Map.of("game", "boatrace")));
        assertTrue(form(details).components().stream().anyMatch(WebViewAdvanced.class::isInstance));
        assertTrue(form(editor.view(READ_ONLY, get(Map.of("game", "boatrace")))).actions().isEmpty());
    }

    private static WebViewForm form(WebView view) {
        return view.components().stream().filter(WebViewPanel.class::isInstance).map(WebViewPanel.class::cast)
            .flatMap(panel -> panel.components().stream()).filter(WebViewForm.class::isInstance)
            .map(WebViewForm.class::cast).findFirst().orElseThrow();
    }

    private static WebServiceRequest get(Map<String, String> query) {
        return new WebServiceRequest("GET", "/editor", "/editor", query, Map.of(), new byte[0], "127.0.0.1");
    }
}

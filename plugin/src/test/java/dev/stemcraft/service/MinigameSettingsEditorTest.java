package dev.stemcraft.service;

import dev.stemcraft.minigame.MinigameEditorDefinition;
import dev.stemcraft.minigame.MinigameEditorDefinition.Setting;
import dev.stemcraft.api.config.ConfigFile;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MinigameSettingsEditorTest {
    @Test
    void validatesOnlyRegisteredTypesAndBounds() {
        var fields = List.of(Setting.integer("countdown", "Countdown", "Timing", 1, 60),
            Setting.decimal("ratio", "Density", "Rules", 0.01, 0.9, 0.18),
            Setting.toggle("join", "Join late", "Rules", false),
            Setting.choice("mode", "Mode", "Advanced", "UNION", "UNION", "OVERRIDE"));
        assertEquals(Map.of("countdown", 20, "ratio", 0.2, "join", true, "mode", "UNION"),
            SettingsFields.values(fields, Map.of("countdown", 20.0, "ratio", 0.2, "join", true, "mode", "UNION")));
        assertThrows(IllegalArgumentException.class, () -> SettingsFields.values(fields, Map.of("countdown", 1.5)));
        assertThrows(IllegalArgumentException.class, () -> SettingsFields.values(fields, Map.of("countdown", 61)));
        assertThrows(IllegalArgumentException.class, () -> SettingsFields.values(fields, Map.of("ratio", "0.5")));
        assertThrows(IllegalArgumentException.class, () -> SettingsFields.values(fields, Map.of("join", "true")));
        assertThrows(IllegalArgumentException.class, () -> SettingsFields.values(fields, Map.of("mode", "UNKNOWN")));
        assertThrows(IllegalArgumentException.class, () -> SettingsFields.values(fields, Map.of("web-server.editor.code", 20)));
    }

    @Test
    void ownerCanValidateASettingAgainstAnExistingValue() {
        ConfigFile config = mock(ConfigFile.class);
        when(config.contains("arenas.a.max-players")).thenReturn(true);
        when(config.getDouble("arenas.a.max-players", 1.0)).thenReturn(8.0);
        var definition = new MinigameEditorDefinition("test", "Test", config, List.of());
        assertThrows(IllegalArgumentException.class, () ->
            definition.validate(new MinigameEditorDefinition.Edits(config, "arenas.a", Map.of("min-players", 9))));
        assertDoesNotThrow(() -> definition.validate(new MinigameEditorDefinition.Edits(config, "arenas.a", Map.of("min-players", 8))));
    }
}

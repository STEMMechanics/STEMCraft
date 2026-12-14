package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.service.config.ConfigService;
import dev.stemcraft.api.service.database.DatabaseService;
import dev.stemcraft.api.service.event.EventService;
import dev.stemcraft.api.service.task.TaskService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.*;

class WorldJournalLifecycleTest {
    @Test void enabledJournalNeedsNeitherWorldEditNorFawe() {
        var api=mock(STEMCraftAPI.class);
        var configs=mock(ConfigService.class);
        var config=mock(ConfigFile.class);
        when(api.config()).thenReturn(configs);
        when(configs.load("config.yml")).thenReturn(config);
        when(config.getBoolean("world-journal.enabled",false)).thenReturn(true);
        when(config.getBoolean("world-journal.external-edits",true)).thenReturn(true);
        when(config.get("world-journal.worlds")).thenReturn(List.of("survival"));
        var storage=mock(DatabaseService.class);
        when(api.database()).thenReturn(storage);
        when(storage.transaction(any())).thenReturn(true);
        when(api.events()).thenReturn(mock(EventService.class));
        when(api.tasks()).thenReturn(mock(TaskService.class));
        try (var bukkit=mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(mock(PluginManager.class));
            var journal=new WorldJournal(api);
            assertDoesNotThrow(journal::start);
            assertDoesNotThrow(journal::stop);
        }
    }
}

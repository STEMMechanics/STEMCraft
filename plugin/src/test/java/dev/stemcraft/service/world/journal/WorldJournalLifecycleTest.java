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
import java.sql.DriverManager;
import java.util.UUID;
import java.util.Map;
import dev.stemcraft.api.database.DatabaseTransaction;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorldJournalLifecycleTest {
    @Test void cleanBoundariesAreSingleUseAndCannotClearPendingRecovery() throws Exception {
        try (var db=DriverManager.getConnection("jdbc:sqlite::memory:")) {
            var api=mock(STEMCraftAPI.class);
            var database=mock(DatabaseService.class);
            when(api.database()).thenReturn(database);
            when(database.transaction(any())).thenAnswer(call -> {
                call.<DatabaseTransaction>getArgument(0).execute(db);
                return true;
            });
            var store=new JournalStore(api);
            store.start();
            var world=UUID.randomUUID();
            var intent=UUID.randomUUID();
            try (var q=db.prepareStatement("INSERT INTO world_journal_recovery VALUES(?,?,0)")) {
                q.setString(1,intent.toString());
                q.setString(2,world.toString());
                q.executeUpdate();
            }
            assertTrue(store.beginHistory().isEmpty());
            var boundaries=Map.of(world,new JournalStore.Boundary(2,30),UUID.randomUUID(),new JournalStore.Boundary(8,45));
            store.endHistory(boundaries);
            assertEquals(boundaries,new JournalStore(api).beginHistory());
            // No clean stop between these two starts.
            assertTrue(new JournalStore(api).beginHistory().isEmpty());
            store.endHistory(boundaries);
            store.interruptHistory();
            assertTrue(store.beginHistory().isEmpty());
            assertEquals(intent,store.recovery(world).id());
        }
    }

    @Test void enabledJournalNeedsNeitherWorldEditNorFawe() {
        var api=mock(STEMCraftAPI.class);
        var configs=mock(ConfigService.class);
        var config=mock(ConfigFile.class);
        when(api.config()).thenReturn(configs);
        when(configs.load("config.yml")).thenReturn(config);
        when(config.getBoolean("world-journal.enabled",true)).thenReturn(true);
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

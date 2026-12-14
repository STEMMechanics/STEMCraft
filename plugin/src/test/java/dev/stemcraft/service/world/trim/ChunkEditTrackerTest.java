/*
 * STEMCraft - Minecraft Plugin
 * Copyright (C) 2026 James Collins
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 *
 * @author STEMMechanics
 * @link https://github.com/STEMMechanics/STEMCraft
 */

package dev.stemcraft.service.world.trim;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigSectionView;
import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.service.config.ConfigService;
import dev.stemcraft.api.service.event.EventService;
import dev.stemcraft.api.service.task.TaskService;
import dev.stemcraft.api.database.DatabaseTransaction;
import dev.stemcraft.api.service.database.DatabaseService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ChunkEditTrackerTest {
    private static final String SETTINGS = ChunkEditTracker.CONFIG_PATH + ".";
    private final UUID world = UUID.fromString("9be99b88-b126-4518-8440-a1e110185c1d");
    private final UUID otherWorld = UUID.fromString("1bebadc3-8f29-428e-b9bf-96c9c4bbb3be");
    private Connection connection;
    private STEMCraftAPI api;
    private ChunkEditTracker tracker;
    private boolean storageAvailable;

    @BeforeEach
    void setUp() throws SQLException {
        connection = DriverManager.getConnection("jdbc:sqlite::memory:");
        api = mock(STEMCraftAPI.class);
        var database = mock(DatabaseService.class);
        when(api.database()).thenReturn(database);
        when(database.transaction(any())).thenAnswer(invocation -> {
            if (!storageAvailable) return false;
            connection.setAutoCommit(false);
            try {
                invocation.<DatabaseTransaction>getArgument(0).execute(connection);
                connection.commit();
                return true;
            } catch (SQLException failure) {
                connection.rollback();
                throw failure;
            } finally {
                connection.setAutoCommit(true);
            }
        });
        var configService = mock(ConfigService.class);
        when(api.config()).thenReturn(configService);
        when(configService.load("config.yml")).thenReturn(mock(ConfigFile.class));
        when(api.events()).thenReturn(mock(EventService.class));
        when(api.tasks()).thenReturn(mock(TaskService.class));
        storageAvailable = true;
        startTracker();
    }

    @AfterEach
    void tearDown() throws SQLException {
        connection.close();
    }

    @Test
    void significantEditMarksNegativeCoordinatesButWeakEditOnlyStartsSeenTracking() {
        tracker.note(world, -1, -17, 10, false);
        assertEquals(List.of(new ChunkEditTracker.Entry(-1, -2, 0, 10, false)), tracker.entries(world));

        tracker.note(world, -16, -32, 20, true);
        assertEquals(List.of(new ChunkEditTracker.Entry(-1, -2, 20, false)), tracker.entries(world));

        tracker.note(world, -1, -17, 30, false);
        tracker.note(world, -16, -32, 28, true); // Clock moving backward cannot age a chunk.
        assertEquals(List.of(new ChunkEditTracker.Entry(-1, -2, 30, false)), tracker.entries(world));
        tracker.note(world, -1, -17, 25, false);
        assertEquals(List.of(new ChunkEditTracker.Entry(-1, -2, 30, false)), tracker.entries(world));
    }

    @Test
    void worldUuidIsolatesIdenticalChunkCoordinatesAndPersistsAcrossTrackerInstances() {
        tracker.note(world, 16, 16, 20, true);
        tracker.note(otherWorld, 16, 16, 30, false);
        tracker.flush();
        startTracker();
        assertEquals(List.of(new ChunkEditTracker.Entry(1, 1, 20, false)), tracker.entries(world));
        assertEquals(List.of(new ChunkEditTracker.Entry(1, 1, 0, 30, false)), tracker.entries(otherWorld));

        tracker.note(otherWorld, 16, 16, 40, true);
        assertEquals(List.of(new ChunkEditTracker.Entry(1, 1, 40, false)), tracker.entries(otherWorld));
        assertEquals(List.of(new ChunkEditTracker.Entry(1, 1, 20, false)), tracker.entries(world));
    }

    @Test
    void permanentKeepIsIndependentOfPlayerEdits() {
        tracker.protect(world, -5, 2, true);
        assertEquals(List.of(new ChunkEditTracker.Entry(-5, 2, 0, true)), tracker.entries(world));
        tracker.protect(world, -5, 2, false);
        assertTrue(tracker.entries(world).isEmpty());

        tracker.note(world, -80, 32, 20, true);
        tracker.protect(world, -5, 2, true);
        tracker.note(world, -80, 32, 30, false);
        assertEquals(List.of(new ChunkEditTracker.Entry(-5, 2, 30, true)), tracker.entries(world));
        tracker.protect(world, -5, 2, false);
        assertEquals(List.of(new ChunkEditTracker.Entry(-5, 2, 30, false)), tracker.entries(world));
    }

    @Test
    void deletionForgetsOnlyTheSelectedWorldAndNeverRemovesManualKeep() {
        tracker.note(world, 16, 16, 20, true);
        tracker.note(otherWorld, 16, 16, 30, true);
        tracker.protect(world, 2, 2, true);
        tracker.forgetTrimmed(world, List.of(new ChunkEditTracker.Chunk(1, 1), new ChunkEditTracker.Chunk(2, 2)));
        assertEquals(List.of(new ChunkEditTracker.Entry(2, 2, 0, true)), tracker.entries(world));
        assertEquals(List.of(new ChunkEditTracker.Entry(1, 1, 30, false)), tracker.entries(otherWorld));
    }

    @Test
    void persistenceFailureNeverLooksLikeAnEmptyPlanAndPendingEditsCanRetry() {
        tracker.protect(world, 4, 4, true);
        tracker.note(world, 16, 16, 30, true);
        storageAvailable = false;
        assertThrows(IllegalStateException.class, () -> tracker.entries(world));
        assertThrows(IllegalStateException.class, () -> tracker.protect(world, 4, 4, false));
        storageAvailable = true;
        assertEquals(2, tracker.entries(world).size());
        storageAvailable = false;
        assertThrows(IllegalStateException.class, () -> tracker.entries(otherWorld));
    }

    @Test
    void configCanClassifyEditsAndLimitTrackingToNamedWorlds() {
        var defaults = ChunkEditTracker.Settings.read(config(Map.of()));
        assertTrue(defaults.tracks("survival"));
        assertTrue(defaults.tracks("survival_the_end"));
        assertFalse(defaults.tracks("hub"));

        var custom = ChunkEditTracker.Settings.read(config(Map.of(
            SETTINGS + "strong-edits", List.of("place"),
            SETTINGS + "weak-edits", List.of("break", "bucket"),
            SETTINGS + "worlds", List.of("land.*"))));
        assertTrue(custom.strong().contains(ChunkEditTracker.Edit.PLACE));
        assertTrue(custom.weak().contains(ChunkEditTracker.Edit.BREAK));
        assertTrue(custom.tracks("land.01"));
        assertFalse(custom.tracks("land_01"));

        assertThrows(IllegalArgumentException.class, () -> ChunkEditTracker.Settings.read(config(Map.of(
            SETTINGS + "strong-edits", List.of("place"), SETTINGS + "weak-edits", List.of("place")))));
        assertFalse(ChunkEditTracker.Settings.read(config(Map.of(SETTINGS + "enabled", false))).tracks("survival"));
    }

    @Test
    void perWorldSwitchesPersistAndDoNotEraseExistingRecords() {
        tracker.note(world, 16, 16, 20, true);
        tracker.setWorldOverride("survival", false);
        tracker.setWorldOverride("hub", true);
        assertFalse(tracker.tracks("survival"));
        assertTrue(tracker.tracks("survival_the_end"));
        assertTrue(tracker.tracks("hub"));
        assertEquals("off (override)", tracker.status("survival"));
        assertEquals(1, tracker.entries(world).size());
        startTracker();
        assertFalse(tracker.tracks("survival"));
        assertTrue(tracker.tracks("hub"));

        tracker.setWorldOverride("survival", null);
        assertEquals("on (default)", tracker.status("survival"));
        storageAvailable = false;
        assertThrows(IllegalStateException.class, () -> tracker.setWorldOverride("survival", false));
        assertTrue(tracker.tracks("survival"));

        storageAvailable = true;
        var config = api.config().load("config.yml");
        when(config.get(SETTINGS + "enabled")).thenReturn(false);
        startTracker();
        assertFalse(tracker.tracks("hub"));
        assertEquals("off (globally disabled)", tracker.status("hub"));
    }

    @Test
    void walksOnlyRefreshSeenAndUnkeepDoesNotDeleteVisits() {
        tracker.noteVisit(world, -1, -1, 100);
        tracker.note(world, -1, -1, 50, true);
        tracker.protect(world, -1, -1, true);
        tracker.protect(world, -1, -1, false);
        assertEquals(List.of(new ChunkEditTracker.Entry(-1, -1, 50, 100, false)), tracker.entries(world));
        tracker.noteVisit(world, -1, -1, 200);
        assertEquals(List.of(new ChunkEditTracker.Entry(-1, -1, 50, 200, false)), tracker.entries(world));
    }

    @Test
    void oldModifiedTimestampsBecomeSeenAndManualOnlyRowsDoNot() throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE world_chunk_edits (world_uuid TEXT, chunk_x INTEGER, chunk_z INTEGER, "
                + "last_edit_millis INTEGER, keep INTEGER, PRIMARY KEY(world_uuid,chunk_x,chunk_z))");
            statement.execute("INSERT INTO world_chunk_edits VALUES ('" + world + "', 0, 0, 200, 0), ('"
                + world + "', 0, 1, 0, 1)");
        }
        assertEquals(List.of(new ChunkEditTracker.Entry(0, 0, 200, 200, false),
            new ChunkEditTracker.Entry(0, 1, 0, 0, true)), tracker.entries(world).stream()
                .sorted(java.util.Comparator.comparingInt(ChunkEditTracker.Entry::chunkZ)).toList());
    }

    @Test
    void aTrackerThatDidNotStartCannotApproveTrim() {
        assertTrue(tracker.tracks("survival"));
        var stopped = new ChunkEditTracker(api);
        assertFalse(stopped.tracks("survival"));
        assertThrows(IllegalStateException.class, () -> stopped.entries(world));
    }

    private void startTracker() {
        tracker = new ChunkEditTracker(api);
        tracker.start();
    }

    private static ConfigSectionView config(Map<String, Object> values) {
        var config = mock(ConfigSectionView.class);
        when(config.get(anyString())).thenAnswer(call -> values.get(call.<String>getArgument(0)));
        return config;
    }
}

package dev.stemcraft.service;

import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.config.ConfigChangeOrigin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ConfigServiceImplTest {
    @TempDir
    Path tempDir;

    @Test
    void directorySnapshotFindsAddedModifiedAndRemovedYaml() throws Exception {
        STEMCraftAPI api = mock(STEMCraftAPI.class);
        when(api.getDataFolder()).thenReturn(tempDir.toFile());
        ConfigServiceImpl service = new ConfigServiceImpl(mock(STEMCraft.class), api);
        Path folder = Files.createDirectory(tempDir.resolve("feature-config"));
        Path existing = Files.writeString(folder.resolve("rules.yml"), "before: true");
        Path removed = Files.writeString(folder.resolve("legacy.yml"), "before: true");
        var changes = new java.util.ArrayList<dev.stemcraft.api.service.config.ConfigDirectoryChange>();
        service.onEnable();
        try {
            Path added;
            try (var subscription = service.watchDirectory(folder.toFile(), changes::add)) {
                service.reconcileWatchedFiles();
                assertTrue(changes.isEmpty());
                Files.writeString(existing, "after: false\nadded: true");
                Files.delete(removed);
                added = Files.writeString(folder.resolve("new.yaml"), "enabled: false");
                Files.writeString(folder.resolve("runtime.db"), "ignored");
                service.reconcileWatchedFiles();
                assertEquals(1, changes.size());
                assertEquals(java.util.Set.of(added), changes.getFirst().added());
                assertEquals(java.util.Set.of(existing), changes.getFirst().modified());
                assertEquals(java.util.Set.of(removed), changes.getFirst().removed());
                assertFalse(subscription.isClosed());
            }
            Files.delete(added);
            service.reconcileWatchedFiles();
            assertEquals(1, changes.size());
        } finally {
            service.onDisable();
        }
    }

    @Test
    void editorPatchKeepsUnrelatedSettingsAndEmitsCommittedEvent() throws Exception {
        STEMCraftAPI api = mock(STEMCraftAPI.class);
        when(api.getDataFolder()).thenReturn(tempDir.toFile());
        ConfigServiceImpl service = new ConfigServiceImpl(mock(STEMCraft.class), api);
        Path file = Files.writeString(tempDir.resolve("arena.yml"), "timing: 30\nrewards: unchanged\n");
        var config = service.load(file.toFile(), false);
        var events = new java.util.ArrayList<ConfigChangeOrigin>();
        config.onChange(event -> events.add(event.origin()));
        String before = config.revision();
        Files.writeString(file, "timing: 30\nrewards: changed\n");
        assertTrue(config.saveValues(java.util.Map.of("timing", 18), before).success());
        assertEquals(18, config.getInt("timing"));
        assertEquals("changed", config.getString("rewards"));
        assertTrue(events.contains(ConfigChangeOrigin.EDITOR));
        assertTrue(config.saveValues(java.util.Map.of("timing", 21), before).hasConflicts());
        config.set("rewards", "dirty");
        assertTrue(config.saveValues(java.util.Map.of("timing", 18), config.revision()).hasConflicts());
    }

    @Test
    void strictSettingsRejectEvenDisjointEditsNotSeenByWatcher() throws Exception {
        STEMCraftAPI api = mock(STEMCraftAPI.class);
        when(api.getDataFolder()).thenReturn(tempDir.toFile());
        var service = new ConfigServiceImpl(mock(STEMCraft.class), api);
        Path file = Files.writeString(tempDir.resolve("coupled.yml"), "minimum: 1\nmaximum: 8\n");
        var config = service.load(file.toFile(), false);
        String original = config.revision();
        Files.writeString(file, "minimum: 1\nmaximum: 4\n");
        assertTrue(config.saveValuesStrict(java.util.Map.of("minimum", 7), original).hasConflicts());
        assertEquals("minimum: 1\nmaximum: 4\n", Files.readString(file));
    }

    @Test
    void strictSettingsKeepUnrelatedUnsavedRuntimeValues() throws Exception {
        STEMCraftAPI api = mock(STEMCraftAPI.class);
        when(api.getDataFolder()).thenReturn(tempDir.toFile());
        var service = new ConfigServiceImpl(mock(STEMCraft.class), api);
        Path file = Files.writeString(tempDir.resolve("dirty.yml"), "setting: 5\nruntime: saved\n");
        var config = service.load(file.toFile(), false);
        config.set("runtime", "pending");
        assertTrue(config.saveValuesStrict(java.util.Map.of("setting", 9), config.revision()).success());
        assertEquals("pending", config.getString("runtime"));
        assertEquals(9, config.getInt("setting"));
        assertTrue(config.isDirty());
        assertTrue(Files.readString(file).contains("runtime: saved"));
        assertTrue(config.saveValuesStrict(java.util.Map.of("runtime", "overwritten"), config.revision()).hasConflicts());
        assertEquals("pending", config.getString("runtime"));
        assertTrue(config.saveChecked().success());
        assertTrue(Files.readString(file).contains("runtime: pending"));
    }

    @Test
    void sharedWatcherDetectsExternalEditsAndCleansUp() throws Exception {
        STEMCraft plugin = mock(STEMCraft.class);
        STEMCraftAPI api = mock(STEMCraftAPI.class);
        when(api.getDataFolder()).thenReturn(tempDir.toFile());
        ConfigServiceImpl service = new ConfigServiceImpl(plugin, api);

        Path file = tempDir.resolve("watched.yml");
        Files.writeString(file, "value: before\n");
        service.onEnable();
        try {
            var config = service.load(file.toFile(), false);
            assertTrue(config != null);

            CountDownLatch changed = new CountDownLatch(1);
            try (var subscription = service.onChange(file.toFile(), event -> {
                if (event.origin() == ConfigChangeOrigin.EXTERNAL) changed.countDown();
            })) {
                assertFalse(subscription.isClosed());
                // Publish the complete edit in one step. A truncate-and-write can
                // notify the watcher while the YAML file is still empty.
                Path replacement = Files.writeString(tempDir.resolve("watched.tmp"), "value: after\n");
                Files.move(replacement, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);

                assertTrue(changed.await(3, TimeUnit.SECONDS), "Expected external config change notification");
                assertEquals("after", config.getString("value", ""));
            }
        } finally {
            service.onDisable();
        }
    }

    @Test
    void savesMadeThroughConfigServiceDoNotEchoAsExternalChanges() throws IOException, InterruptedException {
        STEMCraft plugin = mock(STEMCraft.class);
        STEMCraftAPI api = mock(STEMCraftAPI.class);
        when(api.getDataFolder()).thenReturn(tempDir.toFile());
        ConfigServiceImpl service = new ConfigServiceImpl(plugin, api);
        Path file = tempDir.resolve("internal.yml");
        Files.writeString(file, "value: before\n");

        service.onEnable();
        var config = service.load(file.toFile(), false);
        AtomicInteger internal = new AtomicInteger();
        AtomicInteger external = new AtomicInteger();
        var subscription = service.onChange(file.toFile(), event -> {
            if (event.origin() == ConfigChangeOrigin.INTERNAL) internal.incrementAndGet();
            if (event.origin() == ConfigChangeOrigin.EXTERNAL) external.incrementAndGet();
        });

        config.set("value", "after");
        assertTrue(config.saveChecked().success());
        Thread.sleep(300L);

        assertEquals(1, internal.get());
        assertEquals(0, external.get());
        subscription.close();
        service.onDisable();
    }
}

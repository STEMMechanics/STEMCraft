package dev.stemcraft.minigame;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.minigame.MiniGame;
import dev.stemcraft.api.minigame.MiniGameArena;
import dev.stemcraft.api.service.config.*;
import dev.stemcraft.api.service.task.TaskService;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LiveMinigameConfigTest {
    @Test
    void checkedSaveWaitsForActiveRoundCleanupAndSpectators() {
        STEMCraftAPI api = mock(STEMCraftAPI.class);
        ConfigService service = mock(ConfigService.class);
        ConfigFile file = mock(ConfigFile.class);
        MiniGame game = mock(MiniGame.class);
        MiniGameArena arena = mock(MiniGameArena.class);
        TaskService tasks = mock(TaskService.class);
        when(api.config()).thenReturn(service);
        when(api.tasks()).thenReturn(tasks);
        when(game.arenas()).thenReturn(List.of(arena));
        when(arena.getStatus()).thenReturn(MiniGameArena.ArenaStatus.RUNNING);
        when(arena.getOccupants()).thenReturn(List.of());
        var queue = new ArrayDeque<Runnable>();
        doAnswer(inv -> { queue.add(inv.getArgument(0)); return null; }).when(tasks).nextTick(any());
        doAnswer(inv -> { queue.add(inv.getArgument(1)); return null; }).when(tasks).runLater(eq(20L), any());
        var listener = new java.util.concurrent.atomic.AtomicReference<Consumer<ConfigChangeEvent>>();
        when(service.onChange(same(file), any())).thenAnswer(inv -> {
            listener.set(inv.getArgument(1));
            return ConfigSubscription.noop();
        });
        var applied = new AtomicInteger();
        new BaseMiniGame(api).watchConfigWhenSafe(file, game, () -> { applied.incrementAndGet(); return true; });
        listener.get().accept(change(ConfigChangeOrigin.INTERNAL));
        assertTrue(queue.isEmpty());
        listener.get().accept(change(ConfigChangeOrigin.EDITOR));
        listener.get().accept(change(ConfigChangeOrigin.EXTERNAL));
        assertEquals(1, queue.size());
        queue.remove().run();
        assertEquals(0, applied.get());
        when(arena.getStatus()).thenReturn(MiniGameArena.ArenaStatus.RESETTING);
        queue.remove().run();
        assertEquals(0, applied.get());
        when(arena.getStatus()).thenReturn(MiniGameArena.ArenaStatus.WAITING);
        when(arena.getOccupants()).thenReturn(List.of(mock(Player.class)));
        queue.remove().run();
        assertEquals(0, applied.get());
        when(arena.getOccupants()).thenReturn(List.of());
        queue.remove().run();
        assertEquals(1, applied.get());
        assertTrue(queue.isEmpty());
    }

    private static ConfigChangeEvent change(ConfigChangeOrigin origin) {
        return new ConfigChangeEvent("test.yml", origin, Set.of("timing"), Map.of(), Map.of(), "v1");
    }
}

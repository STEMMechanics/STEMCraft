package dev.stemcraft.service;

import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.config.ConfigService;
import dev.stemcraft.api.service.editor.EditorWebService;
import dev.stemcraft.api.service.event.EventHandler;
import dev.stemcraft.api.service.event.EventService;
import dev.stemcraft.api.service.task.TaskService;
import dev.stemcraft.config.ConfigFileImpl;
import dev.stemcraft.service.rules.RulesServiceImpl;
import org.bukkit.GameMode;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SharedPlayerScriptTest {
    private static final String JOIN = "player-joined-server";
    private static final String ENTER = "player-entered-world";
    private static final List<?> JOIN_BODY = List.of(Map.of("type","set-variable","variable-name","visitor",
        "variable-value",Map.of("kind","object","value",Map.of("kind","owner"))));
    private static final List<?> ENTER_BODY = List.of(Map.of("type","say","message",
        Map.of("kind","variable-type","name","visitor")));
    private static final List<?> WORKSPACE = List.of(Map.of("type","scope-events","children",List.of(
        Map.of("type",JOIN,"children",JOIN_BODY),Map.of("type",ENTER,"children",ENTER_BODY))));

    @TempDir Path temporary;
    private ServerMock bukkit;
    private ConfigFileImpl config;
    private STEMCraft plugin;
    private STEMCraftAPI api;
    private SharedPlayerScript script;

    @BeforeEach
    void setUp() {
        bukkit = MockBukkit.mock();
        bukkit.addSimpleWorld("world");
        plugin = mock(STEMCraft.class);
        api = mock(STEMCraftAPI.class);
        var configurations = mock(ConfigService.class);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("shared-player-script-test"));
        config = new ConfigFileImpl();
        assertTrue(config.load(temporary.toFile(),"player-scripts.yml",true));
        when(api.config()).thenReturn(configurations);
        when(configurations.load("player-scripts.yml")).thenReturn(config);
        when(api.rules()).thenReturn(new RulesServiceImpl(plugin,api));
        script = new SharedPlayerScript(plugin,api);
    }

    @AfterEach
    void tearDown() {
        if (script != null) script.close();
        MockBukkit.unmock();
    }

    @Test
    void sharedWorkspaceUsesOneStateForEachOnlinePlayerAndClearsItOnQuit() {
        var first = bukkit.addPlayer("First");
        var second = bukkit.addPlayer("Second");
        second.setGameMode(GameMode.SPECTATOR);
        while (first.nextMessage() != null) { }
        while (second.nextMessage() != null) { }
        script.save(WORKSPACE,script.revision());
        assertNull(first.nextMessage(),"Saving must not dispatch any hat");
        assertNull(second.nextMessage());

        script.dispatch(JOIN,first,Map.of("location",first.getLocation()));
        script.dispatch(ENTER,first,Map.of("location",first.getLocation()));
        assertEquals("player",first.nextMessage(),"World-enter sees its own player's join variable");
        script.dispatch(ENTER,second,Map.of("location",second.getLocation()));
        assertEquals("unset",second.nextMessage(),"Even an online spectator runs with independent variables");
        script.dispatch(JOIN,second,Map.of("location",second.getLocation()));
        script.dispatch(ENTER,second,Map.of("location",second.getLocation()));
        assertEquals("player",second.nextMessage());

        script.reset(first.getUniqueId());
        script.dispatch(ENTER,first,Map.of("location",first.getLocation()));
        assertEquals("unset",first.nextMessage(),"Rejoining cannot inherit the previous session's variables");
        script.dispatch(ENTER,second,Map.of("location",second.getLocation()));
        assertEquals("player",second.nextMessage(),"Ending one session must not change another");
    }

    @Test
    void realScopeJoinFiresTheSharedHatsAfterThePlayerIsOnline() {
        script.save(WORKSPACE,script.revision());
        var eventOwner = MockBukkit.createMockPlugin();
        var events = mock(EventService.class);
        when(plugin.contentPacks()).thenReturn(mock(ContentPackServiceImpl.class));
        when(api.editorWeb()).thenReturn(mock(EditorWebService.class));
        when(api.events()).thenReturn(events);
        when(api.tasks()).thenReturn(mock(TaskService.class));
        doAnswer(call -> {
            Class<? extends Event> type = call.getArgument(0);
            EventHandler<Event> callback = call.getArgument(1);
            EventPriority priority = call.getArgument(2);
            var listener = new Listener() {};
            bukkit.getPluginManager().registerEvent(type,listener,priority,
                (ignored,event) -> callback.handle(event),eventOwner,call.getArgument(3));
            return listener;
        }).when(events).register(any(),any(),any(),anyBoolean());
        var scope = new ScopeScriptBlocks(plugin,api);
        scope.enable();
        try {
            var player = bukkit.addPlayer("Visitor");
            var messages = new ArrayList<String>();
            for (String message; (message = player.nextMessage()) != null;) messages.add(message);
            assertTrue(messages.contains("player"),"Join sets a variable and the initial world-entry hat sees it: " + messages);
        } finally {
            scope.disable();
        }
    }

    @Test
    void strictSharedSaveAndDeleteKeepLegacyPersonalScriptsIntact() {
        var player = bukkit.addPlayer("Visitor");
        while (player.nextMessage() != null) { }
        var legacyPath = "players." + player.getUniqueId() + ".blocks";
        assertTrue(config.saveValuesStrict(Map.of(legacyPath,WORKSPACE),script.revision()).success());
        assertTrue(script.blocks().isEmpty(),"Legacy per-player data is never loaded as shared");
        script.dispatch(ENTER,player,Map.of());
        assertNull(player.nextMessage());

        var revision = script.revision();
        script.save(WORKSPACE,revision);
        assertEquals(WORKSPACE,script.blocks());
        assertThrows(SharedPlayerScript.RevisionConflict.class,() -> script.delete(revision));
        assertEquals(WORKSPACE,config.getList(legacyPath));
        script.delete(script.revision());
        assertTrue(script.blocks().isEmpty());
        assertFalse(config.contains("shared.blocks"));
        assertEquals(WORKSPACE,config.getList(legacyPath));
    }
}

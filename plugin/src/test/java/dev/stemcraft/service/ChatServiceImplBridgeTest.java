package dev.stemcraft.service;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.minigame.MiniGame;
import dev.stemcraft.api.minigame.MiniGameArena;
import dev.stemcraft.api.model.SCRegion;
import dev.stemcraft.api.service.event.EventHandler;
import dev.stemcraft.api.service.event.EventService;
import dev.stemcraft.api.service.minigame.MiniGameService;
import dev.stemcraft.api.service.web.WebService;
import dev.stemcraft.api.service.web.WebServiceEvent;
import dev.stemcraft.config.ConfigFileImpl;
import dev.stemcraft.feature.hub.HubFeature;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class ChatServiceImplBridgeTest {
    private static final WebServiceImpl.EventSubscriptionSettings SETTINGS = new WebServiceImpl.EventSubscriptionSettings(
        true,
        URI.create("https://bot.example.test/minecraft/event"),
        "token",
        "survival",
        "global",
        Duration.ofSeconds(3),
        0,
        Map.of(),
        List.of("login", "register")
    );

    @Test
    void lifecyclePayloadUsesEventNameAndStructuredData() {
        String payload = WebServiceImpl.eventPayload(new WebServiceEvent(
            UUID.fromString("7b5e1d0e-8d86-4a93-9ea2-92a57fb1b40e"),
            Instant.parse("2026-10-24T01:02:03Z"),
            "minecraft.minigame_end",
            null,
            null,
            Map.of("minigame", "bedwars", "winner_team", "red")
        ), SETTINGS);

        JsonObject json = JsonParser.parseString(payload).getAsJsonObject();
        assertEquals("minecraft.minigame_end", json.get("event").getAsString());
        assertFalse(json.has("player"));
        assertEquals("bedwars", json.getAsJsonObject("data").get("minigame").getAsString());
        assertEquals("red", json.getAsJsonObject("data").get("winner_team").getAsString());
    }

    @Test
    void actualWorldChangesPublishNamesButHubLoginAndMinigamesAreExcluded() {
        var plugin = mock(STEMCraft.class);
        var api = mock(STEMCraftAPI.class);
        var events = mock(EventService.class);
        var web = mock(WebService.class);
        var minigames = mock(MiniGameService.class);
        var hub = mock(HubFeature.class);
        when(api.events()).thenReturn(events);
        when(api.web()).thenReturn(web);
        when(api.minigames()).thenReturn(minigames);
        when(plugin.feature(HubFeature.class)).thenReturn(hub);

        var service = new ChatServiceImpl(plugin, api);
        service.registerWorldChangeBridge();
        ArgumentCaptor<EventHandler<PlayerChangedWorldEvent>> listener = ArgumentCaptor.captor();
        verify(events).register(eq(PlayerChangedWorldEvent.class), listener.capture(), eq(EventPriority.MONITOR), eq(true));
        var player = mock(Player.class);
        UUID id = UUID.randomUUID();
        var lobby = world("world");
        var survival = world("survival");
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn("Alex");
        when(player.isOnline()).thenReturn(true);
        when(player.getWorld()).thenReturn(survival);

        listener.getValue().handle(new PlayerChangedWorldEvent(player, survival));
        verifyNoInteractions(web);
        listener.getValue().handle(new PlayerChangedWorldEvent(player, lobby));
        verify(web).publishEvent("minecraft.player_world_change", id, "Alex",
            Map.of("from_world", "world", "to_world", "survival"));

        clearInvocations(web);
        when(player.getWorld()).thenReturn(lobby);
        when(hub.isLoginPlacement(id, lobby)).thenReturn(true);
        listener.getValue().handle(new PlayerChangedWorldEvent(player, survival));
        verifyNoInteractions(web);
        when(hub.isLoginPlacement(id, lobby)).thenReturn(false);

        var game = mock(MiniGame.class);
        var arena = mock(MiniGameArena.class);
        when(minigames.list()).thenReturn(List.of(game));
        when(game.arenas()).thenReturn(List.of(arena));
        var ordinarySurvival = new Location(survival, 1, 70, 1);
        var arenaLanding = new Location(survival, 120, 70, 120);
        var arenaLobby = new Location(survival, 90, 70, 120);
        var region = mock(SCRegion.class);
        var lobbyRegion = mock(SCRegion.class);
        when(arena.world()).thenReturn(survival);
        when(arena.getRegion()).thenReturn(region);
        when(arena.getLobbyRegion()).thenReturn(lobbyRegion);
        when(region.contains(arenaLanding)).thenReturn(true);
        when(lobbyRegion.contains(arenaLobby)).thenReturn(true);
        when(player.getWorld()).thenReturn(survival);

        when(player.getLocation()).thenReturn(arenaLanding);
        listener.getValue().handle(new PlayerChangedWorldEvent(player, lobby));
        when(player.getLocation()).thenReturn(arenaLobby);
        listener.getValue().handle(new PlayerChangedWorldEvent(player, lobby));
        when(player.getLocation()).thenReturn(ordinarySurvival);
        when(game.findPlayer(player)).thenReturn(arena);
        listener.getValue().handle(new PlayerChangedWorldEvent(player, lobby));
        verifyNoInteractions(web);

        when(game.findPlayer(player)).thenReturn(null);
        listener.getValue().handle(new PlayerChangedWorldEvent(player, lobby));
        verify(web).publishEvent("minecraft.player_world_change", id, "Alex",
            Map.of("from_world", "world", "to_world", "survival"));
    }

    private static World world(String name) {
        var world = mock(World.class);
        when(world.getName()).thenReturn(name);
        return world;
    }

    @Test
    void worldChangeSubscriptionIsOptInWithCanonicalAndLegacyKeys(@TempDir Path temp) throws Exception {
        var file = temp.resolve("bridge.yml");
        assertEquals(Boolean.FALSE, WebServiceImpl.configuredEventTypes(null).get("minecraft.player_world_change"));
        for (String key : List.of("chat", "minecraft.player_world_change", "player-world-change")) {
            Files.writeString(file, "events:\n  " + key + ": true\n  minecraft.player_quit: false\n");
            var config = new ConfigFileImpl();
            assertTrue(config.load(file.toFile(), false));
            var eventTypes = WebServiceImpl.configuredEventTypes(config);
            assertEquals(Boolean.TRUE, eventTypes.get("minecraft.chat"));
            assertEquals(!key.equals("chat"), eventTypes.get("minecraft.player_world_change"), key);
            assertEquals(Boolean.FALSE, eventTypes.get("minecraft.player_quit"));
        }
    }

    @Test
    void endpointNormalisationRemovesTrailingSlashes() {
        assertEquals(
            "https://bot.example.test/minecraft/event",
            WebServiceImpl.normalizeEventEndpoint("https://bot.example.test/minecraft/event///")
        );
    }

    @Test
    void chatPayloadKeepsTheExistingTopLevelMessageShape() {
        UUID playerId = UUID.randomUUID();
        String payload = WebServiceImpl.eventPayload(new WebServiceEvent(
            UUID.randomUUID(),
            Instant.parse("2026-10-24T01:02:03Z"),
            "minecraft.chat",
            playerId,
            "Alex",
            Map.of("message", "Hello from Minecraft")
        ), SETTINGS);

        JsonObject json = JsonParser.parseString(payload).getAsJsonObject();
        assertEquals("Hello from Minecraft", json.get("message").getAsString());
        assertEquals("Alex", json.getAsJsonObject("player").get("name").getAsString());
        assertEquals(playerId.toString(), json.getAsJsonObject("player").get("uuid").getAsString());
        assertFalse(json.has("data"));
    }

    @Test
    void serverSayCommandsBecomePlainServerMessages() {
        assertEquals("Server restarting to apply updates", ChatServiceImpl.serverMessageFromCommand(
            "say Server restarting to apply updates"));
        assertEquals("Maintenance complete", ChatServiceImpl.serverMessageFromCommand(
            "/minecraft:say Maintenance complete"));
        assertEquals("", ChatServiceImpl.serverMessageFromCommand("tellraw @a {}"));
        assertEquals("", ChatServiceImpl.serverMessageFromCommand("say"));
    }

    @Test
    void commandsWithSensitiveArgumentsAreRedactedBeforeForwarding() {
        assertEquals("/login <redacted>", WebServiceImpl.redactCommand(
            "/login secret-value", List.of("login")));
        assertEquals("/spawn home", WebServiceImpl.redactCommand(
            "/spawn home", List.of("login")));
        assertEquals("/minecraft:login <redacted>", WebServiceImpl.redactCommand(
            "/minecraft:login secret-value", List.of("login")));
    }
}

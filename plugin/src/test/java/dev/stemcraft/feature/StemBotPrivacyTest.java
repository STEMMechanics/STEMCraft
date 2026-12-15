package dev.stemcraft.feature;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.task.TaskService;
import dev.stemcraft.feature.stembot.BotSession;
import dev.stemcraft.feature.stembot.BotActor;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.MockBukkit;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StemBotPrivacyTest {
    StemBotFeature feature;
    STEMCraftAPI api;
    TaskService tasks;
    org.mockbukkit.mockbukkit.entity.PlayerMock owner,other;
    Map<UUID,BotSession> sessions;
    @SuppressWarnings("unchecked")
    @BeforeEach void setup() throws Exception {
        var server=MockBukkit.mock();owner=server.addPlayer();other=server.addPlayer();
        api=mock(STEMCraftAPI.class);tasks=mock(TaskService.class);when(api.tasks()).thenReturn(tasks);
        feature=new StemBotFeature(api);
        var field=StemBotFeature.class.getDeclaredField("sessions");field.setAccessible(true);
        sessions=(Map<UUID,BotSession>)field.get(feature);
    }
    @AfterEach void cleanup() { MockBukkit.unmock(); }
    @Test void alwaysActionRunsOnEachQueuedArrivalAndUsesOnlyItsFixedSpawn() throws Exception {
        feature=spy(feature);
        doReturn(true).when(feature).available();
        doReturn(true,false,false).when(feature).verificationActive(owner);
        var yaml=new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("actions.greeting",List.of("say:Hello"));
        String world=owner.getWorld().getName();
        yaml.set("worlds."+world+".always-action","greeting");
        yaml.set("worlds."+world+".always-action-spawn",List.of(4.5,65,8.5,90,0));
        var script=dev.stemcraft.feature.stembot.BotScript.read(new dev.stemcraft.config.ConfigSectionImpl(null,yaml));
        var field=StemBotFeature.class.getDeclaredField("script");
        field.setAccessible(true);
        field.set(feature,script);
        doNothing().when(feature).start(eq(owner),eq("greeting"),eq(false),any(),anyBoolean());
        var queue=StemBotFeature.class.getDeclaredMethod("queueArrival",org.bukkit.entity.Player.class,int.class);
        queue.setAccessible(true);
        var tick=StemBotFeature.class.getDeclaredMethod("tick");
        tick.setAccessible(true);
        queue.invoke(feature,owner,5);
        tick.invoke(feature);
        verify(feature,never()).start(eq(owner),eq("greeting"),eq(false),any(),anyBoolean());
        for(int visit=0;visit<2;visit++) {
            queue.invoke(feature,owner,5);
            tick.invoke(feature);
        }
        var fixed=new org.bukkit.Location(owner.getWorld(),4.5,65,8.5,90,0);
        verify(feature,times(2)).start(owner,"greeting",false,fixed,false);
        tick.invoke(feature);
        verify(feature,times(2)).start(owner,"greeting",false,fixed,false);
        // Explicit action starts, including commands, never inherit the automatic spawn.
        feature.start(owner,"greeting",false);
        verify(feature).start(owner,"greeting",false,null);
    }

    @Test void disengagedSessionsLeavePublicChatUntouchedAndReengagedSessionsCaptureIt() {
        feature=spy(feature);
        doReturn(false).when(feature).verificationActive(owner);
        BotSession session=mock(BotSession.class);
        sessions.put(owner.getUniqueId(),session);
        AsyncChatEvent event=mock(AsyncChatEvent.class);
        when(event.getPlayer()).thenReturn(owner);
        feature.chat(event);
        verify(event,never()).setCancelled(anyBoolean());
        assertFalse(feature.isPrivateChat(event));

        when(session.chatEngaged()).thenReturn(true);
        when(event.message()).thenReturn(Component.text("tour"));
        Set<Audience> viewers=new HashSet<>(List.of(owner,other));
        when(event.viewers()).thenReturn(viewers);
        feature.chat(event);
        verify(event).setCancelled(true);
        assertTrue(viewers.isEmpty());
        when(session.chatEngaged()).thenReturn(false);
        assertTrue(feature.isPrivateChat(event),"An already-captured reply must remain private after walking away");
    }

    @Test void ordinaryBotDoesNotConsumeChatWhileTheQuizOwnsIt() {
        feature=spy(feature);
        doReturn(true).when(feature).verificationActive(owner);
        BotSession session=mock(BotSession.class);
        when(session.chatEngaged()).thenReturn(true);
        sessions.put(owner.getUniqueId(),session);
        AsyncChatEvent event=mock(AsyncChatEvent.class);
        when(event.getPlayer()).thenReturn(owner);

        feature.chat(event);

        verify(tasks,never()).nextTick(any());
        verify(session,never()).input(anyString());
    }

    @Test void controlledChatRequiresListenerAndDiscardsQueuedRepliesAfterStop() {
        feature=spy(feature);
        doReturn(true).when(feature).available();
        BotSession session=mock(BotSession.class);
        when(session.controlled()).thenReturn(true);
        doAnswer(call->{sessions.put(owner.getUniqueId(),session);return null;})
            .when(feature).start(owner,null,false,null,false);
        try(var handle=feature.open(owner).orElseThrow()) {
        AsyncChatEvent event=mock(AsyncChatEvent.class);
        when(event.getPlayer()).thenReturn(owner);
        when(event.message()).thenReturn(Component.text("hello"));
        Set<Audience> viewers=new HashSet<>(List.of(owner,other));
        when(event.viewers()).thenReturn(viewers);
        feature.chat(event);
        verify(event,never()).setCancelled(anyBoolean());
        assertFalse(feature.isPrivateChat(event));
        List<String> replies=new ArrayList<>();
        List<Runnable> queued=new ArrayList<>();
        doAnswer(call->{queued.add(call.getArgument(0));return null;}).when(tasks).nextTick(any());
        java.util.function.Consumer<String> listener=replies::add;
        handle.listen(listener);
        feature.chat(event);
        assertTrue(viewers.isEmpty());
        assertTrue(replies.isEmpty());
        queued.removeFirst().run();
        assertEquals(List.of("hello"),replies);
        feature.chat(event);
        handle.stopListening();
        handle.listen(listener); // Even the same callback begins a new listening period.
        queued.removeFirst().run();
        assertEquals(1,replies.size());
        assertTrue(feature.isPrivateChat(event),"Captured events stay private after listening stops");
        verify(session,never()).input(anyString());
        }
    }

    @Test void apiControlIsExclusiveAndStaleHandlesCannotAffectReplacement() {
        feature=spy(feature);
        doReturn(true).when(feature).available();
        BotSession first=mock(BotSession.class);
        when(first.controlled()).thenReturn(true);
        doAnswer(call->{sessions.put(owner.getUniqueId(),first);return null;})
            .when(feature).start(owner,null,false,null,false);
        var handle=feature.open(owner).orElseThrow();
        assertTrue(handle.active());
        assertTrue(feature.open(owner).isEmpty(),"A second caller cannot steal control");
        handle.follow(true);
        verify(first).follow(true);
        BotActor actor=mock(BotActor.class);
        var position=owner.getLocation();
        when(first.actor()).thenReturn(actor);
        when(actor.location()).thenReturn(position);
        var returned=handle.location().orElseThrow();
        returned.add(10,0,0);
        assertNotEquals(returned,position);
        when(first.teleport(position)).thenReturn(true);
        assertTrue(handle.teleport(position));
        verify(first).teleport(position);
        handle.close();
        handle.close();
        verify(first,times(1)).close(false);
        assertFalse(handle.active());
        assertTrue(handle.location().isEmpty());
        assertFalse(handle.teleport(position));

        BotSession replacement=mock(BotSession.class);
        when(replacement.controlled()).thenReturn(true);
        doAnswer(call->{sessions.put(owner.getUniqueId(),replacement);return null;})
            .when(feature).start(owner,null,false,null,false);
        var next=feature.open(owner).orElseThrow();
        handle.close();
        handle.follow(true);
        handle.startAction("first-hub");
        assertTrue(next.active());
        verify(replacement,never()).close(anyBoolean());
        verify(replacement,never()).follow(anyBoolean());
        feature.onDisable();
        assertFalse(next.active());
    }

    @Test void namedActionsAreGenericAndMissingActionKeepsControl() throws Exception {
        feature=spy(feature);
        doReturn(true).when(feature).available();
        var script=mock(dev.stemcraft.feature.stembot.BotScript.class);
        when(script.actions()).thenReturn(Map.of("give-directions",List.of()));
        var field=StemBotFeature.class.getDeclaredField("script");
        field.setAccessible(true);field.set(feature,script);
        BotSession session=mock(BotSession.class);
        when(session.controlled()).thenReturn(true);
        doAnswer(call->{sessions.put(owner.getUniqueId(),session);return null;})
            .when(feature).start(owner,null,false,null,false);
        var handle=feature.open(owner).orElseThrow();
        assertTrue(feature.hasAction("give-directions"));
        assertFalse(feature.hasAction("first-hub"));
        assertFalse(handle.startAction("missing"));
        assertTrue(handle.active());
        assertFalse(feature.startAction(owner,"give-directions"),"Only the owner can hand off");
        assertTrue(handle.startAction("give-directions"));
        verify(session).releaseControl("give-directions");
        assertFalse(handle.active());
        handle.close();
        verify(session,never()).close(anyBoolean());
    }

    @Test void unavailableGuideDoesNotReserveControl() {
        assertTrue(feature.open(owner).isEmpty());
        assertFalse(feature.available());
    }

    @Test void resummonIsSilentAndWaitsForDepartureWithoutDuplicatingRequests() throws Exception {
        feature=spy(feature);
        doReturn(false).when(feature).verificationActive(owner);
        BotSession session=mock(BotSession.class);
        BotActor actor=mock(BotActor.class);
        sessions.put(owner.getUniqueId(),session);
        doAnswer(call->{feature.depart(owner.getUniqueId(),actor,60);return null;})
            .when(session).close(false);

        feature.summon(owner,"hub");
        verify(session).close(false);
        verify(session,never()).close();
        assertTrue(feature.hasActiveSession(owner.getUniqueId()));
        AsyncChatEvent event=mock(AsyncChatEvent.class);
        when(event.getPlayer()).thenReturn(owner);
        when(event.message()).thenReturn(Component.text("hello"));
        Set<Audience> viewers=new HashSet<>(List.of(owner,other));
        when(event.viewers()).thenReturn(viewers);
        feature.chat(event);
        verify(event).setCancelled(true);
        assertTrue(viewers.isEmpty());
        assertTrue(feature.isPrivateChat(event));
        var field=StemBotFeature.class.getDeclaredField("pendingSummons");
        field.setAccessible(true);
        Map<?,?> pending=(Map<?,?>)field.get(feature);
        assertTrue(pending.containsKey(owner.getUniqueId()));
        feature.summon(owner,"hub");
        assertEquals(1,pending.size());
        List<Runnable> queued=new ArrayList<>();
        doAnswer(call->{queued.add(call.getArgument(0));return null;}).when(tasks).nextTick(any());
        when(event.message()).thenReturn(Component.text("go away"));
        feature.chat(event);
        queued.getFirst().run();
        assertTrue(pending.isEmpty(),"Dismissal must cancel the pending re-summon");
        feature.onDisable();
        assertTrue(pending.isEmpty());
        verify(actor).close();
    }

    @Test void departureLingersThenPuffsAndDestroysExactlyOnce() {
        BotActor actor=mock(BotActor.class);
        when(actor.valid()).thenReturn(true);
        feature.depart(owner.getUniqueId(),actor,60);
        for(int i=0;i<11;i++) feature.tickDepartures();
        verify(actor,never()).puff();
        verify(actor,never()).close();
        feature.tickDepartures();
        var order=inOrder(actor);
        order.verify(actor).puff();
        order.verify(actor).close();
        feature.tickDepartures();
        verify(actor,times(1)).close();
    }

    @Test void shutdownImmediatelyDestroysLingeringActors() {
        BotActor actor=mock(BotActor.class);
        feature.depart(owner.getUniqueId(),actor,60);
        feature.onDisable();
        verify(actor).close();
        verify(actor,never()).puff();
        feature.tickDepartures();
        verify(actor,times(1)).close();
    }

    @Test void spawnSearchFindsGroundFartherOutToTheSide() {
        var world=mock(org.bukkit.World.class);
        var border=mock(org.bukkit.WorldBorder.class);
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.isChunkLoaded(anyInt(),anyInt())).thenReturn(true);
        when(world.getWorldBorder()).thenReturn(border);
        when(border.isInside(any())).thenReturn(true);
        var air=mock(org.bukkit.block.Block.class);
        var stone=mock(org.bukkit.block.Block.class);
        when(air.getType()).thenReturn(org.bukkit.Material.AIR);
        when(stone.getType()).thenReturn(org.bukkit.Material.STONE);
        when(world.getBlockAt(anyInt(),anyInt(),anyInt())).thenReturn(air);
        when(world.getBlockAt(7,63,0)).thenReturn(stone);

        var found=StemBotFeature.findSpawn(new org.bukkit.Location(world,0,64,0),2.5,8);
        assertNotNull(found);
        assertEquals(7,found.getBlockX());
        assertEquals(64,found.getBlockY());
        when(world.isChunkLoaded(anyInt(),anyInt())).thenReturn(false);
        assertNull(StemBotFeature.findSpawn(new org.bukkit.Location(world,0,64,0),2.5,8));
    }

    @Test void replyFormatPreservesPlayerTextLiterally() {
        String reply="&c<red>tour</red> :chat_bubble: {message}";
        Component formatted=StemBotFeature.formatReply("&7You → STEMBot: {message}",reply);
        assertEquals("You → STEMBot: "+reply,
            net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(formatted));
        assertEquals(net.kyori.adventure.text.format.NamedTextColor.GRAY,formatted.color());
    }
    @Test void capturesAndClearsAudienceBeforeDispatchAndRemembersClosedSessionsChat() {
        feature=spy(feature);
        doReturn(false).when(feature).verificationActive(owner);
        BotSession session=mock(BotSession.class);sessions.put(owner.getUniqueId(),session);
        when(session.closed()).thenReturn(true);
        when(session.chatEngaged()).thenReturn(true);
        AsyncChatEvent event=mock(AsyncChatEvent.class);
        when(event.getPlayer()).thenReturn(owner);when(event.message()).thenReturn(Component.text("@close"));
        Set<Audience> viewers=new HashSet<>(List.of(owner,other));when(event.viewers()).thenReturn(viewers);
        List<Runnable> queued=new ArrayList<>();
        doAnswer(call->{ queued.add(call.getArgument(0));return null; }).when(tasks).nextTick(any());
        feature.chat(event);
        verify(event).setCancelled(true);assertTrue(viewers.isEmpty());
        verify(session,never()).input(anyString());
        queued.getFirst().run();
        verify(session).input("@close");
        assertFalse(feature.hasActiveSession(owner.getUniqueId()));
        assertTrue(feature.isPrivateChat(event),"Later audit/formatting handlers must still skip this consumed event");
        assertNull(other.nextMessage());
    }
    @Test void unrelatedPlayersChatIsUntouchedAndReloadDisableDestroysSessions() {
        BotSession session=mock(BotSession.class);sessions.put(owner.getUniqueId(),session);
        AsyncChatEvent event=mock(AsyncChatEvent.class);when(event.getPlayer()).thenReturn(other);
        feature.chat(event);verify(event,never()).setCancelled(anyBoolean());
        feature.onDisable();verify(session).close(false);assertFalse(feature.hasActiveSession(owner.getUniqueId()));
    }
}

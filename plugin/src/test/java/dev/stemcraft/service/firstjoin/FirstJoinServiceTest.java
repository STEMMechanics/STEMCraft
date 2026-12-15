package dev.stemcraft.service.firstjoin;

import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.database.DatabaseService;
import dev.stemcraft.api.service.message.MessageService;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.Random;
import java.util.function.Consumer;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FirstJoinServiceTest {
    private ServerMock server;
    private STEMCraft plugin;
    private STEMCraftAPI api;
    private DatabaseService database;
    private MessageService messages;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        plugin = mock(STEMCraft.class);
        api = mock(STEMCraftAPI.class);
        database = mock(DatabaseService.class);
        messages = mock(MessageService.class);

        when(plugin.getName()).thenReturn("STEMCraft");
        when(plugin.getLogger()).thenReturn(Logger.getLogger("firstjoin-test"));
        when(api.database()).thenReturn(database);
        when(api.messages()).thenReturn(messages);
        when(messages.text(any(),anyString(),any(Object[].class))).thenReturn("Welcome question");
    }

    @AfterEach
    void tearDown() {
        if (MockBukkit.isMocked()) {
            MockBukkit.unmock();
        }
    }

    @Test
    void additionQuestionGenerationProducesExpectedPromptAndAnswer() throws Exception {
        FirstJoinService service = createService(new FixedRandom(true, 7, 4));
        FirstJoinQuestion question = service.generateQuestion();

        assertEquals("8 + 5 = ?", question.prompt());
        assertEquals(13, question.answer());
    }

    @Test
    void subtractionNeverProducesNegativeAnswers() throws Exception {
        FirstJoinService service = createService(new Random(1234L));

        for (int i = 0; i < 200; i++) {
            FirstJoinQuestion question = service.generateQuestion();
            if (question.prompt().contains("-")) {
                assertTrue(question.answer() > 0);
            }
        }
    }

    @Test
    void correctResponseReturnsSuccess() throws Exception {
        FirstJoinService service = createService(new Random(1L));
        FirstJoinSession session = new FirstJoinSession(UUID.randomUUID(), new FirstJoinQuestion("8 + 5 = ?", 13), 3, System.currentTimeMillis(), 1_000L);

        FirstJoinService.FirstJoinEvaluationResult result = service.evaluateResponse(session, "13", System.currentTimeMillis());

        assertEquals(FirstJoinService.FirstJoinOutcome.success, result.outcome());
        assertEquals(3, session.attemptsRemaining());
    }

    @Test
    void incorrectResponseReducesAttemptsAndGeneratesNewQuestion() throws Exception {
        FirstJoinService service = createService(new FixedRandom(true, 1, 1));
        FirstJoinSession session = new FirstJoinSession(UUID.randomUUID(), new FirstJoinQuestion("5 + 4 = ?", 9), 3, System.currentTimeMillis(), 1_000L);

        FirstJoinService.FirstJoinEvaluationResult result = service.evaluateResponse(session, "7", System.currentTimeMillis());

        assertEquals(FirstJoinService.FirstJoinOutcome.incorrect, result.outcome());
        assertEquals(2, session.attemptsRemaining());
        assertNotEquals("5 + 4 = ?", session.prompt());
    }

    @Test
    void expiredSessionReturnsExpired() throws Exception {
        FirstJoinService service = createService(new Random(1L));
        FirstJoinSession session = new FirstJoinSession(UUID.randomUUID(), new FirstJoinQuestion("2 + 2 = ?", 4), 3, System.currentTimeMillis() - 2_000L, 100L);

        FirstJoinService.FirstJoinEvaluationResult result = service.evaluateResponse(session, "4", System.currentTimeMillis());

        assertEquals(FirstJoinService.FirstJoinOutcome.expired, result.outcome());
    }

    @Test
    void markVerifiedPersistsAndSetsPlayerMarker() throws Exception {
        FirstJoinService service = createService(new Random(1L));
        PlayerMock player = server.addPlayer("Alex");
        NamespacedKey key = new NamespacedKey("stemcraft", "human_verified");
        setField(service, "verifiedKey", key);

        Method markVerified = FirstJoinService.class.getDeclaredMethod("markVerified", UUID.class, String.class, Player.class);
        markVerified.setAccessible(true);
        markVerified.invoke(service, player.getUniqueId(), player.getName(), player);

        verify(database, times(1)).update(anyString(), any());
        assertEquals((byte) 1, player.getPersistentDataContainer().get(key, PersistentDataType.BYTE));
    }

    @Test
    void adminResetRemovesPersistentMarkerAndClearsActiveSession() throws Exception {
        FirstJoinService service = createService(new Random(1L));
        PlayerMock player = server.addPlayer("Jamie");
        NamespacedKey key = new NamespacedKey("stemcraft", "human_verified");
        setField(service, "verifiedKey", key);

        player.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);

        Field sessionsField = FirstJoinService.class.getDeclaredField("sessions");
        sessionsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        var sessions = (java.util.Map<UUID, FirstJoinSession>) sessionsField.get(service);
        sessions.put(player.getUniqueId(), new FirstJoinSession(player.getUniqueId(), new FirstJoinQuestion("1 + 1 = ?", 2), 3, System.currentTimeMillis(), 1000L));

        service.resetFirstJoinStatus(player, "console");

        verify(database, times(1)).update(anyString(), any());
        assertFalse(player.getPersistentDataContainer().has(key, PersistentDataType.BYTE));
        assertFalse(service.hasActiveSession(player.getUniqueId()));
    }

    @Test
    void blockedCommandsRepeatQuestionWithoutConsumingAttempt() throws Exception {
        FirstJoinService service=createService(new FixedRandom(true,1,1));
        PlayerMock player=server.addPlayer("NewPlayer");
        service.handleJoin(player);
        for(String command:new String[]{"/pl","/plugins","/bukkit:plugins"}) {
            var event=mock(org.bukkit.event.player.PlayerCommandPreprocessEvent.class);
            when(event.getPlayer()).thenReturn(player);
            service.handleCommand(event);
            verify(event).setCancelled(true);
        }
        verify(messages,times(3)).info(player,"FIRST_JOIN_COMMAND_BLOCKED");
        verify(messages,times(4)).info(player,"FIRST_JOIN_REQUIRED","question","2 + 2 = ?");
        service.processChatResponse(player,"4");
        assertFalse(service.hasActiveSession(player.getUniqueId()));
    }

    @Test
    void guideAppearsAfterQuietRetryAndTransitionsOnlyAfterCorrectAnswer() throws Exception {
        FirstJoinService service=createService(new FixedRandom(true,1,1));
        PlayerMock player=spy(server.addPlayer("NewPlayer"));
        var delayed = captureGuideAttempts(player);
        var bot=mock(dev.stemcraft.api.service.stembot.StemBotService.class);
        var guide=mock(dev.stemcraft.api.service.stembot.StemBotSession.class);
        when(bot.available()).thenReturn(true);
        var waiting = mock(dev.stemcraft.api.service.stembot.StemBotSession.class);
        when(bot.open(player)).thenReturn(java.util.Optional.of(waiting)).thenReturn(java.util.Optional.of(guide));
        when(api.stemBot()).thenReturn(bot);
        when(guide.speak(any())).thenReturn(true);
        when(guide.active()).thenReturn(true);
        when(bot.hasAction("first-hub")).thenReturn(true);
        when(guide.startAction("first-hub")).thenReturn(true);
        service.handleJoin(player);
        verify(bot,org.mockito.Mockito.never()).open(player);
        verify(messages).info(player,"FIRST_JOIN_REQUIRED","question","2 + 2 = ?");
        service.resumeWelcome(player);
        delayed.remove().accept(mock(ScheduledTask.class)); // obsolete attempt before hub routing
        verify(bot,org.mockito.Mockito.never()).open(player);
        delayed.remove().accept(mock(ScheduledTask.class)); // no loaded spawn spot yet
        verify(bot).open(player);
        verify(waiting).close();
        delayed.remove().accept(mock(ScheduledTask.class)); // now able to attach
        verify(bot,times(2)).open(player);
        verify(guide).follow(false);
        verify(guide).trackPlayer(false);
        assertTrue(delayed.isEmpty());
        org.mockito.ArgumentCaptor<java.util.function.Consumer<String>> replies=org.mockito.ArgumentCaptor.captor();
        verify(guide).listen(replies.capture());
        java.util.function.Consumer<String> reply=replies.getValue();
        String hint = "To show you’re not a bot, type your answer: 2 + 2 = ?";
        when(messages.text(player,"FIRST_JOIN_CHAT_HINT","question","2 + 2 = ?")).thenReturn(hint);
        reply.accept("hello");
        reply.accept("help");
        verify(guide).speak(hint);
        verify(messages,org.mockito.Mockito.never()).info(player,"FIRST_JOIN_CHAT_HINT","question","2 + 2 = ?");
        verify(guide,org.mockito.Mockito.never()).startAction("first-hub");
        reply.accept("4");
        verify(guide).startAction("first-hub");
        verify(guide,org.mockito.Mockito.never()).close();
        assertFalse(service.hasActiveSession(player.getUniqueId()));
    }

    @Test
    void commandsOutsideVerificationAreUntouched() throws Exception {
        FirstJoinService service=createService(new Random(1));
        var event=mock(org.bukkit.event.player.PlayerCommandPreprocessEvent.class);
        when(event.getPlayer()).thenReturn(server.addPlayer());
        service.handleCommand(event);
        verify(event,org.mockito.Mockito.never()).setCancelled(true);
    }

    @Test
    void countdownUpdatesOnePrivateBarAndHidesItOnCleanup() {
        Player player = mock(Player.class);
        var session = new FirstJoinSession(UUID.randomUUID(), new FirstJoinQuestion("2 + 2 = ?", 4),
                3, 0, 120_000);
        var label = net.kyori.adventure.text.Component.text("2 + 2 = ?");
        session.updateBar(player, label, 120_000);
        session.updateBar(player, label, 30_000);
        org.mockito.ArgumentCaptor<net.kyori.adventure.bossbar.BossBar> shown = org.mockito.ArgumentCaptor.captor();
        verify(player).showBossBar(shown.capture());
        assertEquals(0.25f, shown.getValue().progress());
        assertEquals(label, shown.getValue().name());
        session.hideBar(player);
        verify(player).hideBossBar(shown.getValue());
    }

    @Test
    void fallbackKeepsTheQuestionVisibleWithoutRepeatingChatOnWorldChange() throws Exception {
        FirstJoinService service = createService(new FixedRandom(true, 1, 1));
        PlayerMock player = server.addPlayer("NewPlayer");
        service.handleJoin(player);
        service.resumeWelcome(player);
        verify(messages).info(player, "FIRST_JOIN_WELCOME");
        verify(messages).info(player, "FIRST_JOIN_REQUIRED", "question", "2 + 2 = ?");
        assertTrue(service.hasActiveSession(player.getUniqueId()));
        service.removeSession(player.getUniqueId());
        assertFalse(service.hasActiveSession(player.getUniqueId()));
    }

    @Test
    void chatIsNotAnAttemptAndJoinAnnouncementsWaitForSuccess() throws Exception {
        FirstJoinService service = createService(new FixedRandom(true, 1, 1));
        setField(service, "stemBotAction", "");
        PlayerMock player = server.addPlayer("NewPlayer");
        Runnable announce = mock(Runnable.class);
        service.handleJoin(player);
        assertTrue(service.deferAnnouncements(player, announce));
        for (String input : new String[]{"hi", "help", "bye"}) service.processChatResponse(player, input);
        verify(messages).info(player,"FIRST_JOIN_CHAT_HINT","question","2 + 2 = ?");
        verify(announce, org.mockito.Mockito.never()).run();
        service.processChatResponse(player, "4");
        verify(announce).run();
        assertFalse(service.deferAnnouncements(player, announce));
        assertFalse(service.hasActiveSession(player.getUniqueId()));
    }

    @Test
    void chatHintCanRepeatAfterCooldownWithoutUsingAnAttempt() {
        var session = new FirstJoinSession(UUID.randomUUID(), new FirstJoinQuestion("2 + 2 = ?", 4), 3, 0, 120_000);
        assertTrue(session.chatHintDue(1_000));
        assertFalse(session.chatHintDue(5_999));
        assertTrue(session.chatHintDue(6_000));
        assertEquals(3, session.attemptsRemaining());
    }

    @Test
    void reminderIsSentOnceAndAStaleTimeoutCannotKickAReconnectedPlayer() throws Exception {
        FirstJoinService service = createService(new FixedRandom(true, 1, 1));
        PlayerMock player = server.addPlayer("NewPlayer");
        service.handleJoin(player);
        Field field = FirstJoinService.class.getDeclaredField("sessions");
        field.setAccessible(true);
        FirstJoinSession session = (FirstJoinSession) ((java.util.Map<?, ?>)field.get(service)).get(player.getUniqueId());
        service.updatePrompt(player, session, session.expiresAt() - 30_001);
        verify(messages, org.mockito.Mockito.never()).info(player, "FIRST_JOIN_REMINDER", "question", "2 + 2 = ?");
        service.updatePrompt(player, session, session.expiresAt() - 30_000);
        service.updatePrompt(player, session, session.expiresAt() - 1_000);
        verify(messages).info(player, "FIRST_JOIN_REMINDER", "question", "2 + 2 = ?");
        Runnable old = mock(Runnable.class);
        service.deferAnnouncements(player, old);
        service.removeSession(player.getUniqueId());
        service.handleJoin(player);
        service.updatePrompt(player, session, session.expiresAt());
        assertTrue(player.isOnline());
        service.processChatResponse(player, "4");
        verify(old, org.mockito.Mockito.never()).run();
    }

    @Test
    void missingCompletionActionClosesGuideWithoutBlockingVerification() throws Exception {
        FirstJoinService service=createService(new FixedRandom(true,1,1));
        PlayerMock player=spy(server.addPlayer("NewPlayer"));
        var delayed = captureGuideAttempts(player);
        var bot=mock(dev.stemcraft.api.service.stembot.StemBotService.class);
        var guide=mock(dev.stemcraft.api.service.stembot.StemBotSession.class);
        when(api.stemBot()).thenReturn(bot);
        when(bot.available()).thenReturn(true);
        when(guide.active()).thenReturn(true);
        when(bot.open(player)).thenReturn(java.util.Optional.of(guide));
        service.handleJoin(player);
        delayed.remove().accept(mock(ScheduledTask.class));
        service.processChatResponse(player,"4");
        assertFalse(service.hasActiveSession(player.getUniqueId()));
        verify(guide).close();
        verify(guide,org.mockito.Mockito.never()).startAction(anyString());
    }

    private Queue<Consumer<ScheduledTask>> captureGuideAttempts(Player player) {
        Queue<Consumer<ScheduledTask>> tasks = new ArrayDeque<>();
        EntityScheduler scheduler = mock(EntityScheduler.class);
        doReturn(scheduler).when(player).getScheduler();
        when(scheduler.runDelayed(org.mockito.ArgumentMatchers.eq(plugin), any(),
                org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.anyLong()))
            .thenAnswer(call -> {
                tasks.add(call.getArgument(1));
                return mock(ScheduledTask.class);
            });
        return tasks;
    }

    private FirstJoinService createService(Random random) throws Exception {
        FirstJoinService service = new FirstJoinService(plugin, api, random);
        setField(service, "minimumNumber", 1);
        setField(service, "maximumNumber", 20);
        setField(service, "maximumAttempts", 3);
        setField(service, "timeoutSeconds", 60);
        setField(service, "bypassPermission", "stemcraft.firstjoin.bypass");
        setField(service, "enabled", true);
        setField(service, "stemBotAction", "first-hub");
        setField(service, "verifiedKey", new NamespacedKey("stemcraft", "human_verified"));
        return service;
    }

    private void setField(Object target, String fieldName, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static final class FixedRandom extends Random {
        @java.io.Serial
        private static final long serialVersionUID = 1L;
        private final boolean firstBoolean;
        private final int[] ints;
        private int index;

        private FixedRandom(boolean firstBoolean, int... ints) {
            this.firstBoolean = firstBoolean;
            this.ints = ints;
        }

        @Override
        public boolean nextBoolean() {
            return firstBoolean;
        }

        @Override
        public int nextInt(int bound) {
            int value = ints[index % ints.length];
            index++;
            return Math.floorMod(value, bound);
        }
    }
}

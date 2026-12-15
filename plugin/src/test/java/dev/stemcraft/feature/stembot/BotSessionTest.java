package dev.stemcraft.feature.stembot;

import org.bukkit.Location;
import org.bukkit.World;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BotSessionTest {
    private BotActor actor;
    private World world;
    private Location here;
    private List<String> output;
    private List<String> navigationDiagnostics;
    private BotSession session;
    private java.util.function.Consumer<Boolean> pendingCallback;
    private int callbackCancels;
    private Boolean immediateResult;

    @BeforeEach
    void setUp() {
        setUp(0);
    }

    @Test
    void suppliedRegionPointsToTheClosestExitAndRecalculatesWhenAskedAgain() throws Exception {
        var border=mock(org.bukkit.WorldBorder.class);
        when(world.getWorldBorder()).thenReturn(border);
        when(border.isInside(any(Location.class))).thenReturn(true);
        here=new Location(world,100.5,64,4000.5);
        session=regionSession("start");

        session.tick(here);
        assertTrue(output.getFirst().contains("west about 101 blocks"));
        verify(actor).lookAt(new Location(world,-0.5,65.4,4000.5));
        verify(actor,never()).move(any(),anyDouble());
        verify(actor,never()).teleport(any());

        session.tick(here);
        session.tick(here);
        here=new Location(world,4000.5,64,7900.5);
        session.input("Where are the new chunks?");
        session.tick(here);

        assertTrue(output.getLast().contains("south about 100 blocks"));
        verify(actor).lookAt(new Location(world,4000.5,65.4,8000.5));
    }

    @Test
    void configuredTopicCannotInterruptAnExternallyControlledSession() throws Exception {
        session=regionSession(null);

        session.input("Where is the new forest?");

        assertTrue(session.controlled());
        assertTrue(output.isEmpty());
        assertNull(session.action());
    }

    @ParameterizedTest
    @CsvSource({"world,NORMAL,true", "survival,NORMAL,true", "Survival_North,NORMAL,true",
        "survival_nether,NETHER,false", "survival_the_end,THE_END,false", "creative,NORMAL,false"})
    void worldRequirementGatesTheDirectionStep(String name, World.Environment environment, boolean allowed) throws Exception {
        when(world.getName()).thenReturn(name);
        when(world.getEnvironment()).thenReturn(environment);
        var border=mock(org.bukkit.WorldBorder.class);
        when(world.getWorldBorder()).thenReturn(border);
        when(border.isInside(any(Location.class))).thenReturn(true);
        session=regionSession("start");

        session.tick(here);
        session.tick(here);
        session.tick(here);

        if(allowed) {
            assertTrue(output.getFirst().contains("Head north"));
            assertFalse(session.closed());
        } else {
            assertEquals(List.of("Wrong world"),output);
            assertTrue(session.closed());
            verify(world,never()).getWorldBorder();
        }
    }

    @Test
    void wildernessWordsDoNotOverrideTheConfiguredChatRoutes() throws Exception {
        session=regionSession("menu");

        session.input("I want a quest in the new forest 26.3 wilderness");

        assertEquals("done",session.action());
        assertTrue(output.isEmpty());
    }

    @Test
    void replyLookaheadUsesTheWrongWorldFallbackMenu() throws Exception {
        when(world.getName()).thenReturn("creative");
        session=regionSession("start");

        session.input("Where are the new chunks?");
        assertEquals("start",session.action(),"A rejected world's end action has no reply menu");
        session.tick(here);
        session.tick(here);
        session.tick(here);
        assertEquals(List.of("Wrong world"),output);
        assertTrue(session.closed());
    }

    private BotSession regionSession(String action) throws Exception {
        var yaml=new org.bukkit.configuration.file.YamlConfiguration();
        yaml.loadFromString("""
            speech:
              post-delay-ticks: 0
            actions:
              start: ['require-world:world|survival* normal -> wrong-world', 'exit-region:test-area', 'listen:* -> start']
              wrong-world: ['talk:Wrong world', 'end']
              menu: ['listen:*quest* -> done, * -> start']
              done: ['end']
            regions:
              test-area:
                bounds: '0,0;7999,7999'
            help-topics:
              wilderness: start
            """);
        var script=BotScript.read(new dev.stemcraft.config.ConfigSectionImpl(null,yaml));
        return new BotSession(script,actor,world.getName(),action,new BotSession.Output() {
            public void say(String text) { output.add(text); }
            public int talk(String text) { output.add(text); return 10; }
        });
    }

    private void setUp(int postDelayTicks) {
        setUp(postDelayTicks,List.of("say:hello","talk:talking","walk:10 64 0",
            "listen:yes|tour -> done, * -> start"));
    }

    private void setUp(int postDelayTicks,List<String> instructions) {
        world=mock(World.class);
        when(world.getName()).thenReturn("world");
        when(world.getEnvironment()).thenReturn(World.Environment.NORMAL);

        here=new Location(world,0,64,0);

        actor=mock(BotActor.class);
        when(actor.valid()).thenReturn(true);
        when(actor.navigating()).thenReturn(true);
        when(actor.findRoute(any())).thenReturn(List::of);
        when(actor.location()).thenAnswer(i->here.clone());

        output=new ArrayList<>();
        navigationDiagnostics=new ArrayList<>();

        var speech=new BotScript.SpeechSettings(
            true,"block.note_block.bit",.2f,1.2f,1.5f,
            2,6,6,2,30,8,18,postDelayTicks
        );

        var actions=new LinkedHashMap<String,List<BotScript.Instruction>>();
        actions.put("start",instructions.stream().map(BotScript::parseInstruction).toList());
        actions.put("menu",List.of(BotScript.parseInstruction("listen:*quest* -> done, * -> start")));
        actions.put("done",List.of(BotScript.parseInstruction("end")));

        var script=new BotScript(
            "STEMBot","","{message}","","","",false,
            2.5,8,60,3,0.9,10,6,600,
            new BotScript.ChatSettings(12,6,60,"public {seconds}","private"),speech,
            List.of("wait"),List.of("scanning"),30,List.of("stuck"),List.of("farewell"),
            Map.copyOf(actions),Map.of("world","start"),Map.of(),Map.of(),Map.of(),Map.of(),Map.of(),BotRegionGuide.empty(),false,10
        );

        session=new BotSession(
            script,
            actor,
            "world",
            "start",
            new BotSession.Output() {
                public void navigationDiagnostic(String message) { navigationDiagnostics.add(message); }
                public Runnable await(String key, java.util.function.Consumer<Boolean> result) {
                    pendingCallback = result;
                    if (immediateResult != null) result.accept(immediateResult);
                    return () -> callbackCancels++;
                }
                public void say(String text) { output.add(text); }
                public int talk(String text) { output.add(text); return 10; }
            }
        );
    }

    @Test void verificationFollowsWithoutRunningTourOrAcceptingDismissal() throws Exception {
        var scriptField=BotSession.class.getDeclaredField("script");
        scriptField.setAccessible(true);
        var script=(BotScript)scriptField.get(session);
        session=new BotSession(script,actor,"world",null,new BotSession.Output() {
            public void say(String text) { output.add(text); }
            public int talk(String text) { output.add(text); return 1; }
        });
        session.follow(true);
        Location owner=here.clone().add(20,0,0);
        session.tick(owner);
        verify(actor).move(owner,0.9);
        assertTrue(session.chatEngaged(),"Verification stays private outside normal chat distance");
        session.input("bye");
        session.input("tour");
        assertTrue(session.controlled());
        assertTrue(output.isEmpty());
        session.releaseControl("start");
        assertFalse(session.controlled());
        session.tick(here);
        assertTrue(output.contains("hello"));
    }

    private void controlSession() throws Exception {
        var field=BotSession.class.getDeclaredField("script");
        field.setAccessible(true);
        var script=(BotScript)field.get(session);
        session=new BotSession(script,actor,"world",null,new BotSession.Output() {
            public void say(String text) { output.add(text); }
            public int talk(String text) { output.add(text);return 1; }
        });
    }

    @Test void controlledGuideCanWaitWithoutTrackingThePlayersHead() throws Exception {
        controlSession();
        session.follow(false);
        session.trackPlayer(false);
        session.tick(here.clone().add(2, 0, 2));
        session.tick(here.clone().add(1, 2, 3));
        verify(actor,never()).lookAt(any());
        verify(actor,never()).move(any(),anyDouble());

        session.trackPlayer(true);
        Location owner = here.clone().add(2, 0, 2);
        session.tick(owner);
        verify(actor).lookAt(owner);
    }

    @Test void controlledMoveCanWaitForPlayerOrProceedIndependently() throws Exception {
        controlSession();
        Location target=here.clone().add(30,0,0);
        Location farOwner=here.clone().add(-20,0,0);
        assertTrue(session.move(target,true));
        session.tick(farOwner);
        verify(actor,never()).move(any(),anyDouble());
        session.tick(here);
        verify(actor).move(target,.9);
        clearInvocations(actor);
        assertTrue(session.move(target,false));
        session.tick(farOwner);
        verify(actor).move(target,.9);
    }

    @Test void teleportCancelsMovementAndRejectsInvalidWorld() throws Exception {
        controlSession();
        Location destination=here.clone().add(5,1,0);
        when(actor.teleport(destination)).thenReturn(true);
        assertTrue(session.move(here.clone().add(30,0,0),false));
        assertTrue(session.teleport(destination));
        clearInvocations(actor);
        session.tick(here);
        verify(actor,never()).move(any(),anyDouble());
        World elsewhere=mock(World.class);
        when(elsewhere.getName()).thenReturn("elsewhere");
        assertFalse(session.teleport(new Location(elsewhere,1,64,1)));
        assertFalse(session.teleport(new Location(world,Double.NaN,64,0)));
        assertFalse(session.move(new Location(elsewhere,1,64,1),false));
        verify(actor,never()).teleport(any());
    }

    @Test void providerSuccessAdvancesButTypedSuccessCannotFakeIt() {
        setUp(0, List.of("await:stemcraft:coordbar 60 -> done, menu"));
        session.tick(here);
        session.input("success");
        assertEquals("start", session.action());
        pendingCallback.accept(true);
        assertEquals("done", session.action());
        assertEquals(1, callbackCancels);
    }

    @Test void skipCancelsPracticeAndIgnoresItsLateCallback() {
        setUp(0, List.of("await:stemcraft:quest-practice 60 -> done, menu"));
        session.tick(here);
        session.input("skip");
        assertEquals("menu", session.action());
        pendingCallback.accept(true);
        assertEquals("menu", session.action());
        assertEquals(1, callbackCancels);
    }

    @Test void callbackTimeoutAndDismissalCleanUpWithoutSuccess() {
        setUp(0, List.of("await:stemcraft:coordbar 1 -> done, menu"));
        session.tick(here);
        for (int i = 0; i < 4; i++) session.tick(here);
        assertEquals("menu", session.action());
        assertEquals(1, callbackCancels);
        session.close();
        pendingCallback.accept(true);
        assertTrue(session.closed());
    }

    @Test void synchronousProvidersAndTopicInterruptionsAreSupported() {
        immediateResult = true;
        setUp(0, List.of("await:stemcraft:coordbar 60 -> done, menu"));
        session.tick(here);
        assertEquals("done", session.action());
        assertEquals(1, callbackCancels);
        immediateResult = null;
        setUp(0, List.of("await:stemcraft:quest-practice 60 -> done, menu", "action:menu"));
        session.tick(here);
        session.input("quests");
        assertEquals("done", session.action());
        pendingCallback.accept(false);
        assertEquals("done", session.action());
    }

    @Test
    void topicInterruptsWalkingThroughALaterActionMenu() {
        setUp(0,List.of("walk:10 64 0","action:menu"));
        session.tick(here);
        clearInvocations(actor);
        session.input("tell me about quests");
        assertEquals("done",session.action());
        verify(actor).cancel();
        session.tick(here);
        verify(actor,never()).move(any(),anyDouble());
        assertTrue(session.closed());
    }

    @Test
    void topicInterruptsSpeechAndInvalidatesQueuedSpeechSounds() {
        session.tick(here);
        long revision=session.speechRevision();
        session.input("tour");
        assertEquals("done",session.action());
        assertTrue(session.speechRevision()>revision);
        session.tick(here);
        verify(actor,never()).move(any(),anyDouble());
    }

    @ParameterizedTest
    @ValueSource(strings={"talk:talking","sleep:100","wave","point:10 64 0","walk:10 64 0"})
    void byeInterruptsEveryBlockingInstruction(String instruction) {
        setUp(0,List.of(instruction,"action:menu"));
        session.tick(here);
        session.input("bye");
        assertTrue(session.closed());
        session.tick(here);
        verify(actor,times(1)).close();
        assertEquals(1,output.stream().filter(line->line.equals("farewell")).count());
    }

    @ParameterizedTest
    @ValueSource(strings={"bye","GOODBYE!","stop","cancel","go away","please go away","leave me alone please"})
    void recognisesDismissalPhrases(String phrase) {
        assertTrue(BotSession.isDismissal(phrase));
        assertFalse(BotSession.isDismissal("how do I stop tracking quests"));
    }

    @Test
    void walkingAwayPausesChatAndResumesOnlyInsideReturnDistance() {
        session.tick(here);
        var far=new Location(world,13,64,0);
        session.tick(far);
        assertFalse(session.chatEngaged());
        assertEquals(1,output.stream().filter(line->line.equals("public 60")).count());
        clearInvocations(actor);
        for(int i=0;i<10;i++) session.tick(new Location(world,8,64,0));
        assertFalse(session.chatEngaged());
        verify(actor,never()).move(any(),anyDouble());
        verify(actor,never()).animate(anyString());
        session.tick(new Location(world,6,64,0));
        assertTrue(session.chatEngaged());
        assertEquals(1,output.stream().filter(line->line.equals("private")).count());
        assertFalse(output.contains("stuck"));
    }

    @Test
    void abandonedSessionExpiresSilentlyEvenIfPublicChatContinues() {
        session.tick(here);
        var far=new Location(world,13,64,0);
        for(int i=0;i<239;i++) {
            session.tick(far);
            session.input("public conversation");
        }
        assertFalse(session.closed());
        session.tick(far);
        assertTrue(session.closed());
        assertFalse(output.contains("farewell"));
        verify(actor).close();
    }

    @Test
    void returningResumesTheExistingReplyPrompt() {
        session.tick(here);
        session.tick(here);
        session.tick(here);
        here=new Location(world,10,64,0);
        session.tick(here);
        session.tick(new Location(world,30,64,0));
        session.input("yes");
        assertFalse(session.closed());
        session.tick(here);
        session.input("yes");
        session.tick(here);
        assertTrue(session.closed());
    }

    @Test
    void stoppedNavigationStartsRecoveryWithinHalfASecondWithoutRestarting() {
        setUp(0, List.of("walk:10 64 0", "say:arrived"));
        when(actor.navigating()).thenReturn(false);
        session.tick(here);
        session.tick(here);
        verify(actor, never()).findRoute(any());
        session.tick(here);
        verify(actor).findRoute(new Location(world,10,64,0));
        verify(actor, times(1)).move(any(), anyDouble());
        assertFalse(output.contains("arrived"));
    }

    @Test
    void activeButStationaryNavigationStartsRecoveryWithinThreeSeconds() {
        setUp(0, List.of("walk:10 64 0", "say:arrived"));
        when(actor.navigating()).thenReturn(true);
        session.tick(here);
        for(int i=0;i<11;i++) session.tick(here);
        verify(actor, never()).findRoute(any());
        session.tick(here);
        verify(actor).findRoute(any());
    }

    @Test
    void movingAwayFromTheDestinationOnADetourDoesNotTriggerRecovery() {
        setUp(0, List.of("walk:10 64 0", "say:arrived"));
        session.tick(here);
        for(int i=0;i<20;i++) {
            here.add(-1, 0, 0);
            session.tick(here);
        }
        verify(actor, never()).findRoute(any());
        verify(actor, times(1)).move(any(), anyDouble());
    }

    @Test
    void loggedStairApproachUsesDirectMovementAndKeepsTheRouteUntilTheCornerIsReached() {
        setUp(0, List.of("walk:-871 85 346", "say:arrived"));
        here = new Location(world, -817.5, 70, 307.5);
        Location corner = new Location(world, -817.5, 70, 302.5);
        Location stair = new Location(world, -816.5, 71, 302.5);
        when(actor.findRoute(any())).thenReturn(() -> List.of(corner, stair));
        when(actor.canNavigateTo(any())).thenReturn(true);
        for(int i=0;i<14;i++) session.tick(here);
        verify(actor).moveWaypoint(corner, .9);
        verify(actor, never()).move(corner, .9);

        here.setZ(303.62); // Actual stopping point reported by the server.
        session.tick(here);
        verify(actor, never()).moveWaypoint(stair, .9);
        verify(actor, times(1)).findRoute(any());

        here.setZ(302.6);
        session.tick(here);
        verify(actor).moveWaypoint(stair, .9);
        verify(actor, times(1)).findRoute(any());
        assertFalse(output.contains("arrived"));
    }

    @Test
    void stoppedStairWaypointLogsItsPositionBeforeSearchingAgain() {
        setUp(0, List.of("walk:10 70 0", "say:arrived"));
        Location step = new Location(world, 2.5, 65, .5);
        when(actor.findRoute(any())).thenReturn(() -> List.of(step));
        when(actor.canNavigateTo(step)).thenReturn(true);
        for(int i=0;i<14;i++) session.tick(here);
        when(actor.navigating()).thenReturn(false);
        session.tick(here);
        session.tick(here);
        verify(actor, times(2)).findRoute(any());
        verify(actor, times(1)).moveWaypoint(step, .9);
        assertTrue(navigationDiagnostics.stream().anyMatch(line -> line.contains("Citizens stopped short")
            && line.contains("waypoint=2.50,65.00,0.50 (1/1)")));
        assertFalse(output.contains("arrived"));
    }

    @Test
    void stalledWalkCanBeSkippedWithoutRepeatingIt() {
        for(int i=0;i<45;i++) session.tick(here);
        assertTrue(output.contains("stuck"));
        assertTrue(output.stream().anyMatch(line->line.contains("continue to skip")));
        clearInvocations(actor);
        session.input("continue");
        session.tick(here);
        verify(actor,never()).move(any(),anyDouble());
        session.input("yes");
        session.tick(here);
        assertTrue(session.closed());
    }

    @Test
    void stalledWalkCanBeRetried() {
        for(int i=0;i<45;i++) session.tick(here);
        assertTrue(output.contains("stuck"));
        clearInvocations(actor);
        session.input("retry");
        session.tick(here);
        verify(actor).move(argThat(l->l.getX()==10),eq(0.9));
        assertFalse(session.closed());
    }

    @Test
    void stalledWalkFollowsWholeRouteIncludingBacktrackingAndElevation() {
        setUp(0,List.of("walk:10 68 0", "listen:yes -> done"));
        Location entrance = new Location(world, -4, 64, 0);
        Location landing = new Location(world, -4, 68, 0);
        Location exit = new Location(world, 2, 68, 0);
        when(actor.findRoute(any())).thenReturn(() -> List.of(entrance, landing, exit));
        when(actor.canNavigateTo(any())).thenReturn(true);
        for(int i=0;i<14;i++) session.tick(here);
        verify(actor).moveWaypoint(entrance, .9);
        here=entrance;
        clearInvocations(actor);
        session.tick(here);
        verify(actor).moveWaypoint(landing, .9);
        verify(actor,never()).move(new Location(world,10,68,0), .9);
        here=landing;
        session.tick(here);
        verify(actor).moveWaypoint(exit, .9);
        here=exit;
        session.tick(here);
        verify(actor).move(new Location(world,10,68,0), .9);
        assertFalse(output.contains("stuck"));
    }

    @Test
    void finishesLandingBeforeTurningOntoSecondStairFlight() {
        setUp(0,List.of("walk:10 70 0", "say:arrived"));
        Location landing = new Location(world, .5, 66, 2.5);
        Location secondFlight = new Location(world, 1.5, 67, 2.5);
        when(actor.findRoute(any())).thenReturn(() -> List.of(landing, secondFlight));
        when(actor.canNavigateTo(landing)).thenReturn(true);
        // The next flight is reachable from the landing, but not from the lower tread.
        when(actor.canNavigateTo(secondFlight)).thenAnswer(i -> here.distanceSquared(landing) < .04);
        for(int i=0;i<14;i++) session.tick(here);
        verify(actor).moveWaypoint(landing, .9);
        here = new Location(world, .5, 65.5, 2);
        clearInvocations(actor);
        session.tick(here);
        verify(actor,never()).canNavigateTo(secondFlight);
        assertFalse(output.contains("stuck"));
        here = landing.clone().add(0, 0, -.1);
        session.tick(here);
        verify(actor).moveWaypoint(secondFlight, .9);
        assertFalse(output.contains("arrived"));
    }

    @Test
    void blockedSecondSegmentStopsInsteadOfSkippingTheStairs() {
        setUp(0,List.of("walk:10 68 0", "say:arrived"));
        Location entrance = new Location(world,-4,64,0);
        Location landing = new Location(world,-4,68,0);
        Location exit = new Location(world,2,68,0);
        when(actor.findRoute(any())).thenReturn(() -> List.of(entrance,landing,exit));
        when(actor.canNavigateTo(entrance)).thenReturn(true);
        for(int i=0;i<14;i++) session.tick(here);
        here=entrance;
        clearInvocations(actor);
        session.tick(here);
        assertTrue(output.contains("stuck"));
        assertFalse(output.contains("arrived"));
        verify(actor,never()).canNavigateTo(exit);
        verify(actor,never()).move(any(),anyDouble());
    }

    @Test
    void routeSearchCanYieldWithoutRestartingNavigation() {
        setUp(0,List.of("walk:10 64 0", "listen:yes -> done"));
        BotActor.RouteSearch search = mock(BotActor.RouteSearch.class);
        when(actor.findRoute(any())).thenReturn(search);
        when(search.advance()).thenReturn(null).thenReturn(null).thenReturn(List.of());
        for(int i=0;i<13;i++) session.tick(here);
        clearInvocations(actor);
        session.tick(here);
        session.tick(here);
        verify(actor,never()).move(any(),anyDouble());
        session.tick(here);
        assertTrue(output.contains("stuck"));
    }

    @Test
    void doesNotArriveOnTheFloorBelowTheDestination() {
        setUp(0,List.of("walk:0 66 0", "say:arrived"));
        for(int i=0;i<5;i++) session.tick(here);
        assertFalse(output.contains("arrived"));
    }

    @Test
    void unreachableRecoveryCandidatesFallBackToPromptAndDoNotAdvanceWalk() {
        setUp(0,List.of("walk:10 64 0", "say:arrived", "listen:yes -> done"));
        when(actor.findRoute(any())).thenReturn(() -> List.of(new Location(world,-4,65,0)));
        for(int i=0;i<45;i++) session.tick(here);
        assertTrue(output.contains("stuck"));
        assertFalse(output.contains("arrived"));
        verify(actor,times(1)).canNavigateTo(any());
    }

    @Test
    void recoveryStopsWhenDismissed() {
        setUp(0,List.of("walk:10 64 0", "listen:yes -> done"));
        when(actor.findRoute(any())).thenReturn(() -> List.of(new Location(world,-4,65,0)));
        for(int i=0;i<13;i++) session.tick(here);
        session.input("bye");
        clearInvocations(actor);
        session.tick(here);
        verify(actor,never()).canNavigateTo(any());
        verify(actor,never()).move(any(),anyDouble());
        assertTrue(session.closed());
    }

    @Test
    void scanningAnnouncementCooldownSurvivesRetry() {
        setUp(0,List.of("walk:10 64 0", "listen:yes -> done"));
        when(actor.findRoute(any())).thenReturn(() -> List.of(new Location(world,-4,65,0)));
        for(int i=0;i<45;i++) session.tick(here);
        assertEquals(1,output.stream().filter("scanning"::equals).count());
        session.input("retry");
        for(int i=0;i<45;i++) session.tick(here);
        assertEquals(1,output.stream().filter("scanning"::equals).count());
        // Wait beyond the cooldown before starting another recovery attempt.
        for(int i=0;i<80;i++) session.tick(here);
        session.input("retry");
        for(int i=0;i<45;i++) session.tick(here);
        assertEquals(2,output.stream().filter("scanning"::equals).count());
    }

    @Test
    void silentCloseSuppressesFarewellAndOnlyClosesOnce() {
        session.close(false);
        session.close();
        assertTrue(session.closed());
        assertFalse(output.contains("farewell"));
        verify(actor,times(1)).close();
    }

    @Test
    void acceptsArrivalWithinThreeBlocks() {
        session.tick(here);
        session.tick(here);
        session.tick(here);
        here=new Location(world,7.5,64,0);
        for(int i=0;i<45;i++) session.tick(here);
        assertFalse(output.contains("stuck"));
        session.input("yes");
        session.tick(here);
        assertTrue(session.closed());
    }

    @Test
    void quietReadingPauseDelaysNextActionAfterSpeech() {
        setUp(60);
        session.tick(here); // Speech starts at tick 5 and ends at tick 15.
        session.tick(here);
        session.tick(here);
        clearInvocations(actor);

        for(int i=0;i<11;i++) session.tick(here);
        verify(actor,never()).move(any(),anyDouble());
        verify(actor,never()).animate(anyString());

        session.tick(here); // Three seconds after speech ends.
        verify(actor).move(argThat(l->l.getX()==10),eq(0.9));
    }

    @Test
    void talkBlocksBeforeWalk() {
        session.tick(here);
        assertEquals(List.of("hello","talking"),output);
        verify(actor,never()).move(any(),anyDouble());

        session.tick(here);
        verify(actor,never()).move(any(),anyDouble());

        session.tick(here);
        verify(actor).move(argThat(l->l.getX()==10),eq(0.9));
    }

    @Test
    void walkBlocksUntilArrivalThenListenBranches() {
        session.tick(here);
        session.tick(here);
        session.tick(here);

        here=new Location(world,10,64,0);
        session.tick(here);

        assertFalse(session.closed());

        session.input("yes");
        session.tick(here);

        assertTrue(session.closed());
        verify(actor).close();
    }

    @Test
    void fallingBehindCancelsWalkAndRandomWaitingMessageIsShown() {
        session.tick(here);
        session.tick(here);
        session.tick(here);

        session.tick(new Location(world,11,64,0));

        verify(actor,atLeastOnce()).cancel();
        assertTrue(output.contains("wait"));
    }
}

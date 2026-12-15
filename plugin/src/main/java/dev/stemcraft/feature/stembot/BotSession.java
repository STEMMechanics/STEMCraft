package dev.stemcraft.feature.stembot;

import org.bukkit.Location;

import java.util.List;
import java.util.HashSet;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Main-thread STEMBot action interpreter.
 *
 * Blocking instructions:
 * - talk: waits for the returned speech duration
 * - sleep: waits the configured ticks
 * - walk: waits until Citizens reaches the target
 * - wave / point: briefly wait for the gesture
 * - listen: waits for matching private chat input
 */
public final class BotSession {
    private static final int STOPPED_NAVIGATION_TICKS = 10;
    private static final int STALLED_NAVIGATION_TICKS = 60;
    /** Main-thread output boundary; implementations own speech presentation and actor departure. */
    public interface Output {
        /** Send an immediate message without delaying the action interpreter. */
        void say(String text);
        /** Speak a message and return the number of ticks before the next instruction may run. */
        int talk(String text);
        /** Bounded recovery diagnostics for the server log, separate from player chat. */
        default void navigationDiagnostic(String message) { }
        /**
         * Start a registered optional step. The provider may complete synchronously.
         * @param key namespaced provider key
         * @param completion receives verified success or provider failure on the server thread
         * @return non-null, idempotent cancellation callback
         */
        default Runnable await(String key, java.util.function.Consumer<Boolean> completion) {
            completion.accept(false);
            return () -> { };
        }
        /** Supply a guide when a step needs one; null leaves that instruction pending. */
        default BotActor spawn() { return null; }
        /** Called after the actor is attached, before the pending instruction executes. */
        default void spawned(BotSession session) { }
        /** Dispose of an actor, optionally after a presentation delay owned by the output. */
        default void depart(BotActor actor) { actor.close(); }
    }

    private enum WaitMode { NONE,SLEEP,TALK,WAVE,POINT,WALK,LISTEN,AWAIT,STUCK }

    private final BotScript script;
    private BotActor actor;
    private final String world;
    private final Output output;

    private String action;
    private int pc;
    private int age;
    private int idle;
    private int waitUntil;
    private int nextGesture;
    private double speed;
    private double walkSpeed;
    private WaitMode waitMode=WaitMode.NONE;
    private List<BotScript.ListenRoute> listening=List.of();
    private Location walkTarget;
    private Location talkTarget;
    private Location progress;
    private Location recoveryTarget;
    private BotActor.RouteSearch routeSearch;
    private List<Location> routeWaypoints;
    private int routeWaypointIndex;
    private int recoveryAttempts;
    private int nextScanningMessage;
    private int lastProgress;
    private int navigationStarted = -1;
    private boolean playerBehind;
    private volatile boolean controlled;
    private boolean following;
    private boolean trackingPlayer=true;
    private boolean waitForPlayer;
    private int followTicks;
    private volatile boolean closed;
    private volatile boolean chatEngaged=true;
    private int awayTicks;
    private long speechRevision;
    private long callbackRevision;
    private Runnable cancelCallback = () -> { };

    /** Create a session at a validated action (null starts external control); tick and input must run on the server thread. */
    public BotSession(
        BotScript script,
        BotActor actor,
        String world,
        String initialAction,
        Output output
    ) {
        this(script,Objects.requireNonNull(actor),world,initialAction,output,false);
    }

    /** Start without an NPC; actor and reply instructions request one from the output when reached. */
    public static BotSession noSpawn(BotScript script,String world,String action,Output output) {
        return new BotSession(script,null,world,Objects.requireNonNull(action),output,true);
    }

    private BotSession(BotScript script,BotActor actor,String world,String initialAction,Output output,boolean noSpawn) {
        this.script=script;
        this.actor=actor;
        this.world=world;
        this.output=output;
        this.speed=script.defaultSpeed();
        chatEngaged=!noSpawn;
        if(initialAction == null) controlled=true;
        else jumpTo(initialAction);
    }

    /** External callers own controlled dialogue; script input cannot interrupt it. */
    public boolean controlled() { return controlled&&!closed; }

    public void follow(boolean enabled) {
        if(!controlled()) return;
        resetRecovery();
        walkTarget=null;
        waitMode=WaitMode.NONE;
        playerBehind=false;
        following=enabled;
        actor.cancel();
    }

    public void trackPlayer(boolean enabled) {
        if(controlled()) trackingPlayer=enabled;
    }

    public boolean move(Location destination,boolean waitForPlayer) {
        if(!controlled()||destination==null||destination.getWorld()==null
            ||!world.equals(destination.getWorld().getName())
            ||!Double.isFinite(destination.getX())||!Double.isFinite(destination.getY())
            ||!Double.isFinite(destination.getZ())) return false;
        follow(false);
        this.waitForPlayer=waitForPlayer;
        walkTarget=destination.clone();
        walkSpeed=speed;
        waitMode=WaitMode.WALK;
        resetWalkProgress();
        return true;
    }

    public boolean teleport(Location destination) {
        if(!controlled()||destination==null||destination.getWorld()==null
            ||!world.equals(destination.getWorld().getName())
            ||!Double.isFinite(destination.getX())||!Double.isFinite(destination.getY())
            ||!Double.isFinite(destination.getZ())||!Float.isFinite(destination.getYaw())
            ||!Float.isFinite(destination.getPitch())) return false;
        follow(false);
        return actor.teleport(destination.clone());
    }

    public void releaseControl(String actionName) {
        if(!controlled()) return;
        follow(false);
        controlled=false;
        idle=0;
        speechRevision++;
        actor.cancel();
        if(actionName==null) close(false);
        else jumpTo(actionName);
    }

    /** @return the private actor, or null for a no-spawn help topic */
    public BotActor actor() { return actor; }
    /** @return whether the session has terminated and no longer accepts input */
    public boolean closed() { return closed; }
    /** @return whether nearby ordinary chat should currently route to the guide */
    public boolean chatEngaged() { return chatEngaged&&!closed; }
    /** @return current script action identifier */
    public String action() { return action; }
    /** @return revision used to reject speech queued before an interruption */
    public long speechRevision() { return speechRevision; }

    /** Recognise dismissal phrases independently of the current action or wait mode. */
    public static boolean isDismissal(String text) {
        return text.trim().matches("(?i)(?:please\\s+)?(?:bye|goodbye|good bye|close|exit|stop|cancel|go away|leave me alone)(?:\\s+please)?[.!?]*");
    }

    /** Route a private player reply, allowing recognised topics to interrupt an active action. */
    public void input(String text) {
        if(controlled||!chatEngaged()) return;
        idle=0;

        String input=text.trim();
        if(isDismissal(input)) {
            close();
            return;
        }

        if(waitMode==WaitMode.AWAIT && input.matches("(?i)(skip|later|not now)[.!]?")) {
            jumpTo(listening.get(1).target());
            return;
        }

        if(waitMode==WaitMode.STUCK) {
            if(input.matches("(?i)(?:retry|try again)[.!]?")) {
                waitMode=WaitMode.WALK;
                resetRecovery();
                resetWalkProgress();
                return;
            }
            if(input.matches("(?i)(?:yes|yep|continue|resume|ready|skip)[.!]?")) {
                walkTarget=null;
                progress=null;
                waitMode=WaitMode.NONE;
                return;
            }
            if(input.matches("(?i)(?:no|nope|bye|close|exit)[.!]?")) {
                close();
            }
            if(closed) return;
        }

        for(BotScript.ListenRoute route:replyRoutes()) {
            if(!route.matches(input)) continue;
            replyTo(route.target());
            return;
        }
        if(waitMode==WaitMode.STUCK) stuckPrompt();
    }

    private void replyTo(String target) {
        speechRevision++;
        actor.cancel();
        walkTarget=null;
        progress=null;
        playerBehind=false;
        listening=List.of();
        waitMode=WaitMode.NONE;
        if(target.equalsIgnoreCase("close")||target.equalsIgnoreCase("end")) close();
        else jumpTo(target);
    }

    /** Find the upcoming reply prompt without executing its intervening actions. */
    private List<BotScript.ListenRoute> replyRoutes() {
        if(waitMode==WaitMode.LISTEN) return listening;
        String nextAction=action;
        int nextPc=pc;
        var visited=new HashSet<String>();
        while(visited.add(nextAction+":"+nextPc)) {
            var program=script.actions().get(nextAction);
            if(program==null||nextPc>=program.size()) return List.of();
            var instruction=program.get(nextPc++);
            switch(instruction.op()) {
                case LISTEN -> { return instruction.routes(); }
                case ACTION -> { nextAction=instruction.text(); nextPc=0; }
                case REQUIRE_WORLD -> {
                    if(!instruction.matchesWorld(actor.location().getWorld())) {
                        nextAction=instruction.routes().getFirst().target();
                        if(nextAction.equalsIgnoreCase("close")||nextAction.equalsIgnoreCase("end")) return List.of();
                        nextPc=0;
                    }
                }
                case END,CLOSE -> { return List.of(); }
                default -> { }
            }
        }
        return List.of();
    }

    /** Advance one five-tick scheduler interval using the owner location for proximity and navigation checks. */
    public void tick(Location owner) {
        idle+=5;

        if(closed) return;

        if(actor==null) {
            if(owner.getWorld()==null||!owner.getWorld().getName().equals(world)
                ||idle>=script.idleSeconds()*20) {
                close(false);
                return;
            }
            age+=5;
            if(waitMode==WaitMode.SLEEP&&age<waitUntil) return;
            waitMode=WaitMode.NONE;
            run(owner);
            return;
        }

        if(!actor.valid()
            ||owner.getWorld()==null
            ||!owner.getWorld().getName().equals(world)) {
            close(chatEngaged);
            return;
        }

        if(controlled) {
            idle=0;
            age+=5;
            if(waitMode==WaitMode.WALK) {
                if(tickWalk(owner)) waitMode=WaitMode.NONE;
                return;
            }
            if(waitMode==WaitMode.STUCK) return;
            if(trackingPlayer) actor.lookAt(owner);
            followTicks-=5;
            if(following&&actor.location().distanceSquared(owner)>9) {
                if(followTicks<=0) {
                    actor.move(owner.clone(),speed);
                    followTicks=20;
                }
            } else if(actor.navigating()) actor.cancel();
            return;
        }

        if(idle>=script.idleSeconds()*20) {
            close(chatEngaged);
            return;
        }

        double distance=actor.location().distanceSquared(owner);
        if(chatEngaged&&distance>script.chat().disengageDistance()*script.chat().disengageDistance()) {
            chatEngaged=false;
            awayTicks=0;
            actor.cancel();
            output.say(script.chat().disengaged()
                .replace("{seconds}",Integer.toString(script.chat().awayTimeoutSeconds())));
        } else if(!chatEngaged&&distance<=script.chat().reengageDistance()*script.chat().reengageDistance()) {
            chatEngaged=true;
            awayTicks=0;
            idle=0;
            if(waitMode==WaitMode.WALK) resetWalkProgress();
            output.say(script.chat().reengaged());
        }

        if(!chatEngaged) {
            awayTicks+=5;
            if(awayTicks>=script.chat().awayTimeoutSeconds()*20) close(false);
            return;
        }

        // Freeze script timers while away, but keep the cleanup timer running.
        age+=5;

        switch(waitMode) {
            case SLEEP -> {
                if(age>=waitUntil) waitMode=WaitMode.NONE;
                else return;
            }
            case TALK -> {
                if(age>=waitUntil) {
                    waitMode=WaitMode.SLEEP;
                    waitUntil=age+script.speech().postDelayTicks();
                    if(script.speech().postDelayTicks()>0) return;
                    waitMode=WaitMode.NONE;
                    break;
                }
                animateTalk(owner);
                return;
            }
            case WAVE -> {
                animateWave(owner);
                if(age>=waitUntil) waitMode=WaitMode.NONE;
                else return;
            }
            case POINT -> {
                if(age>=waitUntil) waitMode=WaitMode.NONE;
                else return;
            }
            case WALK -> {
                if(!tickWalk(owner)) return;
                waitMode=WaitMode.NONE;
            }
            case AWAIT -> {
                if(age < waitUntil) return;
                jumpTo(listening.get(1).target());
            }
            case LISTEN,STUCK -> {
                return;
            }
            case NONE -> {}
        }

        run(owner);
    }

    private void run(Location owner) {
        int guard=0;

        while(!closed&&waitMode==WaitMode.NONE&&guard++<64) {
            List<BotScript.Instruction> program=script.actions().get(action);
            if(program==null)
                throw new IllegalStateException("Unknown STEMBot action: "+action);

            if(pc>=program.size()) {
                close();
                return;
            }

            BotScript.Instruction instruction=program.get(pc);

            if(actor==null&&instruction.requiresActor()) {
                BotActor appearing=output.spawn();
                if(closed) {
                    if(appearing!=null) appearing.close();
                    return;
                }
                if(appearing==null) return;
                actor=appearing;
                chatEngaged=true;
                awayTicks=0;
                idle=0;
                try {
                    output.spawned(this);
                } catch(RuntimeException error) {
                    close(false);
                    throw error;
                }
            }
            pc++;

            if(actor==null) {
                runNoSpawn(instruction,owner);
                continue;
            }

            switch(instruction.op()) {
                case SAY -> output.say(instruction.text());

                case TALK -> {
                    talkTarget=null;
                    int duration=Math.max(1,output.talk(instruction.text()));
                    waitMode=WaitMode.TALK;
                    waitUntil=age+duration;
                    nextGesture=age;
                }

                case REQUIRE_WORLD -> {
                    if(!instruction.matchesWorld(owner.getWorld())) {
                        String fallback=instruction.routes().getFirst().target();
                        if(fallback.equalsIgnoreCase("close")||fallback.equalsIgnoreCase("end")) close();
                        else jumpTo(fallback);
                    }
                }

                case EXIT_REGION -> {
                    var advice=script.regionGuide().advise(instruction.text(),owner);
                    var route=advice.route();
                    talkTarget=route==null?null:new Location(owner.getWorld(),route.x(),owner.getY()+1.4,route.z());
                    int duration=Math.max(1,output.talk(advice.message()));
                    waitMode=WaitMode.TALK;
                    waitUntil=age+duration;
                    nextGesture=age;
                    animateTalk(owner);
                }

                case SLEEP -> {
                    waitMode=WaitMode.SLEEP;
                    waitUntil=age+instruction.ticks();
                }

                case SPEED -> speed=instruction.number();

                case WALK -> {
                    resetRecovery();
                    walkTarget=new Location(
                        owner.getWorld(),
                        instruction.x(),
                        instruction.y(),
                        instruction.z()
                    );

                    walkSpeed=instruction.number()>0
                        ?instruction.number()
                        :speed;

                    waitMode=WaitMode.WALK;
                    resetWalkProgress();

                    if(!tickWalk(owner)) return;
                    waitMode=WaitMode.NONE;
                }

                case LOOK -> {
                    if("player".equals(instruction.text()))
                        actor.lookAt(owner.clone().add(0,1.4,0));
                    else
                        actor.lookAt(new Location(
                            owner.getWorld(),
                            instruction.x(),
                            instruction.y(),
                            instruction.z()
                        ));
                }

                case POINT -> {
                    Location target="player".equals(instruction.text())
                        ?owner.clone().add(0,1.2,0)
                        :new Location(
                            owner.getWorld(),
                            instruction.x(),
                            instruction.y(),
                            instruction.z()
                        );

                    actor.lookAt(target);
                    actor.animate("ARM_SWING");
                    waitMode=WaitMode.POINT;
                    waitUntil=age+12;
                }

                case WAVE -> {
                    actor.lookAt(owner.clone().add(0,1.4,0));
                    actor.animate("ARM_SWING");
                    waitMode=WaitMode.WAVE;
                    waitUntil=age+22;
                    nextGesture=age+7;
                }

                case SNEAK -> actor.sneak(true);
                case STAND -> actor.sneak(false);

                case ACTION -> jumpTo(instruction.text());

                case AWAIT -> await(instruction);

                case LISTEN -> {
                    listening=instruction.routes();
                    waitMode=WaitMode.LISTEN;
                }

                case END,CLOSE -> close();
            }
        }

        if(guard>=64)
            throw new IllegalStateException(
                "STEMBot action loop exceeded 64 immediate instructions; check action:"+action);
    }

    private void runNoSpawn(BotScript.Instruction instruction,Location owner) {
        switch(instruction.op()) {
            case SAY,TALK -> output.say(instruction.text());
            case EXIT_REGION -> output.say(script.regionGuide().advise(instruction.text(),owner).message());
            case REQUIRE_WORLD -> {
                if(!instruction.matchesWorld(owner.getWorld())) {
                    String fallback=instruction.routes().getFirst().target();
                    if(fallback.equalsIgnoreCase("end")||fallback.equalsIgnoreCase("close")) close(false);
                    else jumpTo(fallback);
                }
            }
            case ACTION -> jumpTo(instruction.text());
            case SPEED -> speed=instruction.number();
            case SLEEP -> {
                waitMode=WaitMode.SLEEP;
                waitUntil=age+instruction.ticks();
            }
            case END,CLOSE -> close(false);
            default -> throw new IllegalStateException("STEMBot no-spawn topic cannot use "+instruction.op());
        }
    }

    /**
     * @return true when the walk has completed.
     */
    private boolean tickWalk(Location owner) {
        if(walkTarget==null)
            throw new IllegalStateException("STEMBot WALK state has no target");

        Location here=actor.location();

        double playerDistance=here.distanceSquared(owner);
        double waitDistance=script.waitDistance();
        double resumeDistance=script.resumeDistance();

        if((!controlled||waitForPlayer)&&!playerBehind&&playerDistance>waitDistance*waitDistance) {
            playerBehind=true;
            actor.cancel();

            for(String line:script.randomSystemMessage(script.waiting()))
                output.say(line);

            return false;
        }

        if(playerBehind) {
            if(playerDistance>resumeDistance*resumeDistance)
                return false;

            playerBehind=false;
            resetWalkProgress();
        }

        if(Math.abs(here.getY() - walkTarget.getY()) <= .6
            && here.distanceSquared(walkTarget)<=script.arrivalDistance()*script.arrivalDistance()) {
            actor.cancel();
            resetRecovery();
            walkTarget=null;
            progress=null;
            return true;
        }

        // Reach the tread and centre of a corner before handing off to the next flight.
        // A loose arrival radius can cancel the climb while still on the lower half-step.
        if(recoveryTarget != null && Math.abs(here.getY() - recoveryTarget.getY()) <= .2
            && here.distanceSquared(recoveryTarget) <= .09) {
            recoveryTarget = null;
            resetWalkProgress();
        }

        boolean routeFailed = false;
        if(routeSearch != null) {
            routeWaypoints = routeSearch.advance();
            if(routeWaypoints == null) return false;
            navigationDiagnostic("search finished: " + routeWaypoints.size() + " waypoints; " + routeSearch.diagnostics());
            routeSearch = null;
            routeWaypointIndex = 0;
            if(routeWaypoints.isEmpty()) {
                routeWaypoints = null;
                recoveryAttempts = 3;
                routeFailed = true;
            }
        }

        if(recoveryTarget == null && routeWaypoints != null) {
            if(routeWaypointIndex < routeWaypoints.size()) {
                Location candidate = routeWaypoints.get(routeWaypointIndex++);
                // Never skip an unreachable segment: it may be the only staircase out.
                if(actor.canNavigateTo(candidate)) {
                    recoveryTarget = candidate;
                    resetWalkProgress();
                    if(routeWaypointIndex == 1) navigationDiagnostic("following first waypoint using direct movement");
                    startNavigation(candidate);
                    return false;
                }
                recoveryAttempts = 3;
                navigationDiagnostic("Citizens rejected waypoint " + routeWaypointIndex + "/" + routeWaypoints.size()
                    + " at " + position(candidate));
                routeFailed = true;
            }
            routeWaypoints = null;
        }

        if(progress==null||here.distanceSquared(progress)>.5) {
            progress=here.clone();
            lastProgress=age;
        }

        boolean stoppedShort = navigationStarted >= 0 && age-navigationStarted >= STOPPED_NAVIGATION_TICKS
            && !actor.navigating();
        if(routeFailed || stoppedShort || age-lastProgress>=STALLED_NAVIGATION_TICKS) {
            if(!routeFailed) navigationDiagnostic(stoppedShort ? "Citizens stopped short" : "no movement for 3 seconds");
            actor.cancel();
            if(recoveryAttempts < 3) {
                recoveryTarget = null;
                routeWaypoints = null;
                routeSearch = actor.findRoute(walkTarget);
                recoveryAttempts++;
                navigationStarted = -1;
                navigationDiagnostic("starting route search " + recoveryAttempts + "/3");
                if(age >= nextScanningMessage) {
                    for(String line:script.randomSystemMessage(script.scanning())) output.say(line);
                    nextScanningMessage = age + script.scanningCooldownSeconds() * 20;
                }
                return false;
            }
            waitMode=WaitMode.STUCK;

            if(controlled) {
                output.say("I could not reach that destination.");
                return false;
            }
            for(String line:script.randomSystemMessage(script.stuck()))
                output.say(line.replace("{action}",action)
                    .replace("{world}",world)
                    .replace("{target}",walkTarget.getBlockX()+" "+walkTarget.getBlockY()+" "+walkTarget.getBlockZ()));

            stuckPrompt();

            return false;
        }

        if(navigationStarted < 0) {
            startNavigation(recoveryTarget == null ? walkTarget : recoveryTarget);
        }

        return false;
    }

    private void startNavigation(Location target) {
        navigationStarted = age;
        if(recoveryTarget != null) actor.moveWaypoint(target, walkSpeed);
        else actor.move(target, walkSpeed);
    }

    private void navigationDiagnostic(String reason) {
        output.navigationDiagnostic("action=" + action + " world=" + world + " " + reason
            + "; bot=" + position(actor.location()) + "; destination=" + position(walkTarget)
            + "; waypoint=" + position(recoveryTarget) + " (" + routeWaypointIndex + "/"
            + (routeWaypoints == null ? 0 : routeWaypoints.size()) + ")");
    }

    private static String position(Location location) {
        return location == null ? "none" : String.format(java.util.Locale.ROOT, "%.2f,%.2f,%.2f",
            location.getX(), location.getY(), location.getZ());
    }

    private void animateTalk(Location owner) {
        if(age<nextGesture) return;

        actor.lookAt(talkTarget==null?owner.clone().add(0,1.4,0):talkTarget.clone());

        // Mostly main-hand movement, occasionally off-hand, to avoid a rigid repeated wave.
        actor.animate(ThreadLocalRandom.current().nextInt(4)==0
            ?"ARM_SWING_OFFHAND"
            :"ARM_SWING");

        nextGesture=age+ThreadLocalRandom.current().nextInt(
            script.speech().talkGestureMinTicks(),
            script.speech().talkGestureMaxTicks()+1
        );
    }

    private void stuckPrompt() {
        boolean more=pc<script.actions().get(action).size();
        output.say(more
            ?":chat_bubble: &eShall we carry on from here? Reply continue to skip this walk, retry to try it again, or bye to finish."
            :":chat_bubble: &eThis was my last step. Reply retry to try again, or bye to finish.");
    }

    private void animateWave(Location owner) {
        actor.lookAt(owner.clone().add(0,1.4,0));

        if(age>=nextGesture&&age<waitUntil) {
            actor.animate("ARM_SWING");
            nextGesture=age+7;
        }
    }

    private void resetWalkProgress() {
        actor.cancel();
        navigationStarted = -1;
        progress=null;
        lastProgress=age;
    }

    private void resetRecovery() {
        recoveryTarget = null;
        routeWaypoints = null;
        routeWaypointIndex = 0;
        recoveryAttempts = 0;
        routeSearch = null;
    }

    private void cancelCallback() {
        callbackRevision++;
        Runnable cancel = cancelCallback;
        cancelCallback = () -> { };
        cancel.run();
    }

    private void await(BotScript.Instruction instruction) {
        cancelCallback();
        long revision = callbackRevision;
        listening = instruction.routes();
        waitMode = WaitMode.AWAIT;
        waitUntil = age + instruction.ticks();
        Runnable cancellation = output.await(instruction.text(), success -> {
            if (closed || revision != callbackRevision || waitMode != WaitMode.AWAIT) return;
            idle = 0;
            jumpTo(instruction.routes().get(success ? 0 : 1).target());
        });
        if (revision == callbackRevision && waitMode == WaitMode.AWAIT) cancelCallback = cancellation;
        else cancellation.run(); // Includes providers that complete synchronously.
    }

    private void jumpTo(String target) {
        if(!script.actions().containsKey(target))
            throw new IllegalStateException("Unknown STEMBot action: "+target);

        cancelCallback();
        action=target;
        pc=0;
        talkTarget=null;
        waitMode=WaitMode.NONE;
        listening=List.of();
    }

    /** End the session with its configured farewell. Idempotent. */
    public void close() {
        close(true);
    }

    /** End the session, optionally suppressing farewell when replacing the guide elsewhere. */
    public void close(boolean farewell) {
        if(closed) return;
        closed=true;
        resetRecovery();
        speechRevision++;
        cancelCallback();

        if(actor==null) return;

        try {
            actor.cancel();
            actor.sneak(false);
        } finally {
            try {
                output.depart(actor);
            } finally {
                if(farewell)
                    for(String line:script.farewell())
                        output.say(line);
            }
        }
    }
}

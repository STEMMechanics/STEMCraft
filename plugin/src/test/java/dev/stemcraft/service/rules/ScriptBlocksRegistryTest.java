package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.rules.RulesService;
import dev.stemcraft.api.service.rules.ScriptAction;
import dev.stemcraft.api.service.rules.ScriptContext;
import dev.stemcraft.api.service.rules.ScriptEvent;
import dev.stemcraft.api.service.rules.ScriptHat;
import dev.stemcraft.api.service.rules.ScriptInput;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;

import static org.junit.jupiter.api.Assertions.*;

class ScriptBlocksRegistryTest {
    private static final ScriptContext NPC = new ScriptContext("citizens:npc", "10", Set.of("citizens:npc"));
    private static final ScriptContext ITEM = new ScriptContext(ScriptContext.ITEM, "emerald", Set.of());
    private static final String CLICK = "citizens:right-click";
    private static final String SAY = "citizens:say";
    private static final List<ScriptInput> INPUTS = List.of(ScriptInput.text("message", "Message"));

    @Test
    void locationOfReadsTheConnectedObjectsAndRetainsWorldIdentity() {
        var first = java.util.UUID.randomUUID();
        var second = java.util.UUID.randomUUID();
        var point = new RulePositions.Point(2,70,4,first);
        assertEquals(first,point.offset(1,0,0).world());
        assertFalse(point.samePosition(new RulePositions.Point(2,70,4,second)));

        var received = new ArrayList<String>();
        var engine = new ConsumableScriptInterpreter<String>(new ConsumableScriptInterpreter.Host<>() {
            public void timer(String owner,int seconds,int every,List<dev.stemcraft.api.service.rules.RuleBlock> body) {}
            public void mining(String owner,int seconds,List<dev.stemcraft.api.service.rules.RuleBlock> body) {}
            public Iterable<String> nearby(String owner,int radius) { return List.of(); }
            public boolean hurt(String player) { return false; }
            public void heal(String player,int hearts) {}
            public RulePositions.Point position(String player) { return "owner".equals(player) ? point : new RulePositions.Point(0,64,0); }
            public void message(String player,String text) { received.add(text); }
        });
        var available = Map.of("player","player","block","block","mob","mob","tool","tool");
        var raw = java.util.stream.Stream.of("owner","block","tool","mob").map(object ->
            Map.of("type","say","message",Map.of("kind","number","value",
                Map.of("reporter","coordinate","axis","y","position",Map.of("kind","location-of","object",object)))))
            .toList();
        var rules = ConsumableScriptBlocks.sharedBody(raw,available,(id,args) -> fail());
        var values = new ConsumableScriptInterpreter.EventValues<String>(Map.of(),null,null,null,new RuleVariables(),
            Map.of("block-location",new org.bukkit.Location(null,1,71,2),
                   "tool-location",new org.bukkit.Location(null,2,72,3),
                   "mob-location",new org.bukkit.Location(null,3,73,4)));
        engine.runEvent(rules,"owner",values);
        assertEquals(List.of("70","71","72","73"),received);
        assertThrows(IllegalArgumentException.class,
            () -> ConsumableScriptBlocks.sharedBody(raw,Map.of("player","player"),(id,args)->fail()));
    }

    @Test
    void typedDialogueAcceptsLegacyAndRendersExplicitNpcReporters() {
        var context = new ScriptContext("citizens:npc","npc",Set.of("npc","player"));
        var registry = new ScriptBlocksRegistry();
        var last = new java.util.concurrent.atomic.AtomicReference<Map<String,Object>>();
        registry.register(new ScriptAction() {
            public String id() { return SAY; }
            public String label() { return "Make"; }
            public List<ScriptInput> inputs() { return List.of(ScriptInput.npc("npc","NPC"),
                ScriptInput.message("message","say",160),ScriptInput.player("player","to")); }
            public boolean supports(ScriptContext ctx,String event) { return ctx.equals(context) && CLICK.equals(event); }
            public void run(ScriptEvent event,Map<String,Object> args) { last.set(args); }
        });
        var clicked = new Object();
        var player = org.mockito.Mockito.mock(org.bukkit.entity.Player.class);
        registry.execute(SAY,new ScriptEvent(context,CLICK,Map.of("npc",clicked,"player",player)),Map.of("message","Hello"));
        assertEquals(Map.of("npc",clicked,"player",player,"message","Hello"),last.get());
        assertThrows(IllegalArgumentException.class,() -> registry.validate(SAY,context,CLICK,
            Map.of("npc","npc","message","missing recipient")));
        var name = Map.of("property","name","kind","npc");
        var program = registry.compileShared(List.of(
            Map.of("type",SAY,"npc","npc","message",name,"player","owner"),
            Map.of("type","say","message",Map.of("kind","number","value",
                Map.of("reporter","coordinate","axis","y","position",Map.of("kind","location-of","object","npc"))))
        ),context,CLICK);
        var received = new ArrayList<String>();
        var engine = new ConsumableScriptInterpreter<String>(new ConsumableScriptInterpreter.Host<>() {
            public void timer(String owner,int seconds,int every,List<dev.stemcraft.api.service.rules.RuleBlock> body) { }
            public void mining(String owner,int seconds,List<dev.stemcraft.api.service.rules.RuleBlock> body) { }
            public Iterable<String> nearby(String owner,int radius) { return List.of(); }
            public boolean hurt(String player) { return false; }
            public void heal(String player,int hearts) { }
            public void message(String player,String text) { received.add(text); }
        },(rule,current,text) -> received.add(text.apply(rule.args().get("message"))));
        var values = new ConsumableScriptInterpreter.EventValues<String>(Map.of(),null,null,null,new RuleVariables(),
            Map.of("npc-name","Guide","npc-location",new org.bukkit.Location(null,1,72,3)));
        engine.runEvent(program,"clicker",values);
        assertEquals(List.of("Guide","72"),received);
    }

    @Test
    void sharedNpcBodyComposesCoreBlocksWithExtensionsWithoutInventingEventValues() {
        var registry = new ScriptBlocksRegistry();
        assertTrue(registry.register(npcOnly(SAY, INPUTS, (event, args) -> {})));
        var extension = Map.of("type",SAY,"message","late");
        var core = Map.of("type","if-expression","test",Map.of("op","number-compare","relation","gt",
                "left",Map.of("reporter","world-time","world","minecraft:overworld"),"right",6000),
            "children",List.of(extension),
            "otherwise",List.of(Map.of("type","tell","recipients",Map.of("kind","online-players"),"message","early")));
        assertEquals(List.of("NPC_CLICK"),registry.sharedCatalogue("NPC_CLICK").stream()
            .filter(block -> "set-player-list".equals(block.get("id"))).findFirst().orElseThrow().get("contexts"));
        assertFalse(registry.sharedCatalogue("NPC_CLICK").stream().anyMatch(block -> "event".equals(block.get("category"))));
        var compiled = registry.compileShared(List.of(core),NPC,CLICK);
        assertEquals(SAY,compiled.getFirst().children().getFirst().type());
        assertEquals("tell",compiled.getFirst().otherwise().getFirst().type());
        Map<?,?> parsed = (Map<?,?>) compiled.getFirst().args().get("test");
        assertEquals("minecraft:overworld",((Map<?,?>)parsed.get("left")).get("world"));
        var log = new ArrayList<String>();
        var hour = new java.util.concurrent.atomic.AtomicInteger(10000);
        var engine = new ConsumableScriptInterpreter<String>(new ConsumableScriptInterpreter.Host<>() {
            public void timer(String owner,int seconds,int every,List<dev.stemcraft.api.service.rules.RuleBlock> body) { }
            public void mining(String owner,int seconds,List<dev.stemcraft.api.service.rules.RuleBlock> body) { }
            public Iterable<String> nearby(String owner,int radius) { return List.of(); }
            public Iterable<String> onlinePlayers() { return List.of("Casey"); }
            public String playerName(String player) { return player; }
            public double namedWorldTime(String world) { assertEquals("minecraft:overworld",world); return hour.get(); }
            public boolean hurt(String player) { return false; }
            public void heal(String player,int hearts) { }
            public void message(String player,String text) { log.add(player + ":" + text); }
        }, block -> log.add(block.type()+":"+block.text("message")));
        engine.runEvent(compiled,"actor",Map.of());
        hour.set(0);
        engine.runEvent(compiled,"actor",Map.of());
        assertEquals(List.of("citizens:say:late","Casey:early"),log);
        var online = Map.of("type","if-expression","test",Map.of("op","is-player-online","name","casey"),
            "children",List.of(extension));
        engine.runEvent(registry.compileShared(List.of(online),NPC,CLICK),"actor",Map.of());
        assertEquals("citizens:say:late",log.getLast());
        assertThrows(IllegalArgumentException.class,() -> registry.validateShared(List.of(core),ITEM,"item-use"));
        assertThrows(IllegalArgumentException.class,() -> registry.validateShared(
            List.of(Map.of("type","multiply-drops","factor",2)),NPC,CLICK));
    }

    @Test
    void paletteIncludesOnlyEventsSuppliedByHostAndAllowedForContext() {
        var registry = new ScriptBlocksRegistry();
        assertTrue(registry.register(npcOnly(SAY, INPUTS, (event, args) -> {})));
        var click = new ScriptHat(CLICK, "NPC right-click", "", "NPC_CLICK",
            Map.of("npc", "NPC"), Set.of("citizens:npc"));
        var use = new ScriptHat("item-use", "Item use", "", "ITEM_USE", Map.of(), Set.of(ScriptContext.ITEM));
        var generic = new ScriptHat("timer", "Timer", "", "TIMER", Map.of(), Set.of());

        assertEquals(List.of("item-use", "timer"), registry.eventCatalogue(ITEM, "ROOT", List.of(click, use, generic))
            .stream().map(block -> block.get("id")).toList());
        assertEquals(List.of(CLICK, "timer", SAY), registry.eventCatalogue(NPC, "ROOT", List.of(click, use, generic))
            .stream().map(block -> block.get("id")).toList());
        assertEquals(List.of(), registry.eventCatalogue(NPC, "ROOT", List.of(use)));
        assertThrows(IllegalArgumentException.class, () -> registry.eventCatalogue(NPC, "ROOT", List.of(click, click)));
    }

    @Test
    void idsCannotCollideOrBeUnregisteredByAnImpostor() {
        var registry = new ScriptBlocksRegistry();
        var action = npcOnly(SAY, INPUTS, (event, args) -> {});
        var copy = npcOnly(SAY, INPUTS, (event, args) -> {});
        assertTrue(registry.register(action));
        assertFalse(registry.register(copy));
        assertFalse(registry.unregister(copy));
        assertEquals(List.of(action), registry.actions(NPC, CLICK));
        assertThrows(IllegalArgumentException.class, () ->
            registry.register(npcOnly("say", INPUTS, (event, args) -> {})));
        assertThrows(IllegalArgumentException.class, () ->
            registry.register(npcOnly("citizens:duplicate", List.of(INPUTS.getFirst(), INPUTS.getFirst()),
                (event, args) -> {})));
        assertTrue(registry.unregister(action));
        assertTrue(registry.register(copy));
        registry.clear();
        assertTrue(registry.actions(NPC, CLICK).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> registry.execute(SAY, new ScriptEvent(NPC, CLICK, Map.of()),
            Map.of("message", "Hello")));
    }

    @Test
    void catalogueAndExecutionCheckTrustedContextSeparatelyAndValidateText() {
        var registry = new ScriptBlocksRegistry();
        var values = new HashMap<String, Object>();
        values.put("player", "Visitor");
        var capabilities = new HashSet<String>(Set.of("citizens:npc"));
        var context = new ScriptContext("citizens:npc", "10", capabilities);
        var event = new ScriptEvent(context, CLICK, values);
        capabilities.clear();
        values.clear();
        assertEquals("Visitor", event.value("player", String.class).orElseThrow());
        assertTrue(event.value("player", Integer.class).isEmpty());
        assertEquals(Set.of("citizens:npc"), event.context().capabilities());
        var delivered = new AtomicReference<Map<String, Object>>();
        var action = npcOnly(SAY, new ArrayList<>(INPUTS), (runEvent, args) -> {
            assertSame(event, runEvent);
            delivered.set(args);
        });
        assertTrue(registry.register(action));
        action.inputs().clear(); // Registration owns a stable copy of the descriptor.
        assertTrue(registry.actions(ITEM, CLICK).isEmpty());
        assertTrue(registry.actions(NPC, "item-use").isEmpty());
        var descriptors = registry.catalogue(NPC, Map.of(CLICK, "npc-click", "item-use", "item"));
        assertEquals(1, descriptors.size());
        assertEquals(Map.of("id", SAY, "label", "Test action", "category", "action", "contexts", List.of("npc-click"),
            "fields", List.of(Map.of("id", "message", "label", "Message", "kind", "text", "initial", ""))),
            descriptors.getFirst());
        assertTrue(registry.catalogue(ITEM, Map.of(CLICK, "npc-click")).isEmpty());
        var args = new HashMap<String, Object>(Map.of("message", "Hello"));
        registry.validate(SAY, NPC, CLICK, args);
        assertNull(delivered.get()); // Validation must not execute addon actions.
        for (Map<String, Object> invalid : List.of(Map.<String, Object>of(), Map.<String, Object>of("message", " "),
                Map.<String, Object>of("message", 5), Map.<String, Object>of("message", "x".repeat(513)),
                Map.<String, Object>of("message", "Hello", "player", "forged"))) {
            assertThrows(IllegalArgumentException.class, () -> registry.validate(SAY, NPC, CLICK, invalid));
        }
        assertThrows(IllegalArgumentException.class, () ->
            registry.execute(SAY, new ScriptEvent(ITEM, CLICK, Map.of()), args));
        assertThrows(IllegalArgumentException.class, () ->
            registry.execute(SAY, new ScriptEvent(NPC, "item-use", Map.of()), args));
        assertNull(delivered.get());
        registry.execute(SAY, event, args);
        args.put("message", "Tampered");
        assertEquals(Map.of("message", "Hello"), delivered.get());
        assertThrows(UnsupportedOperationException.class, () -> delivered.get().put("message", "Changed"));
    }

    @Test
    void workspaceIsReusableAndDefaultsFailClosed() {
        var registry = new RulesServiceImpl(null, null).scriptBlocks();
        var field = registry.workspace("npc-script", null, List.of(Map.of("id", "root")),
            Map.of("root-type", "root", "root-context", "npc", "max-blocks", 12));
        assertEquals("rule-list", field.type());
        assertEquals("npc-script", field.name());
        assertEquals("[]", field.value());
        assertEquals("root", field.attributes().get("$root-type"));
        assertEquals("12", field.attributes().get("$max-blocks"));
        assertEquals("[{\"id\":\"root\"}]", field.attributes().get("$catalogue"));
        var unavailable = RulesService.UNAVAILABLE.scriptBlocks();
        assertTrue(unavailable.actions(NPC, CLICK).isEmpty());
        assertTrue(unavailable.catalogue(NPC, Map.of()).isEmpty());
        assertFalse(unavailable.register(npcOnly(SAY, INPUTS, (event, args) -> fail())));
        assertThrows(IllegalArgumentException.class, () -> unavailable.validate(SAY, NPC, CLICK, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> unavailable.execute(SAY, new ScriptEvent(NPC, CLICK, Map.of()), Map.of()));
        assertNotEquals("rule-list", unavailable.workspace("npc-script", null, List.of(), Map.of()).type());
    }

    private static Action npcOnly(String id, List<ScriptInput> inputs, BiConsumer<ScriptEvent, Map<String, Object>> run) {
        return new Action(id, "Test action", inputs,
            (context, event) -> CLICK.equals(event) && "citizens:npc".equals(context.targetKind())
                && context.capabilities().contains("citizens:npc"), run);
    }

    private record Action(String id, String label, List<ScriptInput> inputs,
                          BiPredicate<ScriptContext, String> scoped, BiConsumer<ScriptEvent, Map<String, Object>> action)
        implements ScriptAction {
        @Override public boolean supports(ScriptContext context, String eventId) { return scoped.test(context, eventId); }
        @Override public void run(ScriptEvent event, Map<String, Object> args) { action.accept(event, args); }
    }
}

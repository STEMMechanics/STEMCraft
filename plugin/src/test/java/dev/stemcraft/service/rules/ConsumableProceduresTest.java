package dev.stemcraft.service.rules;

import dev.stemcraft.api.service.rules.RuleBlock;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConsumableProceduresTest {
    @Test
    void expandsTwoCallsAndPreservesTheDefinitionAndCallIdsForReopening() {
        var raw = program(List.of(definition("greet", "Say hello", say("Hello"))), call("greet"), say("Then"), call("greet"));
        var compiled = ConsumableScriptBlocks.validate(raw).getFirst().children().getFirst().children();
        assertEquals(List.of("say", "say", "say"), compiled.stream().map(RuleBlock::type).toList());
        assertEquals(List.of("Hello", "Then", "Hello"), compiled.stream().map(block -> block.text("message")).toList());

        var item = new LinkedHashMap<String, Object>();
        ConsumableScriptBlocks.saveEditor(item, raw, 13);
        var editor = ConsumableScriptBlocks.editor(item.get("abilities"));
        assertTrue(editor.value().contains("Say hello"));
        assertTrue(editor.value().contains("call-procedure"));
        assertTrue(editor.value().contains("greet"));
        assertEquals("13", ConsumableScriptBlocks.duration(item.get("abilities")));
    }

    @Test
    void callsCannotCrossItemBoundariesOrRunWithMissingEventValues() {
        assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.validate(program(List.of(), call("greet"))));
        var scoped = definition("c", "Cancel", Map.of("type", "cancel-hit"));
        assertThrows(ConsumableScriptBlocks.InvalidContext.class,
            () -> ConsumableScriptBlocks.validate(program(List.of(scoped), call("c"))));
    }

    @Test
    void rejectsUnusedCyclesAndOversizedUnrolledPrograms() {
        var cycle = List.of(definition("a", "First", call("b")), definition("b", "Second", call("a")));
        var e = assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.validate(program(cycle, say("Hello"))));
        assertTrue(e.getMessage().contains("cannot call themselves"));
        var lots = List.of(definition("a", "First", call("b"), call("b"), call("b"), call("b"), call("b")),
            definition("b", "Second", say("1"), say("2"), say("3"), say("4"), say("5")));
        assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.validate(program(lots, call("a"))));
    }

    @Test
    void typedReturnIsAValueAndEachCallGetsItsOwnParameters() {
        var number = Map.of("kind","input","id","count","name","Count","type","number");
        var formal = Map.of("kind","procedure-parameter","id","count","use","number");
        var result = Map.of("kind","number","value",Map.of("reporter","arithmetic","operator","add","left",formal,"right",1));
        var definition = Map.<String,Object>of("id","next","name","Next","parts",List.of(
            Map.of("kind","label","text","Next value after"),number),"returnType","number","children",List.of(
                Map.of("type","return-procedure","value",result),say("Should not run")));
        var one = Map.of("kind","call-procedure","procedure","next","arguments",Map.of("count",Map.of("kind","number","value",1)));
        var two = Map.of("kind","call-procedure","procedure","next","use","number","arguments",Map.of("count",Map.of("kind","number","value",3)));
        var raw = program(List.of(definition),Map.of("type","say","message",one),Map.of("type","say","message",
            Map.of("kind","number","value",Map.of("reporter","arithmetic","operator","multiply","left",two,"right",2))));
        var messages = new ArrayList<String>();
        var interpreter = interpreter(messages);
        interpreter.run(ConsumableScriptBlocks.validate(raw),"Player","Player",false,ignored -> {});
        assertEquals(List.of("2","8"),messages);
        var item = new LinkedHashMap<String,Object>();
        ConsumableScriptBlocks.saveEditor(item,raw,20);
        var persisted = ConsumableScriptBlocks.editor(item.get("abilities")).value();
        for (String token : List.of("Next value after","returnType","procedure-parameter","call-procedure"))
            assertTrue(persisted.contains(token),token);
        assertFalse(persisted.contains("zzprocinput"));
    }

    @Test
    void rejectsWrongTypesMissingInputsAndParametersUsedOutsideTheirDefinition() {
        var definition = Map.<String,Object>of("id","echo","name","Echo","parts",List.of(
            Map.of("kind","input","id","message","name","Message","type","text")),
            "children",List.of(Map.of("type","say","message",Map.of("kind","procedure-parameter","id","message"))));
        var wrong = Map.of("type","call-procedure","procedure","echo","arguments",Map.of("message",Map.of("kind","number","value",1)));
        assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.validate(program(List.of(definition),wrong)));
        assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.validate(program(List.of(definition),call("echo"))));
        var outside = Map.of("type","say","message",Map.of("kind","procedure-parameter","id","message"));
        assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.validate(program(List.of(definition),outside)));
    }

    @Test
    void typedInputsKeepPlayerListLocationWorldTextAndBooleanSemantics() {
        var procedure = Map.<String,Object>of("id","announce","name","Announce","parts",List.of(
            input("p","player"),input("group","list"),input("flag","boolean"),input("name","text"),
            input("location","location"),input("world","world")),
            "children",List.of(
                Map.of("type","if-expression","test",formal("flag","condition"),"children",List.of(
                    Map.of("type","tell","recipients",formal("p","list"),"message",Map.of("kind","text","value",
                        Map.of("text-op","uppercase","text",formal("name","text")))),
                    Map.of("type","tell","recipients",formal("group","list"),"message","Group"))),
                Map.of("type","say","message",Map.of("kind","number","value",Map.of("reporter","coordinate","axis","x",
                    "position",formal("location","position")))),
                Map.of("type","say","message",Map.of("kind","number","value",Map.of("reporter","world-time",
                    "world",formal("world","world")))),
                Map.of("type","say","message",Map.of("kind","text","value",Map.of("property","world-of-player:name",
                    "kind",formal("p","player"))))));
        var start = Map.of("type","call-procedure","procedure","announce","arguments",Map.of(
            "p",Map.of("kind","object","value",Map.of("kind","owner")),
            "group",Map.of("kind","list-value","value",Map.of("kind","online-players")),
            "flag",Map.of("kind","condition","value",Map.of("op","boolean","value",true)),
            "name",Map.of("kind","text","value","Hello"),
            "location",Map.of("kind","position","value",Map.of("kind","coordinates","x",5,"y",60,"z",0)),
            "world",Map.of("kind","world","value",Map.of("world","world_two"))));
        var messages = new ArrayList<String>();
        var engine = new ConsumableScriptInterpreter<>(new ConsumableScriptInterpreter.Host<String>() {
            public void timer(String owner,int seconds,int every,List<RuleBlock> body) { }
            public void mining(String owner,int seconds,List<RuleBlock> body) { }
            public Iterable<String> nearby(String owner,int radius) { return List.of(); }
            public Iterable<String> onlinePlayers() { return List.of("Alex","Sam"); }
            public boolean hurt(String player) { return false; }
            public double namedWorldTime(String name) { return "world_two".equals(name) ? 1500 : -1; }
            public String worldText(String player,String property) { return player+"-world"; }
            public String playerName(String player) { return player; }
            public void heal(String player,int hearts) { }
            public void message(String player,String message) { messages.add(player+":"+message); }
        });
        engine.run(ConsumableScriptBlocks.validate(program(List.of(procedure),start)),"Alex","Sam",false,ignored -> {});
        assertEquals(List.of("Alex:HELLO","Alex:Group","Sam:Group","Sam:5","Sam:1500","Sam:Alex-world"),messages);
    }

    @Test
    void turnsAnExplicitPlayerParameterIntoAWorldValueWithoutUsingTheEventTarget() {
        var worldForPlayer = Map.<String,Object>of("id","home","name","Their world","parts",List.of(input("p","player")),
            "returnType","world","children",List.of(Map.of("type","return-procedure","value",
                Map.of("kind","world","value",Map.of("player",formal("p","player"))))));
        var call = Map.of("kind","call-procedure","procedure","home","arguments",
            Map.of("p",Map.of("kind","object","value",Map.of("kind","owner"))));
        var messages = new ArrayList<String>();
        var engine = new ConsumableScriptInterpreter<>(new ConsumableScriptInterpreter.Host<String>() {
            public void timer(String owner,int seconds,int every,List<RuleBlock> body) { }
            public void mining(String owner,int seconds,List<RuleBlock> body) { }
            public Iterable<String> nearby(String owner,int radius) { return List.of(); }
            public boolean hurt(String player) { return false; }
            public String worldText(String player,String property) { return player+"-world"; }
            public void heal(String player,int hearts) { }
            public void message(String player,String message) { messages.add(player+":"+message); }
        });
        engine.run(ConsumableScriptBlocks.validate(program(List.of(worldForPlayer),Map.of("type","say","message",call))),
            "Alex","Sam",false,ignored -> {});
        assertEquals(List.of("Sam:Alex-world"),messages);
    }

    @Test
    void rejectsInternalInstructionsAndAliasNamesInAuthoredInput() {
        var internal = Map.of("type","@procedure-evaluate","children",List.of(say("Unexpected")));
        var alias = Map.of("type","say","message",Map.of("kind","text","value",Map.of("property","variable","kind","zzprocinput1")));
        for (var raw : List.of(internal,alias))
            assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.validate(program(List.of(),raw)));
    }

    @Test
    void missingReturnStopsTheEventInsteadOfTakingTheFalseBranch() {
        var f = Map.<String,Object>of("id","answer","name","Answer","returnType","boolean","children",List.of(
            Map.of("type","if-expression","test",Map.of("op","boolean","value",false),"children",List.of(
                Map.of("type","return-procedure","value",Map.of("kind","condition","value",Map.of("op","boolean","value",true)))))));
        var reporter = Map.of("kind","call-procedure","procedure","answer","use","condition","arguments",Map.of());
        var condition = Map.of("type","if-expression","test",reporter,"children",List.of(say("Yes")),"otherwise",List.of(say("No")));
        var messages = new ArrayList<String>();
        interpreter(messages).run(ConsumableScriptBlocks.validate(program(List.of(f),condition)),"Player","Player",false,ignored -> {});
        assertEquals(List.of("ScriptBlocks stopped: a My Block finished without returning a boolean."),messages);
        var noBody = new LinkedHashMap<>(f);
        noBody.put("children",List.of());
        assertThrows(IllegalArgumentException.class, () -> ConsumableScriptBlocks.validate(program(List.of(noBody),condition)));
    }

    private static Map<String,Object> input(String id,String type) {
        return Map.of("kind","input","id",id,"name",id,"type",type);
    }

    private static Map<String,Object> formal(String id,String use) {
        return Map.of("kind","procedure-parameter","id",id,"use",use);
    }

    private static ConsumableScriptInterpreter<String> interpreter(List<String> messages) {
        return new ConsumableScriptInterpreter<>(new ConsumableScriptInterpreter.Host<String>() {
            public void timer(String owner,int seconds,int every,List<RuleBlock> body) { }
            public void mining(String owner,int seconds,List<RuleBlock> body) { }
            public Iterable<String> nearby(String owner,int radius) { return List.of(); }
            public boolean hurt(String player) { return false; }
            public void heal(String player,int hearts) { }
            public void message(String player,String message) { messages.add(message); }
        });
    }

    private static List<Map<String, Object>> program(List<Map<String, Object>> procedures, Map<?, ?>... body) {
        return List.of(Map.of("type", "active-for", "seconds", 10, "procedures", procedures, "children",
            List.of(Map.of("type", "when-started", "children", List.of(body)))));
    }

    private static Map<String, Object> definition(String id, String name, Map<?, ?>... body) {
        return Map.of("id", id, "name", name, "children", List.of(body));
    }

    private static Map<String, Object> call(String id) { return Map.of("type", "call-procedure", "procedure", id); }

    private static Map<String, Object> say(String message) { return Map.of("type", "say", "message", message); }
}

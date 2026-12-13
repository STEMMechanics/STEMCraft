package dev.stemcraft.feature;

import com.google.gson.Gson;
import dev.stemcraft.service.rules.ItemUseScriptEditor;
import dev.stemcraft.service.rules.RulePositions;
import org.bukkit.Location;
import org.bukkit.World;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItemScriptWorldAndSpawnTest {
    @Test void ordinaryItemReadsExplicitAndEventWorldsAndIteratesLoadedWorlds() {
        World named = mock(World.class), actorWorld = mock(World.class);
        when(named.getName()).thenReturn("creative");
        when(named.getTime()).thenReturn(6000L);
        when(actorWorld.getName()).thenReturn("survival");
        var actor = mock(ItemScriptProgram.Context.class);
        when(actor.loadedWorld("creative")).thenReturn(named);
        when(actor.loadedWorlds()).thenReturn(List.of(named,actorWorld));
        when(actor.playerLocation()).thenReturn(new Location(actorWorld,10,64,20));
        when(actor.onlinePlayers()).thenReturn(List.of("James"));

        var worldList = Map.of("kind","world-list");
        var remember = Map.of("set-variable",Map.of("name","maps","value",Map.of("kind","list-value","value",worldList)));
        var loop = Map.of("for-each-world",Map.of("list",Map.of("kind","variable","name","maps"),"do",
            List.of(tell("text",Map.of("property","entry-world:name","kind","world")))));
        var timer = Map.of("reporter","world-time","world","creative");
        var compare = Map.of("number-compare",Map.of("op","number-compare","relation","eq","left",timer,"right",6000));
        var conditional = Map.of("if",compare,"then",List.of(tell("text",Map.of("text-op","uppercase",
            "text",Map.of("property","world-of-event-player","kind","name")))));
        var recipients = Map.of("tell",Map.of("recipients",worldList,"message","not a player"));
        compile(List.of(remember,loop,conditional,recipients)).run(actor);
        verify(actor).tell(ItemScriptProgram.MessageType.INFO,"creative");
        verify(actor).tell(ItemScriptProgram.MessageType.INFO,"survival");
        verify(actor).tell(ItemScriptProgram.MessageType.INFO,"SURVIVAL");
        verify(actor).tellPlayers(ItemScriptProgram.MessageType.INFO,"not a player",java.util.Set.of());
    }

    @Test void spawningRoundTripsWithAnExplicitLocationAndRejectsUnsupportedMobs() {
        var coordinates = Map.of("kind","coordinates","x",11,"y",64,"z",20);
        var actor = mock(ItemScriptProgram.Context.class);
        compile(List.of(Map.of("spawn-mob",Map.of("mob","chicken","position",coordinates)))).run(actor);
        verify(actor).spawnMobResult("chicken",new RulePositions.Point(11,64,20,null));
        assertThrows(IllegalArgumentException.class, () ->
            ItemScriptProgram.compileEvents(events(List.of(Map.of("spawn-mob",Map.of("mob","wither","position",coordinates)))),"spawn"));
    }


    @Test void vanillaSpawnAcceptsComposedTextButNotUnapprovedOrCustomTypes() {
        var at = Map.of("kind","coordinates","x",11,"y",64,"z",20);
        var ctx = mock(ItemScriptProgram.Context.class);
        var valid = Map.of("text-op","join","text","minecraft:","other","Snow Golem");
        var disallowed = Map.of("text-op","join","text","with","other","er");
        var custom = Map.of("text-op","join","text","workshop/","other","super-zombie");
        compile(List.of(valid,disallowed,custom).stream()
            .map(value -> Map.of("spawn-mob",Map.of("mob",value,"position",at))).toList()).run(ctx);
        verify(ctx).spawnMobResult("snow_golem",new RulePositions.Point(11,64,20,null));
        verify(ctx,times(1)).spawnMobResult(anyString(),any());
    }

    @Test void customSpawnAndIdReporterRoundTripAndExecuteOnTheItemUseEntryPoint() {
        var coordinates = Map.of("kind","coordinates","x",11,"y",64,"z",20);
        var actor = mock(ItemScriptProgram.Context.class);
        var mob = mock(org.bukkit.entity.LivingEntity.class);
        when(actor.spawnMobResult("workshop/super-zombie",new RulePositions.Point(11,64,20,null))).thenReturn(mob);
        dev.stemcraft.service.rules.RuleMobSpawns.registerCustomMobs(id -> null,
            candidate -> candidate == mob ? "workshop/super-zombie" : null, () -> List.of("workshop/super-zombie"));
        try {
            var spawn = Map.of("spawn-custom-mob",Map.of("custom-id","workshop/super-zombie","position",coordinates,"result","my-spawn"));
            var name = tell("text",Map.of("property","custom-mob-id","kind","spawn:my-spawn"));
            compile(List.of(spawn,name)).run(actor);
            verify(actor).spawnMobResult("workshop/super-zombie",new RulePositions.Point(11,64,20,null));
            verify(actor).tell(ItemScriptProgram.MessageType.INFO,"workshop/super-zombie");
        } finally {
            dev.stemcraft.service.rules.RuleMobSpawns.registerCustomMobs(id -> null, ignored -> null, List::of);
        }
        assertThrows(IllegalArgumentException.class, () -> ItemScriptProgram.compileEvents(events(List.of(
            Map.of("spawn-custom-mob",Map.of("custom-id","minecraft:warden","position",coordinates)))),"world-and-spawn"));
    }

    @Test void customSpawnAcceptsTextAndStepsAcceptMathWithoutRemovingBounds() {
        var actor = mock(ItemScriptProgram.Context.class);
        when(actor.playerLocation()).thenReturn(new Location(null,10,64,20,0,0));
        var steps = Map.of("reporter","arithmetic","operator","add","left",1,"right",2);
        var ahead = Map.of("kind","in-front","player","owner","steps",steps);
        var far = Map.of("kind","in-front","player","owner","steps",
            Map.of("reporter","arithmetic","operator","add","left",8,"right",1));
        var custom = Map.of("text-op","join","text","Workshop/","other","Super-Zombie");
        compile(List.of(
            Map.of("spawn-custom-mob",Map.of("custom-id",custom,"position",ahead)),
            Map.of("spawn-mob",Map.of("mob","axolotl","position",ahead)),
            Map.of("spawn-mob",Map.of("mob","axolotl","position",far)))).run(actor);
        var at = new RulePositions.Point(10,64,23,null);
        verify(actor).spawnMobResult("workshop/super-zombie",at);
        verify(actor).spawnMobResult("axolotl",at);
        verify(actor,times(2)).spawnMobResult(anyString(),any());
    }

    @Test void mobRangeAcceptsNumbersAndNumericTextButDeclinesInvalidRanges() {
        var point = Map.of("kind","coordinates","x",11,"y",64,"z",20);
        var dynamic = Map.of("reporter","arithmetic","operator","add","left",2,"right",4);
        var typedText = Map.of("text-op","join","text","0","other","8");
        var inputs = List.of(6, dynamic, Map.of("text",typedText), Map.of("text","oops"), Map.of("text","33"));
        var ranges = inputs.stream().map(input -> dev.stemcraft.service.rules.RuleListValues.basicSource(
            Map.of("kind","mobs-in-range","position",point,"radius",input)).get("radius")).toList();
        var variables = new dev.stemcraft.service.rules.RuleVariables();
        var results = ranges.stream().map(input -> dev.stemcraft.service.rules.RuleListValues.resolveMobRadius(input,
            n -> dev.stemcraft.service.rules.RuleExpressions.basicNumberValue(n,variables, ignored -> null),
            t -> dev.stemcraft.service.rules.RuleExpressions.basicTextValue(t,variables, ignored -> Double.NaN, (p,o) -> null))).toList();
        assertEquals(List.of(6,6,8,0,0),results);
    }

    @Test void sayAddressesOnlyTheSelectedWorldOrUsernameAndKeepsExistingPrivateMessages() {
        var actor = mock(ItemScriptProgram.Context.class);
        var world = mock(World.class);
        var alice = mock(org.bukkit.entity.Player.class);
        var offline = mock(org.bukkit.entity.Player.class);
        when(alice.getName()).thenReturn("Alice");
        when(alice.isOnline()).thenReturn(true);
        when(world.getPlayers()).thenReturn(List.of(alice,offline));
        when(actor.loadedWorld("creative")).thenReturn(world);
        when(actor.onlinePlayers()).thenReturn(List.of("Alice","James"));
        var worldList = Map.of("kind","players-in-world","world","creative");
        var username = Map.of("kind","named-player","name",Map.of("text-op","join","text","Ja","other","mes"));
        compile(List.of(
            Map.of("tell",Map.of("recipients",worldList,"type","warning","message","World only")),
            Map.of("tell",Map.of("recipients",username,"type","success","message","By name")),
            Map.of("tell",Map.of("recipients",Map.of("kind","online-players"),"message","Everyone")),
            Map.of("tell",Map.of("player","event.player","message","Private")))).run(actor);
        verify(actor).tellPlayers(ItemScriptProgram.MessageType.WARNING,"World only",java.util.Set.of("Alice"));
        verify(actor).tellPlayers(ItemScriptProgram.MessageType.SUCCESS,"By name",java.util.Set.of("James"));
        verify(actor).tellPlayers(ItemScriptProgram.MessageType.INFO,"Everyone",java.util.Set.of("Alice","James"));
        verify(actor).tell(ItemScriptProgram.MessageType.INFO,"Private");
    }

    @Test void rangeQueryAcceptsMathAndSkipsInvalidResults() {
        var actor = mock(ItemScriptProgram.Context.class);
        var point = Map.of("kind","coordinates","x",11,"y",64,"z",20);
        List<?> programs = List.of(false,true).stream().map(other -> Map.of("tell",Map.of("message","In range","recipients",
            Map.of("kind","players-in-range","radius",Map.of("reporter","arithmetic","operator","add","left",3,"right",5),
                "exclude-owner",other,"position",point)))).toList();
        compile(programs).run(actor);
        var location = new RulePositions.Point(11,64,20,null);
        verify(actor).nearbyPlayers(location,8,false);
        verify(actor).nearbyPlayers(location,8,true);
    }

    private static Map<String,Object> tell(String kind, Object value) {
        return Map.of("tell",Map.of("player","event.player","message",Map.of("kind",kind,"value",value)));
    }

    private static List<Map<String,Object>> events(List<?> statements) {
        return List.of(Map.of("event","item-use","do",statements));
    }

    private static ItemScriptProgram compile(List<?> statements) {
        var field = ItemUseScriptEditor.editor(events(statements),null);
        var rebuilt = ItemUseScriptEditor.toNative(new Gson().fromJson(field.value(),List.class));
        return ItemScriptProgram.compileEvents(rebuilt,"world-and-spawn").get(ItemScriptProgram.Trigger.USE).program();
    }
}

package dev.stemcraft.feature;

import com.google.gson.Gson;
import dev.stemcraft.service.rules.ItemUseScriptEditor;
import dev.stemcraft.service.rules.RulePositions;
import org.bukkit.Location;
import org.bukkit.World;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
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
            candidate -> candidate == mob ? "workshop/super-zombie" : null);
        try {
            var spawn = Map.of("spawn-custom-mob",Map.of("custom-id","workshop/super-zombie","position",coordinates,"result","my-spawn"));
            var name = tell("text",Map.of("property","custom-mob-id","kind","spawn:my-spawn"));
            compile(List.of(spawn,name)).run(actor);
            verify(actor).spawnMobResult("workshop/super-zombie",new RulePositions.Point(11,64,20,null));
            verify(actor).tell(ItemScriptProgram.MessageType.INFO,"workshop/super-zombie");
        } finally {
            dev.stemcraft.service.rules.RuleMobSpawns.registerCustomMobs(id -> null, ignored -> null);
        }
        assertThrows(IllegalArgumentException.class, () -> ItemScriptProgram.compileEvents(events(List.of(
            Map.of("spawn-custom-mob",Map.of("custom-id","minecraft:warden","position",coordinates)))),"world-and-spawn"));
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

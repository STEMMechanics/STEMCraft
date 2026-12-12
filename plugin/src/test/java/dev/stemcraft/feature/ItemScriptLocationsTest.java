package dev.stemcraft.feature;

import com.google.gson.Gson;
import dev.stemcraft.service.rules.ItemUseScriptEditor;
import org.bukkit.Location;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.*;

class ItemScriptLocationsTest {
    @Test void ordinaryItemCanStoreOffsetCompareAndReadALocation() {
        var here = Map.of("kind","location-of","object","owner");
        var next = Map.of("kind","offset","base",here,"x",1,"y",2,"z",3);
        var saved = Map.of("kind","location-variable","name","spot");
        var expected = Map.of("kind","coordinates","x",11,"y",66,"z",23);
        var test = Map.of("op","position-compare","relation","eq","left",saved,"right",expected);
        var setter = Map.of("set-variable",Map.of("name","spot","value",Map.of("kind","position","value",next)));
        var show = Map.of("tell",Map.of("player","event.player","message",Map.of("kind","variable","name","spot")));
        var height = Map.of("tell",Map.of("player","event.player","message",Map.of("kind","number","value",
            Map.of("reporter","coordinate","axis","y","position",saved))));
        var condition = Map.of("if",Map.of("position-compare",test),"then",List.of(show,height));
        var program = List.of(Map.of("event","item-use","do",List.of(setter,condition)));
        var field = ItemUseScriptEditor.editor(program,null);
        var rebuilt = ItemUseScriptEditor.toNative(new Gson().fromJson(field.value(),List.class));
        var actor = mock(ItemScriptProgram.Context.class);
        when(actor.playerLocation()).thenReturn(new Location(null,10,64,20));
        ItemScriptProgram.compileEvents(rebuilt,"locations").get(ItemScriptProgram.Trigger.USE).program().run(actor);
        verify(actor).tell(ItemScriptProgram.MessageType.INFO,"x: 11, y: 66, z: 23");
        verify(actor).tell(ItemScriptProgram.MessageType.INFO,"66");
        verify(actor,never()).teleport(any());
    }
}

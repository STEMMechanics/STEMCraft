package dev.stemcraft.service;

import dev.stemcraft.api.config.ConfigFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItemRecipeEditorTest {
    private static List<String> grid(String ingredient) {
        var grid = new ArrayList<>(Collections.nCopies(9,""));
        grid.set(0,ingredient);
        return grid;
    }

    @Test
    void sameCanonicalKeyAndUnrelatedYamlArePreserved(@TempDir Path dir) throws Exception {
        var doc = Files.writeString(dir.resolve("recipes.yml"),"original").toFile();
        ConfigFile config = mock(ConfigFile.class);
        var canonical = Map.of("result","stemcraft:homebound_charm","group","keep",
            "ingredients",List.of("customlab:gem"));
        when(config.get("recipes")).thenReturn(Map.of("shapeless", Map.of(
            "homebound_charm", canonical, "unrelated", Map.of("result","minecraft:stick"))));
        var source = new ItemRecipeEditor.Source(doc,config,true);
        var snapshot = ItemRecipeEditor.snapshot(List.of(source),Map.of(),"homebound-charm",64,id -> true);
        var row = snapshot.rows().getFirst();
        assertEquals("homebound_charm", row.id());
        assertEquals("customlab:gem",row.pattern().grid().getFirst());
        var changes = List.of(Map.of("key",row.key(),"mode","shapeless","amount",2,"grid",grid("customlab:other")));
        var files = ItemRecipeEditor.edits(snapshot,Map.of("revision",snapshot.revision(),"changes",changes),source,
            "homebound-charm",new LinkedHashMap<>(),64,id -> true);
        var table = ItemRecipeEditor.map(files.get(doc).get("shapeless"));
        assertEquals(java.util.Set.of("homebound_charm","unrelated"),table.keySet());
        assertEquals(Map.of("result","stemcraft:homebound_charm","group","keep","amount",2,
            "ingredients",List.of("customlab:other")),table.get("homebound_charm"));
        assertThrows(IllegalArgumentException.class, () -> ItemRecipeEditor.edits(snapshot,Map.of("revision","stale",
            "changes",changes),source,"homebound-charm",new LinkedHashMap<>(),64,id -> true));
    }

    @Test
    void explicitlyEditedInlineMigratesButAddingAloneDoesNotRemoveIt(@TempDir Path dir) throws Exception {
        var doc = Files.writeString(dir.resolve("items.yml"),"original").toFile();
        ConfigFile config = mock(ConfigFile.class);
        var source = new ItemRecipeEditor.Source(doc,config,true);
        var inline = Map.of("mode","shaped","amount",1,"grid",grid("customlab:gem"));
        var item = new LinkedHashMap<String,Object>(Map.of(ItemCraftingRecipe.FIELD,inline));
        var snapshot = ItemRecipeEditor.snapshot(List.of(source),item,"homebound-charm",64,id -> true);
        var additional = Map.of("key","","mode","shapeless","amount",1,"grid",grid("customlab:gem"));
        ItemRecipeEditor.edits(snapshot,Map.of("revision",snapshot.revision(),"changes",List.of(additional)),
            source,"homebound-charm",item,64,id -> true);
        assertEquals(inline,item.get(ItemCraftingRecipe.FIELD));
        var migrate = Map.of("key","inline","mode","shaped","amount",2,"grid",grid("customlab:gem"));
        var files = ItemRecipeEditor.edits(snapshot,Map.of("revision",snapshot.revision(),"changes",List.of(migrate,additional)),
            source,"homebound-charm",item,64,id -> true);
        assertFalse(item.containsKey(ItemCraftingRecipe.FIELD));
        assertEquals(java.util.Set.of("item_editor_homebound-charm","item_editor_homebound-charm_2"),
            files.get(doc).values().stream().map(ItemRecipeEditor::map).flatMap(table -> table.keySet().stream())
                .collect(java.util.stream.Collectors.toSet()));
    }
}

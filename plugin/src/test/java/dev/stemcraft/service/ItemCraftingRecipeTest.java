package dev.stemcraft.service;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ItemCraftingRecipeTest {
    private static String vanilla(String id) {
        return id.equals("stick") || id.equals("minecraft:stick") ? "minecraft:stick" : null;
    }

    @Test
    void shapedRecipeTrimsTheOuterGridButKeepsInteriorGapsAndIds() {
        var recipe = ItemCraftingRecipe.parse(Map.of("mode", "shaped", "amount", 2,
            "grid", List.of("", "", "", "", "stick", "", "", "", "stemcraft:gem")),
            64, ItemCraftingRecipeTest::vanilla, "stemcraft:gem"::equals);
        assertEquals(List.of("E ", " I"), recipe.shape());
        assertEquals(Map.of('E', "minecraft:stick", 'I', "stemcraft:gem"), recipe.ingredients());
        assertEquals(2, recipe.amount());
    }

    @Test
    void anyOrderRetainsDuplicateIngredientsAndNoneRemovesOnlyManagedRecipe() {
        var recipe = ItemCraftingRecipe.parse(Map.of("mode", "shapeless", "amount", 1,
            "grid", List.of("minecraft:stick", "", "", "", "", "minecraft:stick", "", "", "")),
            1, ItemCraftingRecipeTest::vanilla, ignored -> false);
        assertEquals(List.of("minecraft:stick", "minecraft:stick"), List.copyOf(recipe.ingredients().values()));
        assertNull(ItemCraftingRecipe.parse(Map.of("mode", "none"), 1, ItemCraftingRecipeTest::vanilla, ignored -> false));
    }

    @Test
    void invalidAmountsAndUnknownIngredientsAreRejected() {
        var slots = List.of("stick", "", "", "", "", "", "", "", "");
        assertThrows(IllegalArgumentException.class, () -> ItemCraftingRecipe.parse(
            Map.of("mode", "shaped", "amount", 2, "grid", slots), 1, ItemCraftingRecipeTest::vanilla, ignored -> false));
        assertThrows(IllegalArgumentException.class, () -> ItemCraftingRecipe.parse(
            Map.of("mode", "shaped", "amount", 1.5, "grid", slots), 64, ItemCraftingRecipeTest::vanilla, ignored -> false));
        assertThrows(IllegalArgumentException.class, () -> ItemCraftingRecipe.parse(
            Map.of("mode", "shaped", "amount", 1, "grid", List.of("stemcraft:unknown", "", "", "", "", "", "", "", "")),
            64, ItemCraftingRecipeTest::vanilla, ignored -> false));
    }
}

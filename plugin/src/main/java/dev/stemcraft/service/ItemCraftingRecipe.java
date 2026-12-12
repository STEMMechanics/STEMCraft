package dev.stemcraft.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import org.bukkit.Material;

/** A workbench recipe saved alongside the custom item it creates. */
record ItemCraftingRecipe(String mode, int amount, List<String> grid) {
    static final String FIELD = "crafting-recipe";

    ItemCraftingRecipe { grid = List.copyOf(grid); }

    static ItemCraftingRecipe parse(Object input, Material result, Predicate<String> hasCustomItem) {
        return parse(input, result == null ? 64 : result.getMaxStackSize(), hasCustomItem);
    }

    static ItemCraftingRecipe parse(Object input, int max, Predicate<String> hasCustomItem) {
        return parse(input, max, id -> {
            if (id.contains(":") && !id.startsWith("minecraft:")) return null;
            Material material = Material.matchMaterial(id);
            return material != null && material.isItem() && !material.isAir() ? material.getKey().toString() : null;
        }, hasCustomItem);
    }

    static ItemCraftingRecipe parse(Object input, int max, UnaryOperator<String> minecraftItem,
                                    Predicate<String> hasCustomItem) {
        if (!(input instanceof Map<?, ?> raw)) throw new IllegalArgumentException("Choose a recipe type.");
        if ("none".equals(raw.get("mode"))) return null;
        String mode = String.valueOf(raw.get("mode"));
        if (!"shaped".equals(mode) && !"shapeless".equals(mode))
            throw new IllegalArgumentException("Choose a crafting-table recipe type.");
        if (!(raw.get("amount") instanceof Number count) || !(count.doubleValue() >= 1 && count.doubleValue() <= max)
            || count.doubleValue() % 1.0 > 0.0)
            throw new IllegalArgumentException("Choose a whole result quantity from 1 to " + max + ".");
        if (!(raw.get("grid") instanceof List<?> cells) || cells.size() != 9)
            throw new IllegalArgumentException("A crafting-table recipe has nine ingredient slots.");
        List<String> ingredients = new ArrayList<>();
        for (Object cell : cells) {
            if (!(cell instanceof String text)) throw new IllegalArgumentException("Choose an item for each ingredient slot.");
            String id = text.trim().toLowerCase(Locale.ROOT);
            if (!id.isEmpty()) {
                String material = minecraftItem.apply(id);
                if (material != null) id = material;
                else if (!id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+") || !hasCustomItem.test(id))
                    throw new IllegalArgumentException("Unknown ingredient “" + text + "”. Choose a Minecraft item or a custom item ID.");
            }
            ingredients.add(id);
        }
        if (ingredients.stream().allMatch(String::isEmpty)) throw new IllegalArgumentException("Add at least one ingredient.");
        return new ItemCraftingRecipe(mode, count.intValue(), ingredients);
    }

    Map<String, Object> values() { return Map.of("mode", mode, "amount", amount, "grid", grid); }

    List<String> shape() {
        int top = 3, bottom = 0, left = 3, right = 0;
        for (int i = 0; i < grid.size(); i++) if (!grid.get(i).isEmpty()) {
            top = Math.min(top, i / 3);
            bottom = Math.max(bottom, i / 3);
            left = Math.min(left, i % 3);
            right = Math.max(right, i % 3);
        }
        List<String> shape = new ArrayList<>();
        for (int row = top; row <= bottom; row++) {
            StringBuilder line = new StringBuilder();
            for (int col = left; col <= right; col++) {
                int i = row * 3 + col;
                line.append(grid.get(i).isEmpty() ? ' ' : (char) ('A' + i));
            }
            shape.add(line.toString());
        }
        return shape;
    }

    Map<Character, String> ingredients() {
        Map<Character, String> entries = new LinkedHashMap<>();
        for (int i = 0; i < grid.size(); i++)
            if (!grid.get(i).isEmpty()) entries.put((char) ('A' + i), grid.get(i));
        return entries;
    }
}

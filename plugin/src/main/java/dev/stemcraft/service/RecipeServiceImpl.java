/*
 * STEMCraft - Minecraft Plugin
 * Copyright (C) 2026 James Collins
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 *
 * @author STEMMechanics
 * @link https://github.com/STEMMechanics/STEMCraft
 */

package dev.stemcraft.service;

import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigSection;
import dev.stemcraft.api.service.recipe.RecipeService;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.*;
import org.bukkit.inventory.recipe.CookingBookCategory;
import org.jetbrains.annotations.NotNull;
import org.jspecify.annotations.NonNull;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Color;
import org.bukkit.Registry;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.inventory.meta.trim.TrimPattern;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;

/**
 * Implementation of the RecipeService for managing custom recipes.
 */
public class RecipeServiceImpl extends BaseService implements RecipeService {
    private static final String MINECRAFT_NAMESPACE = "minecraft";
    private final Map<String, java.util.Set<NamespacedKey>> ownedRecipes = new HashMap<>();
    private String loadingOwner = "__root__";

    /**
     * Constructor for RecipeServiceImpl.
     *
     * @param plugin The STEMCraft plugin instance.
     * @param api The STEMCraft API instance.
     */
    public RecipeServiceImpl(STEMCraft plugin, STEMCraftAPI api) {
        super(plugin, api, "recipes");
    }

    /**
     * Called when the service is being enabled.
     */
    @Override
    public void onEnable() {
        if (plugin.contentPacks() != null) {
            plugin.contentPacks().registerHandler("recipes", this::reloadContentPack, this::unloadContentPack);
        }
        loadFromConfig();
    }

    /**
     * Load recipes from the configuration.
     */
    private void loadFromConfig() {
        loadRecipes(getConfigSection(), "__root__");
    }

    /** Reload recipes owned by one content pack. */
    public boolean reloadContentPack(@NotNull String packId) {
        unloadContentPack(packId);
        if (plugin.contentPacks() == null) return true;
        var info = plugin.contentPacks().find(packId);
        if (info == null || !info.enabled()) return true;
        try {
            for (ContentPackDocument document : plugin.contentPacks().documents(packId)) {
                loadRecipes(document.config().getSection("recipes", false), document.packId());
            }
            for (ContentPackDocument document : plugin.contentPacks().documents(packId)) {
                loadItemWorkbenchRecipes(document);
            }
        } catch (RuntimeException exception) {
            unloadContentPack(packId);
            plugin.getLogger().warning("[recipes] Refusing to activate '" + packId + "': "
                + (exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage()));
            return false;
        }
        return true;
    }

    /** Remove recipes registered by one content pack. */
    public void unloadContentPack(@NotNull String packId) {
        java.util.Set<NamespacedKey> keys = ownedRecipes.remove(packId);
        if (keys != null) keys.forEach(Bukkit::removeRecipe);
    }

    private RecipeChoice workbenchIngredientChoice(String id) {
        if (id.startsWith("minecraft:")) {
            Material material = Material.matchMaterial(id);
            if (material != null) return new RecipeChoice.MaterialChoice(material);
        } else {
            ItemStack custom = api.items().createCustomItem(id, 1);
            if (custom != null) return RecipeChoice.exactChoice(custom);
        }
        throw new IllegalArgumentException("Unknown crafting ingredient: " + id);
    }

    private void loadItemWorkbenchRecipes(ContentPackDocument document) {
        var items = document.config().getSection("custom-items", false);
        if (items == null) return;
        loadingOwner = document.packId();
        try {
            for (String name : items.getKeys(false)) {
                var item = items.getSection(name, false);
                if (item == null) continue;
                var config = item.getSection(ItemCraftingRecipe.FIELD, false);
                if (config == null) continue;
                String id = name.contains(":") ? name : document.namespace() + ":" + name;
                ItemStack result = api.items().createCustomItem(id, 1);
                if (result == null) throw new IllegalArgumentException("Recipe result does not exist: " + id);
                var recipe = ItemCraftingRecipe.parse(Map.of("mode", config.getString("mode", ""),
                    "amount", config.getInt("amount", 1), "grid", config.getStringList("grid")), result.getMaxStackSize(),
                    ingredient -> api.items().createCustomItem(ingredient, 1) != null);
                if (recipe == null) continue;
                result.setAmount(recipe.amount());
                NamespacedKey recipeKey = new NamespacedKey(plugin, "item_editor/" +
                    document.packId() + "/" + id.replace(':', '/'));
                Recipe crafting;
                if ("shaped".equals(recipe.mode())) {
                    var shaped = new ShapedRecipe(recipeKey, result);
                    shaped.shape(recipe.shape().toArray(String[]::new));
                    recipe.ingredients().forEach((symbol, ingredient) -> shaped.setIngredient(symbol, workbenchIngredientChoice(ingredient)));
                    crafting = shaped;
                } else {
                    var shapeless = new ShapelessRecipe(recipeKey, result);
                    recipe.ingredients().values().forEach(ingredient -> shapeless.addIngredient(workbenchIngredientChoice(ingredient)));
                    crafting = shapeless;
                }
                if (!addRecipe(crafting)) throw new IllegalArgumentException("A recipe already uses " + recipeKey);
            }
        } finally { loadingOwner = "__root__"; }
    }

    private void loadRecipes(ConfigSection recipesSec, String owner) {
        loadingOwner = owner;
        if (recipesSec == null) {
            loadingOwner = "__root__";
            return;
        }

        /* -------- REMOVE -------- */
        for (String raw : recipesSec.getStringList("remove")) {
            if (raw == null || raw.isEmpty()) continue;

            NamespacedKey key;
            if (raw.contains(":")) {
                key = NamespacedKey.fromString(raw);
            } else {
                key = new NamespacedKey("minecraft", raw.toLowerCase(Locale.ROOT));
            }

            if (key == null) {
                api.messages().warn("RECIPE_INVALID", "key", raw);
                continue;
            }

            if (Bukkit.removeRecipe(key)) {
                api.messages().info("RECIPE_REMOVED", "key", key.asString());
            }
        }

        /* -------- STONECUTTER -------- */
        ConfigSection stonecutterSec = recipesSec.getSection("stonecutter");
        if (stonecutterSec != null) {
            for (String inputKey : stonecutterSec.getKeys(false)) {
                Material inputMat = Material.matchMaterial(inputKey.toUpperCase(Locale.ROOT));
                if (inputMat == null) {
                    api.messages().warn("RECIPE_STONECUTTER_UNKNOWN_INPUT", "material", inputKey);
                    continue;
                }

                ConfigSection outputsSec = stonecutterSec.getSection(inputKey);
                if (outputsSec == null) continue;

                for (String outputKey : outputsSec.getKeys(false)) {
                    Material outputMat = Material.matchMaterial(outputKey.toUpperCase(Locale.ROOT));
                    if (outputMat == null) {
                        api.messages().warn("RECIPE_STONECUTTER_UNKNOWN_OUTPUT", "material", outputKey);
                        continue;
                    }

                    int amount = outputsSec.getInt(outputKey, 1);
                    if (amount <= 0) amount = 1;

                    addStonecutter(inputMat, outputMat, amount);
                    api.messages().info(
                        "RECIPE_STONECUTTER_RESULT",
                        "input", formatMaterialName(inputMat),
                        "amount", String.valueOf(amount),
                        "output", formatMaterialName(outputMat)
                    );
                }
            }
        }

        /* -------- SHAPED -------- */
        ConfigSection shapedSec = recipesSec.getSection("shaped");
        if (shapedSec != null) {
            for (String id : shapedSec.getKeys(false)) {
                ConfigSection rSec = shapedSec.getSection(id);
                if (rSec == null) continue;

                String resultMatStr = rSec.getString("result");
                int amount = rSec.getInt("amount", 1);
                if (amount <= 0) amount = 1;
                ItemStack result = createRecipeResult(resultMatStr, amount);
                if (result == null) {
                    plugin.getLogger().warning("shaped." + id + " unknown result: " + resultMatStr);
                    continue;
                }

                List<String> shapeList = rSec.getStringList("shape");
                if (shapeList.isEmpty()) {
                    plugin.getLogger().warning("shaped." + id + " missing shape");
                    continue;
                }
                String[] shape = shapeList.toArray(new String[0]);

                ConfigSection ingSec = rSec.getSection("ingredients");
                if (ingSec == null) {
                    plugin.getLogger().warning("shaped." + id + " missing ingredients");
                    continue;
                }

                Map<Character, RecipeChoice> ingMap = new HashMap<>();
                for (String key : ingSec.getKeys(false)) {
                    if (key.length() != 1) {
                        plugin.getLogger().warning("shaped." + id + " ingredient key must be 1 char: " + key);
                        continue;
                    }
                    char c = key.charAt(0);
                    String matStr = ingSec.getString(key);
                    RecipeChoice choice = ingredientChoice(matStr);
                    if (choice == null) {
                        plugin.getLogger().warning("shaped." + id + " unknown ingredient: " + matStr);
                        continue;
                    }
                    ingMap.put(c, choice);
                }
                ShapedRecipe recipe = new ShapedRecipe(key(id), result);
                recipe.shape(shape);
                ingMap.forEach(recipe::setIngredient);
                addRecipe(recipe);
                api.messages().info("RECIPE_SHAPED_LOADED", "id", id);
            }
        }

        /* -------- SHAPELESS -------- */
        ConfigSection shapelessSec = recipesSec.getSection("shapeless");
        if (shapelessSec != null) {
            for (String id : shapelessSec.getKeys(false)) {
                ConfigSection rSec = shapelessSec.getSection(id);
                if (rSec == null) continue;

                String resultMatStr = rSec.getString("result");
                int amount = rSec.getInt("amount", 1);
                if (amount <= 0) amount = 1;
                ItemStack result = createRecipeResult(resultMatStr, amount);
                if (result == null) {
                    plugin.getLogger().warning("shapeless." + id + " unknown result: " + resultMatStr);
                    continue;
                }

                List<String> ingList = rSec.getStringList("ingredients");
                if (ingList.isEmpty()) {
                    plugin.getLogger().warning("shapeless." + id + " missing ingredients");
                    continue;
                }

                ShapelessRecipe recipe = new ShapelessRecipe(key(id), result);
                for (String matStr : ingList) {
                    RecipeChoice choice = ingredientChoice(matStr);
                    if (choice == null) {
                        plugin.getLogger().warning("shapeless." + id + " unknown ingredient: " + matStr);
                        continue;
                    }
                    recipe.addIngredient(choice);
                }
                addRecipe(recipe);
                api.messages().info("RECIPE_SHAPELESS_LOADED", "id", id);
            }
        }

        /* -------- FURNACE / SMOKER / BLAST / CAMPFIRE -------- */
        loadCookingSection(recipesSec.getSection("furnace"),  "furnace");
        loadCookingSection(recipesSec.getSection("smoker"),   "smoker");
        loadCookingSection(recipesSec.getSection("blast_furnace"), "blast_furnace");
        loadCookingSection(recipesSec.getSection("campfire"), "campfire");
        loadBrewingSection(recipesSec.getSection("brewing"));

        /* -------- SMITHING TRANSFORM -------- */
        ConfigSection smithTransSec = recipesSec.getSection("smithing_transform");
        if (smithTransSec != null) {
            for (String id : smithTransSec.getKeys(false)) {
                ConfigSection rSec = smithTransSec.getSection(id);
                if (rSec == null) continue;

                String resultMatStr = rSec.getString("result");
                ItemStack result = createRecipeResult(resultMatStr, rSec.getInt("amount", 1));
                if (result == null) {
                    plugin.getLogger().warning("smithing_transform." + id + " unknown result: " + resultMatStr);
                    continue;
                }

                String templateStr = rSec.getString("template");
                String baseStr     = rSec.getString("base");
                String addStr      = rSec.getString("addition");

                Material templateMat = Material.matchMaterial(templateStr.toUpperCase(Locale.ROOT));
                Material baseMat     = Material.matchMaterial(baseStr.toUpperCase(Locale.ROOT));
                Material addMat      = Material.matchMaterial(addStr.toUpperCase(Locale.ROOT));

                if (templateMat == null || baseMat == null || addMat == null) {
                    plugin.getLogger().warning("smithing_transform." + id + " invalid materials");
                    continue;
                }

                RecipeChoice template = new RecipeChoice.MaterialChoice(templateMat);
                RecipeChoice base     = new RecipeChoice.MaterialChoice(baseMat);
                RecipeChoice addition = new RecipeChoice.MaterialChoice(addMat);

                addSmithingTransform(id, result, template, base, addition);
                api.messages().info("RECIPE_SMITHING_TRANSFORM_LOADED", "id", id);
            }
        }

        /* -------- SMITHING TRIM -------- */
        ConfigSection smithTrimSec = recipesSec.getSection("smithing_trim");
        if (smithTrimSec != null) {
            for (String id : smithTrimSec.getKeys(false)) {
                ConfigSection rSec = smithTrimSec.getSection(id);
                if (rSec == null) continue;

                String templateStr = rSec.getString("template");
                String baseStr     = rSec.getString("base");
                String matStr      = rSec.getString("material");

                Material templateMat = Material.matchMaterial(templateStr.toUpperCase(Locale.ROOT));
                Material baseMat     = Material.matchMaterial(baseStr.toUpperCase(Locale.ROOT));
                Material materialMat = Material.matchMaterial(matStr.toUpperCase(Locale.ROOT));

                if (templateMat == null || baseMat == null || materialMat == null) {
                    plugin.getLogger().warning("smithing_trim." + id + " invalid materials");
                    continue;
                }

                RecipeChoice template = new RecipeChoice.MaterialChoice(templateMat);
                RecipeChoice base     = new RecipeChoice.MaterialChoice(baseMat);
                RecipeChoice material = new RecipeChoice.MaterialChoice(materialMat);

                addSmithingTrim(id, template, base, material);
                api.messages().info("RECIPE_SMITHING_TRIM_LOADED", "id", id);
            }
        }
        loadingOwner = "__root__";
    }

    /**
     * Load cooking recipes from a configuration section.
     *
     * @param sec The configuration section containing the recipes.
     * @param type The type of cooking recipe (furnace, smoker, blast_furnace, campfire).
     */
    private void loadCookingSection(ConfigSection sec, String type) {
        if (sec == null) return;

        for (String id : sec.getKeys(false)) {
            ConfigSection rSec = sec.getSection(id);
            if (rSec == null) continue;

            String inputStr  = rSec.getString("input");
            String resultStr = rSec.getString("result");
            int amount       = rSec.getInt("amount", 1);
            float exp        = (float) rSec.getDouble("exp", 0.0);
            int time         = rSec.getInt("time", 200);

            RecipeChoice input = ingredientChoice(inputStr);
            ItemStack result = createRecipeResult(resultStr, amount);
            if (input == null || result == null) {
                plugin.getLogger().warning(type + "." + id + " invalid input or result");
                continue;
            }

            switch (type) {
                case "furnace" -> addRecipe(new FurnaceRecipe(key(id), result, input, exp, time));
                case "smoker" -> addRecipe(new SmokingRecipe(key(id), result, input, exp, time));
                case "blast_furnace" -> addRecipe(new BlastingRecipe(key(id), result, input, exp, time));
                case "campfire" -> addRecipe(new CampfireRecipe(key(id), result, input, exp, time));
                default -> {
                }
            }
            api.messages().info("RECIPE_COOKING_LOADED", "type", type, "id", id);
        }
    }

    private ItemStack createRecipeResult(String configured, int amount) {
        if (configured == null || configured.isBlank()) return null;
        String value = configured.trim();
        boolean explicitCustom = value.regionMatches(true, 0, "custom:", 0, 7);
        boolean vanilla = value.regionMatches(true, 0, "minecraft:", 0, 10);
        if (!vanilla) {
            String customId = explicitCustom ? value.substring(7) : value;
            ItemStack custom = api.items().createCustomItem(customId, Math.max(1, amount));
            if (custom != null || explicitCustom) return custom;
        }
        Material material = Material.matchMaterial(vanilla ? value.substring(10) : value);
        return material == null ? null : new ItemStack(material, Math.max(1, amount));
    }

    private RecipeChoice ingredientChoice(String configured) {
        if (configured == null || configured.isBlank()) return null;
        String value = configured.trim();
        boolean explicitCustom = value.regionMatches(true, 0, "custom:", 0, 7);
        boolean vanilla = value.regionMatches(true, 0, "minecraft:", 0, 10);
        if (!vanilla) {
            ItemStack custom = api.items().createCustomItem(explicitCustom ? value.substring(7) : value, 1);
            if (custom != null) return RecipeChoice.exactChoice(custom);
            if (explicitCustom) return null;
        }
        Material material = Material.matchMaterial(vanilla ? value.substring(10) : value);
        return material == null ? null : new RecipeChoice.MaterialChoice(material);
    }

    private void loadBrewingSection(ConfigSection section) {
        if (section == null) return;
        for (String id : section.getKeys(false)) {
            ConfigSection recipe = section.getSection(id, false);
            if (recipe == null) continue;
            RecipeChoice ingredient = ingredientChoice(recipe.getString("ingredient"));
            PotionEffectType effect = Registry.MOB_EFFECT.get(NamespacedKey.minecraft(
                recipe.getString("effect").toLowerCase(Locale.ROOT)));
            if (ingredient == null || effect == null) {
                plugin.getLogger().warning("brewing." + id + " has an invalid ingredient or effect");
                continue;
            }
            String configuredResult = recipe.getString("result", "").trim();
            ItemStack result = configuredResult.isBlank() ? new ItemStack(Material.POTION)
                : createRecipeResult(configuredResult, 1);
            if (result == null || !(result.getItemMeta() instanceof PotionMeta meta)) {
                plugin.getLogger().warning("brewing." + id + " result must be a potion or registered potion item");
                continue;
            }
            meta.addCustomEffect(new PotionEffect(effect, Math.max(1, recipe.getInt("duration-ticks", 3600)),
                Math.max(0, recipe.getInt("amplifier", 0))), true);
            String name = recipe.getString("name", "").trim();
            if (!name.isEmpty()) meta.displayName(dev.stemcraft.api.util.TextUtil.colourise(name)
                .decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
            String color = recipe.getString("color", "").replace("#", "");
            try { if (!color.isEmpty()) meta.setColor(Color.fromRGB(Integer.parseInt(color, 16))); }
            catch (IllegalArgumentException ignored) { plugin.getLogger().warning("brewing." + id + " has an invalid color"); }
            result.setItemMeta(meta);

            RecipeChoice input = potionInputChoice(recipe.getString("input", "AWKWARD"));
            if (input == null) continue;
            NamespacedKey key = key("brew_" + id);
            Bukkit.removeRecipe(key);
            addRecipe(new BrewingRecipe(key, result, input, ingredient));
        }
    }

    private RecipeChoice potionInputChoice(String configured) {
        String value = configured.trim();
        if (value.regionMatches(true, 0, "effect:", 0, 7)) {
            PotionEffectType effect = Registry.MOB_EFFECT.get(NamespacedKey.minecraft(value.substring(7).toLowerCase(Locale.ROOT)));
            if (effect == null) return null;
            ItemStack example = new ItemStack(Material.POTION);
            PotionMeta meta = (PotionMeta) example.getItemMeta();
            meta.addCustomEffect(new PotionEffect(effect, 3600, 0), true);
            example.setItemMeta(meta);
            return RecipeChoice.predicateChoice(item -> item.getItemMeta() instanceof PotionMeta potion
                && potion.hasCustomEffect(effect), example);
        }
        PotionType type;
        try { type = PotionType.valueOf(value.toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException ignored) { return null; }
        ItemStack example = new ItemStack(Material.POTION);
        PotionMeta meta = (PotionMeta) example.getItemMeta();
        meta.setBasePotionType(type);
        example.setItemMeta(meta);
        return RecipeChoice.predicateChoice(item -> item.getItemMeta() instanceof PotionMeta potion
            && potion.getBasePotionType() == type, example);
    }

    /**
     * Remove a recipe by its namespaced key.
     *
     * @param name The namespaced key of the recipe to remove.
     */
    @Override
    public void remove(@NonNull String name) {
        NamespacedKey namespaceItem = NamespacedKey.fromString(name);
        if (namespaceItem != null) {
            Bukkit.removeRecipe(namespaceItem);
        }
    }

    /**
     * Create a NamespacedKey for the plugin with the given id.
     *
     * @param id The id for the NamespacedKey.
     * @return The created NamespacedKey.
     */
    private NamespacedKey key(String id) {
        String normalized = id.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "_");
        if ("__root__".equals(loadingOwner)) return new NamespacedKey(plugin, normalized);
        String owner = loadingOwner == null ? "pack" : loadingOwner.toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9._-]", "_");
        return new NamespacedKey(plugin, owner + "_" + normalized);
    }

    private boolean addRecipe(org.bukkit.inventory.Recipe recipe) {
        boolean added = Bukkit.addRecipe(recipe);
        if (added && recipe instanceof org.bukkit.Keyed keyed) {
            ownedRecipes.computeIfAbsent(loadingOwner, ignored -> new java.util.HashSet<>()).add(keyed.getKey());
        }
        return added;
    }

    private @NotNull String formatMaterialName(@NotNull Material material) {
        NamespacedKey key = material.getKey();
        if (MINECRAFT_NAMESPACE.equals(key.getNamespace())) {
            return key.getKey();
        }

        return key.asString();
    }

    // Shaped: shape like new String[]{"ABC", "A A", " B "}
    /**
     * Add a shaped crafting recipe.
     *
     * @param id The unique identifier for the recipe.
     * @param result The resulting ItemStack from the recipe.
     * @param shape The shape of the recipe as an array of strings.
     * @param ingredients A map of characters to Materials representing the ingredients.
     */
    @Override
    public void addShaped(@NotNull String id, @NotNull ItemStack result, @NotNull String[] shape, @NotNull Map<Character, Material> ingredients) {
        ShapedRecipe recipe = new ShapedRecipe(key(id), result);
        recipe.shape(shape);

        for (Map.Entry<Character, Material> entry : ingredients.entrySet()) {
            recipe.setIngredient(entry.getKey(), entry.getValue());
        }

        addRecipe(recipe);
    }

    /**
     * Add a shapeless crafting recipe.
     *
     * @param id The unique identifier for the recipe.
     * @param result The resulting ItemStack from the recipe.
     * @param inputs The input Materials for the recipe.
     */
    @Override
    public void addShapeless(@NotNull String id, @NotNull ItemStack result, @NotNull Material... inputs) {
        ShapelessRecipe recipe = new ShapelessRecipe(key(id), result);
        for (Material mat : inputs) {
            recipe.addIngredient(mat);
        }
        addRecipe(recipe);
    }

    /**
     * Add a furnace cooking recipe.
     *
     * @param id The unique identifier for the recipe.
     * @param input The input Material for the recipe.
     * @param output The resulting ItemStack from the recipe.
     * @param exp The experience gained from the recipe.
     * @param cookTicks The cooking time in ticks.
     */
    @Override
    public void addFurnace(@NotNull String id, @NotNull Material input, @NotNull ItemStack output, float exp, int cookTicks) {
        FurnaceRecipe recipe = new FurnaceRecipe(key(id), output, input, exp, cookTicks);
        recipe.setCategory(CookingBookCategory.MISC);
        addRecipe(recipe);
    }

    /**
     * Add a smoker cooking recipe.
     *
     * @param id The unique identifier for the recipe.
     * @param input The input Material for the recipe.
     * @param output The resulting ItemStack from the recipe.
     * @param exp The experience gained from the recipe.
     * @param cookTicks The cooking time in ticks.
     */
    @Override
    public void addSmoker(@NotNull String id, @NotNull Material input, @NotNull ItemStack output, float exp, int cookTicks) {
        SmokingRecipe recipe = new SmokingRecipe(key(id), output, input, exp, cookTicks);
        recipe.setCategory(CookingBookCategory.FOOD);
        addRecipe(recipe);
    }

    /**
     * Add a blast furnace cooking recipe.
     *
     * @param id The unique identifier for the recipe.
     * @param input The input Material for the recipe.
     * @param output The resulting ItemStack from the recipe.
     * @param exp The experience gained from the recipe.
     * @param cookTicks The cooking time in ticks.
     */
    @Override
    public void addBlastFurnace(@NotNull String id, @NotNull Material input, @NotNull ItemStack output, float exp, int cookTicks) {
        BlastingRecipe recipe = new BlastingRecipe(key(id), output, input, exp, cookTicks);
        recipe.setCategory(CookingBookCategory.BLOCKS);
        addRecipe(recipe);
    }

    /**
     * Add a campfire cooking recipe.
     *
     * @param id The unique identifier for the recipe.
     * @param input The input Material for the recipe.
     * @param output The resulting ItemStack from the recipe.
     * @param exp The experience gained from the recipe.
     * @param cookTicks The cooking time in ticks.
     */
    @Override
    public void addCampfire(@NotNull String id, @NotNull Material input, @NotNull ItemStack output, float exp, int cookTicks) {
        CampfireRecipe recipe = new CampfireRecipe(key(id), output, input, exp, cookTicks);
        recipe.setCategory(CookingBookCategory.FOOD);
        addRecipe(recipe);
    }

    /**
     * Add a stonecutter recipe.
     *
     * @param input The input Material for the recipe.
     * @param output The output Material from the recipe.
     * @param amount The amount of the output Material.
     */
    @Override
    public void addStonecutter(@NotNull Material input, @NotNull Material output, int amount) {
        ItemStack result = new ItemStack(output, amount);
        String id = "stonecut_" + input.name().toLowerCase() + "_to_" + output.name().toLowerCase();
        StonecuttingRecipe recipe = new StonecuttingRecipe(key(id), result, input);
        addRecipe(recipe);
    }

    // Smithing Transform: template + base + addition -> new item
    // Example: netherite upgrade (template, diamond chestplate, netherite ingot)

    /**
     * Add a smithing transform recipe.
     *
     * @param id The unique identifier for the recipe.
     * @param result The resulting ItemStack from the smithing process.
     * @param template The template RecipeChoice for the smithing recipe.
     * @param base The base RecipeChoice for the smithing recipe.
     * @param addition The addition RecipeChoice for the smithing recipe.
     */
    @Override
    public void addSmithingTransform(
            @NonNull String id,
            @NonNull ItemStack result,
            @NonNull RecipeChoice template,
            @NonNull RecipeChoice base,
            @NonNull RecipeChoice addition
    ) {
        SmithingTransformRecipe recipe =
                new SmithingTransformRecipe(key(id), result, template, base, addition);
        addRecipe(recipe);
    }

    // Smithing Trim: template + armor + material -> trimmed armor
    /**
     * Add a smithing trim recipe.
     *
     * @param id The unique identifier for the recipe.
     * @param template The template RecipeChoice for the smithing trim recipe.
     * @param baseArmor The base armor RecipeChoice for the smithing trim recipe.
     * @param material The material RecipeChoice for the smithing trim recipe.
     */
    @Override
    public void addSmithingTrim(
            @NonNull String id,
            @NonNull RecipeChoice template,
            @NonNull RecipeChoice baseArmor,
            @NonNull RecipeChoice material
    ) {
        SmithingTrimRecipe recipe =
                new SmithingTrimRecipe(key(id), template, baseArmor, material, trimPattern(template));
        addRecipe(recipe);
    }

    /** Preserve the template inference of the former four-argument Paper constructor. */
    static TrimPattern trimPattern(RecipeChoice template) {
        Material material = template instanceof RecipeChoice.ExactChoice exact ? exact.getChoices().getFirst().getType()
            : template instanceof RecipeChoice.MaterialChoice choices ? choices.getChoices().getFirst() : null;
        if (material != null) {
            String name = material.name().toLowerCase(Locale.ROOT);
            String suffix = "_armor_trim_smithing_template";
            if (name.endsWith(suffix)) {
                TrimPattern pattern = RegistryAccess.registryAccess().getRegistry(RegistryKey.TRIM_PATTERN).get(NamespacedKey.minecraft(name.substring(0, name.length() - suffix.length())));
                if (pattern != null) return pattern;
            }
        }
        return TrimPattern.BOLT;
    }
}

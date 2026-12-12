/*
 * STEMCraft - Minecraft Plugin
 * Copyright (C) 2026 James Collins
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package dev.stemcraft.service;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigSection;
import dev.stemcraft.api.service.condition.ConditionContext;
import dev.stemcraft.api.service.editor.WebViewAdvanced;
import dev.stemcraft.api.service.editor.WebViewFields;
import dev.stemcraft.api.service.editor.WebViewStarters;
import dev.stemcraft.api.service.editor.EditorWebContext;
import dev.stemcraft.api.service.editor.EditorWebModule;
import dev.stemcraft.api.service.editor.EditorWebResponse;
import dev.stemcraft.api.service.editor.WebView;
import dev.stemcraft.api.service.editor.WebViewBadge;
import dev.stemcraft.api.service.editor.WebViewButton;
import dev.stemcraft.api.service.editor.WebViewCards;
import dev.stemcraft.api.service.editor.WebViewComponent;
import dev.stemcraft.api.service.editor.WebViewDialog;
import dev.stemcraft.api.service.editor.WebViewDataEditor;
import dev.stemcraft.api.service.editor.WebViewDocumentPicker;
import dev.stemcraft.api.service.editor.WebViewEmpty;
import dev.stemcraft.api.service.editor.WebViewList;
import dev.stemcraft.api.service.editor.WebViewField;
import dev.stemcraft.api.service.editor.WebViewForm;
import dev.stemcraft.api.service.editor.WebViewItem;
import dev.stemcraft.api.service.editor.WebViewLink;
import dev.stemcraft.api.service.editor.WebViewOption;
import dev.stemcraft.api.service.editor.WebViewPanel;
import dev.stemcraft.api.service.editor.WebViewRules;
import dev.stemcraft.api.service.editor.WebViewSubview;
import dev.stemcraft.api.service.loot.LootService;
import dev.stemcraft.api.service.web.WebServiceRequest;
import org.bukkit.Location;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockState;
import org.bukkit.block.Biome;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * General loot evaluation service.  The first consumer is MOB_DEATH; the
 * evaluator deliberately has no dependency on a particular mob or item.
 *
 * <p>Chance and quantity are evaluated once per entry per event.  A removal
 * quantity is then consumed across matching stacks in list order.  A failed
 * REPLACE roll never removes its source stack.</p>
 */
public final class LootServiceImpl extends BaseService implements LootService {
    private record BrokenTool(Location location, int tick, Material tool, ItemStack stack) { }
    private final Map<java.util.UUID, BrokenTool> brokenTools = new java.util.HashMap<>();
    private record BreakKey(java.util.UUID player, Location location) { }
    private record ScriptBreak(BlockBreakEvent event, Material before, BrokenTool held) {
        boolean succeeded() { return !event.isCancelled() && event.getBlock().getType() != before; }
    }
    private final Map<BreakKey, ScriptBreak> pendingScriptBreaks = new HashMap<>();

    private static final String MOB_DEATH = "mob-death";
    private static final String BLOCK_BREAK = "block-break";
    private static final String SPAWN_REASON = "workshop_spawn_reason";
    private static final String SPAWN_BIOME = "workshop_spawn_biome";
    private static final Gson EDITOR_GSON = new GsonBuilder().serializeNulls().create();

    private final Map<String, LootTable> tables = new LinkedHashMap<>();
    private final Map<String, Set<String>> ownedTables = new HashMap<>();
    private NamespacedKey spawnReasonKey;
    private NamespacedKey spawnBiomeKey;

    public LootServiceImpl(STEMCraft plugin, STEMCraftAPI api) {
        super(plugin, api, "loot");
    }

    @Override
    public void onEnable() {
        spawnReasonKey = new NamespacedKey(plugin, SPAWN_REASON);
        spawnBiomeKey = new NamespacedKey(plugin, SPAWN_BIOME);
        if (plugin.contentPacks() != null) {
            plugin.contentPacks().registerHandler("loot", this::reloadContentPack, this::unloadContentPack,
                this::validateContentPack);
        }
        if (api.editorWeb() != null) api.editorWeb().registerModule(new LootEditorModule());
        api.events().register(CreatureSpawnEvent.class, this::recordSpawnContext, EventPriority.MONITOR, false);
        // Apply before feature/minigame listeners so their existing clear/restrict
        // rules can remove workshop drops in the same way they remove vanilla drops.
        api.events().register(EntityDeathEvent.class, this::handleDeath, EventPriority.LOWEST, true);
        api.events().register(BlockBreakEvent.class, this::captureBlockBreak, EventPriority.MONITOR, true);
        api.events().register(org.bukkit.event.player.PlayerQuitEvent.class, event -> {
            var player = event.getPlayer().getUniqueId();
            brokenTools.remove(player);
            pendingScriptBreaks.keySet().removeIf(key -> key.player().equals(player));
        });
        api.events().register(BlockDropItemEvent.class, this::handleBlockDrops, EventPriority.HIGHEST, true);
        reloadAll();
    }

    @Override
    public void onReload() {
        super.onReload();
        reloadAll();
        if (plugin.contentPacks() != null) plugin.contentPacks().activateEnabledPacks();
    }

    @Override
    public void onDisable() {
        pendingScriptBreaks.clear();
        brokenTools.clear();
        tables.clear();
        ownedTables.clear();
    }

    /** Reconcile one pack without disturbing tables owned by other packs. */
    public boolean reloadContentPack(@NotNull String packId) {
        unloadContentPack(packId);
        if (plugin.contentPacks() == null) return true;
        var info = plugin.contentPacks().find(packId);
        if (info == null || !info.enabled()) return true;

        List<LootTable> loaded = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (ContentPackDocument document : plugin.contentPacks().documents(packId)) {
            loaded.addAll(parseDocument(document, errors));
        }
        if (!errors.isEmpty()) {
            plugin.getLogger().warning("[loot] Refusing to activate '" + packId + "': " + String.join(" | ", errors));
            return false;
        }
        Set<String> ids = ConcurrentHashMap.newKeySet();
        for (LootTable table : loaded) {
            if (!ids.add(table.id()) || tables.containsKey(table.id())) {
                plugin.getLogger().warning("[loot] Duplicate table ID '" + table.id() + "' in pack '" + packId + "'.");
                return false;
            }
        }
        for (LootTable table : loaded) tables.put(table.id(), table);
        ownedTables.put(normalize(packId), ids);
        return true;
    }

    public void unloadContentPack(@NotNull String packId) {
        Set<String> ids = ownedTables.remove(normalize(packId));
        if (ids != null) ids.forEach(tables::remove);
    }

    /** Validate table syntax without mutating the active table registry. */
    public List<String> validateContentPack(@NotNull String packId) {
        if (plugin.contentPacks() == null) return List.of();
        List<String> errors = new ArrayList<>();
        for (ContentPackDocument document : plugin.contentPacks().documents(packId)) {
            parseDocument(document, errors);
        }
        return List.copyOf(errors);
    }

    public void reloadAll() {
        tables.clear();
        ownedTables.clear();
    }

    @Override
    public @NotNull List<String> tableIds() {
        return tables.keySet().stream().sorted().toList();
    }

    @Override
    public @NotNull List<LootDrop> simulate(@NotNull String tableId, int rolls, @NotNull LootContext context,
                                            @NotNull Random random) {
        LootTable table = tables.get(normalize(tableId));
        if (table == null || rolls <= 0) return List.of();
        int boundedRolls = Math.min(100_000, rolls);
        Map<String, Integer> totals = new HashMap<>();
        for (int roll = 0; roll < boundedRolls; roll++) {
            List<ItemStack> drops = initialDrops(context);
            evaluate(table, context, random, drops);
            for (ItemStack drop : drops) {
                if (drop == null || drop.getType().isAir() || drop.getAmount() <= 0) continue;
                totals.merge(canonical(drop), drop.getAmount(), Integer::sum);
            }
        }
        return totals.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .map(entry -> new LootDrop(entry.getKey(), entry.getValue()))
            .toList();
    }

    private final class LootEditorModule implements EditorWebModule {
        @Override public @NotNull String id() { return "loot"; }
        @Override public @NotNull String title() { return "Drops"; }
        @Override public @NotNull String icon() { return "boxes"; }
        @Override public @NotNull String description() { return "Choose what falls out when a block breaks or a mob is defeated."; }
        @Override public @NotNull String readPermission() { return "stemcraft.command.stemcraft.loot"; }
        @Override public @NotNull String writePermission() { return "stemcraft.command.stemcraft.loot"; }

        @Override public @NotNull WebView view(@NotNull EditorWebContext context,
                                                @NotNull WebServiceRequest request) {
            return typedLootEditorView(context, request);
        }

        @Override public @NotNull EditorWebResponse handle(@NotNull EditorWebContext context, @NotNull String path,
                                                            @NotNull WebServiceRequest request) {
            return handleEditorRequest(context, path, request);
        }
    }

    private @NotNull WebView typedLootEditorView(@NotNull EditorWebContext context,
                                                  @NotNull WebServiceRequest request) {
        ContentPackServiceImpl packs = plugin.contentPacks();
        List<LootEditorDefinition> definitions = lootEditorDefinitions(packs);
        String packFilter = request.queryParam("pack");
        if (packFilter != null && !packFilter.isBlank())
            definitions = definitions.stream().filter(definition -> definition.pack().equalsIgnoreCase(packFilter)).toList();
        String selectedFile = request.queryParam("file");
        if (packs != null && selectedFile != null && !selectedFile.isBlank()) {
            String packId = request.queryParam("pack");
            ContentPackServiceImpl.EditorDataSnapshot snapshot = packs.editorData(packId, selectedFile);
            if (snapshot == null) return new WebView("loot", "Drops", "", context.writable(), List.of(
                new WebViewSubview(selectedFile, WebViewButton.navigate("back-to-loot", "Back", Map.of())),
                new WebViewEmpty("That configuration file could not be opened.")));
            String table = request.queryParam("table");
            Map<String, String> backQuery = table == null || table.isBlank()
                ? Map.of("pack", packId) : Map.of("table", table, "pack", packId);
            WebViewButton save = new WebViewButton("request", "save-config", "Save changes", "primary",
                "data", "PUT", Map.of(), Map.of(), null, Map.of());
            WebViewForm form = new WebViewForm("loot-config-editor", List.of(),
                List.of(new WebViewDataEditor("data", "Values", 2)),
                context.writable() ? List.of(save) : List.of(), 1, "", true, "");
            return new WebView("loot", selectedFile, "", context.writable(), List.of(
                new WebViewSubview(selectedFile, WebViewButton.navigate("back-to-loot", "Back", backQuery)),
                new WebViewPanel("Configuration fields", snapshot.pack() + " / " + snapshot.file(), 1,
                    List.of(form))),
                Map.of("pack", snapshot.pack(), "file", snapshot.file(), "revision", snapshot.revision(), "data", snapshot.data()));
        }
        String selectedKey = request.queryParam("table");
        if (selectedKey != null && !selectedKey.isBlank()) {
            LootEditorDefinition selected = definitions.stream().filter(definition -> definition.key().equals(selectedKey))
                .findFirst().orElse(null);
            if (selected == null) {
                return new WebView("loot", "Drops", "", context.writable(), List.of(
                    new WebViewSubview(selectedKey, WebViewButton.navigate("back", "Back", Map.of())),
                    new WebViewEmpty("Loot table not found.")));
            }
            WebViewButton addDrop = context.writable() && packs != null && editableTableId(selected.id())
                ? typedCreateLootAction(packs, selected.pack(), selected.file(), selected.id(),
                    normalize(text(selected.table().get("target")))) : null;
            List<WebViewButton> actions = addDrop == null ? List.of() : List.of(addDrop);
            String title = EditorLabels.title(selected.id());
            return new WebView("loot", title, "", context.writable(), List.of(
                new WebViewSubview(title, WebViewButton.navigate("back", "All drops", packQuery(packFilter))),
                new WebViewPanel("What drops?", displayTarget(selected.table()) + " · " + EditorLabels.title(selected.pack()), 1,
                    List.of(new WebViewList("", dropCards(selected, context.writable()), false, "",
                        "Nothing drops yet. Add an item to get started.")), actions, ""),
                new WebViewAdvanced("Advanced drop rules and files", List.of(
                    new WebViewRules(typedEditorRules(selected.table())),
                    new WebViewDocumentPicker("loot", selected.pack(), typedLootEditorDocuments(packs, selected.pack()))))
            ));
        }

        List<WebViewItem> items = definitions.stream().map(definition -> {
            Map<String,String> query = new LinkedHashMap<>(packQuery(packFilter));
            query.put("table", definition.key());
            return new WebViewItem(definition.key(), EditorLabels.title(definition.id()), EditorLabels.title(definition.pack()),
                List.of(new WebViewBadge(displayTarget(definition.table()), "default")),
                WebViewButton.navigate("open-" + definition.key(), "Open drop", query));
        }).toList();
        boolean canCreate = context.writable() && packs != null;
        boolean hasPacks = packs != null && packs.packs().stream().anyMatch(info -> info.valid());
        if (canCreate && packFilter != null && !packFilter.isBlank())
            canCreate = packs.packs().stream().anyMatch(info -> info.id().equals(packFilter) && info.valid());
        String chosenPack = packQuery(packFilter).get("pack");
        List<WebViewField> simulationFields = List.of(
            new WebViewField("select", "table", "What drop are you testing?", definitions.isEmpty() ? "" : definitions.getFirst().id(), "", true, null,
                definitions.stream().map(definition -> new WebViewOption(definition.id(), EditorLabels.title(definition.id()))).toList()),
            WebViewField.number("rolls", "How many times?", "10", "", true, "1", "100000", "1"),
            WebViewField.suggestion("entity", "Mob (optional)", "ZOMBIE", lootEntityOptions(), false),
            WebViewField.suggestion("block", "Block (optional)", "OAK_LOG", lootBlockOptions(), false),
            WebViewField.suggestion("biome", "Biome (optional)", "Search biomes", lootBiomeOptions(), false)
                .withHelp("Leave blank to test the table in any biome."),
            WebViewField.suggestion("world", "World (optional)", "Search loaded worlds", worldOptions(), false)
                .withHelp("Leave blank to test without a world-specific rule.")
        );
        WebViewButton simulate = new WebViewButton("request", "simulate", "Run test", "default", "simulate", "POST",
            Map.of(), Map.of(), null, Map.of("target", "loot-simulation-result", "items", "drops", "label", "item",
                "value", "amount", "empty", "No drops.", "refresh", false));
        WebViewForm simulation = new WebViewForm("loot-simulation", simulationFields.subList(0, 2),
            List.of(new WebViewAdvanced("Test specific conditions",
                List.of(new WebViewFields(simulationFields.subList(2, simulationFields.size()), 2)))),
            List.of(simulate), 2, "", false, "loot-simulation-result");
        List<WebViewComponent> components = new ArrayList<>();
        if (chosenPack != null) components.add(new WebViewSubview(EditorLabels.title(chosenPack),
            WebViewButton.navigate("all-drops", "All packs’ drops", Map.of())));
        if (canCreate && hasPacks) components.add(new WebViewPanel("Make a drop",
            "Pick an example or choose your own block, mob and reward.", 1,
            List.of(new WebViewStarters(List.of(
                new WebViewStarters.Starter("Zombie bonus", "Give players 3 emeralds when they defeat a zombie.", "mob",
                    typedCreateLootAction(packs, chosenPack, null, null, MOB_DEATH, true)),
                new WebViewStarters.Starter("Create blank", "Choose what happens and what item players get.", "cube",
                    typedCreateLootAction(packs, chosenPack, null, null, null))))), List.of(), ""));
        else if (context.writable() && !hasPacks) components.add(new WebViewPanel("First, make a pack",
            "A pack keeps your drops and other creations together.", 1, List.of(),
            List.of(WebViewButton.moduleNavigate("create-a-pack", "Go to packs", "packs", Map.of())), ""));
        components.add(new WebViewPanel("Find a drop", 1,
            List.of(new WebViewCards(items, 3, "No saved drops yet.", "Search drops"))));
        if (!definitions.isEmpty()) components.add(new WebViewPanel("Try it out",
            "Test drops here without changing your Minecraft world.", 1, List.of(simulation), List.of(), ""));
        return new WebView("loot", "Drops", "", context.writable(), components);
    }

    private static Map<String,String> packQuery(String pack) {
        return pack == null || pack.isBlank() ? Map.of() : Map.of("pack", pack);
    }

    private static boolean editableTableId(String id) {
        return id.matches("[a-zA-Z0-9_-]+");
    }

    private static boolean ordinaryRule(Map<?,?> rule) {
        String operation = text(rule.get("operation"));
        return operation == null || operation.isBlank() || Set.of("APPEND","REPLACE").contains(operation.toUpperCase(Locale.ROOT));
    }

    private List<WebViewItem> dropCards(LootEditorDefinition definition, boolean writable) {
        Object raw = definition.table().get("rules");
        if (!(raw instanceof List<?> rules)) return List.of();
        List<WebViewItem> cards = new ArrayList<>();
        for (int r = 0; r < rules.size(); r++) {
            if (!(rules.get(r) instanceof Map<?,?> rule) || !(rule.get("entries") instanceof List<?> entries)) continue;
            for (int e = 0; e < entries.size(); e++) {
                if (!(entries.get(e) instanceof Map<?,?> entry)) continue;
                String item = text(entry.get("item"));
                if (item == null || item.isBlank()) continue;
                int min = integer(entry.get("min"), 1);
                int max = integer(entry.get("max"), min);
                double chance = number(entry.get("chance"), 1D) * 100;
                String key = "drop-" + r + "-" + e;
                var action = writable && ordinaryRule(rule) && editableTableId(definition.id()) && !definition.revision().isBlank()
                    ? WebViewButton.dialog(key, "Edit drop", "default", "entry",
                        Map.of("pack", definition.pack(), "file", definition.file(), "table", definition.id(),
                            "rule", r, "entry", e, "revision", definition.revision()),
                        new WebViewDialog("Edit " + EditorLabels.title(item), "Save drop", List.of(
                            itemField(item),
                            WebViewField.number("min", "How many at least?", String.valueOf(min), "", true, "1", null, "1"),
                            WebViewField.number("max", "How many at most?", String.valueOf(max), "", true, "1", null, "1"),
                            WebViewField.number("chancePercent", "Chance to drop (%)", percent(chance), "", true, "0", "100", "any")
                                .withHelp("25 means about one time in four.")), 2))
                    : null;
                cards.add(new WebViewItem(key, EditorLabels.title(item), describeConditions(rule),
                    List.of(new WebViewBadge((min == max ? String.valueOf(min) : min + " to " + max) + " items", "default"),
                        new WebViewBadge(chance == 100 ? "Every time" : percent(chance) + "% chance", "default")), action));
            }
        }
        return List.copyOf(cards);
    }

    private WebViewField itemField(String selected) {
        return WebViewField.suggestion("item", "Item to drop", "Search items", lootItemOptions(), true)
            .withHelp("Choose a Minecraft item or one of your custom items.")
            .withLink(new WebViewLink("items", "item", "Open custom item", Map.of(), "*:"))
            .withValue(selected);
    }

    private static String percent(double value) {
        return Double.isFinite(value) ? java.math.BigDecimal.valueOf(value).round(new java.math.MathContext(10))
            .stripTrailingZeros().toPlainString() : "0";
    }

    private static String describeConditions(Map<?,?> rule) {
        Map<String,Object> conditions = stringMap(rule.get("conditions"));
        if (conditions.isEmpty()) return "Any matching block or mob";
        return conditions.entrySet().stream().map(entry -> {
            String title = switch (entry.getKey()) {
                case "entity-type" -> "Mob";
                case "player-kill" -> "Defeated by a player";
                default -> EditorLabels.title(entry.getKey());
            };
            String values = entry.getValue() instanceof Collection<?> list
                ? list.stream().map(String::valueOf).map(EditorLabels::title).collect(java.util.stream.Collectors.joining(", "))
                : EditorLabels.title(String.valueOf(entry.getValue()));
            return title + ": " + values;
        }).collect(java.util.stream.Collectors.joining(" · "));
    }

    private @NotNull WebViewButton typedCreateLootAction(@NotNull ContentPackServiceImpl packs,
                                                          String presetPack, String presetFile,
                                                          String presetTable, String presetTarget) {
        return typedCreateLootAction(packs, presetPack, presetFile, presetTable, presetTarget, false);
    }

    private @NotNull WebViewButton typedCreateLootAction(@NotNull ContentPackServiceImpl packs,
                                                         String presetPack, String presetFile,
                                                         String presetTable, String presetTarget, boolean zombieStarter) {
        List<WebViewField> fields = new ArrayList<>();
        Map<String, Object> payload = new LinkedHashMap<>();
        if (presetPack == null || presetPack.isBlank()) {
            List<WebViewOption> choices = new ArrayList<>();
            choices.add(new WebViewOption("", "Choose a content pack"));
            packs.packs().stream().filter(info -> info.valid())
                .map(info -> new WebViewOption(info.id(), EditorLabels.title(info.id()) + (info.enabled() ? "" : " (off)")))
                .forEach(choices::add);
            fields.add(WebViewField.select("pack", "Save to pack", choices)
                .withHelp("A pack keeps your creations together. Drops in an off pack won’t work until you turn it on.")
                .inStep(0));
        } else payload.put("pack", presetPack);
        if (presetFile != null && !presetFile.isBlank()) payload.put("file", presetFile);
        if (presetTable != null && !presetTable.isBlank()) payload.put("table", presetTable);
        else payload.put("newTable", true);
        if (presetTarget != null && !presetTarget.isBlank()) payload.put("target", presetTarget);
        if (presetTable == null || presetTable.isBlank()) {
            fields.add(WebViewField.text("table", "Give your drop a name", "For example: Forest treasure", true, null)
                .withValue(zombieStarter ? "Zombie bonus" : "").inStep(0));
            if (presetTarget == null || presetTarget.isBlank()) fields.add(WebViewField.select("target", "When should it drop?", List.of(
                new WebViewOption(BLOCK_BREAK, "When a block is broken"),
                new WebViewOption(MOB_DEATH, "When a mob is defeated")))
                .withHelp("Choose whether players get this drop from breaking a block or defeating a mob.").inStep(0));
        }
        if (presetTarget == null || presetTarget.isBlank() || BLOCK_BREAK.equals(presetTarget)) {
            fields.add(new WebViewField("multiselect", "blocks", "Blocks that can drop this item", "", "", false, null,
                lootBlockOptions(), Map.of(), true)
                .withHelp("Choose the blocks players break to get this drop. Search the list to find a block.")
                .visibleWhen("target", BLOCK_BREAK).inStep(0));
        }
        if (presetTarget == null || presetTarget.isBlank() || MOB_DEATH.equals(presetTarget)) {
            fields.add(WebViewField.suggestion("entity", "Mob that can drop this item", "Search mobs", lootEntityOptions(), false)
                .withHelp("Choose a creature, or leave blank to match any mob.")
                .withValue(zombieStarter ? "ZOMBIE" : "").visibleWhen("target", MOB_DEATH).inStep(0));
        }
        fields.add(itemField(zombieStarter ? "EMERALD" : "").inStep(1));
        fields.add(WebViewField.number("min", "How many items?", zombieStarter ? "3" : "1", "", true, "1", null, "1")
            .withHelp("This many items drop unless you set a larger amount in Advanced options.").inStep(1));
        fields.add(WebViewField.number("chancePercent", "Chance to drop (%)", "100", "0 to 100", true, "0", "100", "1")
            .withHelp("For example, 25 means this item drops about one time in four.").advanced().inStep(1));
        fields.add(WebViewField.number("max", "Largest amount (optional)", "", "", false, "1", null, "1")
            .withHelp("Leave blank to always drop the same amount.").advanced().inStep(1));
        fields.add(WebViewField.suggestion("world", "World (optional)", "Search loaded worlds", worldOptions(), false)
            .withHelp("Leave blank to allow this drop in every world.").advanced().inStep(1));
        fields.add(WebViewField.suggestion("biome", "Biome (optional)", "Search biomes", lootBiomeOptions(), false)
            .withHelp("Leave blank to allow this drop in every biome.").advanced().inStep(1));
        boolean isNew = presetTable == null || presetTable.isBlank();
        String title = isNew ? (zombieStarter ? "Make a zombie bonus" : "Make a drop")
            : "Add a drop to " + EditorLabels.title(presetTable);
        return WebViewButton.dialog("create", isNew ? "Start here" : "Add drop", "primary", "create", payload,
            new WebViewDialog(title, isNew ? "Create drop" : "Add drop", fields, 2, List.of("When it drops", "What drops")));
    }

    private @NotNull List<WebViewRules.Rule> typedEditorRules(@NotNull Map<String, Object> table) {
        List<WebViewRules.Rule> result = new ArrayList<>();
        for (Map<String, Object> rule : editorRulesRaw(table)) {
            result.add(new WebViewRules.Rule(String.valueOf(rule.get("drops")),
                String.valueOf(rule.get("conditions")), String.valueOf(rule.get("operation"))));
        }
        return List.copyOf(result);
    }

    private @NotNull List<Map<String, Object>> editorRulesRaw(@NotNull Map<String, Object> table) {
        List<Map<String, Object>> result = new ArrayList<>();
        Object rawRules = table.get("rules");
        if (!(rawRules instanceof Collection<?> rules)) return result;
        for (Object rawRule : rules) {
            if (!(rawRule instanceof Map<?, ?> rule)) continue;
            List<String> drops = new ArrayList<>();
            Object rawEntries = rule.get("entries");
            if (rawEntries instanceof Collection<?> entries) for (Object rawEntry : entries) {
                if (!(rawEntry instanceof Map<?, ?> entry)) continue;
                int min = integer(entry.get("min"), 1);
                int max = integer(entry.get("max"), min);
                int chance = (int) Math.round(number(entry.get("chance"), 1D) * 100D);
                Object item = entry.get("item");
                drops.add(String.valueOf(item == null ? "Unknown item" : item) + " × " + min + "-" + max + " (" + chance + "%)");
            }
            Map<String, Object> conditions = stringMap(rule.get("conditions"));
            String when = conditions.isEmpty() ? "Always" : conditions.entrySet().stream()
                .map(entry -> entry.getKey() + ": " + (entry.getValue() instanceof Collection<?> values
                    ? values.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(", "))
                    : String.valueOf(entry.getValue())))
                .collect(java.util.stream.Collectors.joining(" · "));
            Object operation = rule.get("operation");
            result.add(Map.of("drops", String.join(", ", drops.isEmpty() ? List.of("No drops") : drops),
                "conditions", when, "operation", String.valueOf(operation == null ? "Drop" : operation)));
        }
        return result;
    }

    private @NotNull List<WebViewOption> typedLootEditorDocuments(ContentPackServiceImpl packs, String packId) {
        if (packs == null) return List.of();
        return packs.documents(packId).stream()
            .filter(document -> !ContentPackServiceImpl.configurationMap(document.config(), "loot.tables").isEmpty())
            .map(document -> {
                String file = documentPath(document);
                return new WebViewOption(file, packId + " / " + file);
            }).sorted(Comparator.comparing(WebViewOption::label)).toList();
    }

    private @NotNull List<LootEditorDefinition> lootEditorDefinitions(ContentPackServiceImpl packs) {
        if (packs == null) return List.of();
        List<LootEditorDefinition> definitions = new ArrayList<>();
        for (var info : packs.packs()) {
            for (ContentPackDocument document : packs.documents(info.id())) {
                String file = documentPath(document);
                Map<String, Object> rawTables = ContentPackServiceImpl.configurationMap(document.config(), "loot.tables");
                for (Map.Entry<String, Object> table : rawTables.entrySet()) {
                    if (!(table.getValue() instanceof Map<?, ?> rawTable)) continue;
                    String key = info.id() + "|" + file + "|" + table.getKey();
                    ContentPackServiceImpl.DocumentSnapshot snapshot = packs.editorDocument(info.id(), file);
                    definitions.add(new LootEditorDefinition(key, table.getKey(), info.id(), file,
                        snapshot == null ? "" : snapshot.revision(), copyMap(rawTable)));
                }
            }
        }
        return definitions.stream().sorted(Comparator.comparing(LootEditorDefinition::id)
            .thenComparing(LootEditorDefinition::pack).thenComparing(LootEditorDefinition::file)).toList();
    }

    private @NotNull List<WebViewOption> lootItemOptions() {
        List<String> values = new ArrayList<>();
        for (Material material : Material.values()) if (!material.isAir() && material.isItem()) values.add(material.name());
        Map<String, String> namespaces = new LinkedHashMap<>();
        ContentPackServiceImpl packs = plugin.contentPacks();
        if (packs != null) for (var pack : packs.packs()) for (ContentPackDocument document : packs.documents(pack.id())) {
            ConfigSection items = document.config().getSection("custom-items", false);
            if (items != null) for (String id : items.getKeys(false)) namespaces.put(id.toLowerCase(Locale.ROOT), document.namespace());
        }
        values.addAll(api.items().customItemDefinitions().stream().map(definition ->
            namespaces.getOrDefault(definition.id().toLowerCase(Locale.ROOT), "stemcraft") + ":" + definition.id()).toList());
        return values.stream().distinct().sorted(String.CASE_INSENSITIVE_ORDER)
            .map(value -> new WebViewOption(value, EditorLabels.title(value))).toList();
    }

    private @NotNull List<WebViewOption> lootBlockOptions() {
        return java.util.Arrays.stream(Material.values()).filter(material -> material.isBlock() && !material.isAir())
            .map(Material::name).sorted().map(value -> new WebViewOption(value, EditorLabels.title(value))).toList();
    }

    private @NotNull List<WebViewOption> lootEntityOptions() {
        return java.util.Arrays.stream(EntityType.values()).map(EntityType::name).sorted()
            .map(value -> new WebViewOption(value, EditorLabels.title(value))).toList();
    }

    private @NotNull List<WebViewOption> lootBiomeOptions() {
        return RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME).keyStream().sorted()
            .map(key -> new WebViewOption(key.toString(), key.getKey().replace('_', ' '))).toList();
    }

    private @NotNull List<WebViewOption> worldOptions() {
        return Bukkit.getWorlds().stream().map(world -> new WebViewOption(world.getName(), world.getName())).toList();
    }

    private static @NotNull String displayTarget(@NotNull Map<String, Object> table) {
        return BLOCK_BREAK.equals(normalize(text(table.get("target")))) ? "When a block breaks" : "When a mob is defeated";
    }

    private EditorWebResponse handleEditorRequest(EditorWebContext context, String path, WebServiceRequest request) {
        ContentPackServiceImpl packs = plugin.contentPacks();
        try {
            if ("/data".equals(path) && "GET".equalsIgnoreCase(request.method())) {
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("kind", "loot");
                data.put("tables", tableIds());
                List<Map<String, Object>> documents = new ArrayList<>();
                List<Map<String, Object>> definitions = new ArrayList<>();
                List<Map<String, Object>> packOptions = new ArrayList<>();
                if (packs != null) {
                    for (var info : packs.packs()) {
                        packOptions.add(Map.of("id", info.id(), "enabled", info.enabled(), "valid", info.valid()));
                        for (ContentPackDocument document : packs.documents(info.id())) {
                            String file = document.packDirectory().toPath().relativize(document.file().toPath()).toString()
                                .replace(java.io.File.separatorChar, '/');
                            Map<String, Object> rawTables = ContentPackServiceImpl.configurationMap(document.config(), "loot.tables");
                            if (!rawTables.isEmpty()) {
                                documents.add(Map.of("pack", info.id(), "file", file,
                                    "label", info.id() + " / " + file));
                            }
                            for (Map.Entry<String, Object> table : rawTables.entrySet()) {
                                if (!(table.getValue() instanceof Map<?, ?> rawTable)) continue;
                                ContentPackServiceImpl.DocumentSnapshot snapshot = packs.editorDocument(info.id(), file);
                                if (snapshot == null) continue;
                                Map<String, Object> definition = new LinkedHashMap<>();
                                definition.put("id", table.getKey());
                                definition.put("pack", info.id());
                                definition.put("file", file);
                                definition.put("revision", snapshot.revision());
                                definition.put("table", copyConfigValue(rawTable));
                                definitions.add(definition);
                            }
                        }
                    }
                }
                data.put("documents", documents);
                data.put("definitions", definitions);
                data.put("packs", packOptions);
                data.put("items", api.items().customItemDefinitions().stream()
                    .map(definition -> definition.id()).sorted(String.CASE_INSENSITIVE_ORDER).toList());
                data.put("blocks", java.util.Arrays.stream(Material.values())
                    .filter(material -> material.isBlock() && !material.isAir())
                    .map(Material::name).sorted().toList());
                return json(200, data);
            }
            if ("/data".equals(path) && "PUT".equalsIgnoreCase(request.method())) {
                if (!context.writable()) return textResponse(403, "This link is read-only.");
                if (packs == null) return textResponse(503, "Content Packs are unavailable.");
                Map<?, ?> body = EDITOR_GSON.fromJson(request.bodyAsString(), Map.class);
                if (body == null || !(body.get("data") instanceof Map<?, ?> data))
                    return textResponse(400, "The editor did not submit configuration fields.");
                String pack = body.get("pack") == null ? "" : String.valueOf(body.get("pack"));
                String file = body.get("file") == null ? "" : String.valueOf(body.get("file"));
                String revision = body.get("revision") == null ? "" : String.valueOf(body.get("revision"));
                ContentPackServiceImpl.DocumentSaveResult result = packs.saveEditorData(pack, file, data, revision);
                return json(result.success() ? 200 : 409, result);
            }
            if ("/entry".equals(path) && "POST".equalsIgnoreCase(request.method())) {
                if (!context.writable()) return textResponse(403, "This link is read-only.");
                if (packs == null) return textResponse(503, "Content packs are unavailable.");
                Map<?, ?> body = EDITOR_GSON.fromJson(request.bodyAsString(), Map.class);
                if (body == null) return textResponse(400, "The drop form was empty.");
                String pack = requiredText(body.get("pack"), "Open a pack first.");
                String file = requiredText(body.get("file"), "Reopen the drop to find its file.");
                String tableId = requiredText(body.get("table"), "Open the drop again.");
                if (!editableTableId(tableId)) return textResponse(400, "Use Advanced to edit this drop.");
                String revision = requiredText(body.get("revision"), "Refresh the drop before saving.");
                var snapshot = packs.editorDocument(pack, file);
                if (snapshot == null || !snapshot.revision().equals(revision))
                    return textResponse(409, "This drop has changed. Refresh the page before editing it.");
                Object original = packs.editorValue(pack, file, "loot.tables." + tableId);
                if (!(original instanceof Map<?,?> rawTable)) return textResponse(404, "That drop no longer exists.");
                Map<String,Object> table = copyMap(rawTable);
                int r = integer(body.get("rule"), -1), e = integer(body.get("entry"), -1);
                if (!(table.get("rules") instanceof List<?> rules) || r < 0 || r >= rules.size()
                    || !(rules.get(r) instanceof Map<?,?> rule) || !ordinaryRule(rule)
                    || !(rule.get("entries") instanceof List<?> entries) || e < 0 || e >= entries.size()
                    || !(entries.get(e) instanceof Map<?,?> item))
                    return textResponse(404, "That item is not available for simple editing.");
                int min = integer(body.get("min"), 0), max = integer(body.get("max"), 0);
                double chance = number(body.get("chancePercent"), Double.NaN) / 100D;
                if (min < 1 || max < min || !Double.isFinite(chance) || chance < 0D || chance > 1D)
                    return textResponse(400, "Chance must be 0–100%, and the largest amount must be at least the smallest.");
                Map<String,Object> newItem = copyMap(item);
                newItem.put("item", requiredText(body.get("item"), "Choose an item to drop."));
                newItem.put("min", min);
                newItem.put("max", max);
                newItem.put("chance", chance);
                List<Object> newEntries = new ArrayList<>(entries);
                newEntries.set(e, newItem);
                Map<String,Object> newRule = copyMap(rule);
                newRule.put("entries", newEntries);
                List<Object> newRules = new ArrayList<>(rules);
                newRules.set(r, newRule);
                table.put("rules", newRules);
                var result = packs.saveEditorValue(pack, file, "loot.tables." + tableId, table, revision);
                return json(result.success() ? 200 : 409, Map.of("success", result.success(),
                    "message", result.success() ? "Drop saved." : result.message()));
            }
            if ("/create".equals(path) && "POST".equalsIgnoreCase(request.method())) {
                if (!context.writable()) return textResponse(403, "This link is read-only.");
                if (packs == null) return textResponse(503, "Content packs are unavailable.");
                Map<?, ?> body = EDITOR_GSON.fromJson(request.bodyAsString(), Map.class);
                String pack = requiredText(body.get("pack"), "Choose a content pack.");
                String file = text(body.get("file"));
                if (file == null || file.isBlank()) file = "configs/loot.yml";
                if (!file.contains("/")) file = "configs/" + file;
                String rawTitle = requiredText(body.get("table"), "Give your drop a name.");
                boolean newTable = Boolean.TRUE.equals(body.get("newTable"));
                String tableId = newTable ? EditorSlugs.itemId(rawTitle) : rawTitle;
                if (!editableTableId(tableId)) return textResponse(400, "Use Advanced to edit this drop.");
                String target = normalize(requiredText(body.get("target"), "Choose what causes the drop."));
                if (!Set.of(MOB_DEATH, BLOCK_BREAK).contains(target)) return textResponse(400, "Choose mob-death or block-break.");
                String item = requiredText(body.get("item"), "Enter an item or material to drop.");
                double chance = body.get("chancePercent") == null
                    ? number(body.get("chance"), 1D)
                    : number(body.get("chancePercent"), 100D) / 100D;
                int minimum = integer(body.get("min"), 1);
                int maximum = integer(body.get("max"), minimum);
                if (!Double.isFinite(chance) || chance < 0D || chance > 1D || minimum < 1 || maximum < minimum)
                    return textResponse(400, "The drop chance must be 0–100%, and the largest amount cannot be smaller than the starting amount.");

                ContentPackServiceImpl.DocumentSnapshot snapshot = packs.editorDocument(pack, file);
                if (snapshot == null) {
                    snapshot = packs.createEditorDocument(pack, file, "loot:\n  tables: {}\n");
                    if (snapshot == null) return textResponse(400, "The loot file could not be created in that pack.");
                }
                Object existing = packs.editorValue(pack, file, "loot.tables." + tableId);
                if (existing != null && newTable)
                    return textResponse(409, "A drop with that name already exists. Choose a different name, or open that drop to edit it.");
                Map<String, Object> table = existing instanceof Map<?, ?> raw
                    ? copyMap(raw) : new LinkedHashMap<>();
                String existingTarget = normalize(text(table.get("target")));
                if (!existingTarget.isBlank() && !existingTarget.equals(target))
                    return textResponse(409, "That table already belongs to a different trigger.");
                table.put("target", target.toUpperCase(Locale.ROOT).replace('-', '_'));
                List<Object> rules = new ArrayList<>();
                if (table.get("rules") instanceof Collection<?> rawRules)
                    rawRules.forEach(value -> rules.add(copyConfigValue(value)));
                int priority = rules.stream().mapToInt(value -> value instanceof Map<?, ?> rule
                    ? integer(rule.get("priority"), 0) : 0).max().orElse(0) + 10;
                Map<String, Object> conditions = new LinkedHashMap<>();
                if (target.equals(BLOCK_BREAK)) {
                    List<String> blocks = body.get("blocks") instanceof Collection<?> rawBlocks
                        ? rawBlocks.stream().map(String::valueOf).map(value -> value.toUpperCase(Locale.ROOT)).distinct().toList()
                        : splitValues(text(body.get("block")));
                    if (blocks.isEmpty()) return textResponse(400, "Enter at least one block type.");
                    conditions.put("block", blocks.size() == 1 ? blocks.getFirst() : blocks);
                } else {
                    String entity = text(body.get("entity"));
                    if (entity != null && !entity.isBlank()) conditions.put("entity-type", entity.toUpperCase(Locale.ROOT));
                }
                String world = text(body.get("world"));
                if (world != null && !world.isBlank()) conditions.put("world", world);
                String biome = text(body.get("biome"));
                if (biome != null && !biome.isBlank()) conditions.put("biome", biome);
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("item", item);
                entry.put("chance", chance);
                entry.put("min", minimum);
                entry.put("max", maximum);
                Map<String, Object> rule = new LinkedHashMap<>();
                rule.put("priority", priority);
                rule.put("operation", "APPEND");
                rule.put("conditions", conditions);
                rule.put("entries", List.of(entry));
                rules.add(rule);
                table.put("rules", rules);
                ContentPackServiceImpl.DocumentSaveResult result = packs.saveEditorValue(
                    pack, file, "loot.tables." + tableId, table, snapshot.revision());
                Map<String, Object> response = new LinkedHashMap<>();
                response.put("success", result.success());
                response.put("message", result.message());
                response.put("revision", result.revision());
                response.put("table", tableId);
                response.put("editorQuery", Map.of("pack", pack, "table", pack + "|" + file + "|" + tableId));
                return json(result.success() ? 200 : 409, response);
            }
            if ("/simulate".equals(path) && "POST".equalsIgnoreCase(request.method())) {
                Map<?, ?> body = EDITOR_GSON.fromJson(request.bodyAsString(), Map.class);
                String table = body.get("table") == null ? "" : String.valueOf(body.get("table"));
                int rolls = Math.clamp(integer(body.get("rolls"), 10), 1, 100_000);
                EntityType entity = null;
                String entityName = body.get("entity") == null ? "" : String.valueOf(body.get("entity"));
                if (!entityName.isBlank()) {
                    try { entity = EntityType.valueOf(entityName.toUpperCase(Locale.ROOT)); }
                    catch (IllegalArgumentException ignored) { return textResponse(400, "Choose a valid creature type."); }
                }
                boolean playerKill = Boolean.parseBoolean(String.valueOf(body.get("playerKill")));
                String block = text(body.get("block"));
                LootContext simulation = new LootContext(
                    text(body.get("world")), entity, text(body.get("biome")), text(body.get("spawnReason")),
                    playerKill, Math.max(0, integer(body.get("tier"), 0)), Map.of(
                        "player-kill", playerKill,
                        "block", block == null ? "" : block.toUpperCase(Locale.ROOT)
                    ));
                List<Map<String, Object>> drops = simulate(table, rolls, simulation, new Random(0L)).stream()
                    .map(drop -> Map.<String, Object>of("item", drop.item(), "amount", drop.amount())).toList();
                return json(200, Map.of("table", table, "rolls", rolls, "drops", drops));
            }
            return textResponse(405, "Method not allowed.");
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.WARNING, "[loot-editor] Request failed for " + path + ".", exception);
            String detail = exception.getMessage() == null || exception.getMessage().isBlank()
                ? exception.getClass().getSimpleName() : exception.getMessage();
            return textResponse(400, "Loot editor could not complete that action: " + detail);
        }
    }

    private static EditorWebResponse json(int status, Object value) {
        return new EditorWebResponse(status, "application/json; charset=utf-8", EDITOR_GSON.toJson(value));
    }

    private static EditorWebResponse textResponse(int status, String value) {
        return new EditorWebResponse(status, "text/plain; charset=utf-8", value == null ? "" : value);
    }

    private void recordSpawnContext(CreatureSpawnEvent event) {
        LivingEntity entity = event.getEntity();
        PersistentDataContainer data = entity.getPersistentDataContainer();
        data.set(spawnReasonKey, PersistentDataType.STRING, event.getSpawnReason().name());
        String biome = biome(entity.getLocation());
        if (!biome.isBlank()) data.set(spawnBiomeKey, PersistentDataType.STRING, biome);
    }

    private void handleDeath(EntityDeathEvent event) {
        LivingEntity entity = event.getEntity();
        if (entity instanceof Player || entity.hasMetadata("NPC")) return;
        NamespacedKey questNpcKey = new NamespacedKey(plugin, "quest-npc-profile");
        if (entity.getPersistentDataContainer().has(questNpcKey, PersistentDataType.STRING)) return;
        Player killer = entity.getKiller();
        Location location = entity.getLocation();
        String spawnReason = entity.getPersistentDataContainer().get(spawnReasonKey, PersistentDataType.STRING);
        String spawnedBiome = entity.getPersistentDataContainer().get(spawnBiomeKey, PersistentDataType.STRING);
        int distanceTier = api.distanceDifficulty().storedTier(entity);
        LootContext context = new LootContext(
            location.getWorld() == null ? null : location.getWorld().getName(),
            entity.getType(),
            biome(location),
            spawnReason,
            killer != null,
            distanceTier,
            Map.of(
                "player-kill", killer != null,
                "killer", killer == null ? "" : killer.getName(),
                "mob-spawn-biome", spawnedBiome == null ? "" : spawnedBiome,
                "killer-biome", killer == null ? "" : biome(killer.getLocation())
            )
        );
        for (LootTable table : tables.values()) {
            if (!MOB_DEATH.equals(table.target())) continue;
            evaluate(table, context, new Random(), event.getDrops());
        }
    }

    // Paper's drop event is synchronous when emitted, but certain breaks skip it entirely.
    // Wait one tick only for an active script, and dispatch once, with an empty Items list.
    void captureBlockBreak(BlockBreakEvent event) {
        Player player = event.getPlayer();
        var scripts = api.rules().consumables().orElse(null);
        boolean track = scripts != null && scripts.tracksBlockBreak(player);
        if (!event.isDropItems() && !track) return;
        Location location = event.getBlock().getLocation();
        var hand = player.getInventory().getItemInMainHand();
        var held = new BrokenTool(location,org.bukkit.Bukkit.getCurrentTick(),hand.getType(),track ? hand.clone() : null);
        if (event.isDropItems()) brokenTools.put(player.getUniqueId(),held);
        if (!track) return;
        var key = new BreakKey(player.getUniqueId(),location);
        var pending = new ScriptBreak(event,event.getBlock().getType(),held);
        pendingScriptBreaks.put(key,pending);
        api.tasks().nextTick(() -> {
            brokenTools.remove(player.getUniqueId(),held);
            if (pendingScriptBreaks.remove(key,pending) && pending.succeeded())
                scripts.blockBrokenWithoutDrops(player,pending.before(),pending.held().tool(),location,pending.held().stack());
        });
    }

    void handleBlockDrops(BlockDropItemEvent event) {
        if (event.isCancelled()) return;
        BlockState state = event.getBlockState();
        String blockType = state.getType().name();
        String blockKey = state.getType().getKey().asString();
        Location location = state.getLocation();
        Player player = event.getPlayer();
        LootContext context = new LootContext(
            location.getWorld() == null ? null : location.getWorld().getName(),
            null,
            biome(location),
            null,
            false,
            api.distanceDifficulty().storedTier(player),
            Map.of(
                "player-kill", false,
                "block", blockType,
                "block-key", blockKey,
                "breaker", player.getName()
            )
        );
        List<ItemStack> bonus = new ArrayList<>();
        ScriptBreak pending = pendingScriptBreaks.remove(new BreakKey(player.getUniqueId(),location));
        BrokenTool fromPlayer = brokenTools.remove(player.getUniqueId());
        BrokenTool captured = pending != null ? pending.held() : fromPlayer;
        boolean match = captured != null && captured.tick() == org.bukkit.Bukkit.getCurrentTick() && captured.location().equals(location);
        Material tool = match ? captured.tool() : player.getInventory().getItemInMainHand().getType();
        ItemStack snapshot = match ? captured.stack() : null;
        int scriptDrops = api.rules().consumables().map(rules -> snapshot == null
            ? rules.blockDrops(event,tool) : rules.blockDrops(event,tool,snapshot)).orElse(1);
        if (scriptDrops == 0) return; // Clear Drops also suppresses this service's bonus loot.
        int multiplier = Math.clamp(scriptDrops, 1, 3);
        if (multiplier > 1) {
            for (Item original : event.getItems()) {
                ItemStack stack = original.getItemStack();
                if (stack.getType().isAir() || (blockType.endsWith("_ORE") || state.getType() == Material.ANCIENT_DEBRIS) && stack.getType() == state.getType()) continue;
                for (int copy = 1; copy < multiplier; copy++) bonus.add(stack.clone());
            }
        }
        for (LootTable table : tables.values()) {
            if (!BLOCK_BREAK.equals(table.target())) continue;
            List<ItemStack> extraDrops = new ArrayList<>();
            evaluate(table, context, new Random(), extraDrops);
            if (location.getWorld() == null) continue;
            for (ItemStack drop : extraDrops) {
                if (drop == null || drop.getType().isAir() || drop.getAmount() <= 0) continue;
                Item item = location.getWorld().dropItemNaturally(location.clone().add(0.5, 0.5, 0.5), drop);
                event.getItems().add(item);
            }
        }
        if (location.getWorld() != null) {
            for (ItemStack extra : bonus) {
                Item item = location.getWorld().dropItemNaturally(location.clone().add(0.5, 0.5, 0.5), extra);
                event.getItems().add(item);
            }
        }
    }

    private void evaluate(LootTable table, LootContext context, Random random, List<ItemStack> drops) {
        Map<String, Object> conditionValues = new LinkedHashMap<>(context.values());
        if (context.world() != null) conditionValues.putIfAbsent("world", context.world());
        for (LootRule rule : table.rules()) {
            String selectedBiome = switch (rule.biomeSource()) {
                case "mob-spawn" -> String.valueOf(context.values().getOrDefault("mob-spawn-biome", ""));
                case "killer" -> killerBiome(context);
                default -> context.biome();
            };
            ConditionContext conditions = new ConditionContext(
                null, null, null, null, selectedBiome,
                context.entityType() == null ? "" : context.entityType().name(),
                context.spawnReason(), context.distanceTier(), conditionValues);
            if (!api.conditions().matches(rule.conditions(), conditions)) continue;
            switch (rule.operation()) {
                case APPEND -> append(rule.entries(), random, drops);
                case REMOVE -> remove(rule, random, drops);
                case REPLACE -> replace(rule, random, drops, false);
                case REPLACE_ALL -> replace(rule, random, drops, true);
            }
        }
    }

    private static String killerBiome(LootContext context) {
        Object value = context.values().get("killer-biome");
        return value == null ? "" : String.valueOf(value);
    }

    private void append(List<LootEntry> entries, Random random, List<ItemStack> drops) {
        for (LootEntry entry : entries) {
            if (!roll(entry.chance(), random)) continue;
            ItemStack item = create(entry.item(), entry.quantity(random));
            if (item != null) drops.add(item);
        }
    }

    private void remove(LootRule rule, Random random, List<ItemStack> drops) {
        if (rule.match() == null || !roll(rule.chance(), random)) return;
        int remaining = rule.quantity(random);
        if (remaining <= 0) return;
        for (int index = 0; index < drops.size() && remaining > 0; index++) {
            ItemStack stack = drops.get(index);
            if (!sameItem(stack, rule.match())) continue;
            int removed = Math.min(remaining, stack.getAmount());
            stack.setAmount(stack.getAmount() - removed);
            remaining -= removed;
            if (stack.getAmount() <= 0) {
                drops.remove(index--);
            }
        }
    }

    private void replace(LootRule rule, Random random, List<ItemStack> drops, boolean all) {
        if (!roll(rule.chance(), random)) return;
        List<ItemStack> replacements = new ArrayList<>();
        for (LootEntry entry : rule.entries()) {
            if (!roll(entry.chance(), random)) continue;
            ItemStack item = create(entry.item(), entry.quantity(random));
            if (item != null) replacements.add(item);
        }
        // A failed replacement must leave the original drops untouched.
        if (replacements.isEmpty()) return;
        if (all) {
            drops.clear();
        } else if (rule.match() != null) {
            int remaining = rule.quantity(random);
            for (int index = 0; index < drops.size() && remaining > 0; index++) {
                ItemStack stack = drops.get(index);
                if (!sameItem(stack, rule.match())) continue;
                int removed = Math.min(remaining, stack.getAmount());
                stack.setAmount(stack.getAmount() - removed);
                remaining -= removed;
                if (stack.getAmount() <= 0) drops.remove(index--);
            }
        }
        drops.addAll(replacements);
    }

    private List<ItemStack> initialDrops(LootContext context) {
        Object configured = context.values().get("original-drops");
        if (!(configured instanceof Collection<?> values)) return new ArrayList<>();
        List<ItemStack> result = new ArrayList<>();
        for (Object value : values) {
            if (value instanceof ItemStack stack) result.add(stack.clone());
            else if (value != null) {
                ItemStack item = create(String.valueOf(value), 1);
                if (item != null) result.add(item);
            }
        }
        return result;
    }

    private ItemStack create(String reference, int quantity) {
        if (reference == null || reference.isBlank() || quantity <= 0) return null;
        ItemStack custom = api.items().createCustomItem(reference, quantity);
        if (custom != null) return custom;
        String materialName = reference.contains(":") ? reference.substring(reference.indexOf(':') + 1) : reference;
        Material material = Material.matchMaterial(materialName.trim().toUpperCase(Locale.ROOT));
        return material == null ? null : new ItemStack(material, quantity);
    }

    private boolean sameItem(ItemStack stack, String reference) {
        if (stack == null || stack.getType().isAir()) return false;
        String expected = canonical(reference);
        return expected != null && expected.equalsIgnoreCase(canonical(stack));
    }

    private String canonical(String reference) {
        if (reference == null) return null;
        ItemStack custom = api.items().createCustomItem(reference, 1);
        if (custom != null) return canonical(custom);
        String value = reference.trim().toLowerCase(Locale.ROOT);
        if (!value.contains(":")) value = "minecraft:" + value;
        return value;
    }

    private String canonical(ItemStack stack) {
        String custom = api.items().getCustomItemId(stack);
        if (custom != null && !custom.isBlank()) return normalize(custom);
        return stack.getType().getKey().asString().toLowerCase(Locale.ROOT);
    }

    static boolean roll(double chance, Random random) {
        return chance >= 1D || chance > 0D && random.nextDouble() < chance;
    }

    static int inclusiveQuantity(Random random, int min, int max) {
        if (max < min) throw new IllegalArgumentException("max must be at least min");
        return min == max ? min : min + random.nextInt(max - min + 1);
    }

    private static String biome(Location location) {
        if (location == null || location.getWorld() == null) return "";
        Biome biome = location.getBlock().getBiome();
        return biome == null ? "" : biome.getKey().asString();
    }

    private List<LootTable> parseDocument(ContentPackDocument document, List<String> errors) {
        ConfigSection section = document.config();
        Map<String, Object> rawTables = ContentPackServiceImpl.configurationMap(section, "loot.tables");
        if (rawTables.isEmpty()) return List.of();
        List<LootTable> result = new ArrayList<>();
        for (Map.Entry<String, Object> tableEntry : rawTables.entrySet()) {
            if (!(tableEntry.getValue() instanceof Map<?, ?> rawTable)) {
                errors.add(source(document, "loot.tables." + tableEntry.getKey()) + " must be a mapping.");
                continue;
            }
            String id = normalize(tableEntry.getKey());
            String target = normalize(value(rawTable, "target", MOB_DEATH));
            List<LootRule> rules = parseRules(document, id, rawTable.get("rules"), errors);
            result.add(new LootTable(id, target, rules));
        }
        return result;
    }

    private List<LootRule> parseRules(ContentPackDocument document, String tableId, Object raw, List<String> errors) {
        if (!(raw instanceof Collection<?> values)) return List.of();
        List<LootRule> result = new ArrayList<>();
        int order = 0;
        for (Object value : values) {
            String path = source(document, "loot.tables." + tableId + ".rules[" + order + "]");
            if (!(value instanceof Map<?, ?> map)) {
                errors.add(path + " must be a mapping.");
                order++;
                continue;
            }
            String operationName = normalize(value(map, "operation", "APPEND"));
            Operation operation;
            try {
                operation = Operation.valueOf(operationName.toUpperCase(Locale.ROOT).replace('-', '_'));
            } catch (IllegalArgumentException exception) {
                errors.add(path + ".operation must be APPEND, REMOVE, REPLACE, or REPLACE_ALL.");
                order++;
                continue;
            }
            Map<String, Object> conditions = stringMap(map.get("conditions"));
            String biomeSource = normalize(value(map, "biome-source", "mob-death"));
            double chance = number(map.get("chance"), 1D);
            if (chance < 0D || chance > 1D) errors.add(path + ".chance must be between 0 and 1.");
            String match = text(map.get("match"));
            List<LootEntry> entries = parseEntries(map, path, errors, chance);
            int min = integer(map.get("min"), integer(map.get("quantity"), 1));
            int max = integer(map.get("max"), integer(map.get("quantity"), min));
            if (max < min || min < 0) errors.add(path + " quantity range is invalid.");
            result.add(new LootRule(integer(map.get("priority"), 0), order++, conditions, biomeSource,
                operation, match, min, max, entries, chance));
        }
        result.sort(Comparator.comparingInt(LootRule::priority).thenComparingInt(LootRule::order));
        return List.copyOf(result);
    }

    private List<LootEntry> parseEntries(Map<?, ?> rule, String path, List<String> errors, double defaultChance) {
        Object rawEntries = rule.get("entries");
        Collection<?> values = rawEntries instanceof Collection<?> collection ? collection : List.of(rule);
        List<LootEntry> result = new ArrayList<>();
        for (Object raw : values) {
            if (!(raw instanceof Map<?, ?> entry)) {
                errors.add(path + ".entries must contain mappings.");
                continue;
            }
            String item = text(entry.get("item"));
            if (item == null || item.isBlank()) {
                errors.add(path + ".entries.item is required.");
                continue;
            }
            double chance = number(entry.get("chance"), defaultChance);
            int min = integer(entry.get("min"), integer(entry.get("amount"), 1));
            int max = integer(entry.get("max"), integer(entry.get("amount"), min));
            if (chance < 0D || chance > 1D || min < 0 || max < min) {
                errors.add(path + ".entries for '" + item + "' has invalid chance or quantity.");
                continue;
            }
            result.add(new LootEntry(item, chance, min, max));
        }
        return List.copyOf(result);
    }

    private String source(ContentPackDocument document, String path) {
        return document.packId() + "/" + document.file().getName() + ":" + path;
    }

    private static String normalize(String value) {
        if (value == null) return "";
        return value.trim().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }

    private static String documentPath(ContentPackDocument document) {
        return document.packDirectory().toPath().relativize(document.file().toPath()).toString()
            .replace(java.io.File.separatorChar, '/');
    }

    private static String requiredText(Object value, String message) {
        String text = text(value);
        if (text == null || text.isBlank()) throw new IllegalArgumentException(message);
        return text;
    }

    private static List<String> splitValues(String value) {
        if (value == null || value.isBlank()) return List.of();
        return java.util.Arrays.stream(value.split(","))
            .map(String::trim)
            .filter(entry -> !entry.isBlank())
            .map(entry -> entry.contains(":") ? entry.substring(entry.indexOf(':') + 1) : entry)
            .map(entry -> entry.toUpperCase(Locale.ROOT))
            .distinct()
            .toList();
    }

    private static String value(Map<?, ?> map, String key, String fallback) {
        String value = text(map.get(key));
        return value == null || value.isBlank() ? fallback : value;
    }

    private static double number(Object value, double fallback) {
        if (value instanceof Number number) return number.doubleValue();
        if (value != null) {
            try { return Double.parseDouble(String.valueOf(value).trim()); }
            catch (NumberFormatException ignored) { }
        }
        return fallback;
    }

    private static int integer(Object value, int fallback) {
        if (value instanceof Number number) return number.intValue();
        if (value != null) {
            try { return Integer.parseInt(String.valueOf(value).trim()); }
            catch (NumberFormatException ignored) { }
        }
        return fallback;
    }

    private static Map<String, Object> stringMap(Object value) {
        if (!(value instanceof Map<?, ?> map)) return Map.of();
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() != null) result.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return result;
    }

    private static Map<String, Object> copyMap(Map<?, ?> value) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : value.entrySet()) {
            if (entry.getKey() != null) result.put(String.valueOf(entry.getKey()), copyConfigValue(entry.getValue()));
        }
        return result;
    }

    private static Object copyConfigValue(Object value) {
        if (value instanceof Map<?, ?> map) return copyMap(map);
        if (value instanceof Collection<?> collection) return collection.stream().map(LootServiceImpl::copyConfigValue).toList();
        return value;
    }

    private record LootEditorDefinition(String key, String id, String pack, String file, String revision,
                                        Map<String, Object> table) { }

    private enum Operation { APPEND, REMOVE, REPLACE, REPLACE_ALL }

    private record LootTable(String id, String target, List<LootRule> rules) { }

    private record LootRule(int priority, int order, Map<String, Object> conditions, String biomeSource,
                            Operation operation, String match, int min, int max, List<LootEntry> entries,
                            double chance) {
        private int quantity(Random random) {
            return inclusiveQuantity(random, min, max);
        }
    }

    private record LootEntry(String item, double chance, int min, int max) {
        private int quantity(Random random) {
            return inclusiveQuantity(random, min, max);
        }
    }
}

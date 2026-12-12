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
import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.rules.ConsumableScripts;
import dev.stemcraft.service.rules.AttachedScripts;
import dev.stemcraft.service.rules.ItemUseScriptEditor;
import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.config.ConfigSection;
import dev.stemcraft.api.service.dialog.DialogResponse;
import dev.stemcraft.api.service.editor.WebViewStarters;
import dev.stemcraft.api.service.editor.EditorWebContext;
import dev.stemcraft.api.service.editor.EditorWebModule;
import dev.stemcraft.api.service.editor.EditorWebResponse;
import dev.stemcraft.api.service.editor.WebView;
import dev.stemcraft.api.service.editor.WebViewAdvanced;
import dev.stemcraft.api.service.editor.WebViewBadge;
import dev.stemcraft.api.service.editor.WebViewButton;
import dev.stemcraft.api.service.editor.WebViewCards;
import dev.stemcraft.api.service.editor.WebViewComponent;
import dev.stemcraft.api.service.editor.WebViewDialog;
import dev.stemcraft.api.service.editor.WebViewEmpty;
import dev.stemcraft.api.service.editor.WebViewField;
import dev.stemcraft.api.service.editor.WebViewForm;
import dev.stemcraft.api.service.editor.WebViewFields;
import dev.stemcraft.api.service.editor.WebViewItem;
import dev.stemcraft.api.service.editor.WebViewOption;
import dev.stemcraft.api.service.editor.WebViewPanel;
import dev.stemcraft.api.service.editor.WebViewSubview;
import dev.stemcraft.api.service.itemeditor.ItemEditorService;
import dev.stemcraft.api.service.item.CustomItemDefinition;
import dev.stemcraft.api.service.config.ConfigSaveResult;
import dev.stemcraft.api.service.web.WebServiceRequest;
import dev.stemcraft.api.util.TextUtil;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Per-player draft editor with a live preview and atomic YAML publication step. */
public final class ItemEditorServiceImpl extends BaseService implements ItemEditorService {
    private static final int MAX_AMOUNT = 99 * 36;
    private static final long DRAFT_TIMEOUT_MILLIS = 30L * 60L * 1_000L;
    private static final Gson EDITOR_GSON = new GsonBuilder().serializeNulls().create();
    private final Map<UUID, Draft> drafts = new HashMap<>();
    private final ItemEditLeases editLeases = new ItemEditLeases();
    private static final String ITEM_LEASE_HEADER = "X-STEMCraft-Item-Lease";
    private static final String ITEM_HELD = "Someone else is editing this item. You can still view it or make a copy.";
    private static final String LEASE_ENDED = "Your edit lock ended. Your changes are still here; try saving again.";

    public ItemEditorServiceImpl(STEMCraft plugin, STEMCraftAPI api) {
        super(plugin, api, "item-editor");
    }

    @Override
    public void onEnable() {
        api.tasks().repeating("workshop:item-editor:cleanup", 1_200L, 1_200L, () -> {
            expireDrafts();
            editLeases.expire();
        });
        if (api.editorWeb() != null) api.editorWeb().registerModule(new EditorWebModule() {
            @Override public @NotNull String id() { return "items"; }
            @Override public @NotNull String title() { return "Items"; }
            @Override public @NotNull String icon() { return "cube"; }
            @Override public @NotNull String description() { return "Edit custom item definitions."; }
            @Override public @NotNull String readPermission() { return "stemcraft.itemedit.edit"; }
            @Override public @NotNull String writePermission() { return "stemcraft.itemedit.publish"; }
            @Override public @NotNull WebView view(@NotNull EditorWebContext context,
                                                   @NotNull WebServiceRequest request) {
                return itemEditorView(context, request);
            }
            @Override public @NotNull EditorWebResponse handle(@NotNull EditorWebContext context, @NotNull String path,
                                                                 @NotNull WebServiceRequest request) {
                return handleEditorRequest(context, path, request);
            }
        });
        api.events().register(org.bukkit.event.player.PlayerQuitEvent.class,
            event -> {
                Draft draft = drafts.remove(event.getPlayer().getUniqueId());
                if (draft != null) api.itemAbilities().unregisterPreview(draft.token);
            });
    }

    @Override
    public void onDisable() {
        api.tasks().cancel("workshop:item-editor:cleanup");
        drafts.values().forEach(draft -> api.itemAbilities().unregisterPreview(draft.token));
        drafts.clear();
        editLeases.clear();
    }

    @Override
    public boolean open(@NotNull Player player, @NotNull String itemId) {
        String id = normalizeItemId(itemId);
        Located located = locate(id);
        if (located == null) return false;
        Draft previous = drafts.remove(player.getUniqueId());
        if (previous != null) api.itemAbilities().unregisterPreview(previous.token);
        Draft draft = new Draft(id, located.configKey(), located.packId(), located.file(), deepCopy(located.values()),
            lastModified(located.file()), UUID.randomUUID().toString());
        drafts.put(player.getUniqueId(), draft);
        syncPreviewAbilities(draft);
        preview(player, draft);
        showIndicator(player, draft);
        openDialog(player, draft);
        return true;
    }

    @Override
    public boolean create(@NotNull Player player, @NotNull String itemId, @NotNull String material,
                          @NotNull String packId) {
        String id = normalizeItemId(itemId);
        if (locate(id) != null) return false;
        Material parsed = Material.matchMaterial(material.trim().toUpperCase(Locale.ROOT));
        if (parsed == null || !parsed.isItem()) return false;
        var pack = plugin.contentPacks() == null ? null : plugin.contentPacks().find(packId);
        if (pack == null || !pack.enabled()) return false;
        Draft previous = drafts.remove(player.getUniqueId());
        if (previous != null) api.itemAbilities().unregisterPreview(previous.token);
        File file = new File(new File(pack.path()), "configs/workshop-items.yml");
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("material", parsed.name());
        Draft draft = new Draft(id, id, pack.id(), file, values, lastModified(file), UUID.randomUUID().toString());
        drafts.put(player.getUniqueId(), draft);
        syncPreviewAbilities(draft);
        preview(player, draft);
        showIndicator(player, draft);
        openDialog(player, draft);
        return true;
    }

    @Override
    public boolean set(@NotNull Player player, @NotNull String field, @NotNull String value) {
        Draft draft = drafts.get(player.getUniqueId());
        if (draft == null) return false;
        touch(draft);
        Map<String, Object> before = deepCopy(draft.values);
        try {
            mutate(draft.values, field, value, draft.packId);
        } catch (IllegalArgumentException exception) {
            return reportError(player, exception.getMessage());
        }
        draft.undo.push(before);
        draft.redo.clear();
        syncPreviewAbilities(draft);
        preview(player, draft);
        showIndicator(player, draft);
        return true;
    }

    @Override
    public boolean undo(@NotNull Player player) {
        Draft draft = drafts.get(player.getUniqueId());
        if (draft == null || draft.undo.isEmpty()) return false;
        touch(draft);
        draft.redo.push(deepCopy(draft.values));
        draft.values = draft.undo.pop();
        syncPreviewAbilities(draft);
        preview(player, draft);
        showIndicator(player, draft);
        return true;
    }

    @Override
    public boolean redo(@NotNull Player player) {
        Draft draft = drafts.get(player.getUniqueId());
        if (draft == null || draft.redo.isEmpty()) return false;
        touch(draft);
        draft.undo.push(deepCopy(draft.values));
        draft.values = draft.redo.pop();
        syncPreviewAbilities(draft);
        preview(player, draft);
        showIndicator(player, draft);
        return true;
    }

    @Override
    public boolean cancel(@NotNull Player player) {
        Draft draft = drafts.remove(player.getUniqueId());
        if (draft == null) return false;
        api.itemAbilities().unregisterPreview(draft.token);
        ItemStack held = player.getInventory().getItemInMainHand();
        if (hasPreviewToken(held, draft.token)) {
            if (draft.originalHeld != null) {
                ItemStack restored = draft.originalHeld.clone();
                restored.setAmount(Math.clamp(held.getAmount(), 1, restored.getMaxStackSize()));
                player.getInventory().setItemInMainHand(restored);
            } else {
                player.getInventory().setItemInMainHand(new ItemStack(Material.AIR));
            }
        }
        api.itemAbilities().refresh(player);
        player.sendActionBar(Component.text("Live draft cancelled: " + draft.itemId));
        return true;
    }

    @Override
    public boolean save(@NotNull Player player) {
        Draft draft = drafts.get(player.getUniqueId());
        if (draft == null) return false;
        touch(draft);
        if ("held".equals(editLeases.status(normalizeItemId(draft.itemId), "", null)))
            return reportError(player, "someone is editing this item in the web editor.");
        long currentModified = lastModified(draft.file);
        if (currentModified != draft.baseModified) {
            return reportError(player, "the definition changed elsewhere; reload it before saving.");
        }
        File parent = draft.file.getParentFile();
        if (!parent.exists() && !parent.mkdirs())
            return reportError(player, "could not create the item file directory.");
        ConfigFile config = api.config().load(draft.file);
        if (config == null) return reportError(player, "could not load the item file.");
        byte[] previousFile = null;
        boolean fileExisted = draft.file.isFile();
        try {
            if (fileExisted) previousFile = Files.readAllBytes(draft.file.toPath());
        } catch (IOException exception) {
            return reportError(player, "could not read the item file before saving.");
        }
        ConfigSection items = config.getSection("custom-items");
        items.set(draft.configKey, deepCopy(draft.values));
        config.save();
        boolean reloaded = "__root__".equals(draft.packId)
            ? plugin.items() != null && plugin.items().reloadRootItems()
            : plugin.contentPacks() != null && plugin.contentPacks().reload(draft.packId);
        if (!reloaded) {
            try {
                if (fileExisted && previousFile != null) Files.write(draft.file.toPath(), previousFile);
                else Files.deleteIfExists(draft.file.toPath());
                config.reload();
            } catch (IOException restoreFailure) {
                plugin.getLogger().warning("[item-editor] Could not restore failed draft file '"
                    + draft.file + "': " + restoreFailure.getMessage());
            }
            return reportError(player, "validation failed; runtime definition was not changed.");
        }
        draft.baseModified = lastModified(draft.file);
        draft.undo.clear();
        draft.redo.clear();
        syncPreviewAbilities(draft);
        preview(player, draft);
        player.sendActionBar(Component.text("Published " + draft.itemId + " (live draft retained)"));
        return true;
    }

    private boolean reportError(Player player, String message) {
        api.messages().error(player, "Item edit: " + message);
        return false;
    }

    @Override
    public boolean test(@NotNull Player editor, @Nullable Player target, int amount) {
        Draft draft = drafts.get(editor.getUniqueId());
        if (draft == null) return false;
        touch(draft);
        Player recipient = target == null ? editor : target;
        int remaining = Math.clamp(amount, 1, MAX_AMOUNT);
        while (remaining > 0) {
            ItemStack stack = buildPreview(editor, draft, Math.min(remaining, 64), null);
            if (stack == null) return false;
            recipient.getInventory().addItem(stack).values()
                .forEach(item -> recipient.getWorld().dropItemNaturally(recipient.getLocation(), item));
            remaining -= stack.getAmount();
        }
        return true;
    }

    @Override
    public @Nullable String selected(@NotNull Player player) {
        Draft draft = drafts.get(player.getUniqueId());
        return draft == null ? null : draft.itemId;
    }

    private EditorWebResponse handleEditorRequest(EditorWebContext context, String path, WebServiceRequest request) {
        try {
            if ("/lease".equals(path)) return handleEditLease(context, request);
            if ("/data".equals(path) && "GET".equalsIgnoreCase(request.method())) {
                List<Map<String, Object>> items = new ArrayList<>();
                Map<String, Located> locations = itemLocations();
                api.items().customItemDefinitions().stream()
                    .sorted(java.util.Comparator.comparing(CustomItemDefinition::id, String.CASE_INSENSITIVE_ORDER))
                    .forEach(definition -> {
                        Located located = locations.get(normalizeItemId(definition.id()));
                        if (located == null) return;
                        Map<String, Object> value = new LinkedHashMap<>();
                        value.put("id", definition.id());
                        value.put("displayName", api.items().getItemName(definition.template()));
                        value.put("material", definition.template().getType().name());
                        value.put("pack", located.packId());
                        value.put("file", located.file().getName());
                        value.put("revision", String.valueOf(lastModified(located.file())));
                        value.put("values", deepCopy(located.values()));
                        items.add(value);
                    });
                List<Map<String, Object>> packs = plugin.contentPacks() == null ? List.of() : plugin.contentPacks().packs().stream()
                    .map(pack -> Map.<String, Object>of("id", pack.id(), "enabled", pack.enabled()))
                    .toList();
                List<String> materials = java.util.Arrays.stream(Material.values())
                    .filter(material -> material.isItem() && !material.isAir())
                    .map(Material::name).sorted().toList();
                return json(200, Map.of("kind", "items", "items", items, "packs", packs, "materials", materials));
            }
            if ("/create".equals(path) && "POST".equalsIgnoreCase(request.method())) {
                if (!context.writable()) return textResponse(403, "This link is read-only.");
                if (plugin.contentPacks() == null) return textResponse(503, "Content packs are unavailable.");
                Map<?, ?> body = EDITOR_GSON.fromJson(request.bodyAsString(), Map.class);
                if (body == null) return textResponse(400, "Enter a name for your item.");
                boolean makeProject = "new".equals(body.get("project"));
                if (makeProject && !context.canWriteModule("packs"))
                    return textResponse(403, "This editor link does not allow creating a pack. Choose an existing one.");
                String pack = makeProject ? "" : requiredText(body.get("pack"), "Choose an existing pack.");
                String file = body.get("file") == null ? "configs/custom-items.yml" : String.valueOf(body.get("file")).trim();
                if (file.isBlank()) file = "configs/custom-items.yml";
                if (!file.contains("/")) file = "configs/" + file;
                String name = body.get("name") == null ? "" : String.valueOf(body.get("name")).trim();
                String manualId = body.get("id") == null ? "" : String.valueOf(body.get("id")).trim();
                if (manualId.isBlank()) requiredText(name, "Give your item a name.");
                String id = manualId.isBlank() ? EditorSlugs.itemId(name) : normalizeItemId(manualId);
                Located copy = body.get("copy-from") instanceof String source ? locate(normalizeItemId(source)) : null;
                if (body.containsKey("copy-from") && copy == null) return textResponse(404, "The original item is no longer available.");
                ItemStarter starter = copy == null && body.get("starter") instanceof String key ? STARTERS.get(key) : null;
                String material = (copy != null ? requiredText(copy.values().get("material"), "The original item needs a material.") :
                    starter == null ? requiredText(body.get("material"), "Choose an item material.") :
                    starter.material()).toUpperCase(Locale.ROOT);
                Material parsed = Material.matchMaterial(material);
                if (parsed == null || !parsed.isItem() || parsed.isAir()) return textResponse(400, "Choose a Minecraft item from the material list.");
                if (locate(id) != null && makeProject && manualId.isBlank())
                    id = id.substring(0, Math.min(id.length(), 50)) + "-" + java.util.UUID.randomUUID().toString().substring(0, 8);
                if (locate(id) != null)
                    return textResponse(409, "An item with that name already exists. Try a different name.");
                if (makeProject) {
                    String packName = requiredText(body.get("pack-name"), "Give your new pack a name.");
                    pack = EditorSlugs.packId(packName);
                    final String newPack = pack;
                    if (plugin.contentPacks().packs().stream().anyMatch(p -> p.id().equals(newPack)))
                        return textResponse(409, "That pack name is already taken. Try a different name or use the existing pack.");
                    if (!plugin.contentPacks().create(pack, null))
                        return textResponse(409, "Could not create that pack. Try a different name or choose an existing pack.");
                    file = "configs/custom-items.yml";
                } else {
                    final String existingPack = pack;
                    if (plugin.contentPacks().packs().stream().noneMatch(p -> p.id().equals(existingPack) && p.enabled() && p.valid()))
                        return textResponse(400, "Choose an enabled pack from the list.");
                }
                boolean completed = false;
                try {
                    ContentPackServiceImpl.DocumentSnapshot snapshot = plugin.contentPacks().editorDocument(pack, file);
                    if (snapshot == null) {
                        snapshot = plugin.contentPacks().createEditorDocument(pack, file, "custom-items: {}\n");
                        if (snapshot == null) return textResponse(400, "The item file could not be created in that pack.");
                    }
                    if (plugin.contentPacks().editorValue(pack, file, "custom-items." + id) != null)
                        return textResponse(409, "You already have an item with that name. Try a different name.");
                    Map<String, Object> item = copy == null ? new LinkedHashMap<>() : deepCopy(copy.values());
                    boolean textureOmitted = copy != null && !pack.equals(copy.packId()) && item.remove("texture") != null;
                    item.put("material", material);
                    if (!name.isBlank()) item.put("name", name);
                    if (starter != null && starter.effect() != null) setPotionEffects(item, starter.effect());
                    if (starter != null && starter.rule() != null)
                        consumableScripts().applyStarter(item, starter.rule());
                    ContentPackServiceImpl.DocumentSaveResult result = plugin.contentPacks().saveEditorValue(
                        pack, file, "custom-items." + id, item, snapshot.revision());
                    if (!result.success()) return json(409, result);
                    if (makeProject && !plugin.contentPacks().enable(pack))
                        return textResponse(409, "The new pack could not be enabled. Try again.");
                    completed = true;
                    return json(200, Map.of("message", (copy == null ? "Created " : "Copied as ") + (name.isBlank() ? id : name) +
                        (makeProject ? " in a new pack." : ".") +
                        (textureOmitted ? " The original pack’s custom texture was not copied." : ""),
                        "editorQuery", Map.of("pack", pack, "item", id)));
                } finally {
                    if (makeProject && !completed) plugin.contentPacks().delete(pack);
                }
            }
            if ("/potion-effect".equals(path) && "POST".equalsIgnoreCase(request.method())) {
                if (!context.writable()) return textResponse(403, "This link is read-only.");
                Map<?, ?> body = EDITOR_GSON.fromJson(request.bodyAsString(), Map.class);
                String id = normalizeItemId(requiredText(body.get("id"), "Choose an item."));
                Located item = locate(id);
                if (item == null || !potionMaterial(item.values().get("material")))
                    return textResponse(400, "Choose a potion or a tipped arrow.");
                String revision = requiredText(body.get("revision"), "Reopen this item before saving.");
                String effect = requiredText(body.get("effect"), "Choose a potion effect.");
                if (!List.of("speed", "jump_boost", "slowness", "fire_resistance", "night_vision", "slow_falling").contains(effect))
                    return textResponse(400, "Choose an effect from the list.");
                int seconds = workshopAmount(body.get("seconds"), 1, 120, "Seconds");
                int level = workshopAmount(body.get("level"), 1, 3, "Strength");
                return withEditLease(context, request, id, () -> saveWebItem(id, revision,
                    Map.of("potion-effects", effect + "=" + seconds + "=" + level)));
            }
            if ("/save".equals(path) && "POST".equalsIgnoreCase(request.method())) {
                if (!context.writable()) return textResponse(403, "This link is read-only.");
                Map<?, ?> body = EDITOR_GSON.fromJson(request.bodyAsString(), Map.class);
                String id = body.get("id") == null ? "" : String.valueOf(body.get("id"));
                String revision = body.get("revision") == null ? "" : String.valueOf(body.get("revision"));
                Map<String, Object> fields = body.get("fields") instanceof Map<?, ?> raw ? stringMap(raw) : Map.of();
                return withEditLease(context, request, id, () -> saveWebItem(id, revision, fields));
            }
            if ("/delete".equals(path) && "POST".equalsIgnoreCase(request.method())) {
                if (!context.writable()) return textResponse(403, "This link is read-only.");
                Map<?, ?> body = EDITOR_GSON.fromJson(request.bodyAsString(), Map.class);
                String id = body.get("id") == null ? "" : String.valueOf(body.get("id"));
                String revision = body.get("revision") == null ? "" : String.valueOf(body.get("revision"));
                return withEditLease(context, request, id, () -> deleteWebItem(id, revision));
            }
            return textResponse(405, "Method not allowed.");
        } catch (IllegalArgumentException exception) {
            return textResponse(400, exception.getMessage() == null ? "Invalid item details." : exception.getMessage());
        } catch (RuntimeException exception) {
            plugin.getLogger().warning("[item-editor] Web editor request failed: " + exception.getMessage());
            return textResponse(500, "The item editor could not complete that action.");
        }
    }

    private EditorWebResponse handleEditLease(EditorWebContext context, WebServiceRequest request) {
        if (!context.writable()) return textResponse(403, "This link is read-only.");
        String id = normalizeItemId(request.queryParam("item"));
        String token = request.firstHeader(ITEM_LEASE_HEADER);
        String method = request.method();
        if ("GET".equalsIgnoreCase(method))
            return json(200, Map.of("status", editLeases.status(id, context.token(), token)));
        if (!"POST".equalsIgnoreCase(method)) return textResponse(405, "Method not allowed.");
        String operation = request.queryParam("op");
        if ("release".equals(operation)) {
            editLeases.release(id, context.token(), token);
            return json(200, Map.of("released", true));
        }
        if ("renew".equals(operation)) return editLeases.renew(id, context.token(), token)
            ? json(200, Map.of("status", "owned")) : textResponse(409, LEASE_ENDED);
        if (!"acquire".equals(operation)) return textResponse(400, "Choose an editing action.");
        if (locate(id) == null) return textResponse(404, "This item is no longer available.");
        String key = editLeases.acquire(id, context.token(), token);
        return key == null ? textResponse(409, ITEM_HELD) : json(200, Map.of("status", "owned", "token", key));
    }

    private EditorWebResponse withEditLease(EditorWebContext context, WebServiceRequest request, String item,
                                             java.util.function.Supplier<WebItemSaveResult> save) {
        String id = normalizeItemId(item);
        String token = request.firstHeader(ITEM_LEASE_HEADER);
        String status = editLeases.status(id, context.token(), token);
        if (!"owned".equals(status)) return textResponse(409, "held".equals(status) ? ITEM_HELD : LEASE_ENDED);
        WebItemSaveResult result = save.get();
        if (result.success()) editLeases.release(id, context.token(), token);
        return json(result.success() ? 200 : 409, result);
    }

    private @NotNull WebView itemEditorView(@NotNull EditorWebContext context,
                                            @NotNull WebServiceRequest request) {
        String selectedId = request.queryParam("item");
        String packFilter = request.queryParam("pack");
        if (selectedId == null || selectedId.isBlank()) {
            Map<String, Located> locations = itemLocations();
            List<WebViewItem> items = api.items().customItemDefinitions().stream()
                .sorted(java.util.Comparator.comparing(CustomItemDefinition::id, String.CASE_INSENSITIVE_ORDER))
                .map(definition -> {
                    Located located = locations.get(normalizeItemId(definition.id()));
                    if (located == null || packFilter != null && !packFilter.equalsIgnoreCase(located.packId())) return null;
                    return new WebViewItem(definition.id(), api.items().getItemName(definition.template()),
                        "Pack: " + located.packId(),
                        List.of(new WebViewBadge(friendlyMaterial(definition.template().getType().name()), "default")),
                        WebViewButton.navigate("open-" + definition.id(), "Open", packFilter == null || packFilter.isBlank()
                            ? Map.of("item", definition.id()) : Map.of("item", definition.id(), "pack", packFilter)));
                }).filter(java.util.Objects::nonNull).toList();
            List<WebViewButton> actions = context.writable() && plugin.contentPacks() != null
                ? List.of(createWebItemAction(context, packFilter)) : List.of();
            String heading = packFilter == null || packFilter.isBlank() ? "Custom items" : "Items in " + packFilter;
            List<WebViewComponent> sections = new ArrayList<>();
            if (!actions.isEmpty()) sections.add(new WebViewPanel("Make an item",
                "Start with an example or make your own.", 1,
                List.of(new WebViewStarters(List.of(
                    new WebViewStarters.Starter("Speed Potion", "Drink it to move faster for 15 seconds.", "potion",
                        createWebItemAction(context, packFilter, "speed")),
                    new WebViewStarters.Starter("Slowness Arrow", "A tipped arrow that slows its target for 8 seconds.", "arrow",
                        createWebItemAction(context, packFilter, "slow-arrow")),
                    new WebViewStarters.Starter("Healing Aura Potion", "Heal nearby players once a second for 30 seconds.", "potion",
                        createWebItemAction(context, packFilter, "healing-aura")),
                    new WebViewStarters.Starter("Miner’s Luck Potion", "Double mineral drops while mining ore for 30 seconds.", "potion",
                        createWebItemAction(context, packFilter, "miners-luck")),
                    new WebViewStarters.Starter("Create blank", "Choose any Minecraft item and start from scratch.", "cube",
                        actions.getFirst())))), List.of(), ""));
            sections.add(new WebViewPanel(heading, 1,
                List.of(new WebViewCards(items, 3, "No custom items in this pack yet.", "Search your items")), List.of(),
                items.size() + " item" + (items.size() == 1 ? "" : "s")));
            return new WebView("items", "Items", "Make Minecraft items for players to use in the world.",
                context.writable(), sections).withTopbarActions(actions);
        }

        String normalized = normalizeItemId(selectedId);
        Located located = locate(normalized);
        if (located == null) {
            return new WebView("items", "Items", "", context.writable(), List.of(
                new WebViewSubview(selectedId, WebViewButton.navigate("back", "Back", Map.of())),
                new WebViewEmpty("Custom item not found.")));
        }
        Map<String, Object> values = located.values();
        List<WebViewField> appearance = List.of(
            fieldValue(WebViewField.text("name", "Name shown in Minecraft", "For example: Forest Shard", false, null),
                values.get("name"))
                .withHelp("This is the name players see in their inventory."),
            materialPicker().withValue(stringValue(values.get("material"))),
            fieldValue(WebViewField.text("color", "Leather or potion colour", "For example: #75B84A", false, null),
                values.containsKey("color") ? values.get("color") : values.get("colour"))
                .withHelp("Only leather armour and potions use this colour.")
                .visibleWhen("material", COLOUR_MATERIALS),
            fieldValue(WebViewField.suggestion("texture", "Custom texture", "Search this pack's textures", textureOptions(located.packId()), false),
                values.get("texture"))
                .withHelp("Optional PNG texture from this pack's textures folder."),
            WebViewField.number("durability", "Tool durability", stringValue(values.get("max-damage")),
                "For example: 250", false, "1", null, "1")
                .withHelp("How many uses the item has before it breaks. Leave blank to use the usual durability.")
                .visibleWhen("material", DAMAGEABLE_MATERIALS)
        );
        WebViewField stats = WebViewField.checkboxGroup("stats", "Item attributes", numericMap(values.get("stats")),
            List.of(new WebViewOption("attack-damage", "Attack damage"),
                new WebViewOption("attack-speed", "Attack speed"),
                new WebViewOption("armor", "Armour"),
                new WebViewOption("toughness", "Armour toughness")),
            "Total value", "0", null, "0.1", true)
            .withHelp("Tick an attribute to set its total on the item. For example, attack damage 8 means eight total damage; armour 5 means five armour points.")
            .visibleWhen("material", EQUIPMENT_MATERIALS);
        WebViewField enchantments = WebViewField.checkboxGroup("enchantments", "Enchantments",
            integerMap(values.get("enchantments")), enchantmentOptions(), "Level", "1", "255", "1", true)
            .withHelp("Search and tick the enchantments to add. Set the level beside each selected enchantment.")
            .visibleWhen("material", ENCHANTABLE_MATERIALS);
        List<WebViewField> extra = List.of(
            WebViewField.textarea("lore", "Item description (optional)", String.join("\n", stringList(values.get("lore"))), true)
                .withHelp("Players see this underneath the name in their inventory."),
            WebViewField.json("abilities", "Special powers (advanced)", values.get("abilities"), true)
                .withHelp("Advanced: effects that happen when this item is used, hits a mob, or is worn.")
        );
        WebViewButton save = new WebViewButton("request", "save", "Save item", "primary", "save", "POST",
            Map.of("id", normalized, "revision", String.valueOf(lastModified(located.file()))), Map.of(), null, Map.of());
        var baseMaterial = Material.matchMaterial(stringValue(values.get("material")));
        var defaultFood = foodDefaults(baseMaterial);
        String[] foodMaterials = Arrays.stream(Material.values()).filter(material -> foodDefaults(material) != null)
            .map(Material::name).toArray(String[]::new);
        String[] consumables = Arrays.stream(Material.values()).filter(ItemEditorServiceImpl::supportsConsumeScript)
            .map(Material::name).toArray(String[]::new);
        String consumeLabel = defaultFood == null || baseMaterial == Material.HONEY_BOTTLE
            ? "drinks this item" : "eats this item";
        CustomItemDefinition definition = api.items().customItemDefinitions().stream()
            .filter(item -> normalizeItemId(item.id()).equals(normalized)).findFirst().orElse(null);
        String registeredId = definition != null ? definition.id() : located.configKey().contains(":")
            ? located.configKey() : located.namespace() + ":" + located.configKey();
        List<WebViewComponent> panels = new ArrayList<>();
        panels.add(new WebViewPanel("The basics", 1, List.of(new WebViewFields(
            List.of(appearance.get(0),
                WebViewField.readOnlyText("item-id", "STEMCraft Item ID", ItemServiceImpl.formatCustomItemCompletionId(registeredId))
                    .withHelp("Use this ID in commands and ScriptBlocks. The base Minecraft item has a separate ID."),
                appearance.get(1), appearance.get(2), extra.getFirst()), 2))));
        var advanced = new WebViewFields(
            List.of(appearance.get(3), appearance.get(4), stats, enchantments, extra.get(1)), 2);
        Map<String, String> backQuery = packFilter == null || packFilter.isBlank() ? Map.of() : Map.of("pack", packFilter);
        WebViewButton delete = new WebViewButton("request", "delete", "Remove item", "danger", "delete", "POST",
            Map.of("id", normalized, "revision", String.valueOf(lastModified(located.file()))),
            Map.of(), null, Map.of("query", backQuery), "Remove '" + normalized + "' from this pack?");
        String title = definition == null ? normalized : api.items().getItemName(definition.template());
        List<WebViewComponent> components = new ArrayList<>();
        boolean sharedPotion = values.get("potion") instanceof String;
        List<Map<String, Object>> effects = new ArrayList<>();
        if (definition != null && definition.template().getItemMeta() instanceof PotionMeta potion) {
            for (PotionEffect effect : potion.getCustomEffects()) {
                effects.add(Map.of("type", effect.getType().getKey().toString(),
                    "seconds", Math.max(1, effect.getDuration() / 20), "level", effect.getAmplifier() + 1));
            }
        }
        WebViewField effectList = new WebViewField("effect-list", "effect-list", "Effects",
            EDITOR_GSON.toJson(effects), "", false, null, potionEffectOptions(),
            Map.of("$popular", String.join("|", WORKSHOP_EFFECTS.keySet())), true)
            .withHelp(sharedPotion
                ? "This item uses a shared potion recipe. Changing its effects makes a copy just for this item."
                : "Mix different effects on one item. Each effect has its own duration and strength.")
            .visibleWhen("material", POTION_MATERIALS.toArray(String[]::new));
        panels.add(new WebViewPanel("Potion effects", "What happens when someone uses this item?", 1,
            List.of(new WebViewFields(List.of(effectList), 1)), List.of(), ""));
        var recipeSnapshot = recipeSnapshot(located);
        if (!"__root__".equals(located.packId()) || !recipeSnapshot.rows().isEmpty()) {
            List<WebViewOption> ingredients = new ArrayList<>(itemMaterialOptions());
            api.items().customItemDefinitions().forEach(item -> ingredients.add(new WebViewOption(
                item.id().contains(":") ? item.id() : "stemcraft:" + item.id(), api.items().getItemName(item.template()))));
            WebViewField recipe = new WebViewField("crafting-recipe", ItemCraftingRecipe.FIELD, "Crafting table",
                EDITOR_GSON.toJson(recipeSnapshot.display()), "", false, null, ingredients,
                Map.of("$allow-add", String.valueOf(!"__root__".equals(located.packId()))), true);
            panels.add(new WebViewAdvanced("Recipe", List.of(new WebViewFields(List.of(recipe), 1)), true));
        }
        Map<String,Object> food = map(values.get("food"));
        panels.add(new WebViewPanel("Food", "Set what this item gives the player when they eat it.", 1,
            List.of(new WebViewFields(List.of(
                WebViewField.number("food-nutrition", "Hunger points restored", stringValue(food.get("nutrition")),
                    defaultFood == null ? "" : "Minecraft default: " + defaultFood.nutrition(), false, "0", "20", "1")
                    .withHelp("Two hunger points fill one drumstick. Leave blank to use the base item’s value.")
                    .visibleWhen("material", foodMaterials),
                WebViewField.number("food-saturation", "Saturation", stringValue(food.get("saturation")),
                    defaultFood == null ? "" : "Minecraft default: " + defaultFood.saturation(), false, "0", "20", "any")
                    .withHelp("Higher saturation keeps the player from getting hungry for longer. Leave blank to use the base item’s value.")
                    .visibleWhen("material", foodMaterials),
                WebViewField.number("food-hearts", "Hearts healed", food.get("heal") instanceof Number health ? String.valueOf(health.doubleValue() / 2) : "",
                    "0", false, "0", "20", "0.5")
                    .withHelp("Instant healing in addition to filling hunger. Leave blank for no extra healing.")
                    .visibleWhen("material", foodMaterials)), 2))));
        WebViewField activeDuration = WebViewField.number("rule-duration", "Keep scripts active for (seconds)",
            consumableScripts().duration(values.get("abilities")), "", true, "1", "60", "1")
            .withHelp("After a player eats or drinks this item, it can react to what they do next, like walking or breaking a block, for this long. The eat or drink event runs straight away.")
            .visibleWhen("material", consumables);
        panels.add(new WebViewPanel("ScriptBlocks", "Snap blocks together to give this item a behaviour.", 1,
            List.of(new WebViewFields(List.of(activeDuration, consumableScripts().editor(values.get("abilities"),consumeLabel)
                .visibleWhen("material", consumables),
                AttachedScripts.editor("sword-script", AttachedScripts.gearBlocks(values.get("abilities"), AttachedScripts.Profile.SWORD),
                    AttachedScripts.Profile.SWORD).visibleWhen("material", AttachedScripts.materials(AttachedScripts.Profile.SWORD)),
                AttachedScripts.editor("armour-script", AttachedScripts.gearBlocks(values.get("abilities"), AttachedScripts.Profile.ARMOUR),
                    AttachedScripts.Profile.ARMOUR).visibleWhen("material", AttachedScripts.materials(AttachedScripts.Profile.ARMOUR)),
                AttachedScripts.editor("shield-script", AttachedScripts.gearBlocks(values.get("abilities"), AttachedScripts.Profile.SHIELD),
                    AttachedScripts.Profile.SHIELD).visibleWhen("material", AttachedScripts.materials(AttachedScripts.Profile.SHIELD))), 1))));
        String[] ordinaryMaterials = Arrays.stream(Material.values()).filter(material -> material.isItem() && !material.isAir() &&
                (values.containsKey("scriptblocks") || values.containsKey(ItemUseScriptEditor.NOTES) || values.containsKey(ItemUseScriptEditor.LAYOUT)
                    || !supportsConsumeScript(material) && AttachedScripts.gearProfile(material) == null))
            .map(Material::name).toArray(String[]::new);
        panels.add(new WebViewPanel("Item use and holding", "Held means in either hand. Carried means anywhere in your inventory.",
            1, List.of(new WebViewFields(List.of(ItemUseScriptEditor.editor(values.get("scriptblocks"), values.get("item-hold"), normalized, api.rules().scriptBlocks(),
                    values.get(ItemUseScriptEditor.NOTES), values.get(ItemUseScriptEditor.LAYOUT))
                .visibleWhen("material", ordinaryMaterials)), 1))));
        String status = context.writable()
            ? editLeases.status(normalized, context.token(), request.firstHeader(ITEM_LEASE_HEADER)) : "read-only";
        // Loading or viewing an item is never an edit reservation.
        boolean editing = "available".equals(status) || "owned".equals(status);
        panels.add(new WebViewAdvanced("Advanced item options", List.of(advanced), true));
        WebViewForm form = new WebViewForm("item-form", List.of(), panels,
            editing ? List.of(save) : List.of(), 1, "fields", false, "",
            List.of(), editing ? List.of(delete) : List.of(), true);
        components.add(form);
        // Isolate browser drafts by login and item file without exposing a session token or path.
        var draftScope = UUID.nameUUIDFromBytes(("item-editor-draft:" + context.token() + "\n"
            + located.packId() + "\n" + located.file().getAbsolutePath()).getBytes(StandardCharsets.UTF_8));
        WebView view = new WebView("items", title, "", editing, components, Map.of(
            "itemLease", Map.of("id", normalized, "status", status),
            "itemDraft", Map.of("scope", draftScope.toString(), "revision", String.valueOf(lastModified(located.file())))));
        List<WebViewButton> header = new ArrayList<>();
        header.add(WebViewButton.navigate("back-to-items", "Back to items", backQuery));
        if (context.writable() && plugin.contentPacks() != null)
            header.add(createWebItemAction(context, null, "", normalized, title));
        return view.withTopbarActions(header);
    }

    private ItemRecipeEditor.Snapshot recipeSnapshot(Located located) {
        List<ItemRecipeEditor.Source> sources = new ArrayList<>();
        File root = new File(plugin.getDataFolder(), "config.yml");
        ConfigFile rootConfig = api.config().load(root);
        if (rootConfig != null) sources.add(new ItemRecipeEditor.Source(root,rootConfig,false));
        if (plugin.contentPacks() != null) for (String pack : plugin.contentPacks().enabledPackIds()) {
            for (ContentPackDocument doc : plugin.contentPacks().documents(pack))
                sources.add(new ItemRecipeEditor.Source(doc.file(),doc.config(),pack.equals(located.packId())));
        }
        return ItemRecipeEditor.snapshot(sources, located.values(), located.configKey(), recipeResultLimit(located.values()),
            ingredient -> api.items().createCustomItem(ingredient, 1) != null);
    }

    @SuppressWarnings("UnstableApiUsage")
    private static io.papermc.paper.datacomponent.item.FoodProperties foodDefaults(Material item) {
        return item != null && item.isItem() && item.isEdible()
            ? item.getDefaultData(io.papermc.paper.datacomponent.DataComponentTypes.FOOD) : null;
    }

    private static boolean supportsConsumeScript(Material item) {
        return item == Material.POTION || item == Material.MILK_BUCKET || foodDefaults(item) != null;
    }

    private ConsumableScripts consumableScripts() {
        return api.rules().consumables().orElseThrow(() -> new IllegalStateException("The consumable ScriptBlocks profile is not available."));
    }

    private record ItemStarter(String name, String material, String effect, String rule) {}
    private static final Map<String, ItemStarter> STARTERS = Map.of(
        "speed", new ItemStarter("Speed Potion", "POTION", "speed=15=1", null),
        "slow-arrow", new ItemStarter("Slowness Arrow", "TIPPED_ARROW", "slowness=8=1", null),
        "healing-aura", new ItemStarter("Healing Aura Potion", "POTION", null, ConsumableScripts.HEALING_AURA),
        "miners-luck", new ItemStarter("Miner’s Luck Potion", "POTION", null, ConsumableScripts.MINERS_LUCK));
    private static final Set<String> POTION_MATERIALS = Set.of("POTION", "SPLASH_POTION", "LINGERING_POTION", "TIPPED_ARROW");
    private static final String[] COLOUR_MATERIALS = Arrays.stream(Material.values()).map(Material::name)
        .filter(name -> POTION_MATERIALS.contains(name) || name.startsWith("LEATHER_") &&
            !name.equals("LEATHER") && !name.equals("LEATHER_HORSE_ARMOR")).toArray(String[]::new);
    private static final String[] DAMAGEABLE_MATERIALS = Arrays.stream(Material.values())
        .filter(material -> material.getMaxDurability() > 0).map(Material::name).toArray(String[]::new);
    private static final String[] EQUIPMENT_MATERIALS = Arrays.stream(Material.values()).map(Material::name)
        .filter(name -> name.matches(".*_(SWORD|AXE|PICKAXE|HOE|SHOVEL|HELMET|CHESTPLATE|LEGGINGS|BOOTS)$")
            || Set.of("MACE", "TRIDENT", "BOW", "CROSSBOW", "SHIELD").contains(name)).toArray(String[]::new);
    private static final String[] ENCHANTABLE_MATERIALS = java.util.stream.Stream.concat(
        Arrays.stream(DAMAGEABLE_MATERIALS), java.util.stream.Stream.of("BOOK", "ENCHANTED_BOOK")).toArray(String[]::new);

    private @NotNull WebViewButton createWebItemAction(EditorWebContext context, String presetPack) {
        return createWebItemAction(context, presetPack, "");
    }

    private @NotNull WebViewButton createWebItemAction(EditorWebContext context, String presetPack, String starterId) {
        return createWebItemAction(context, presetPack, starterId, null, "");
    }

    private @NotNull WebViewButton createWebItemAction(EditorWebContext context, String presetPack, String starterId,
                                                       @Nullable String sourceId, String sourceTitle) {
        ItemStarter starter = STARTERS.get(starterId);
        boolean needsPack = presetPack == null || presetPack.isBlank();
        List<WebViewField> fields = new ArrayList<>();
        fields.add(WebViewField.text("name", "Item name", "For example, Glow Boots", true, null)
            .withValue(sourceId != null ? sourceTitle + " Copy" : starter == null ? "" : starter.name()));
        if (starter == null && sourceId == null) fields.add(materialPicker().withHelp(""));
        Map<String, Object> payload = new LinkedHashMap<>();
        if (!needsPack) payload.put("pack", presetPack);
        if (starter != null) payload.put("starter", starterId);
        if (sourceId != null) payload.put("copy-from", sourceId);

        if (needsPack) {
            List<WebViewOption> packs = plugin.contentPacks().packs().stream().filter(pack -> pack.enabled() && pack.valid())
                .map(pack -> new WebViewOption(pack.id(), pack.id())).toList();
            boolean mayCreate = context.canWriteModule("packs");
            Located source = sourceId == null ? null : locate(sourceId);
            String sourcePack = source != null && packs.stream().anyMatch(pack -> pack.value().equals(source.packId()))
                ? source.packId() : "";
            boolean chooseDestination = mayCreate && !packs.isEmpty();
            if (chooseDestination) {
                fields.add(WebViewField.select("project", "Save to", List.of(
                    new WebViewOption("new", "A new pack"), new WebViewOption("existing", "An existing pack")))
                    .withValue(sourcePack.isEmpty() ? "new" : "existing"));
            } else if (mayCreate) {
                payload.put("project", "new");
            }
            if (mayCreate) {
                var packName = new WebViewField("text", "pack-name", "New pack name", "", "For example, Jungle Lab",
                    true, null, List.of(), Map.of("maxlength", "60"), true);
                fields.add(chooseDestination ? packName.visibleWhen("project", "new") : packName);
            }
            if (!mayCreate || chooseDestination) {
                List<WebViewOption> packOptions = new ArrayList<>();
                packOptions.add(new WebViewOption("", "Choose a pack"));
                packOptions.addAll(packs);
                var pack = new WebViewField("select", "pack", "Pack", sourcePack, "",
                    true, null, packOptions, Map.of(), true);
                fields.add(chooseDestination ? pack.visibleWhen("project", "existing") : pack);
            }
        }

        WebViewDialog dialog = new WebViewDialog(sourceId != null ? "Duplicate item" :
            starter == null ? "New custom item" : "Make a " + starter.name(),
            sourceId != null ? "Duplicate item" : "Create item", fields, 1);
        return WebViewButton.dialog(sourceId != null ? "copy" : starter == null ? "create" : "create-" + starterId,
            sourceId != null ? "Duplicate" : "New item", sourceId != null ? "neutral" : "primary", "create", payload, dialog);
    }

    private static boolean potionMaterial(Object material) {
        return material != null && POTION_MATERIALS.contains(String.valueOf(material).toUpperCase(Locale.ROOT));
    }

    private static final Map<String, String> WORKSHOP_EFFECTS = Map.of(
        "minecraft:speed", "Move faster", "minecraft:jump_boost", "Jump higher",
        "minecraft:slowness", "Move slower", "minecraft:fire_resistance", "Resist fire",
        "minecraft:night_vision", "See in the dark", "minecraft:slow_falling", "Fall slowly");

    private static List<WebViewOption> potionEffectOptions() {
        return Registry.MOB_EFFECT.stream().map(PotionEffectType::getKey)
            .map(key -> new WebViewOption(key.toString(), WORKSHOP_EFFECTS.getOrDefault(key.toString(),
                friendlyMaterial(key.getKey())))).sorted(java.util.Comparator.comparing(WebViewOption::label)).toList();
    }

    private static int workshopAmount(Object value, int min, int max, String label) {
        if (!(value instanceof Number n) || n.doubleValue() != n.intValue() || n.intValue() < min || n.intValue() > max)
            throw new IllegalArgumentException(label + " must be a whole number from " + min + " to " + max + ".");
        return n.intValue();
    }

    private @NotNull WebViewField materialPicker() {
        return new WebViewField("material-picker", "material", "Base Minecraft item", "", "", true, null, itemMaterialOptions())
            .withHelp("The Minecraft item this is built on. It has its own ID, separate from the STEMCraft Item ID.");
    }

    private @NotNull List<WebViewOption> itemMaterialOptions() {
        return Arrays.stream(Material.values()).filter(material -> material.isItem() && !material.isAir())
            .map(Material::name).sorted().map(value -> new WebViewOption(value, friendlyMaterial(value))).toList();
    }

    private static String friendlyMaterial(String name) {
        return Arrays.stream(name.toLowerCase(Locale.ROOT).split("_"))
            .map(word -> word.isEmpty() ? word : Character.toUpperCase(word.charAt(0)) + word.substring(1))
            .collect(java.util.stream.Collectors.joining(" "));
    }

    private @NotNull List<WebViewOption> enchantmentOptions() {
        var registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT);
        return registry.keyStream().sorted().map(key -> {
            Enchantment enchantment = registry.get(key);
            String label = Arrays.stream(key.getKey().split("_")).map(word ->
                word.isEmpty() ? word : Character.toUpperCase(word.charAt(0)) + word.substring(1))
                .collect(java.util.stream.Collectors.joining(" "));
            return new WebViewOption(key.getKey(), label + " (max " + enchantment.getMaxLevel() + ")");
        }).toList();
    }

    private static Map<String, Number> numericMap(Object raw) {
        Map<String, Number> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : map(raw).entrySet()) {
            if (entry.getValue() instanceof Number number) result.put(entry.getKey(), number);
        }
        return result;
    }

    private static Map<String, Number> integerMap(Object raw) {
        Map<String, Number> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : map(raw).entrySet()) {
            if (entry.getValue() instanceof Number number) result.put(entry.getKey(), number.intValue());
        }
        return result;
    }

    private @NotNull List<WebViewOption> textureOptions(String packId) {
        return plugin.contentPacks() == null ? List.of() : plugin.contentPacks().texturePaths(packId).stream()
            .map(path -> new WebViewOption(path.replaceFirst("(?i)\\.png$", ""), path)).toList();
    }

    private static String stringValue(Object value) { return value == null ? "" : String.valueOf(value); }

    private static WebViewField fieldValue(WebViewField field, Object value) {
        return new WebViewField(field.type(), field.name(), field.label(), stringValue(value), field.placeholder(),
            field.required(), field.pattern(), field.options(), field.attributes(), field.wide(), field.help(), field.link());
    }

    private static String nestedValue(Map<String, Object> values, String path) {
        Object current = values;
        for (String part : path.split("\\.")) current = current instanceof Map<?, ?> map ? map.get(part) : null;
        return stringValue(current);
    }

    private static String enchantmentLines(Map<String, Object> values) {
        Object raw = values.get("enchantments");
        if (!(raw instanceof Map<?, ?> map)) return "";
        return map.entrySet().stream().map(entry -> entry.getKey() + "=" + entry.getValue())
            .collect(java.util.stream.Collectors.joining(","));
    }

    private void saveEffectList(Map<String, Object> values, Object raw) {
        if (!potionMaterial(values.get("material")))
            throw new IllegalArgumentException("Choose a potion or tipped arrow to add potion effects.");
        if (!(raw instanceof List<?> rows))
            throw new IllegalArgumentException("Add potion effects using the Effects list.");
        Set<NamespacedKey> selected = new java.util.HashSet<>();
        List<Map<String, Object>> effects = new ArrayList<>();
        for (Object row : rows) {
            if (!(row instanceof Map<?, ?> effect) || !(effect.get("type") instanceof String id))
                throw new IllegalArgumentException("Choose a Minecraft effect for each row.");
            NamespacedKey key = NamespacedKey.fromString(id);
            if (key == null || Registry.MOB_EFFECT.get(key) == null)
                throw new IllegalArgumentException("Choose a Minecraft effect from the list.");
            if (!selected.add(key))
                throw new IllegalArgumentException("Use each effect once. Adjust its duration and strength in that row.");
            int seconds = workshopAmount(effect.get("seconds"), 1, Integer.MAX_VALUE / 20, "Seconds");
            int level = workshopAmount(effect.get("level"), 1, 256, "Strength");
            effects.add(Map.of("type", key.getNamespace().equals("minecraft") ? key.getKey() : key.toString(),
                "duration-seconds", seconds, "level", level));
        }
        Map<String, Object> potion = map(values.get("potion"));
        potion.put("effects", effects);
        values.put("potion", potion);
    }

    private static int recipeResultLimit(Map<String, Object> values) {
        if (values.get("max-stack-size") instanceof Number maximum && maximum.intValue() > 0)
            return Math.min(99, maximum.intValue());
        Material material = Material.matchMaterial(stringValue(values.get("material")));
        return material == null ? 64 : material.getMaxStackSize();
    }

    private WebItemSaveResult saveWebItem(String itemId, String expectedRevision, Map<String, Object> fields) {
        String id = normalizeItemId(itemId);
        Located located = locate(id);
        if (located == null) return new WebItemSaveResult(false, "Item not found.", null);
        String currentRevision = String.valueOf(lastModified(located.file()));
        if (expectedRevision == null || expectedRevision.isBlank() || !expectedRevision.equals(currentRevision))
            return new WebItemSaveResult(false, "This item changed elsewhere. Reload it before saving.", currentRevision);
        Map<String, Object> values = deepCopy(located.values());
        if (fields.containsKey("material")) applyWebField(values, "material", fields.get("material"), located.packId());
        for (Map.Entry<String, Object> field : fields.entrySet()) {
            if (!Set.of("material", "quick-effect", "quick-seconds", "quick-level", "effect-list", "rule-script", "rule-duration", "workshop-rules", "workshop-duration", "sword-script", "armour-script", ItemUseScriptEditor.FIELD, ItemCraftingRecipe.FIELD).contains(field.getKey()))
                applyWebField(values, field.getKey(), field.getValue(), located.packId());
        }
        Map<File,Map<String,Object>> recipeEdits = Map.of();
        if (fields.containsKey(ItemCraftingRecipe.FIELD)) {
            if ("__root__".equals(located.packId()))
                throw new IllegalArgumentException("Copy this item into a pack to add a crafting recipe.");
            var snapshot = recipeSnapshot(located);
            var destination = snapshot.sources().stream().filter(source -> source.writable() && source.file().equals(located.file()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("The item’s recipe source is no longer writable."));
            recipeEdits = ItemRecipeEditor.edits(snapshot, fields.get(ItemCraftingRecipe.FIELD), destination, located.configKey(),
                values, recipeResultLimit(values), ingredient -> api.items().createCustomItem(ingredient, 1) != null);
        } else if (fields.containsKey("material") && values.containsKey(ItemCraftingRecipe.FIELD)) {
            ItemCraftingRecipe.parse(values.get(ItemCraftingRecipe.FIELD), recipeResultLimit(values),
                ingredient -> api.items().createCustomItem(ingredient, 1) != null);
        }
        for (String scriptField : List.of("sword-script", "armour-script", "shield-script")) {
            if (!fields.containsKey(scriptField)) continue;
            AttachedScripts.Profile profile = switch (scriptField) {
                case "sword-script" -> AttachedScripts.Profile.SWORD;
                case "shield-script" -> AttachedScripts.Profile.SHIELD;
                default -> AttachedScripts.Profile.ARMOUR;
            };
            if (AttachedScripts.gearProfile(Material.matchMaterial(stringValue(values.get("material")))) != profile)
                throw new IllegalArgumentException("Choose a compatible sword, shield or armour material before saving that script.");
            AttachedScripts.saveGear(values, values.get("abilities"), profile, fields.get(scriptField));
        }
        if (fields.containsKey(ItemUseScriptEditor.FIELD))
            ItemUseScriptEditor.save(values, fields.get(ItemUseScriptEditor.FIELD), id, api.rules().scriptBlocks());
        if (fields.containsKey("rule-script") || fields.containsKey("rule-duration")
            || fields.containsKey("workshop-rules") || fields.containsKey("workshop-duration")) {
            if (!supportsConsumeScript(Material.matchMaterial(stringValue(values.get("material")))))
                throw new IllegalArgumentException("Choose something a player can eat or drink to add ScriptBlocks.");
            consumableScripts().save(values, fields.getOrDefault("rule-script", fields.get("workshop-rules")),
                fields.getOrDefault("rule-duration", fields.get("workshop-duration")));
        }
        if (fields.containsKey("effect-list")) {
            if (values.get("potion") instanceof String && !fields.containsKey("color")
                && !values.containsKey("color") && !values.containsKey("colour")) {
                api.items().customItemDefinitions().stream()
                    .filter(item -> normalizeItemId(item.id()).equals(id))
                    .map(item -> item.template().getItemMeta()).filter(PotionMeta.class::isInstance)
                    .map(PotionMeta.class::cast).filter(PotionMeta::hasColor).findFirst()
                    .ifPresent(potion -> values.put("color", "%06X".formatted(potion.getColor().asRGB())));
            }
            saveEffectList(values, fields.get("effect-list"));
        } else if (fields.get("quick-effect") instanceof String effect && !effect.isBlank()) {
            if (!potionMaterial(values.get("material")))
                throw new IllegalArgumentException("Choose a potion or tipped arrow to add a potion effect.");
            if (!Set.of("speed", "jump_boost", "slowness", "fire_resistance", "night_vision", "slow_falling").contains(effect))
                throw new IllegalArgumentException("Choose an effect from the list.");
            int seconds = workshopAmount(fields.get("quick-seconds"), 1, 120, "Seconds");
            int level = workshopAmount(fields.get("quick-level"), 1, 3, "Strength");
            setPotionEffects(values, effect + "=" + seconds + "=" + level);
        }
        File parent = located.file().getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs())
            return new WebItemSaveResult(false, "Could not create the item file directory.", currentRevision);
        ConfigFile config = api.config().load(located.file());
        if (config == null) return new WebItemSaveResult(false, "Could not load the item file.", currentRevision);
        Map<File,ConfigFile> pending = new LinkedHashMap<>();
        pending.put(located.file(),config);
        for (File file : recipeEdits.keySet()) {
            if (pending.containsKey(file)) continue;
            ConfigFile document = api.config().load(file);
            if (document == null) return new WebItemSaveResult(false,"Could not load the recipe file.",currentRevision);
            pending.put(file,document);
        }
        Map<File,byte[]> backups = new LinkedHashMap<>();
        try {
            for (File file : pending.keySet()) backups.put(file,file.isFile() ? Files.readAllBytes(file.toPath()) : null);
        } catch (IOException error) {
            return new WebItemSaveResult(false,"Could not back up the item and recipes before saving.",currentRevision);
        }
        config.getSection("custom-items").set(located.configKey(), values);
        recipeEdits.forEach((file,recipes) -> pending.get(file).set("recipes",recipes));
        var written = new ArrayList<File>();
        for (var document : pending.entrySet()) {
            ConfigSaveResult outcome = document.getValue().saveChecked();
            if (!outcome.success()) {
                restoreItemDocuments(written,pending,backups);
                pending.values().forEach(ConfigFile::reload);
                return new WebItemSaveResult(false,outcome.message(),String.valueOf(lastModified(located.file())));
            }
            if (outcome.changed()) written.add(document.getKey());
        }
        boolean reloaded = "__root__".equals(located.packId())
            ? plugin.items() != null && plugin.items().reloadRootItems()
            : plugin.contentPacks() != null && plugin.contentPacks().reload(located.packId());
        if (!reloaded) {
            restoreItemDocuments(written,pending,backups);
            if ("__root__".equals(located.packId())) plugin.items().reloadRootItems();
            else if (plugin.contentPacks() != null) plugin.contentPacks().reload(located.packId());
            return new WebItemSaveResult(false, "Validation failed; the previous item and recipes were restored.",
                String.valueOf(lastModified(located.file())));
        }
        return new WebItemSaveResult(true, "Saved " + id + " and reloaded it.", String.valueOf(lastModified(located.file())));
    }

    private void restoreItemDocuments(List<File> files, Map<File,ConfigFile> pending, Map<File,byte[]> backups) {
        for (File file : files.reversed()) {
            try {
                byte[] previous = backups.get(file);
                if (previous == null) Files.deleteIfExists(file.toPath());
                else Files.write(file.toPath(), previous);
                pending.get(file).reload();
            } catch (IOException error) {
                plugin.getLogger().warning("[item-editor] Could not restore '" + file + "': " + error.getMessage());
            }
        }
    }

    private WebItemSaveResult deleteWebItem(String itemId, String expectedRevision) {
        String id = normalizeItemId(itemId);
        Located located = locate(id);
        if (located == null) return new WebItemSaveResult(false, "Item not found.", null);
        String currentRevision = String.valueOf(lastModified(located.file()));
        if (expectedRevision == null || expectedRevision.isBlank() || !expectedRevision.equals(currentRevision))
            return new WebItemSaveResult(false, "This item changed elsewhere. Reload it before removing it.", currentRevision);
        byte[] previous;
        try {
            previous = Files.readAllBytes(located.file().toPath());
        } catch (IOException exception) {
            return new WebItemSaveResult(false, "Could not read the item file before removing the item.", currentRevision);
        }
        ConfigFile config = api.config().load(located.file());
        ConfigSection items = config == null ? null : config.getSection("custom-items", false);
        if (items == null) return new WebItemSaveResult(false, "The custom items section could not be found.", currentRevision);
        items.remove(located.configKey());
        ConfigSaveResult saveResult = config.saveChecked();
        if (!saveResult.success())
            return new WebItemSaveResult(false, saveResult.message(), saveResult.currentDiskRevision());
        boolean reloaded = "__root__".equals(located.packId())
            ? plugin.items() != null && plugin.items().reloadRootItems()
            : plugin.contentPacks() != null && plugin.contentPacks().reload(located.packId());
        if (!reloaded) {
            try {
                Files.write(located.file().toPath(), previous);
                config.reload();
                if ("__root__".equals(located.packId())) plugin.items().reloadRootItems();
                else if (plugin.contentPacks() != null) plugin.contentPacks().reload(located.packId());
            } catch (IOException restoreFailure) {
                plugin.getLogger().warning("[item-editor] Could not restore failed item removal from '"
                    + located.file() + "': " + restoreFailure.getMessage());
            }
            return new WebItemSaveResult(false, "The pack rejected the change; the item was restored.",
                String.valueOf(lastModified(located.file())));
        }
        return new WebItemSaveResult(true, "Removed " + id + " from the pack.", String.valueOf(lastModified(located.file())));
    }

    private void applyWebField(Map<String, Object> values, String field, Object rawValue, String packId) {
        String key = field == null ? "" : field.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        String value = rawValue == null ? "" : String.valueOf(rawValue);
        if (Set.of("food-nutrition","food-saturation","food-hearts").contains(key)) {
            if (foodDefaults(Material.matchMaterial(stringValue(values.get("material")))) == null)
                throw new IllegalArgumentException("Choose a food item to change its hunger or healing.");
            String property = switch (key) {
                case "food-nutrition" -> "nutrition"; case "food-saturation" -> "saturation"; default -> "heal";
            };
            Map<String,Object> food = map(values.get("food"));
            if (value.isBlank()) food.remove(property);
            else {
                String label = switch (property) {
                    case "nutrition" -> "Hunger points"; case "saturation" -> "Saturation"; default -> "Hearts healed";
                };
                double amount;
                try { amount = Double.parseDouble(value); }
                catch (NumberFormatException error) { throw new IllegalArgumentException(label + " must be a number."); }
                if (!Double.isFinite(amount) || amount < 0 || amount > 20)
                    throw new IllegalArgumentException(label + " must be between 0 and 20.");
                switch (property) {
                    case "nutrition" -> {
                        if (amount % 1D > 0D) throw new IllegalArgumentException("Hunger points must be a whole number.");
                        food.put(property,(int)amount);
                    }
                    case "heal" -> {
                        double halfHearts = amount * 2;
                        if (halfHearts % 1D > 0D) throw new IllegalArgumentException("Use whole or half hearts.");
                        food.put(property,halfHearts);
                    }
                    default -> food.put(property,amount);
                }
            }
            if (food.isEmpty()) values.remove("food"); else values.put("food",food);
            return;
        }
        if ("abilities".equals(key) && rawValue instanceof Map<?, ?> map) {
            values.put("abilities", stringMap(map));
            return;
        }
        if ("stats".equals(key) && rawValue instanceof Map<?, ?> rawStats) {
            Set<String> allowed = Set.of("attack-damage", "attack-speed", "armor", "toughness");
            Map<String, Object> stats = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : rawStats.entrySet()) {
                String stat = String.valueOf(entry.getKey());
                if (!allowed.contains(stat)) throw new IllegalArgumentException("Unknown Minecraft item attribute: " + stat);
                if (entry.getValue() == null) continue;
                double amount;
                try { amount = Double.parseDouble(String.valueOf(entry.getValue())); }
                catch (NumberFormatException exception) { throw new IllegalArgumentException(stat + " must be a number."); }
                if (!Double.isFinite(amount) || amount < 0D) throw new IllegalArgumentException(stat + " must be zero or greater.");
                stats.put(stat, amount);
            }
            if (stats.isEmpty()) values.remove("stats");
            else values.put("stats", stats);
            return;
        }
        if ("enchantments".equals(key) && rawValue instanceof Map<?, ?> rawEnchantments) {
            Map<String, Object> enchantments = new LinkedHashMap<>();
            var registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT);
            for (Map.Entry<?, ?> entry : rawEnchantments.entrySet()) {
                String enchantmentId = String.valueOf(entry.getKey()).trim().toLowerCase(Locale.ROOT);
                Enchantment enchantment = registry.get(NamespacedKey.minecraft(enchantmentId));
                if (enchantment == null) throw new IllegalArgumentException("Unknown Minecraft enchantment: " + enchantmentId);
                int level;
                try {
                    double rawLevel = entry.getValue() instanceof Number number
                        ? number.doubleValue() : Double.parseDouble(String.valueOf(entry.getValue()));
                    if (!Double.isFinite(rawLevel) || rawLevel != Math.rint(rawLevel)) throw new NumberFormatException();
                    level = (int) rawLevel;
                } catch (NumberFormatException exception) {
                    throw new IllegalArgumentException("Enchantment level must be a whole number.");
                }
                if (level < 1 || level > 255) throw new IllegalArgumentException("Enchantment level must be between 1 and 255.");
                enchantments.put(enchantmentId, level);
            }
            if (enchantments.isEmpty()) values.remove("enchantments");
            else values.put("enchantments", enchantments);
            return;
        }
        if (value.isBlank() && Set.of("color", "texture", "durability", "enchantments", "potion-effects").contains(key)) {
            if ("durability".equals(key)) values.remove("max-damage");
            else if ("potion-effects".equals(key)) {
                if (!(values.get("potion") instanceof String)) values.remove("potion");
            }
            else values.remove(key);
            return;
        }
        mutate(values, key, value, packId);
    }

    private static EditorWebResponse json(int status, Object value) {
        return new EditorWebResponse(status, "application/json; charset=utf-8", EDITOR_GSON.toJson(value));
    }

    private static EditorWebResponse textResponse(int status, String value) {
        return new EditorWebResponse(status, "text/plain; charset=utf-8", value == null ? "" : value);
    }

    private void openDialog(Player player, Draft draft) {
        List<String> textures = plugin.contentPacks() == null ? List.of()
            : plugin.contentPacks().texturePaths(draft.packId);
        String texturePicker = textures.isEmpty() ? "No PNG textures in this pack yet."
            : "Available PNG textures: " + String.join(", ", textures.stream().limit(40).toList())
                + (textures.size() > 40 ? " …" : "");
        var dialog = api.dialogs().create("item-editor:" + draft.itemId)
            .title(Component.text("Live item draft: " + draft.itemId))
            .body(Component.text("Changes apply to this preview immediately. Save publishes the YAML definition.\n"
                + texturePicker))
            .textInput("name", Component.text("On-screen item name"), text(draft.values.get("name")), 128)
            .multilineTextInput("lore", Component.text("Lore (one line per entry)"),
                String.join("\n", stringList(draft.values.get("lore"))), 1000, 4)
            .textInput("color", Component.text("Colour (#RRGGBB, if supported)"),
                text(draft.values.getOrDefault("color", "")), 16)
            .textInput("texture", Component.text("Texture path (PNG)"),
                text(draft.values.getOrDefault("texture", "")), 160)
            .textInput("attack-damage", Component.text("Attack damage"), text(nested(draft.values, "stats.attack-damage")), 16)
            .textInput("attack-speed", Component.text("Attack speed"), text(nested(draft.values, "stats.attack-speed")), 16)
            .textInput("armor", Component.text("Armour"), text(nested(draft.values, "stats.armor")), 16)
            .textInput("toughness", Component.text("Armour toughness"), text(nested(draft.values, "stats.toughness")), 16)
            .textInput("enchantments", Component.text("Enchantments (id=level,...)"), enchantments(draft.values), 500)
            .textInput("potion-effects", Component.text("Potion effects (type=seconds=level,...)"), potionEffects(draft.values), 500)
            .textInput("ability-add", Component.text("Add ability (trigger:action:value[:seconds[:level]])"), "", 240)
            .textInput("ability-edit", Component.text("Edit ability (trigger:index:field:value)"), "", 240)
            .textInput("ability-remove", Component.text("Remove ability/action (trigger[:index[:action]])"), "", 120)
            .submit(Component.text("Apply to live draft"), response -> applyDialog(player, response))
            .cancel(Component.text("Keep live draft open"), () -> showIndicator(player, draft));
        dialog.open(player);
    }

    private void applyDialog(Player player, DialogResponse response) {
        for (String field : List.of("name", "lore", "color", "texture", "attack-damage", "attack-speed",
            "armor", "toughness", "enchantments", "potion-effects", "ability-add", "ability-edit",
            "ability-remove")) {
            String value = response.text(field);
            if (!value.isBlank()) set(player, field, value);
        }
    }

    private void mutate(Map<String, Object> values, String field, String raw, String packId) {
        String key = field.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        switch (key) {
            case "name" -> values.put("name", raw);
            case "lore" -> values.put("lore", splitLines(raw));
            case "material" -> {
                Material material = Material.matchMaterial(raw.trim().toUpperCase(Locale.ROOT));
                if (material == null || !material.isItem()) throw new IllegalArgumentException("unknown item material");
                values.put("material", material.name());
            }
            case "color", "colour" -> {
                String value = raw.trim().replace("#", "");
                if (!value.matches("[0-9a-fA-F]{6}")) throw new IllegalArgumentException("colour must be #RRGGBB");
                values.put("color", value.toUpperCase(Locale.ROOT));
            }
            case "texture" -> {
                String value = raw.trim();
                if (value.isBlank()) { values.remove("texture"); break; }
                String path = value.contains(":") ? value.substring(value.indexOf(':') + 1) : value;
                path = path.replace('\\', '/');
                if (path.startsWith("textures/")) path = path.substring("textures/".length());
                String requestedPath = path;
                String selected = plugin.contentPacks() == null ? null : plugin.contentPacks().texturePaths(packId)
                    .stream()
                    .filter(candidate -> candidate.equalsIgnoreCase(requestedPath)
                        || candidate.replaceFirst("(?i)\\.png$", "").equalsIgnoreCase(
                            requestedPath.replaceFirst("(?i)\\.png$", "")))
                    .findFirst().orElse(null);
                if (selected == null)
                    throw new IllegalArgumentException("texture PNG was not found in pack " + packId);
                values.put("texture", selected.replaceFirst("(?i)\\.png$", ""));
                if (plugin.contentPacks() != null) plugin.contentPacks().markResourcePackChange(packId);
            }
            case "durability", "max-damage" -> values.put("max-damage", positiveInt(raw, "durability"));
            case "attack-damage", "attack-speed", "armor", "toughness" -> setNested(values, "stats." + key, positiveDouble(raw, key));
            case "enchantments" -> values.put("enchantments", parseEnchantments(raw));
            case "potion-effects", "effects" -> setPotionEffects(values, raw);
            case "ability", "ability-add" -> addSimpleAbility(values, raw);
            case "ability-edit" -> editAbility(values, raw);
            case "ability-remove" -> removeAbility(values, raw);
            default -> throw new IllegalArgumentException("unsupported field: " + field);
        }
    }

    private void setPotionEffects(Map<String, Object> values, String raw) {
        List<Map<String, Object>> effects = new ArrayList<>();
        for (String part : raw.split(",")) {
            String[] pieces = part.trim().split("=");
            if (pieces.length < 2) throw new IllegalArgumentException("effects use type=seconds=level");
            String type = pieces[0].trim().toLowerCase(Locale.ROOT);
            if (Registry.MOB_EFFECT.get(NamespacedKey.minecraft(type)) == null)
                throw new IllegalArgumentException("unknown potion effect: " + type);
            Map<String, Object> effect = new LinkedHashMap<>();
            effect.put("type", type);
            effect.put("duration-seconds", positiveInt(pieces[1], "duration"));
            effect.put("level", pieces.length > 2 ? positiveInt(pieces[2], "level") : 1);
            effects.add(effect);
        }
        Map<String, Object> potion = map(values.get("potion"));
        potion.put("effects", effects);
        values.put("potion", potion);
    }

    private void addSimpleAbility(Map<String, Object> values, String raw) {
        String[] pieces = raw.split(":");
        if (pieces.length < 3) throw new IllegalArgumentException("ability uses trigger:action:effect[:seconds[:level]]");
        String trigger = pieces[0].trim().toLowerCase(Locale.ROOT).replace('_', '-');
        String action = pieces[1].trim().toLowerCase(Locale.ROOT).replace('_', '-');
        Map<String, Object> actionMap = new LinkedHashMap<>();
        actionMap.put("type", action);
        switch (action) {
            case "effect" -> {
                actionMap.put("effect", pieces[2].trim());
                if (pieces.length > 3) actionMap.put("duration-seconds", positiveInt(pieces[3], "duration"));
                if (pieces.length > 4) actionMap.put("level", positiveInt(pieces[4], "level"));
            }
            case "particles" -> {
                actionMap.put("particle", pieces[2].trim());
                if (pieces.length > 3) actionMap.put("count", positiveInt(pieces[3], "particle count"));
            }
            case "plant-flower" -> actionMap.put("flower", pieces[2].trim());
            case "sound" -> actionMap.put("sound", pieces[2].trim());
            case "title" -> {
                actionMap.put("title", pieces[2].trim());
                if (pieces.length > 3) actionMap.put("subtitle", pieces[3].trim());
            }
            default -> throw new IllegalArgumentException("unsupported ability action: " + action);
        }
        Map<String, Object> ability = new LinkedHashMap<>();
        ability.put("actions", List.of(actionMap));
        Map<String, Object> abilities = map(values.get("abilities"));
        List<Object> entries = new ArrayList<>();
        Object existing = abilities.get(trigger);
        if (existing instanceof List<?> list) entries.addAll(list);
        else if (existing instanceof Map<?, ?> map) entries.add(stringMap(map));
        entries.add(ability);
        abilities.put(trigger, entries);
        values.put("abilities", abilities);
    }

    private void removeAbility(Map<String, Object> values, String raw) {
        String value = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (value.isBlank()) throw new IllegalArgumentException("ability trigger is required");
        Map<String, Object> abilities = map(values.get("abilities"));
        String[] parts = value.split(":", 3);
        String trigger = parts[0];
        Object existing = abilities.get(trigger);
        if (existing == null) return;
        if (parts.length == 1) {
            abilities.remove(trigger);
        } else if (existing instanceof List<?> list) {
            int index;
            try { index = Integer.parseInt(parts[1]); }
            catch (NumberFormatException exception) { throw new IllegalArgumentException("ability index must be a number"); }
            List<Object> remaining = new ArrayList<>(list);
            if (index < 0 || index >= remaining.size()) throw new IllegalArgumentException("ability index is out of range");
            if (parts.length == 2) {
                remaining.remove(index);
            } else {
                if (!(remaining.get(index) instanceof Map<?, ?> rawAbility))
                    throw new IllegalArgumentException("ability entry must be a mapping");
                Map<String, Object> ability = stringMap(rawAbility);
                List<Object> actions = new ArrayList<>();
                Object rawActions = ability.get("actions");
                if (rawActions instanceof List<?> listActions) actions.addAll(listActions);
                int actionIndex;
                try { actionIndex = Integer.parseInt(parts[2]); }
                catch (NumberFormatException exception) { throw new IllegalArgumentException("action index must be a number"); }
                if (actionIndex < 0 || actionIndex >= actions.size())
                    throw new IllegalArgumentException("action index is out of range");
                actions.remove(actionIndex);
                if (actions.isEmpty()) remaining.remove(index); else {
                    ability.put("actions", actions);
                    remaining.set(index, ability);
                }
            }
            if (remaining.isEmpty()) abilities.remove(trigger); else abilities.put(trigger, remaining);
        } else {
            abilities.remove(trigger);
        }
        values.put("abilities", abilities);
    }

    private void editAbility(Map<String, Object> values, String raw) {
        String[] pieces = raw.trim().split(":", 5);
        if (pieces.length < 4) throw new IllegalArgumentException(
            "ability edit uses trigger:index:field:value or trigger:index:action:field:value");
        String trigger = pieces[0].trim().toLowerCase(Locale.ROOT).replace('_', '-');
        int abilityIndex = parseIndex(pieces[1], "ability");
        Map<String, Object> abilities = map(values.get("abilities"));
        Object rawEntries = abilities.get(trigger);
        if (!(rawEntries instanceof List<?> list) || abilityIndex < 0 || abilityIndex >= list.size())
            throw new IllegalArgumentException("ability index is out of range");
        if (!(list.get(abilityIndex) instanceof Map<?, ?> rawAbility))
            throw new IllegalArgumentException("ability entry must be a mapping");
        Map<String, Object> ability = stringMap(rawAbility);
        int actionIndex = pieces.length == 4 ? 0 : parseIndex(pieces[2], "action");
        String field = pieces.length == 4 ? pieces[2].trim().toLowerCase(Locale.ROOT).replace('_', '-') : pieces[3]
            .trim().toLowerCase(Locale.ROOT).replace('_', '-');
        String newValue = pieces.length == 4 ? pieces[3].trim() : pieces[4].trim();
        if (Set.of("chance", "cooldown-seconds", "cooldown", "spacing", "slot", "target").contains(field)) {
            switch (field) {
                case "chance" -> {
                    double chance = positiveDouble(newValue, "ability chance");
                    if (chance > 1D) throw new IllegalArgumentException("ability chance must be between 0 and 1");
                    ability.put(field, chance);
                }
                case "cooldown", "cooldown-seconds", "spacing" -> ability.put(field,
                    positiveDouble(newValue, field));
                default -> ability.put(field, newValue.toLowerCase(Locale.ROOT));
            }
        } else {
            Object rawActions = ability.get("actions");
            if (!(rawActions instanceof List<?> listActions) || actionIndex < 0 || actionIndex >= listActions.size())
                throw new IllegalArgumentException("action index is out of range");
            if (!(listActions.get(actionIndex) instanceof Map<?, ?> rawAction))
                throw new IllegalArgumentException("action entry must be a mapping");
            Map<String, Object> actions = new LinkedHashMap<>(stringMap(rawAction));
            if (field.equals("type")) {
                String type = newValue.toLowerCase(Locale.ROOT).replace('_', '-');
                if (!Set.of("effect", "particles", "title", "sound", "plant-flower").contains(type))
                    throw new IllegalArgumentException("unsupported ability action: " + newValue);
                actions.put(field, type);
            } else if (Set.of("duration-seconds", "level", "count", "fade-in", "stay", "fade-out").contains(field)) {
                actions.put(field, positiveInt(newValue, field));
            } else {
                actions.put(field, newValue);
            }
            List<Object> updatedActions = new ArrayList<>(listActions);
            updatedActions.set(actionIndex, actions);
            ability.put("actions", updatedActions);
        }
        List<Object> updated = new ArrayList<>(list);
        updated.set(abilityIndex, ability);
        abilities.put(trigger, updated);
        values.put("abilities", abilities);
    }

    private static int parseIndex(String value, String label) {
        try { return Integer.parseInt(value.trim()); }
        catch (NumberFormatException exception) { throw new IllegalArgumentException(label + " index must be a number"); }
    }

    private void preview(Player player, Draft draft) {
        int amount = 1;
        ItemStack held = player.getInventory().getItemInMainHand();
        String heldId = api.items().getCustomItemId(held);
        boolean ownsHeld = hasPreviewToken(held, draft.token)
            || heldId != null && draft.itemId.equalsIgnoreCase(normalizeItemId(heldId));
        if (ownsHeld || held == null || held.getType().isAir()) {
            if (ownsHeld && draft.originalHeld == null) draft.originalHeld = held.clone();
            if (ownsHeld) amount = held.getAmount();
            ItemStack updated = buildPreview(player, draft, amount, ownsHeld ? held : null);
            if (updated != null) player.getInventory().setItemInMainHand(updated);
        }
        replacePreviewCopies(draft, player);
        api.itemAbilities().refresh(player);
    }

    private void syncPreviewAbilities(Draft draft) {
        api.itemAbilities().registerPreview(draft.token, draft.itemId, deepCopy(draft.values));
    }

    private ItemStack buildPreview(Player player, Draft draft, int amount, @Nullable ItemStack existing) {
        Material material = Material.matchMaterial(text(draft.values.getOrDefault("material", "PAPER")).toUpperCase(Locale.ROOT));
        if (material == null || !material.isItem()) return null;
        ItemStack stack = existing == null || existing.getType() != material ? new ItemStack(material, amount) : existing.clone();
        stack.setAmount(Math.clamp(amount, 1, stack.getMaxStackSize()));
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) return stack;
        String name = text(draft.values.get("name"));
        meta.displayName(name.isBlank() ? null : TextUtil.colourise(name)
            .decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
        List<String> lore = stringList(draft.values.get("lore"));
        meta.lore(lore.isEmpty() ? null : lore.stream().map(TextUtil::colourise).toList());
        if (draft.values.containsKey("max-damage") && meta instanceof Damageable damageable) {
            int max = positiveInt(text(draft.values.get("max-damage")), "durability");
            damageable.setMaxDamage(max);
            damageable.setDamage(Math.min(damageable.getDamage(), max));
        }
        applyColour(meta, draft.values.get("color"));
        applyStats(meta, draft.values, draft.itemId);
        applyEnchantments(meta, draft.values.get("enchantments"));
        applyPotion(meta, draft.values.get("potion"));
        stack.setItemMeta(meta);
        api.items().addAttrib(stack, "custom-item-id", draft.itemId);
        api.items().addAttrib(stack, "workshop-preview-token", draft.token);
        applyPreviewVisual(stack, draft);
        return stack;
    }

    @SuppressWarnings("UnstableApiUsage")
    private void applyPreviewVisual(ItemStack stack, Draft draft) {
        CustomItemDefinition definition = api.items().customItemDefinition(draft.itemId);
        if (definition == null || definition.clients() == null || definition.clients().java() == null) return;
        var java = definition.clients().java();
        NamespacedKey itemModel = NamespacedKey.fromString(java.itemModelId());
        ItemMeta meta = stack.getItemMeta();
        if (itemModel == null || meta == null) return;
        meta.setItemModel(itemModel);
        CustomModelDataComponent modelData = meta.getCustomModelDataComponent();
        modelData.setFloats(List.of((float) java.customModelData()));
        meta.setCustomModelDataComponent(modelData);
        stack.setItemMeta(meta);
    }

    private void replacePreviewCopies(Draft draft, Player editor) {
        for (Player player : Bukkit.getOnlinePlayers()) {
            ItemStack[] contents = player.getInventory().getContents();
            for (int slot = 0; slot < contents.length; slot++) {
                ItemStack item = contents[slot];
                if (!hasPreviewToken(item, draft.token)) continue;
                ItemStack updated = buildPreview(editor, draft, item.getAmount(), item);
                if (updated != null) player.getInventory().setItem(slot, updated);
            }
            ItemStack[] armor = player.getInventory().getArmorContents();
            for (int slot = 0; slot < armor.length; slot++) {
                if (!hasPreviewToken(armor[slot], draft.token)) continue;
                ItemStack updated = buildPreview(editor, draft, armor[slot].getAmount(), armor[slot]);
                if (updated != null) armor[slot] = updated;
            }
            player.getInventory().setArmorContents(armor);
            ItemStack offHand = player.getInventory().getItemInOffHand();
            if (hasPreviewToken(offHand, draft.token)) {
                ItemStack updated = buildPreview(editor, draft, offHand.getAmount(), offHand);
                if (updated != null) player.getInventory().setItemInOffHand(updated);
            }
            api.itemAbilities().refresh(player);
        }
    }

    private boolean hasPreviewToken(ItemStack item, String token) {
        return item != null && token.equals(api.items().getAttrib(item, "workshop-preview-token", String.class, ""));
    }

    private Located locate(String itemId) {
        return itemLocations().get(itemId);
    }

    private Map<String, Located> itemLocations() {
        Map<String, Located> result = new LinkedHashMap<>();
        ConfigFile root = api.config().load("config.yml");
        if (root != null)
            addItemLocations(result, "__root__", "stemcraft", new File(plugin.getDataFolder(), "config.yml"), root);
        if (plugin.contentPacks() != null) {
            for (String packId : plugin.contentPacks().enabledPackIds()) {
                for (ContentPackDocument document : plugin.contentPacks().documents(packId))
                    addItemLocations(result, packId, document.namespace(), document.file(), document.config());
            }
        }
        return result;
    }

    private static void addItemLocations(Map<String, Located> result, String packId, String namespace, File file, ConfigFile config) {
        for (Map.Entry<String, Object> entry : ContentPackServiceImpl.configurationMap(config, "custom-items").entrySet()) {
            if (entry.getValue() instanceof Map<?, ?> map)
                result.putIfAbsent(normalizeItemId(entry.getKey()), new Located(packId, namespace, entry.getKey(), file, stringMap(map)));
        }
    }

    private void showIndicator(Player player, Draft draft) {
        player.sendActionBar(Component.text("Live draft: " + draft.itemId + "  •  /itemedit save to publish"));
    }

    private void expireDrafts() {
        long cutoff = System.currentTimeMillis() - DRAFT_TIMEOUT_MILLIS;
        for (var iterator = drafts.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            Draft draft = entry.getValue();
            if (draft.lastActivity >= cutoff) continue;
            api.itemAbilities().unregisterPreview(draft.token);
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null) player.sendActionBar(Component.text("Live draft expired: " + draft.itemId));
            iterator.remove();
        }
    }

    private static void touch(Draft draft) {
        draft.lastActivity = System.currentTimeMillis();
    }

    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> raw ? stringMap(raw) : new LinkedHashMap<>();
    }

    private static Map<String, Object> stringMap(Map<?, ?> raw) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) if (entry.getKey() != null)
            result.put(String.valueOf(entry.getKey()), deepCopyValue(entry.getValue()));
        return result;
    }

    private static Map<String, Object> deepCopy(Map<String, Object> value) {
        return stringMap(value);
    }

    private static Object deepCopyValue(Object value) {
        if (value instanceof Map<?, ?> map) return stringMap(map);
        if (value instanceof List<?> list) return list.stream().map(ItemEditorServiceImpl::deepCopyValue).toList();
        return value;
    }

    @SuppressWarnings("unchecked")
    private static void setNested(Map<String, Object> values, String path, Object value) {
        String[] parts = path.split("\\.");
        Map<String, Object> current = values;
        for (int index = 0; index < parts.length - 1; index++) {
            Object existing = current.get(parts[index]);
            Map<String, Object> next = existing instanceof Map<?, ?> map ? stringMap(map) : new LinkedHashMap<>();
            current.put(parts[index], next);
            current = next;
        }
        current.put(parts[parts.length - 1], value);
    }

    private static Object nested(Map<String, Object> values, String path) {
        Object current = values;
        for (String part : path.split("\\.")) {
            if (!(current instanceof Map<?, ?> map)) return "";
            current = map.get(part);
        }
        return current == null ? "" : current;
    }

    private static List<String> splitLines(String value) {
        return List.of(value.replace('|', '\n').split("\\R", -1)).stream().filter(line -> !line.isBlank()).toList();
    }

    private static List<String> stringList(Object value) {
        if (!(value instanceof List<?> list)) return value == null ? List.of() : List.of(String.valueOf(value));
        return list.stream().map(String::valueOf).toList();
    }

    private static Map<String, Integer> parseEnchantments(String raw) {
        Map<String, Integer> result = new LinkedHashMap<>();
        for (String entry : raw.split(",")) {
            String[] parts = entry.trim().split("=");
            if (parts.length != 2 || RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT)
                .get(NamespacedKey.minecraft(parts[0].trim().toLowerCase(Locale.ROOT))) == null)
                throw new IllegalArgumentException("enchantments use id=level");
            result.put(parts[0].trim().toLowerCase(Locale.ROOT), positiveInt(parts[1], "enchantment level"));
        }
        return result;
    }

    private static String enchantments(Map<String, Object> values) {
        Map<String, Object> map = map(values.get("enchantments"));
        return map.entrySet().stream().map(entry -> entry.getKey() + "=" + entry.getValue()).reduce((a, b) -> a + "," + b).orElse("");
    }

    private static String potionEffects(Map<String, Object> values) {
        Object raw = map(values.get("potion")).get("effects");
        if (!(raw instanceof List<?> list)) return "";
        return list.stream().filter(value -> value instanceof Map<?, ?>).map(value -> {
            Map<String, Object> effect = stringMap((Map<?, ?>) value);
            return text(effect.get("type")) + "=" + text(effect.getOrDefault("duration-seconds", 1))
                + "=" + text(effect.getOrDefault("level", 1));
        }).reduce((a, b) -> a + "," + b).orElse("");
    }

    private static void applyColour(ItemMeta meta, Object raw) {
        if (raw == null || String.valueOf(raw).isBlank()) return;
        Color color = Color.fromRGB(Integer.parseInt(String.valueOf(raw).replace("#", ""), 16));
        if (meta instanceof LeatherArmorMeta leather) leather.setColor(color);
        if (meta instanceof PotionMeta potion) potion.setColor(color);
    }

    private void applyStats(ItemMeta meta, Map<String, Object> values, String id) {
        Map<String, Object> stats = map(values.get("stats"));
        Material material = Material.matchMaterial(text(values.getOrDefault("material", "PAPER")).toUpperCase(Locale.ROOT));
        applyStat(meta, Attribute.ATTACK_DAMAGE, stats, "attack-damage", id, material, EquipmentSlotGroup.MAINHAND);
        applyStat(meta, Attribute.ATTACK_SPEED, stats, "attack-speed", id, material, EquipmentSlotGroup.MAINHAND);
        applyStat(meta, Attribute.ARMOR, stats, "armor", id, material,
            ItemServiceImpl.equipmentGroup(material));
        applyStat(meta, Attribute.ARMOR_TOUGHNESS, stats, "toughness", id, material,
            ItemServiceImpl.equipmentGroup(material));
    }

    private void applyStat(ItemMeta meta, Attribute attribute, Map<String, Object> stats, String key, String id,
                           Material material, EquipmentSlotGroup slot) {
        if (!stats.containsKey(key)) return;
        NamespacedKey modifierKey = new NamespacedKey(plugin, "workshop_" + normalizeItemId(id) + "_" + key);
        var existing = meta.getAttributeModifiers(attribute);
        if (existing != null) existing.stream().filter(modifier -> modifierKey.equals(modifier.getKey()))
            .forEach(modifier -> meta.removeAttributeModifier(attribute, modifier));
        double total = number(stats.get(key), 0D);
        meta.addAttributeModifier(attribute, new AttributeModifier(modifierKey,
            ItemServiceImpl.configuredModifierValue(material, attribute, total),
            AttributeModifier.Operation.ADD_NUMBER, slot));
    }

    private static void applyEnchantments(ItemMeta meta, Object raw) {
        if (!(raw instanceof Map<?, ?> map)) return;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            NamespacedKey key = NamespacedKey.minecraft(String.valueOf(entry.getKey()).toLowerCase(Locale.ROOT));
            var enchantment = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT).get(key);
            if (enchantment != null) meta.addEnchant(enchantment, Math.max(1, integer(entry.getValue(), 1)), true);
        }
    }

    private void applyPotion(ItemMeta meta, Object raw) {
        if (raw instanceof String reference && plugin.items() != null) {
            plugin.items().applyPotionDefinition(meta, reference);
            return;
        }
        if (!(meta instanceof PotionMeta potion) || !(raw instanceof Map<?, ?> potionMap)) return;
        Object effects = potionMap.get("effects");
        if (!(effects instanceof List<?> list)) return;
        for (Object value : list) {
            if (!(value instanceof Map<?, ?> map)) continue;
            NamespacedKey key = NamespacedKey.fromString(text(map.get("type")).toLowerCase(Locale.ROOT));
            PotionEffectType type = key == null ? null : Registry.MOB_EFFECT.get(key);
            if (type == null) continue;
            int seconds = Math.max(1, integer(map.get("duration-seconds"), 1));
            int level = Math.max(1, integer(map.get("level"), 1));
            potion.addCustomEffect(new PotionEffect(type, seconds * 20, level - 1), true);
        }
    }

    private static String normalizeItemId(String id) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("item ID must not be blank");
        String value = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        return value.trim().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    private static String requiredText(Object value, String message) {
        String text = value == null ? "" : String.valueOf(value).trim();
        if (text.isBlank()) throw new IllegalArgumentException(message);
        return text;
    }

    private static int positiveInt(String raw, String label) {
        try {
            int value = Integer.parseInt(raw.trim());
            if (value <= 0) throw new NumberFormatException();
            return value;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(label + " must be a positive whole number");
        }
    }

    private static double positiveDouble(String raw, String label) {
        try {
            double value = Double.parseDouble(raw.trim());
            if (!Double.isFinite(value) || value < 0D) throw new NumberFormatException();
            return value;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(label + " must be a non-negative number");
        }
    }

    private static double number(Object value, double fallback) {
        return value instanceof Number number ? number.doubleValue() : fallback;
    }

    private static int integer(Object value, int fallback) {
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private static String text(Object value) { return value == null ? "" : String.valueOf(value); }

    private static long lastModified(File file) {
        try {
            if (!file.isFile()) return -1L;
            long modified = Files.getLastModifiedTime(file.toPath()).toMillis();
            long size = Files.size(file.toPath());
            return 31L * (31L * modified + size) + Arrays.hashCode(Files.readAllBytes(file.toPath()));
        }
        catch (IOException exception) { return -2L; }
    }

    private record Located(String packId, String namespace, String configKey, File file, Map<String, Object> values) { }

    private record WebItemSaveResult(boolean success, String message, String revision) { }

    private static final class Draft {
        private final String itemId;
        private final String configKey;
        private final String packId;
        private final File file;
        private Map<String, Object> values;
        private final Deque<Map<String, Object>> undo = new ArrayDeque<>();
        private final Deque<Map<String, Object>> redo = new ArrayDeque<>();
        private long baseModified;
        private final String token;
        private ItemStack originalHeld;
        private long lastActivity = System.currentTimeMillis();

        private Draft(String itemId, String configKey, String packId, File file, Map<String, Object> values,
                      long baseModified, String token) {
            this.itemId = itemId;
            this.configKey = configKey;
            this.packId = packId;
            this.file = file;
            this.values = values;
            this.baseModified = baseModified;
            this.token = token;
        }
    }
}

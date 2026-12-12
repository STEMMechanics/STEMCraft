package dev.stemcraft.service;

import com.google.gson.Gson;
import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.editor.*;
import dev.stemcraft.api.service.web.WebServiceRequest;
import dev.stemcraft.api.service.rules.ScriptWorkspaceNotes;
import dev.stemcraft.service.rules.AttachedScripts;
import dev.stemcraft.service.rules.RuleMobSpawns;
import net.kyori.adventure.text.Component;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Workshop-editable custom mob definitions, separate from ordinary vanilla entities. */
final class AttachedMobScripts implements EditorWebModule {
    private static final Gson JSON = new Gson();
    private static final String FILE = "configs/custom-mobs.yml";
    private static final String FIELD = "mob-script";
    private static final String SECTION = "custom-mobs";
    private final STEMCraft plugin;
    private final STEMCraftAPI api;
    private final NamespacedKey mobKey;
    private final Map<String, Definition> definitions = new LinkedHashMap<>();

    private record Definition(String pack, String file, String id, String name, EntityType type, double hearts,
                              Object blocks, AttachedScripts.Program program) {
        String key() { return pack + "/" + id; }
        Map<String,String> route() { return Map.of("pack", pack, "mob", id); }
    }

    AttachedMobScripts(STEMCraft plugin, STEMCraftAPI api) {
        this.plugin = plugin;
        this.api = api;
        this.mobKey = new NamespacedKey(plugin, "workshop_mob");
    }

    void enable() {
        if (plugin.contentPacks() == null) return;
        plugin.contentPacks().registerHandler("custom-mobs", this::reload, this::unload, this::validate);
        RuleMobSpawns.registerCustomMobs(id -> {
            var definition = definitions.get(id);
            return definition == null ? null : new RuleMobSpawns.CustomMob(definition.type(),
                (spawned, actor) -> configure(definition,spawned,actor));
        }, entity -> entity.getPersistentDataContainer().get(mobKey,PersistentDataType.STRING));
        if (api.editorWeb() != null) api.editorWeb().registerModule(this);
        api.events().register(EntityDeathEvent.class, this::died, EventPriority.MONITOR, false);
        api.commands().create("workshopmob")
            .description("Spawn one of your custom STEMCraft mobs")
            .usage("/workshopmob <pack/mob>")
            .permission("stemcraft.mob.spawn")
            .executor((unused, cmd, ctx) -> {
                if (!(ctx.getSender() instanceof Player player) || ctx.args().size() != 1) {
                    ctx.returnError("Use /workshopmob <pack/mob> from Minecraft.");
                    return;
                }
                Definition mob = definitions.get(ctx.args().getFirst().toLowerCase(Locale.ROOT));
                if (mob == null) { ctx.returnError("This custom mob is not in an enabled pack."); return; }
                var here = player.getLocation();
                var direction = here.getDirection().setY(0);
                var target = direction.lengthSquared() == 0 ? here : here.add(direction.normalize().multiply(2));
                if (!(player.getWorld().spawnEntity(target, mob.type()) instanceof LivingEntity spawned)) {
                    ctx.returnError("This mob could not spawn here."); return;
                }
                configure(mob,spawned,player);
                player.sendMessage(Component.text("Spawned " + mob.name() + "."));
            }).register(plugin);
    }

    void disable() {
        RuleMobSpawns.registerCustomMobs(ignored -> null,ignored -> null);
        definitions.clear();
    }

    private void configure(Definition mob, LivingEntity spawned, Player player) {
        spawned.getPersistentDataContainer().set(mobKey,PersistentDataType.STRING,mob.key());
        spawned.customName(Component.text(mob.name()));
        spawned.setCustomNameVisible(true);
        var health = spawned.getAttribute(Attribute.MAX_HEALTH);
        if (health != null) {
            health.setBaseValue(mob.hearts() * 2);
            spawned.setHealth(health.getValue());
        }
        mob.program().run(AttachedScripts.Hat.MOB_SPAWN,spawned,null,player,null);
    }

    private List<String> validate(String pack) {
        try { load(pack); return List.of(); }
        catch (IllegalArgumentException invalid) { return List.of(invalid.getMessage()); }
    }

    private boolean reload(String pack) {
        var info = plugin.contentPacks().find(pack);
        if (info == null || !info.enabled()) { unload(pack); return true; }
        try {
            var parsed = load(pack);
            unload(pack);
            definitions.putAll(parsed);
            return true;
        } catch (IllegalArgumentException invalid) {
            plugin.getLogger().warning("[custom mobs] " + invalid.getMessage());
            return false;
        }
    }

    private void unload(String pack) { definitions.values().removeIf(mob -> mob.pack().equals(pack)); }

    private Map<String, Definition> load(String pack) {
        Map<String, Definition> result = new LinkedHashMap<>();
        for (var document : plugin.contentPacks().documents(pack)) {
            String path = document.packDirectory().toPath().relativize(document.file().toPath()).toString().replace('\\', '/');
            if (!path.equals(FILE)) continue;
            for (var entry : ContentPackServiceImpl.configurationMap(document.config(), SECTION).entrySet()) {
                if (!(entry.getValue() instanceof Map<?,?> fields))
                    throw new IllegalArgumentException("Custom mob '" + entry.getKey() + "' must contain fields.");
                Definition definition = parse(pack, path, entry.getKey(), fields);
                if (result.putIfAbsent(definition.key(), definition) != null)
                    throw new IllegalArgumentException("Custom mob '" + definition.key() + "' is already defined.");
            }
        }
        return result;
    }

    private static Definition parse(String pack, String file, String id, Map<?,?> fields) {
        if (!id.matches("[a-z0-9][a-z0-9_-]{0,59}")) throw new IllegalArgumentException("Choose a valid mob ID.");
        String display = required(fields.get("name"), "Give the mob a name.", 64);
        String typeName = required(fields.get("type"), "Choose a Minecraft mob.", 64).toUpperCase(Locale.ROOT);
        EntityType type;
        try { type = EntityType.valueOf(typeName); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("Choose a Minecraft mob."); }
        if (!available(type)) throw new IllegalArgumentException("Choose a spawnable Minecraft animal or monster.");
        double hearts = fields.get("hearts") instanceof Number amount ? amount.doubleValue() : 10;
        if (!Double.isFinite(hearts) || hearts < 1 || hearts > 100) throw new IllegalArgumentException("Choose 1 to 100 hearts.");
        Object blocks = fields.get("blocks");
        return new Definition(pack, file, id, display, type, hearts, blocks,
            AttachedScripts.compile(blocks, AttachedScripts.Profile.MOB));
    }

    private static boolean available(EntityType type) {
        Class<? extends Entity> cls = type.getEntityClass();
        return cls != null && Mob.class.isAssignableFrom(cls) && type.isSpawnable() &&
            type != EntityType.ENDER_DRAGON && type != EntityType.WITHER && type != EntityType.WARDEN;
    }

    private Definition byEntity(Entity entity) {
        if (!(entity instanceof LivingEntity living)) return null;
        String key = living.getPersistentDataContainer().get(mobKey, PersistentDataType.STRING);
        return key == null ? null : definitions.get(key);
    }

    void damage(EntityDamageEvent event, Entity attacker) {
        if (AttachedScripts.running()) return;
        Definition attacking = byEntity(attacker);
        Definition hurt = byEntity(event.getEntity());
        if (attacking != null && attacker instanceof LivingEntity actor)
            attacking.program().run(AttachedScripts.Hat.MOB_ATTACK, actor, event.getEntity(),
                event.getEntity() instanceof Player p ? p : null, event);
        if (!event.isCancelled() && hurt != null && event.getEntity() instanceof LivingEntity victim)
            hurt.program().run(AttachedScripts.Hat.MOB_HURT, victim, attacker, attacker instanceof Player p ? p : null, event);
    }

    private void died(EntityDeathEvent event) {
        Definition mob = byEntity(event.getEntity());
        if (mob != null && !AttachedScripts.running())
            mob.program().run(AttachedScripts.Hat.MOB_DEATH, event.getEntity(), null, event.getEntity().getKiller(), null, event.getDrops());
    }

    @Override public @NotNull String id() { return "mobs"; }
    @Override public @NotNull String title() { return "Mobs"; }
    @Override public @NotNull String icon() { return "cube"; }
    @Override public @NotNull String description() { return "Build custom mobs and give them ScriptBlocks."; }
    @Override public @NotNull String readPermission() { return "stemcraft.itemedit.edit"; }
    @Override public @NotNull String writePermission() { return "stemcraft.itemedit.publish"; }

    @Override public @NotNull WebView view(@NotNull EditorWebContext context, @NotNull WebServiceRequest request) {
        String pack = request.queryParam("pack");
        String mob = request.queryParam("mob");
        if (mob == null || mob.isBlank()) {
            List<WebViewItem> cards = definitions.values().stream().map(d -> new WebViewItem(
                d.key(), d.name(), typeLabel(d.type()) + " · " + d.pack(), List.of(),
                WebViewButton.navigate(d.key(), "Open mob", d.route()))).toList();
            List<WebViewButton> actions = context.writable() ? List.of(createAction()) : List.of();
            return new WebView("mobs", "Custom mobs", "Make a mob with its own name, health and behaviour.", context.writable(),
                List.of(new WebViewPanel("Custom mobs", 1,
                    List.of(new WebViewCards(cards, 3, "No custom mobs yet. Create one to get started.", "Find a mob")),
                    List.of(), ""))).withTopbarActions(actions);
        }
        Definition definition = definitions.get(pack + "/" + mob);
        if (definition == null) return new WebView("mobs", "Mob not found", "", false, List.of(new WebViewSubview("",
            WebViewButton.navigate("back", "Back to mobs", Map.of())), new WebViewEmpty("This mob is no longer available.")));
        var doc = plugin.contentPacks().editorDocument(definition.pack(), definition.file());
        WebViewButton save = new WebViewButton("request", "save-mob", "Save mob", "primary", "save", "POST",
            Map.of("pack", definition.pack(), "mob", definition.id(), "revision", doc == null ? "" : doc.revision()),
            Map.of(), null, Map.of());
        return new WebView("mobs", definition.name(), "Test this mob in Minecraft with /workshopmob " + definition.key() + ".",
            context.writable(), List.of(
                new WebViewSubview("", WebViewButton.navigate("back", "Back to mobs", Map.of())),
                new WebViewForm("mob-form", List.of(
                    WebViewField.text("name", "Name in Minecraft", "For example: Flower Zombie", true, null).withValue(definition.name()),
                    typeField(definition.type().name()),
                    WebViewField.number("hearts", "Hearts", String.valueOf(definition.hearts()), "10", true, "1", "100", "any"),
                    AttachedScripts.editor(FIELD, definition.blocks(), AttachedScripts.Profile.MOB)),
                    List.of(), context.writable() ? List.of(save) : List.of(), 2, "fields", false, "")));
    }

    private WebViewButton createAction() {
        List<WebViewOption> packs = plugin.contentPacks().packs().stream().filter(pack -> pack.enabled() && pack.valid())
            .map(pack -> new WebViewOption(pack.id(), pack.id())).toList();
        var fields = List.of(WebViewField.text("name", "Name your mob", "For example: Flower Zombie", true, null),
            typeField("ZOMBIE"), new WebViewField("select", "pack", "Enabled pack",
                packs.isEmpty() ? "" : packs.getFirst().value(), "", true, null, packs));
        return WebViewButton.dialog("new-mob", "New mob", "primary", "create", Map.of(),
            new WebViewDialog("Create a custom mob", "Create mob", fields, 1, List.of()));
    }

    private static WebViewField typeField(String value) {
        return new WebViewField("select", "type", "Base Minecraft mob", value, "", true, null,
            java.util.Arrays.stream(EntityType.values()).filter(AttachedMobScripts::available)
                .map(type -> new WebViewOption(type.name(), typeLabel(type))).toList());
    }

    private static String typeLabel(EntityType type) {
        String label = type.name().toLowerCase(Locale.ROOT).replace('_', ' ');
        return Character.toUpperCase(label.charAt(0)) + label.substring(1);
    }

    @Override public @NotNull EditorWebResponse handle(@NotNull EditorWebContext context, @NotNull String path,
                                                       @NotNull WebServiceRequest request) {
        if (!context.writable()) return error(403, "This link is read-only.");
        if (!"POST".equalsIgnoreCase(request.method())) return error(405, "Method not allowed.");
        try {
            Map<?,?> body = JSON.fromJson(request.bodyAsString(), Map.class);
            if (body == null) return error(400, "Add the mob details first.");
            String pack = required(body.get("pack"), "Choose an enabled pack.", 64);
            if (plugin.contentPacks().packs().stream().noneMatch(p -> p.id().equals(pack) && p.enabled() && p.valid()))
                return error(400, "Choose an enabled pack from the list.");
            if ("/create".equals(path)) {
                String name = required(body.get("name"), "Give the mob a name.", 64);
                String id = EditorSlugs.packId(name);
                var definition = parse(pack, FILE, id, body);
                var doc = plugin.contentPacks().editorDocument(pack, FILE);
                if (doc == null) doc = plugin.contentPacks().createEditorDocument(pack, FILE, SECTION + ": {}\n");
                if (doc == null) return error(409, "The pack could not create its custom-mob file.");
                if (definitions.containsKey(definition.key())) return error(409, "A mob with that name already exists.");
                return save(definition, doc.revision(), "Created " + name + ".");
            }
            if ("/save".equals(path)) {
                String id = required(body.get("mob"), "Open a mob before saving.", 60);
                var definition = definitions.get(pack + "/" + id);
                if (definition == null) return error(404, "This mob is no longer available.");
                String revision = required(body.get("revision"), "Reload this mob before saving.", 160);
                if (!(body.get("fields") instanceof Map<?,?> fields)) return error(400, "Choose the mob details first.");
                Map<String,Object> values = new LinkedHashMap<>();
                values.put("name", fields.get("name"));
                values.put("type", fields.get("type"));
                values.put("hearts", fields.get("hearts"));
                Object blocks = fields.containsKey(FIELD) ? fields.get(FIELD) : definition.blocks();
                if (fields.containsKey(FIELD)) ScriptWorkspaceNotes.fromWorkspace(blocks);
                values.put("blocks", blocks);
                return save(parse(pack, definition.file(), id, values), revision, "Saved the mob.");
            }
            return error(404, "Not found.");
        } catch (IllegalArgumentException invalid) { return error(400, invalid.getMessage()); }
    }

    private EditorWebResponse save(Definition mob, String revision, String message) {
        Map<String,Object> value = new LinkedHashMap<>();
        value.put("name", mob.name());
        value.put("type", mob.type().name());
        value.put("hearts", mob.hearts());
        if (mob.blocks() != null) value.put("blocks", mob.blocks());
        var result = plugin.contentPacks().saveEditorValue(mob.pack(), mob.file(), SECTION + "." + mob.id(), value, revision);
        return result.success() ? new EditorWebResponse(200, "application/json; charset=utf-8",
            JSON.toJson(Map.of("message", message, "editorQuery", mob.route()))) : error(409, result.message());
    }

    private static String required(Object raw, String help, int max) {
        if (!(raw instanceof String value) || value.isBlank() || value.length() > max) throw new IllegalArgumentException(help);
        return value.strip();
    }

    private static EditorWebResponse error(int code, String message) {
        return new EditorWebResponse(code, "text/plain; charset=utf-8", message);
    }
}

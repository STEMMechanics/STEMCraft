package dev.stemcraft.service.world;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.editor.EditorWebContext;
import dev.stemcraft.api.service.editor.EditorWebModule;
import dev.stemcraft.api.service.editor.EditorWebResponse;
import dev.stemcraft.api.service.editor.WebView;
import dev.stemcraft.api.service.editor.WebViewBadge;
import dev.stemcraft.api.service.editor.WebViewButton;
import dev.stemcraft.api.service.editor.WebViewCards;
import dev.stemcraft.api.service.editor.WebViewComponent;
import dev.stemcraft.api.service.editor.WebViewDialog;
import dev.stemcraft.api.service.editor.WebViewEmpty;
import dev.stemcraft.api.service.editor.WebViewField;
import dev.stemcraft.api.service.editor.WebViewFields;
import dev.stemcraft.api.service.editor.WebViewForm;
import dev.stemcraft.api.service.editor.WebViewItem;
import dev.stemcraft.api.service.editor.WebViewOption;
import dev.stemcraft.api.service.editor.WebViewPanel;
import dev.stemcraft.api.service.editor.WebViewSubview;
import dev.stemcraft.api.service.editor.WebViewTabs;
import dev.stemcraft.api.service.web.WebServiceRequest;
import dev.stemcraft.api.service.world.WorldService;
import dev.stemcraft.api.util.WorldUtil;
import dev.stemcraft.service.ScopeScriptBlocks;
import dev.stemcraft.service.world.setting.WorldStateFlagSetting;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** World administration through the same management service and setting handlers as /world. */
public final class WorldsEditor implements EditorWebModule {
    private static final Gson JSON = new Gson();
    private static final String ID = "worlds";
    private static final String PERMISSION = "stemcraft.command.world";
    private static final List<String> SECTIONS = List.of("overview", "settings", "scripts");
    private static final List<String> OPTIONS = List.of("gamemode", "time", "weather", "tickspeed",
        "deny-spawn", "no-damage", "no-hunger", "force-spawn-on-death", "randomspawn", "nether", "end");
    private static final Set<String> BOOLEAN_OPTIONS = Set.of("no-damage", "no-hunger", "force-spawn-on-death", "randomspawn");
    private static final List<String> GAME_MODES = List.of("unset", "survival", "creative", "adventure", "spectator");
    private static final List<String> SPAWN_MODES = List.of("unset", "all natural", "mobs natural", "animals natural", "all", "mobs", "animals");
    private static final List<String> TIME_NAMES = List.of("sunrise", "noon", "sunset", "night", "midnight");
    private final STEMCraft plugin;
    private final STEMCraftAPI api;

    public WorldsEditor(STEMCraft plugin, STEMCraftAPI api) {
        this.plugin = plugin;
        this.api = api;
    }

    @Override public @NotNull String id() { return ID; }
    @Override public @NotNull String title() { return "Worlds"; }
    @Override public @NotNull String icon() { return "world"; }
    @Override public @NotNull String description() { return "Manage Minecraft worlds and their settings."; }
    @Override public @NotNull String readPermission() { return PERMISSION; }

    private WorldServiceImpl worlds() { return (WorldServiceImpl) api.worlds(); }

    @Override public @NotNull WebView view(@NotNull EditorWebContext context, @NotNull WebServiceRequest request) {
        String requested = request.queryParam("world");
        if (requested == null || requested.isBlank()) return list(context);
        String name = canonicalName(requested);
        if (name == null) return new WebView(ID, "World not found", "", false,
            List.of(back(), new WebViewEmpty("This world is no longer available.")));
        String selected = request.queryParam("section");
        String section = selected != null && SECTIONS.contains(selected) ? selected : "overview";
        World loaded = Bukkit.getWorld(name);
        var content = new ArrayList<WebViewComponent>();
        content.add(back());
        content.add(new WebViewTabs(SECTIONS.stream().map(tab -> new WebViewTabs.Tab(tab, label(tab),
            WebViewButton.navigate("world-" + tab, label(tab), route(name, tab)), tab.equals(section))).toList()));
        if ("scripts".equals(section)) {
            var scripts = ScopeScriptBlocks.worldView(plugin, context, request, loaded == null ? name : loaded.getKey().asString());
            content.addAll(scripts.components());
            return new WebView(ID, "Scripts".equals(scripts.title()) ? displayName(name) : scripts.title(),
                scripts.description(), scripts.writable(), content, scripts.state(), scripts.topbarActions(), scripts.sidebarItems());
        } else if ("settings".equals(section)) {
            content.addAll(settings(context, name, loaded));
        } else {
            content.add(overview(context, name, loaded));
        }
        return new WebView(ID, displayName(name), "", context.writable(), content);
    }

    private WebView list(EditorWebContext context) {
        List<WebViewItem> cards = worlds().listWorlds().stream().map(name -> {
            World world = Bukkit.getWorld(name);
            boolean loaded = world != null;
            String description = name + " · " + environment(name, world)
                + (loaded ? " · " + world.getPlayers().size() + " online" : "");
            return new WebViewItem(name, displayName(name), description,
                List.of(new WebViewBadge(loaded ? "Loaded" : "Not loaded", loaded ? "good" : "default")),
                WebViewButton.navigate("open-world", "Open world", route(name, "overview")));
        }).toList();
        var view = new WebView(ID, title(), description(), context.writable(),
            List.of(new WebViewPanel("Minecraft worlds", 1,
                List.of(new WebViewCards(cards, 3, "No worlds found.", "Search worlds")))));
        return context.writable() ? view.withTopbarActions(List.of(createAction())) : view;
    }

    private WebViewComponent overview(EditorWebContext context, String name, World loaded) {
        var config = worlds().getExistingConfigSection(name);
        var fields = new ArrayList<WebViewField>();
        fields.add(info("id", "World name", name));
        fields.add(info("status", "Status", loaded == null ? "Not loaded" : "Loaded"));
        fields.add(info("dimension", "Dimension", environment(name, loaded)));
        fields.add(info("startup", "Load on restart", config != null && config.contains("load")
            ? (config.getBoolean("load", false) ? "Yes" : "No") : "Server default"));
        fields.add(info("generator", "Generator", config == null ? "Default" : config.getString("generator.key", "Default")));
        if (loaded != null) {
            fields.add(info("players", "Players online", Integer.toString(loaded.getPlayers().size())));
            fields.add(info("seed", "Seed", Long.toString(loaded.getSeed())));
            fields.add(info("difficulty", "Difficulty", label(loaded.getDifficulty().name().toLowerCase(Locale.ROOT))));
            fields.add(info("world-key", "Minecraft ID", loaded.getKey().asString()));
            var spawn = loaded.getSpawnLocation();
            fields.add(info("spawn", "Spawn", spawn.getBlockX() + ", " + spawn.getBlockY() + ", " + spawn.getBlockZ()));
        }
        String reason = loaded == null ? null : disableBlock(name,
            Bukkit.getWorlds().stream().map(World::getName).findFirst().orElse(null),
            worlds().getDefaultWorld().getName(), loaded.getPlayers().size());
        List<WebViewButton> actions = new ArrayList<>();
        if (context.writable()) {
            if (loaded == null) actions.add(WebViewButton.request("enable-world", "Enable world", "primary", "enable", Map.of("world", name)));
            else if (reason == null) actions.add(WebViewButton.dialog("disable-world", "Disable world", "danger", "disable", Map.of("world", name),
                new WebViewDialog("Disable " + displayName(name), "Disable world",
                    List.of(WebViewField.text("confirmation", "Type the world name to confirm", name, true, null)
                        .withHelp("This saves and unloads " + name + " and stops it loading at restart. It does not delete anything.")), 1)));
        }
        String detail = reason == null ? (loaded == null ? "Enable this world to load it now and at future restarts." : "")
            : reason;
        return new WebViewPanel("World overview", detail, 1, List.of(new WebViewFields(fields, 2)), actions, "");
    }

    private List<WebViewComponent> settings(EditorWebContext context, String name, World loaded) {
        var panels = new ArrayList<WebViewComponent>();
        var config = worlds().getExistingConfigSection(name);
        String display = config == null ? "" : config.getString("display-name", "");
        String generator = config == null ? "normal" : config.getString("generator.key", "normal");
        String generatorOptions = config == null ? "" : config.getString("generator.options", "");
        var generation = new ArrayList<WebViewField>();
        generation.add(WebViewField.text("display-name", "Display name", WorldService.defaultDisplayName(name), false, null)
            .withValue(display));
        generatorFields(generator, generatorOptions).stream().map(field -> field.saveWith("generation")).forEach(generation::add);
        panels.add(settingsPanel(context, "Name and generation",
            "Generator changes affect only new chunks after the world is reloaded.", generation));
        if (loaded == null) {
            panels.add(new WebViewEmpty("Enable this world to edit its live settings."));
        } else {
            var gameplay = new ArrayList<WebViewField>();
            var flags = new ArrayList<WebViewField>();
            for (String key : optionKeys()) {
                if (!worlds().isSettingRegistered(key)) continue;
                String current = worlds().getSetting(loaded, key);
                var field = settingField(key, current == null ? "unset" : current);
                if (worlds().getSettingHandler(key) instanceof WorldStateFlagSetting) flags.add(field);
                else gameplay.add(field);
            }
            if (!gameplay.isEmpty()) panels.add(settingsPanel(context, "World options", "", gameplay));
            if (!flags.isEmpty()) panels.add(settingsPanel(context, "Environmental flags", "", flags));
        }
        var actions = context.writable() ? List.of(WebViewButton.request("save-world-settings",
            "Save changes", "primary", "save-settings", Map.of("world", name))) : List.<WebViewButton>of();
        return List.of(new WebViewForm("world-settings", List.of(), panels, actions,
            1, "fields", false, "", List.of(), List.of(), true));
    }

    private static WebViewPanel settingsPanel(EditorWebContext context, String title, String description,
                                              List<WebViewField> fields) {
        var visible = context.writable() ? fields : fields.stream().map(field -> info(field.name(), field.label(),
            field.options().stream().filter(option -> option.value().equals(field.value())).findFirst()
                .map(WebViewOption::label).orElse(field.value().isBlank() || "unset".equals(field.value()) ? "Default" : field.value())))
            .toList();
        return new WebViewPanel(title, description, 1, List.of(new WebViewFields(visible, 2)));
    }

    private List<String> optionKeys() {
        var keys = new LinkedHashSet<>(OPTIONS);
        worlds().getSettingHandlerKeys(WorldService.SettingCommandMode.FLAG).stream()
            .filter(key -> worlds().getSettingHandler(key) instanceof WorldStateFlagSetting).sorted().forEach(keys::add);
        return List.copyOf(keys);
    }

    private WebViewField settingField(String key, String current) {
        List<String> choices = choices(key);
        if (choices != null) {
            var all = new LinkedHashSet<>(choices);
            all.add(current);
            var field = WebViewField.select(key, settingLabel(key), all.stream().map(v -> new WebViewOption(v,
                optionLabel(v))).toList()).withValue(current);
            return "deny-spawn".equals(key) ? field.withHelp(
                "All, Mobs and Animals also remove existing matching creatures. The Natural options only affect natural spawns.") : field;
        }
        String help = switch (key) {
            case "time" -> "Use 0–23999, sunrise, noon, sunset, night, midnight, or unset. Add “always” to lock it.";
            case "tickspeed" -> "Use a whole number from 0 to 4096, or unset to use Minecraft’s default (3).";
            default -> "Enter a world name, or unset to use the default.";
        };
        return WebViewField.text(key, settingLabel(key), "", true, null).withValue(current).withHelp(help);
    }

    private List<String> choices(String key) {
        if (BOOLEAN_OPTIONS.contains(key)) return List.of("unset", "true", "false");
        return switch (key) {
            case "gamemode" -> GAME_MODES;
            case "deny-spawn" -> SPAWN_MODES;
            case "weather" -> List.of("unset", "clear", "rain", "thunder", "clear always", "rain always", "thunder always");
            default -> worlds().getSettingHandler(key) instanceof WorldStateFlagSetting ? List.of("unset", "allow", "deny") : null;
        };
    }

    private WebViewButton createAction() {
        var fields = new ArrayList<WebViewField>();
        fields.add(WebViewField.text("name", "World name", "For example, sky_lab", true, "[a-z0-9][a-z0-9_-]{0,47}")
            .withHelp("Use lowercase letters, numbers, underscores or hyphens."));
        fields.addAll(generatorFields("normal", ""));
        fields.add(WebViewField.text("seed", "Seed (optional)", "Leave blank for a random seed", false, "-?[0-9]+"));
        return WebViewButton.dialog("create-world", "Create world", "primary", "create", Map.of(),
            new WebViewDialog("Create a world", "Create world", fields, 1));
    }

    private List<WebViewField> generatorFields(String selected, String options) {
        var generators = new LinkedHashSet<String>();
        generators.add("normal");
        generators.addAll(worlds().generator().list());
        generators.add(selected);
        return List.of(WebViewField.select("generator", "Generator", generators.stream()
                .map(key -> new WebViewOption(key, label(key))).toList()).withValue(selected),
            WebViewField.text("generator-options", "Generator options (optional)", "", false, null).withValue(options)
                .withHelp("Leave blank unless this generator needs additional options."));
    }

    @Override public @NotNull EditorWebResponse handle(@NotNull EditorWebContext context, @NotNull String path,
                                                        @NotNull WebServiceRequest request) {
        if (!context.writable()) return error(403, "This editor link is read-only.");
        if (!"POST".equalsIgnoreCase(request.method())) return error(405, "Method not allowed.");
        if (path.startsWith("/scripts/")) return ScopeScriptBlocks.worldHandle(plugin, context, path, request);
        if (request.body().length > 8192) return error(413, "World settings request is too large.");
        try {
            Map<?, ?> fields = JSON.fromJson(request.bodyAsString(), Map.class);
            if (fields == null) return error(400, "Enter the world settings.");
            if ("/create".equals(path)) return create(fields);
            String name = canonicalName(read(fields, "world", 128));
            if (name == null) return error(404, "This world is no longer available.");
            World loaded = Bukkit.getWorld(name);
            return switch (path) {
                case "/enable" -> {
                    if (loaded == null && worlds().loadWorld(name) == null)
                        yield error(409, worlds().getLastWorldOperationErrorOrDefault(name));
                    yield success("Enabled " + name + ".", name, "overview");
                }
                case "/disable" -> {
                    if (!name.equals(read(fields, "confirmation", 128))) yield error(400, "Type the exact world name to confirm.");
                    if (loaded == null) yield error(409, "This world is already unloaded.");
                    String reason = disableBlock(name, Bukkit.getWorlds().stream().map(World::getName).findFirst().orElse(null),
                        worlds().getDefaultWorld().getName(), loaded.getPlayers().size());
                    if (reason != null) yield error(409, reason);
                    if (!worlds().unloadWorld(name, true)) yield error(409, "Minecraft could not unload this world.");
                    yield success("Saved and disabled " + name + ".", name, "overview");
                }
                case "/save-settings" -> saveSettings(name, loaded, fields.get("fields"));
                default -> error(404, "Not found.");
            };
        } catch (IllegalArgumentException | JsonParseException invalid) {
            return error(400, invalid.getMessage() == null ? "Check your world settings." : invalid.getMessage());
        }
    }

    private EditorWebResponse create(Map<?, ?> fields) {
        String name = read(fields, "name", 48);
        if (!validNewName(name)) return error(400, "Use a lowercase world name with letters, numbers, underscores or hyphens.");
        if (Bukkit.getWorld(name) != null || worlds().listWorlds().stream().anyMatch(name::equalsIgnoreCase))
            return error(409, "A world with that name already exists.");
        String generator = generator(fields, name);
        String rawSeed = read(fields, "seed", 20);
        Long seed = null;
        if (!rawSeed.isEmpty()) {
            try { seed = Long.valueOf(rawSeed); }
            catch (NumberFormatException invalid) { return error(400, "Enter a whole-number Minecraft seed."); }
        }
        World created = worlds().createWorld(name, generator, read(fields, "generator-options", 2048), seed);
        if (created == null) return error(409, worlds().getLastWorldOperationErrorOrDefault(name));
        return success("Created and enabled " + created.getName() + ".", created.getName(), "overview");
    }

    private String generator(Map<?, ?> fields, String name) {
        String generator = read(fields, "generator", 100);
        if (generator.isEmpty()) generator = "normal";
        if (!"normal".equals(generator) && !worlds().generator().isRegistered(generator)) {
            String options = read(fields, "generator-options", 2048);
            String key = options.isBlank() || generator.contains(":") ? generator : generator + ":" + options;
            if (!worlds().generator().isAvailable(key, name)) throw new IllegalArgumentException("Choose an available world generator.");
        }
        return generator;
    }

    private EditorWebResponse saveSettings(String name, World loaded, Object body) {
        if (!(body instanceof Map<?, ?> fields) || fields.isEmpty()) return error(400, "No changes to save.");
        String displayName = fields.containsKey("display-name") ? read(fields, "display-name", 96) : null;
        boolean generationChanged = fields.containsKey("generator") || fields.containsKey("generator-options");
        if (generationChanged && !(fields.containsKey("generator") && fields.containsKey("generator-options")))
            return error(400, "Send the generator and its options together.");
        String generator = generationChanged ? generator(fields, name) : null;
        String options = generationChanged ? read(fields, "generator-options", 2048) : null;

        // Validate the complete patch before changing configuration or live world state.
        var settings = new LinkedHashMap<String, String>();
        var allowed = optionKeys();
        for (Object field : fields.keySet()) {
            if (Set.of("display-name", "generator", "generator-options").contains(field)) continue;
            if (!(field instanceof String key) || !allowed.contains(key) || !worlds().isSettingRegistered(key))
                return error(400, "This world setting is not available.");
            if (loaded == null) return error(409, "Enable this world to save its live settings.");
            String value = read(fields, key, 128);
            if (!validSettingValue(key, value, choices(key)))
                return error(400, "Choose a valid value for " + settingLabel(key) + ".");
            if (Set.of("nether", "end").contains(key) && !"unset".equals(value)) {
                value = canonicalName(value);
                if (value == null) return error(400, "Enter the exact name of an existing world, or unset.");
                World.Environment expected = "nether".equals(key) ? World.Environment.NETHER : World.Environment.THE_END;
                if (WorldUtil.resolveEnvironment(value) != expected)
                    return error(400, "Choose an existing " + ("nether".equals(key) ? "Nether" : "End") + " world.");
            }
            settings.put(key, value);
        }

        // Resolving a generator can fail, so do it before applying other changes.
        if (generator != null) worlds().setStoredGenerator(name, generator, options);
        if (displayName != null) {
            var config = worlds().getConfigSection(name);
            config.set("display-name", displayName.isEmpty() ? null : displayName);
            config.save();
        }
        if (loaded != null) {
            // Deny Spawn can remove existing creatures. Apply it last, and only if its value changed.
            String spawn = settings.remove("deny-spawn");
            settings.forEach((key, value) -> {
                if (!value.equals(worlds().getSetting(loaded, key))) worlds().setSetting(loaded, key, value);
            });
            if (spawn != null && !spawn.equals(worlds().getSetting(loaded, "deny-spawn"))) {
                String storedMode = switch (spawn) {
                    case "all natural" -> "natural";
                    case "mobs natural" -> "natural-mobs";
                    case "animals natural" -> "natural-animals";
                    default -> spawn;
                };
                worlds().setSetting(loaded, "deny-spawn", storedMode);
            }
        }
        return success("Saved world settings.", name, "settings");
    }

    private static String optionLabel(String value) {
        return switch (value) {
            case "unset" -> "Default";
            case "true" -> "Yes";
            case "false" -> "No";
            case "all natural" -> "Natural spawns";
            case "mobs natural" -> "Naturally spawned monsters";
            case "animals natural" -> "Naturally spawned animals";
            default -> label(value);
        };
    }

    static boolean validNewName(String name) {
        return name.matches("[a-z0-9][a-z0-9_-]{0,47}") && !WorldServiceImpl.isTemporaryWorld(name);
    }

    static boolean validSettingValue(String key, String value, List<String> options) {
        if (options != null) return options.contains(value);
        if ("time".equals(key)) {
            if ("unset".equals(value)) return true;
            String time = value.endsWith(" always") ? value.substring(0, value.length() - 7) : value;
            return TIME_NAMES.contains(time) || integerInRange(time, 0, 23999);
        }
        if ("tickspeed".equals(key)) return "unset".equals(value) || integerInRange(value, 0, 4096);
        return !value.isBlank();
    }

    private static boolean integerInRange(String raw, int min, int max) {
        if (!raw.matches("[0-9]{1,6}")) return false;
        int value = Integer.parseInt(raw);
        return value >= min && value <= max;
    }

    static String disableBlock(String name, String primary, String defaultWorld, int players) {
        String base = WorldUtil.baseName(name);
        if (base.equals(WorldUtil.baseName(primary)) || base.equals(WorldUtil.baseName(defaultWorld)))
            return "The main world and its dimensions stay enabled.";
        return players > 0 ? "Move all players out of this world before disabling it." : null;
    }

    private String canonicalName(String requested) {
        if (requested.isBlank() || requested.length() > 128) return null;
        if (worlds().worldExists(requested)) return requested;
        return Bukkit.getWorlds().stream().filter(world -> !WorldServiceImpl.isTemporaryWorld(world.getName()))
            .filter(world -> world.getKey().asString().equals(requested)).map(World::getName).findFirst().orElse(null);
    }

    private String displayName(String name) {
        var config = worlds().getExistingConfigSection(name);
        String display = config == null ? "" : config.getString("display-name", "").trim();
        return display.isEmpty() ? WorldService.defaultDisplayName(name) : display;
    }

    private static String environment(String name, World world) {
        return label((world == null ? WorldUtil.resolveEnvironment(name) : world.getEnvironment()).name().toLowerCase(Locale.ROOT));
    }

    private static String read(Map<?, ?> fields, String key, int max) {
        if (fields.get(key) == null) return "";
        if (!(fields.get(key) instanceof String value) || value.length() > max || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0)
            throw new IllegalArgumentException("Enter a valid " + key.replace('-', ' ') + ".");
        return value.trim();
    }

    private static WebViewField info(String id, String title, String value) { return WebViewField.readOnlyText(id, title, value); }
    private static WebViewSubview back() { return new WebViewSubview("", WebViewButton.navigate("back-worlds", "All worlds", Map.of())); }
    private static Map<String, String> route(String name, String section) { return Map.of("world", name, "section", section); }

    private static String label(String key) {
        String value = key.replace('-', ' ').replace('_', ' ');
        return value.isEmpty() ? value : Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }

    private static String settingLabel(String key) {
        return switch (key) {
            case "gamemode" -> "Game mode";
            case "tickspeed" -> "Random tick speed";
            case "nether" -> "Linked Nether";
            case "end" -> "Linked End";
            case "randomspawn" -> "Random first spawn";
            default -> label(key);
        };
    }

    private static EditorWebResponse success(String message, String name, String section) {
        return new EditorWebResponse(200, "application/json; charset=utf-8",
            JSON.toJson(Map.of("message", message, "editorQuery", route(name, section))));
    }

    private static EditorWebResponse error(int status, String message) {
        return new EditorWebResponse(status, "text/plain; charset=utf-8", message);
    }
}

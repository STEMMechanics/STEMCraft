package dev.stemcraft.service;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.service.editor.*;
import dev.stemcraft.api.service.web.WebServiceRequest;
import dev.stemcraft.minigame.MinigameEditorDefinition.Setting;
import org.jetbrains.annotations.NotNull;

import java.util.*;

import static dev.stemcraft.service.MinigameSettingsEditor.json;
import static dev.stemcraft.service.MinigameSettingsEditor.text;

/** Typed, allowlisted settings plus a path-only index of the remaining configuration. */
final class ServerSettingsEditor implements EditorWebModule {
    static final String ID = "settings";
    private static final Gson JSON = new Gson();
    private final STEMCraftAPI api;
    private record Page(String id, String title, String description, List<Setting> fields, List<LineList> lists) {
        Page(String id, String title, String description, List<Setting> fields) {
            this(id,title,description,fields,List.of());
        }
    }
    private record LineList(String key, String label, String hint, boolean worldNames) { }
    private record MessageText(String key, String label, String hint) { }
    private static final int MAX_MESSAGE_LENGTH = 2048;
    private static final List<MessageText> SERVER_LIST_MESSAGES = List.of(
        new MessageText("motd.title","Server list title","The first line players see in Minecraft’s server list."),
        new MessageText("motd.text","Server list subtitle","Leave blank to hide the subtitle."));
    private record Category(String title, List<String> pages) { }
    private static final String INDEX = "config-index";
    private static final List<Category> CATEGORIES = List.of(
        new Category("Players", List.of("welcome","afk","coordinates","join-messages","notices")),
        new Category("World and survival", List.of("sleep","difficulty","survival-tools","travel","mobs","rotten-flesh")),
        new Category("Building and displays", List.of("previews","signs","visuals")),
        new Category("Server tools", List.of("server-list","mail","performance",INDEX)));
    private static final Set<String> LIVE = Set.of("afk","difficulty","previews","coordinates","sleep","welcome");
    private static final String LIVE_NOTE = "Changes apply live while the feature is active.";
    private static final String RESTART_NOTE = "Restart the server to make sure these changes take effect.";

    private static final List<Page> PAGES = List.of(
        new Page("afk", "Away from keyboard", "Set when idle players are marked away and when they are disconnected.", List.of(
            Setting.toggle("afk.enabled", "Track idle players", "Idle players", true),
            Setting.integer("afk.idle-minutes", "Minutes before marking a player away", "Idle players", 1, 1440, 5),
            Setting.integer("afk.kick-after-afk-minutes", "Minutes away before disconnecting", "Idle players", 0, 1440, 30)
                .help("Use 0 to never disconnect idle players."))),
        new Page("difficulty", "Distance difficulty", "Set the default. New mobs use these values. Existing mobs and worlds with custom profiles keep their settings.", List.of(
            Setting.integer("distance_difficulty.range", "Blocks per difficulty step", "Default difficulty", 1, 100000, 1000),
            Setting.decimal("distance_difficulty.multiplier", "Difficulty increase per step", "Default difficulty", 0, 10, 0.25))),
        new Page("previews", "Selection previews", "Control the outlines players see while selecting areas.", List.of(
            Setting.toggle("selection_preview.enabled", "Show selection previews by default", "Previews", true),
            Setting.decimal("selection_preview.particle-viewdistance", "Visible distance (blocks)", "Previews", 8, 256, 48),
            Setting.toggle("selection_preview.advanced-grid.enabled", "Show the grid by default", "Previews", false),
            Setting.decimal("selection_preview.advanced-grid.spacing", "Grid spacing (blocks)", "Previews", 1, 64, 5),
            Setting.decimal("selection_preview.particles-per-block", "Particles per block", "Advanced", 0.25, 5, 0.5),
            Setting.integer("selection_preview.particle-send-interval", "Preview update interval (ticks)", "Advanced", 1, 200, 10),
            Setting.integer("selection_preview.max-particles-per-update", "Maximum particles per update", "Advanced", 16, 10000, 1000),
            Setting.integer("selection_preview.advanced-grid.max-points", "Maximum grid points", "Advanced", 128, 10000, 1000),
            Setting.decimal("selection_preview.advanced-grid.max-side-length", "Maximum grid side length (blocks)", "Advanced", 1, 512, 64),
            Setting.integer("selection_preview.major-marker-interval", "Blocks between major markers", "Advanced", 2, 256, 10),
            Setting.integer("selection_preview.max-selection-size-to-display", "Maximum selection volume (blocks)", "Advanced", 1, 50000000, 10000000))),
        new Page("coordinates", "Coordinates", "Set defaults for players who haven’t chosen their own display preferences.", List.of(
            Setting.toggle("coordinates.defaults.boss-bar", "Show coordinates in the boss bar by default", "Coordinate display", false),
            Setting.toggle("coordinates.defaults.action-bar", "Show coordinates in the action bar by default", "Coordinate display", false))),
        new Page("sleep", "Sleep and night skip", "Set how many players must sleep to skip the night.", List.of(
            Setting.decimal("skip_night.required", "Share of players who need to sleep", "Night skip", 0, 1, 0.25)
                .help("0.25 means 25% of players. Use 1 for everyone."),
            Setting.integer("skip_night.random_tick_speed", "Random tick speed during the skip", "Advanced", 0, 300, 300)),
            List.of(worlds("skip_night.worlds","Worlds that can skip the night"))),
        new Page("welcome", "Welcome messages", "Control the activity summary shown to returning players.", List.of(
            Setting.toggle("player-welcome.away-summary.enabled", "Show the away summary", "Returning players", true),
            Setting.integer("player-welcome.away-summary.limit", "Maximum entries in the summary", "Returning players", 1, 20, 3),
            Setting.text("player-welcome.away-summary.heading", "Summary heading", "Returning players", 160),
            Setting.text("player-welcome.away-summary.line", "Summary line format", "Returning players", 240)
                .help("Use {player} for the name and {ago} for how long ago they were seen.")),
            List.of(lines("player-welcome.first-time","Welcome for new players","One line per chat line."),
                lines("player-welcome.returning","Welcome for returning players","One line per chat line."))),
        new Page("join-messages","Join, leave and death messages","Decide which events are announced to the server.",List.of(
            existingToggle("player_game_messages.join.enabled","Announce joins","Messages"),
            existingToggle("player_game_messages.quit.enabled","Announce departures","Messages"),
            existingToggle("player_game_messages.death.enabled","Announce deaths","Messages")),
            List.of(lines("player_game_messages.join.list","Join messages","One possible message on each line."),
                lines("player_game_messages.quit.list","Leave messages","One possible message on each line."),
                lines("player_game_messages.death.list","Death messages","One possible message on each line."))),
        new Page("notices","Announcements and notice boards","Choose whether announcements appear and how long notices stay up.",List.of(
            existingToggle("announcements.scheduled-enabled","Show scheduled announcements","Announcements"),
            existingToggle("announcements.announce-on-startup","Announce when the server starts","Announcements"),
            existingToggle("announcements.join-enabled","Show a welcome announcement on join","Announcements"),
            Setting.text("announcements.prefix","Announcement prefix","Announcements",160),
            Setting.integer("notice-boards.retention-days","Days to keep notices","Notice boards",1,3650),
            Setting.text("notice-boards.title","Notice board title","Notice boards",160),
            Setting.text("notice-boards.server-author","Name on server notices","Notice boards",80))),
        new Page("survival-tools","Mining and farming helpers","Choose which shortcuts players can use in Survival.",List.of(
            existingToggle("survival-qol.hoe-harvest.enabled","Harvest crops using a hoe","Farming"),
            existingToggle("survival-qol.disable-crop-trampling.enabled","Protect crops from trampling","Farming"),
            existingToggle("survival-qol.stronger-leads.enabled","Use stronger leads","Farming"),
            existingToggle("survival-qol.auto-refill.enabled","Refill held items automatically","Tools"),
            existingToggle("survival-qol.auto-refill-tools.enabled","Replace a broken tool from inventory","Tools"),
            existingToggle("survival-qol.auto-select-tool.enabled","Choose the right tool automatically","Tools"),
            existingToggle("survival-qol.tree-felling.enabled","Fell whole trees","Trees and ore"),
            existingToggle("survival-qol.tree-felling.require-sneaking","Only fell trees while sneaking","Trees and ore"),
            Setting.integer("survival-qol.tree-felling.max-blocks","Maximum blocks per tree","Advanced",1,256),
            existingToggle("survival-qol.vein-mining.enabled","Mine a whole ore vein","Trees and ore"),
            existingToggle("survival-qol.vein-mining.require-sneaking","Only vein-mine while sneaking","Trees and ore"),
            Setting.integer("survival-qol.vein-mining.max-blocks","Maximum blocks per vein","Advanced",1,256),
            existingToggle("survival-qol.durability-warning.enabled","Warn when tools are nearly broken","Tools"),
            Setting.integer("survival-qol.durability-warning.warning-percent","First tool warning (%)","Advanced",1,100),
            Setting.integer("survival-qol.durability-warning.critical-percent","Urgent tool warning (%)","Advanced",1,100))),
        new Page("travel","Spawning and travel","Set where the hub is and how travel helpers work.",List.of(
            Setting.text("hub.world","Hub world name","The hub",80),
            existingToggle("random-first-spawn.enabled","Find a random spot on first join","First spawn"),
            Setting.integer("random-first-spawn.delay-ticks","Wait before finding a spawn (ticks)","Advanced",1,1200),
            existingToggle("survival-qol.powered-minecarts.enabled","Speed up powered minecarts","Minecarts"),
            existingDecimal("survival-qol.powered-minecarts.multiplier","Speed multiplier","Minecarts",1,4),
            existingDecimal("survival-qol.powered-minecarts.max-speed","Maximum speed (blocks per tick)","Advanced",0.1,2))),
        new Page("mobs","Mobs and the End","Tune golems, phantoms and the Ender Dragon.",List.of(
            existingToggle("phantom-spawning.enabled","Enable STEMCraft phantom spawn rules","Phantoms"),
            existingToggle("rebalance_iron_golem.enabled","Change how much iron golems drop","Iron golems"),
            Setting.integer("rebalance_iron_golem.min_drops","Fewest iron nuggets","Iron golems",0,64),
            Setting.integer("rebalance_iron_golem.max_drops","Most iron nuggets","Iron golems",0,64),
            existingToggle("iron-golem-poppy.enabled","Attract golems with poppies","Iron golems"),
            existingDecimal("iron-golem-poppy.range","Golem attraction distance (blocks)","Iron golems",1,64),
            existingToggle("dragon-respawn.enabled","Respawn the Ender Dragon","Ender Dragon"),
            Setting.integer("dragon-respawn.days","Days until the dragon returns","Ender Dragon",1,365)),
            List.of(worlds("dragon-respawn.worlds","End worlds"))),
        new Page("rotten-flesh","Rotten flesh uses","Change how rotten flesh works as compost, a dog treat and zombie bait.",List.of(
            existingToggle("rotten-flesh-uses.composting.enabled","Compost rotten flesh","Compost"),
            existingDecimal("rotten-flesh-uses.dog-treat.heal","Dog treat healing (health points)","Dog treats",0,40),
            Setting.integer("rotten-flesh-uses.dog-treat.love-mode-ticks","Dog breeding duration (ticks)","Advanced",1,12000),
            existingDecimal("rotten-flesh-uses.zombie-bait.carried-range-multiplier","Attraction multiplier in inventory","Zombie bait",1,10),
            existingDecimal("rotten-flesh-uses.zombie-bait.held-range-multiplier","Attraction multiplier while held","Zombie bait",1,10),
            existingDecimal("rotten-flesh-uses.zombie-bait.dropped-range","Attraction range after dropping (blocks)","Zombie bait",1,64),
            existingDecimal("rotten-flesh-uses.zombie-bait.consume-distance","How close zombies get before eating (blocks)","Advanced",0.5,8),
            Setting.integer("rotten-flesh-uses.stew.night-vision-ticks","Night vision duration (ticks)","Stew",1,12000),
            Setting.integer("rotten-flesh-uses.stew.hunger-ticks","Hunger effect duration (ticks)","Stew",1,12000))),
        new Page("signs","Signs and building tools","Turn on tools for making and decorating builds.",List.of(
            existingToggle("formatted-signs.enabled","Allow formatted signs","Signs"),
            existingToggle("chisel.enabled","Enable the chisel tool","Building tools"),
            existingToggle("held-light.enabled","Show light from held items","Building tools"),
            existingToggle("image-maps.enabled","Enable pictures on maps","Building tools"))),
        new Page("visuals","Holograms and grave maps","Adjust what players can see nearby.",List.of(
            existingToggle("holograms.visibility.enabled","Limit holograms to nearby players","Holograms"),
            Setting.integer("holograms.visibility.max_distance","Hologram range (blocks)","Holograms",1,256),
            existingToggle("holograms.visibility.require_line_of_sight","Hide holograms behind walls","Holograms"),
            existingToggle("graves.map.enabled","Show a grave marker on the map","Graves"),
            Setting.integer("graves.map.update-seconds","Grave marker update rate (seconds)","Graves",1,120))),
        new Page("server-list","Server list appearance","Set what players see before they join.",List.of(
            existingToggle("motd.center-title","Centre the title","Server list"),
            existingToggle("motd.center-text","Centre the subtitle","Server list"))),
        new Page("mail","Mailboxes","Adjust how players send and receive in-game mail.",List.of(
            Setting.integer("mailboxes.delivery.base-delay","Delivery delay (ticks)","Delivery",0,1728000),
            Setting.integer("mailboxes.delivery.process-mail-queue","Check for new mail every (ticks)","Advanced",1,1200),
            Setting.integer("mailboxes.delivery.mailbox-full-cooldown","Wait before retrying a full mailbox (ticks)","Advanced",1,1728000),
            Setting.text("mailboxes.dialog.title","Mail form title","Mail form",160),
            Setting.text("mailboxes.dialog.recipient-label","Recipient label","Mail form",80),
            Setting.text("mailboxes.dialog.message-label","Message label","Mail form",80),
            Setting.text("mailboxes.dialog.send-label","Send button label","Mail form",80))),
        new Page("performance","Performance display and logs","Control the server speed display and extra request logging.",List.of(
            existingToggle("tps-bar.enabled","Enable the server speed bar","Server speed bar"),
            existingToggle("tps-bar.default-enabled","Show the speed bar by default","Server speed bar"),
            Setting.text("tps-bar.title","Speed bar title","Server speed bar",160),
            Setting.integer("tps-bar.tick-interval","Speed bar update interval (ticks)","Advanced",1,1200),
            existingToggle("web-server.log-requests","Log each web request","Advanced")
                .help("Leave off unless you are troubleshooting. Requests can fill the console quickly.")))
    );
    private static Setting existingToggle(String path,String label,String group) {
        return new Setting(path,label,group,dev.stemcraft.minigame.MinigameEditorDefinition.Kind.TOGGLE,0,0,null,"",List.of());
    }
    private static Setting existingDecimal(String path,String label,String group,double min,double max) {
        return new Setting(path,label,group,dev.stemcraft.minigame.MinigameEditorDefinition.Kind.DECIMAL,min,max,null,"",List.of());
    }
    private static LineList lines(String path,String label,String hint) {
        return new LineList(path,label,hint,false);
    }
    private static LineList worlds(String path,String label) {
        return new LineList(path,label,"Use one exact world name per line, such as survival.",true);
    }

    ServerSettingsEditor(STEMCraftAPI api) { this.api = api; }

    @Override public @NotNull String id() { return ID; }
    @Override public @NotNull String title() { return "Settings"; }
    @Override public @NotNull String icon() { return "settings"; }
    @Override public @NotNull String description() { return "Change how STEMCraft works, from welcomes to worlds."; }
    @Override public @NotNull String readPermission() { return MinigameSettingsEditor.PERMISSION; }
    @Override public @NotNull String writePermission() { return MinigameSettingsEditor.PERMISSION; }

    @Override public @NotNull WebView view(@NotNull EditorWebContext context, @NotNull WebServiceRequest request) {
        String selected = request.queryParam("section");
        Page page = page(selected);
        var file = api.config().load("config.yml", false);
        var sidebar = CATEGORIES.stream().flatMap(category -> category.pages().stream().map(id -> {
            String label = INDEX.equals(id) ? "Config index" : page(id).title();
            return new WebViewSidebarItem(id,label,"circle",open(id,label),id.equals(selected),category.title());
        })).toList();
        if (file == null) {
            return new WebView(ID,title(),"",false,List.of(new WebViewNotice("The server configuration could not be loaded.")))
                .withSidebarItems(sidebar);
        }
        if (INDEX.equals(selected)) return index(request,file).withSidebarItems(sidebar);
        if (page == null) {
            List<WebViewComponent> panels = new ArrayList<>();
            for (Category category : CATEGORIES) {
                List<WebViewItem> entries = category.pages().stream().map(id -> {
                    Page entry = page(id);
                    String label = entry == null ? "Config index" : entry.title();
                    String description = entry == null ? "Find options that still need a dedicated editor." : entry.description();
                    return new WebViewItem(id,label,description,List.of(),open(id,"Open"));
                }).toList();
                panels.add(new WebViewPanel(category.title(),1,List.of(new WebViewCards(entries,3))));
            }
            return new WebView(ID,title(),"Choose an area to make a change.",context.writable(),panels).withSidebarItems(sidebar);
        }
        WebViewButton save = new WebViewButton("request", "save-settings", "Save settings", "primary", "save", "POST",
            Map.of("section", page.id(), "revision", file.revision()), Map.of(), null, Map.of());
        List<WebViewComponent> fields = new ArrayList<>(SettingsFields.panels(file, "", fieldsFor(page, file)));
        List<WebViewField> messages = textsFor(page,file).stream().map(field -> new WebViewField("textarea",field.key(),
            field.label(),file.getString(field.key(),""),"",false,null,List.of(),
            Map.of("maxlength",Integer.toString(MAX_MESSAGE_LENGTH),"rows","3"),true).withHelp(field.hint())).toList();
        if (!messages.isEmpty()) fields.addFirst(new WebViewPanel("Messages",1,List.of(new WebViewFields(messages,1))));
        List<WebViewField> lists = listsFor(page,file).stream().map(list -> new WebViewField("lines",list.key(),list.label(),
            String.join("\n",file.getStringList(list.key())),"",false,null,List.of(),Map.of("rows","4"),true).withHelp(list.hint())).toList();
        if (!lists.isEmpty()) fields.add(new WebViewPanel(page.lists().stream().allMatch(LineList::worldNames) ? "Worlds" : "Message lines",
            1,List.of(new WebViewFields(lists,1))));
        List<WebViewComponent> panels = new ArrayList<>();
        if (fields.isEmpty()) panels.add(new WebViewNotice("These options are not set up in this server's config yet."));
        else panels.add(new WebViewForm("server-settings", List.of(), fields, context.writable() ? List.of(save) : List.of(),
            2, "fields", false, "",List.of(),List.of(),true));
        return new WebView(ID,page.title(),page.description() + " " + timing(page),context.writable(),panels).withSidebarItems(sidebar);
    }

    private static WebViewButton open(String section, String label) {
        return WebViewButton.navigate("section-" + section,label,Map.of("section",section));
    }

    private static String timing(Page page) { return LIVE.contains(page.id()) ? LIVE_NOTE : RESTART_NOTE; }

    @Override public @NotNull EditorWebResponse handle(@NotNull EditorWebContext context, @NotNull String path,
                                                        @NotNull WebServiceRequest request) {
        if (!context.writable()) return text(403, "This editor is read-only.");
        if (!"/save".equals(path) || !"POST".equalsIgnoreCase(request.method())) return text(405, "Action not available.");
        if (request.body().length > 65536) return text(413, "The settings request is too large.");
        try {
            Map<?, ?> body = JSON.fromJson(request.bodyAsString(), Map.class);
            if (body == null || !(body.get("fields") instanceof Map<?, ?> fields) || fields.isEmpty()
                || !(body.get("revision") instanceof String revision) || revision.isBlank())
                return text(400, "Reload these settings before saving.");
            Page page = page(Objects.toString(body.get("section"), ""));
            var file = api.config().load("config.yml", false);
            if (page == null || file == null) return text(404, "That settings page is not available.");
            var allowed = SettingsFields.available(file,"",fieldsFor(page,file));
            var allowedLists = listsFor(page,file);
            var allowedTexts = textsFor(page,file);
            var scalar = new LinkedHashMap<Object,Object>();
            var listPatch = new LinkedHashMap<String,Object>();
            fields.forEach((key,value) -> {
                var list = allowedLists.stream().filter(option -> option.key().equals(key)).findFirst();
                if (list.isPresent()) listPatch.put(list.get().key(),parseLines(list.get(),value));
                else {
                    var message = allowedTexts.stream().filter(option -> option.key().equals(key)).findFirst();
                    if (message.isPresent()) listPatch.put(message.get().key(),parseText(message.get(),value));
                    else scalar.put(key,value);
                }
            });
            var values = SettingsFields.values(allowed, scalar);
            validatePairs(file,allowed,values);
            var patch = SettingsFields.patch(file,"",allowed,values);
            patch.putAll(listPatch);
            var result = file.saveValuesStrict(patch, revision);
            if (!result.success()) return text(result.hasConflicts() ? 409 : 400, result.message());
            return json(result.changed() ? "Settings saved. " + timing(page) : "No changes to save.");
        } catch (JsonParseException | IllegalArgumentException exception) {
            return text(400, exception instanceof JsonParseException ? "The settings could not be read." : exception.getMessage());
        }
    }

    private static String parseText(MessageText field,Object value) {
        if (!(value instanceof String message) || message.length() > MAX_MESSAGE_LENGTH
            || message.chars().anyMatch(character -> character != '\n' && character != '\r' && Character.isISOControl(character)))
            throw new IllegalArgumentException(field.label() + ": use up to " + MAX_MESSAGE_LENGTH + " characters.");
        return message;
    }

    private static List<String> parseLines(LineList field,Object raw) {
        if (!(raw instanceof List<?> items) || items.size() > 80)
            throw new IllegalArgumentException(field.label() + ": use at most 80 lines.");
        List<String> parsed = new ArrayList<>();
        for (Object item : items) {
            if (!(item instanceof String line) || line.isBlank() || line.length() > 320
                || line.chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException(field.label() + ": each line may have up to 320 characters.");
            if (field.worldNames() && !line.matches("[a-zA-Z0-9_.-]{1,80}"))
                throw new IllegalArgumentException(field.label() + ": enter exact world names, such as survival.");
            parsed.add(line.strip());
        }
        return List.copyOf(parsed);
    }

    private static void validatePairs(ConfigFile file,List<Setting> allowed,Map<String,Object> values) {
        for (Setting low : allowed) {
            String key = low.key();
            if (key.endsWith(".min_drops")) {
                SettingsFields.orderedPair(file,"",allowed,values,key,key.replace(".min_drops",".max_drops"),
                    "The fewest iron nuggets must not be more than the most iron nuggets.");
            } else if (key.endsWith(".critical-percent")) {
                SettingsFields.orderedPair(file,"",allowed,values,key,key.replace(".critical-percent",".warning-percent"),
                    "The urgent tool warning must be lower than the first warning.");
            } else if (key.endsWith(".carried-range-multiplier")) {
                SettingsFields.orderedPair(file,"",allowed,values,key,key.replace(".carried-range-multiplier",".held-range-multiplier"),
                    "The held-item attraction must be at least as strong as the inventory attraction.");
            }
        }
    }

    /** Keep the same aliases and priority as the owning feature or service. */
    private static String resolve(String key, Page page, ConfigFile file) {
        String canonical = key.split("\\.",2)[0];
        String kebab = canonical.replace('_','-'), snake = canonical.replace('-','_');
        List<String> aliases = page.id().equals("previews")
            ? List.of("features.selection_preview", "features.selection-preview", "selection_preview", "selection-preview")
            : List.of(kebab,snake,"features." + kebab,"features." + snake);
        return aliases.stream().filter(file::isSection).findFirst().orElse(canonical) + key.substring(canonical.length());
    }

    private static List<Setting> fieldsFor(Page page, ConfigFile file) {
        return page.fields().stream().map(setting -> new Setting(resolve(setting.key(),page,file),
            setting.label(), setting.group(), setting.kind(), setting.min(), setting.max(), setting.fallback(),
            setting.hint(), setting.choices())).toList();
    }

    private static List<MessageText> textsFor(Page page, ConfigFile file) {
        if (!"server-list".equals(page.id())) return List.of();
        return SERVER_LIST_MESSAGES.stream()
            .map(field -> new MessageText(resolve(field.key(),page,file),field.label(),field.hint())).toList();
    }

    private static List<LineList> listsFor(Page page,ConfigFile file) {
        return page.lists().stream().map(list -> new LineList(resolve(list.key(),page,file),list.label(),list.hint(),list.worldNames()))
            .filter(list -> file.contains(list.key()) ? file.get(list.key()) instanceof List<?>
                : file.isSection(list.key().substring(0,list.key().lastIndexOf('.')))).toList();
    }

    private static WebView index(WebServiceRequest request, ConfigFile file) {
        String group = Objects.toString(request.queryParam("config-group"),"");
        var configured = file.getKeys(false).stream().filter(ServerSettingsEditor::safeIndexPath).sorted().toList();
        var editable = new LinkedHashMap<String,Page>();
        for (Page page : PAGES) {
            SettingsFields.available(file,"",fieldsFor(page,file)).forEach(s -> editable.put(s.key(),page));
            // Only key names enter the index, not their saved contents.
            page.lists().forEach(list -> editable.put(resolve(list.key(),page,file),page));
            textsFor(page,file).forEach(field -> editable.put(field.key(),page));
        }
        if (!configured.contains(group)) group = "";
        String selected = group;
        var entries = selected.isBlank()
            ? configured.stream().map(key -> new WebViewItem(key,key,indexHint(key),List.of(),indexLink(key,"Open"))).toList()
            : (file.isSection(selected) ? file.getSectionKeys(selected,true).stream().map(key -> selected + "." + key)
                : java.util.stream.Stream.of(selected)).filter(ServerSettingsEditor::safeIndexPath).sorted()
                .map(key -> {
                    Page owner = editable.get(key);
                    return new WebViewItem(key,key,owner == null ? indexHint(key) : "Editable in " + owner.title() + ".",
                        List.of(),owner == null ? null : open(owner.id(),"Edit"));
                }).toList();
        List<WebViewComponent> content = new ArrayList<>();
        if (!selected.isBlank()) content.add(new WebViewSubview(selected,indexLink("","All config sections")));
        content.add(new WebViewList("",entries,true,"Find an option…","No matching options."));
        return new WebView(ID,"Config index",
            "Find a setting in config.yml. This index shows names only. Sensitive options are hidden. Paths without an Edit button are managed elsewhere or in config.yml.",
            false,content);
    }

    private static String indexHint(String key) {
        if (key.equals("minigames") || key.startsWith("minigames.")) return "See the Minigames page for game and arena settings.";
        if (key.equals("quest") || key.startsWith("quest.")) return "See the Quests page for quest content.";
        return "In config.yml";
    }

    private static WebViewButton indexLink(String group,String label) {
        return WebViewButton.navigate("index-" + group,label,Map.of("section",INDEX,"config-group",group));
    }

    static boolean safeIndexPath(String path) {
        // No values in this index. Avoid displaying secret-looking key names or free-form keys.
        if (!path.matches("[a-zA-Z0-9_.*-]{1,220}")) return false;
        for (String part : path.toLowerCase(Locale.ROOT).split("\\.")) {
            if (part.matches(".*(?:auth|token|secret|password|credential|private|api[_-]?key|webhook|session|connection|jdbc).*")
                || Set.of("database","code","key","keys","permission","permissions","binding","bindings").contains(part))
                return false;
        }
        return true;
    }

    private static Page page(String id) { return PAGES.stream().filter(p -> p.id().equals(id)).findFirst().orElse(null); }
}

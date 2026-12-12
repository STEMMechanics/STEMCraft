package dev.stemcraft.service;

import com.google.gson.Gson;
import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.service.config.ConfigSubscription;
import dev.stemcraft.api.service.editor.*;
import dev.stemcraft.api.service.rules.ScriptContext;
import dev.stemcraft.api.service.rules.ScriptEvent;
import dev.stemcraft.api.service.rules.ScriptWorkspaceNotes;
import dev.stemcraft.api.service.web.WebServiceRequest;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** One server-local workspace per player UUID, stored separately from content packs. */
final class PlayerScriptEditor implements EditorWebModule {
    static final String ID = "players";
    static final String PERMISSION = "stemcraft.playerscripts.manage";
    private static final String ROOT = "players";
    private static final String FIELD = "blocks";
    private static final String FILE = "player-scripts.yml";
    private static final int MAX_REQUEST_BYTES = 128_000;
    private static final Set<String> EVENT_VALUES = Set.of("player","location");
    private static final Gson JSON = new Gson();

    private final STEMCraft plugin;
    private final STEMCraftAPI api;
    private final ConfigFile file;
    private final ConfigSubscription changes;
    private final Map<UUID,Program> programs = new LinkedHashMap<>();
    private final Set<UUID> invalid = new HashSet<>();
    private final Set<String> loggedRuntimeErrors = new HashSet<>();
    private boolean readable;

    private record Program(List<?> blocks,Map<String,List<List<?>>> events) {}

    PlayerScriptEditor(STEMCraft plugin,STEMCraftAPI api) {
        this.plugin = plugin;
        this.api = api;
        file = api.config().load(FILE);
        changes = file == null ? ConfigSubscription.noop() : file.onChange(ROOT, ignored -> reload());
        reload();
        if (file != null) api.config().watch(file);
    }

    void close() { changes.close(); }

    /** A validated workshop session needs no player identity; linked sessions do. */
    static boolean allows(boolean workshopSession,UUID sessionOwner,Player actor) {
        return workshopSession || (sessionOwner != null && actor != null && sessionOwner.equals(actor.getUniqueId()) &&
            actor.isOnline() && !actor.hasMetadata("NPC") && actor.hasPermission(PERMISSION));
    }

    private void reload() {
        if (file == null) return;
        programs.clear();
        invalid.clear();
        loggedRuntimeErrors.clear();
        final Map<String,Object> entries;
        try {
            if (file.contains(ROOT) && !file.isSection(ROOT))
                throw new IllegalArgumentException("Expected a players configuration section.");
            entries = ContentPackServiceImpl.configurationMap(file,ROOT);
            readable = true;
        } catch (IllegalArgumentException failure) {
            readable = false;
            plugin.getLogger().warning("[player scripts] " + failure.getMessage());
            return;
        }
        for (var entry : entries.entrySet()) {
            UUID id = uuid(entry.getKey());
            if (id == null || !id.toString().equals(entry.getKey())) continue;
            try {
                if (!(entry.getValue() instanceof Map<?,?> info))
                    throw new IllegalArgumentException("Expected a player script definition.");
                if (info.containsKey(FIELD)) programs.put(id,compile(id,info.get(FIELD)));
            } catch (IllegalArgumentException failure) {
                invalid.add(id);
                plugin.getLogger().warning("[player scripts] " + id + ": " + failure.getMessage());
            }
        }
    }

    private Program compile(UUID id,Object value) {
        if (!(value instanceof List<?> blocks)) throw new IllegalArgumentException("Choose a valid ScriptBlocks workspace.");
        ScriptWorkspaceNotes.fromWorkspace(blocks);
        var events = ScopeScriptBlocks.readProgram(ScopeScriptBlocks.PLAYER,blocks);
        events.forEach((event,bodies) -> {
            for (var body : bodies) api.rules().scriptBlocks().validateShared(body,context(id),event);
        });
        return new Program(List.copyOf(blocks),events);
    }

    private static ScriptContext context(UUID id) {
        return new ScriptContext("minecraft:player","player/" + id,EVENT_VALUES);
    }

    /** Only the actual event player is looked up. There is no synthetic owner or global match. */
    void dispatch(String event,Player player,Map<String,Object> data) {
        UUID id = player.getUniqueId();
        Program program = programs.get(id);
        if (program == null) return;
        List<List<?>> eventBodies = program.events().getOrDefault(event,List.of());
        if (eventBodies.isEmpty()) return;
        var explicitValues = new LinkedHashMap<>(data);
        explicitValues.put("player",player);
        for (List<?> body : eventBodies) {
            try {
                api.rules().scriptBlocks().runShared(body,new ScriptEvent(context(id),event,explicitValues));
            } catch (RuntimeException failure) {
                if (loggedRuntimeErrors.size() >= 128) loggedRuntimeErrors.clear();
                String key = id + ":" + event;
                if (loggedRuntimeErrors.add(key)) plugin.getLogger().warning("[player scripts] " + key + ": " + failure.getMessage());
                break;
            }
        }
    }

    @Override public @NotNull String id() { return ID; }
    @Override public @NotNull String title() { return "Players"; }
    @Override public @NotNull String icon() { return "users"; }
    @Override public @NotNull String description() { return "Attach scripts to a specific Minecraft player."; }
    @Override public @NotNull String readPermission() { return PERMISSION; }

    @Override public @NotNull WebView view(@NotNull EditorWebContext context,@NotNull WebServiceRequest request) {
        if (!context.canWriteModule(ID)) return notFound("Your editor session does not have access to player scripts.");
        UUID selected = uuid(request.queryParam("player"));
        if (selected == null) return playerList();

        OfflinePlayer target = knownPlayer(selected);
        if (target == null) return notFound("This Minecraft player was not found.");
        String name = name(target);
        boolean scripts = "scripts".equals(request.queryParam("section"));
        var components = new ArrayList<WebViewComponent>();
        components.add(new WebViewSubview("",WebViewButton.navigate("back","All players",Map.of())));
        components.add(new WebViewTabs(List.of(
            new WebViewTabs.Tab("overview","Overview",WebViewButton.navigate("overview","Overview",
                playerQuery(selected,false)),!scripts),
            new WebViewTabs.Tab("scripts","Scripts",WebViewButton.navigate("scripts","Scripts",
                playerQuery(selected,true)),scripts))));
        if (!scripts) {
            components.add(new WebViewPanel("Player details",1,List.of(new WebViewFields(List.of(
                WebViewField.readOnlyText("player-name","Minecraft name",name),
                WebViewField.readOnlyText("player-id","Player UUID",selected.toString()),
                WebViewField.readOnlyText("player-status","Status",target.isOnline() ? "Online" : "Offline")),2))));
            return new WebView(ID,name,"",false,components);
        }
        if (file == null || !readable) {
            components.add(new WebViewEmpty("Player scripts are unavailable. Check the server log."));
            return new WebView(ID,name,"",false,components);
        }

        List<?> saved = programs.containsKey(selected) ? programs.get(selected).blocks() : List.of();
        var fields = List.of(ScopeScriptBlocks.workspace(api,ScopeScriptBlocks.PLAYER,context(selected),saved));
        var payload = Map.<String,Object>of("player",selected.toString(),"revision",file.revision());
        var buttons = new ArrayList<WebViewButton>();
        if (invalid.contains(selected)) components.add(
            new WebViewNotice("The saved script has an error and isn’t running. Save a new script to replace it."));
        buttons.add(new WebViewButton("request","save-player-script","Save script","primary","scripts/save","POST",payload,
            Map.of(),null,Map.of()));
        if (programs.containsKey(selected) || invalid.contains(selected)) buttons.add(
            new WebViewButton("request","clear-player-script","Remove script","danger","scripts/delete","POST",payload,
                Map.of(),null,Map.of(),"Remove the script from this player?"));
        components.add(new WebViewForm("player-script-form",fields,List.of(),buttons,1,"fields",false,""));
        return new WebView(ID,name,"These scripts run only for this player.",true,components);
    }

    private WebView playerList() {
        Map<UUID,OfflinePlayer> players = new LinkedHashMap<>();
        for (OfflinePlayer offline : Bukkit.getOfflinePlayers()) {
            if (offline.getName() != null && known(offline)) players.put(offline.getUniqueId(),offline);
        }
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (!online.hasMetadata("NPC")) players.put(online.getUniqueId(),online);
        }
        List<WebViewItem> cards = players.values().stream()
            .sorted(Comparator.<OfflinePlayer,Boolean>comparing(OfflinePlayer::isOnline).reversed()
                .thenComparing(PlayerScriptEditor::name,String.CASE_INSENSITIVE_ORDER)
                .thenComparing(OfflinePlayer::getUniqueId))
            .map(player -> {
                UUID id = player.getUniqueId();
                var badge = new ArrayList<WebViewBadge>();
                badge.add(new WebViewBadge(player.isOnline() ? "Online" : "Offline",player.isOnline() ? "success" : "default"));
                if (programs.containsKey(id)) badge.add(new WebViewBadge("Has script","default"));
                if (invalid.contains(id)) badge.add(new WebViewBadge("Script error","warning"));
                return new WebViewItem(id.toString(),name(player),"",badge,
                    WebViewButton.navigate(id.toString(),"Open player",playerQuery(id,false)));
            }).toList();
        return new WebView(ID,title(),description(),false,List.of(new WebViewCards(cards,3,"No players yet.","Find a player")));
    }

    private WebView notFound(String message) {
        return new WebView(ID,title(),"",false,List.of(new WebViewSubview("",WebViewButton.navigate("back","All players",Map.of())),
            new WebViewEmpty(message)));
    }

    private static String name(OfflinePlayer player) {
        return player.getName() == null ? player.getUniqueId().toString() : player.getName();
    }

    private static OfflinePlayer knownPlayer(UUID id) {
        OfflinePlayer player = Bukkit.getOfflinePlayer(id);
        return known(player) ? player : null;
    }

    private static boolean known(OfflinePlayer player) {
        Player online = player.getPlayer();
        return online != null ? !online.hasMetadata("NPC") : player.hasPlayedBefore();
    }

    private static Map<String,String> playerQuery(UUID id,boolean scripts) {
        return scripts ? Map.of("player",id.toString(),"section","scripts") : Map.of("player",id.toString());
    }

    static UUID uuid(String value) {
        if (value == null || value.length() != 36) return null;
        try {
            UUID id = UUID.fromString(value);
            return id.toString().equalsIgnoreCase(value) ? id : null;
        } catch (IllegalArgumentException ignored) { return null; }
    }

    @Override public @NotNull EditorWebResponse handle(@NotNull EditorWebContext context,@NotNull String path,
                                                        @NotNull WebServiceRequest request) {
        if (!context.canWriteModule(ID)) return reply(403,"Your editor session does not have access to player scripts.");
        if (!"POST".equalsIgnoreCase(request.method())) return reply(405,"Method not allowed.");
        if (!Set.of("/scripts/save","/scripts/delete").contains(path)) return reply(404,"Not found.");
        if (request.body().length > MAX_REQUEST_BYTES) return reply(413,"This script is too large.");
        if (file == null || !readable) return reply(503,"Player scripts are unavailable.");
        try {
            Map<?,?> data = JSON.fromJson(request.bodyAsString(),Map.class);
            if (data == null || !(data.get("player") instanceof String rawId)) return reply(400,"Open a player first.");
            UUID id = uuid(rawId);
            if (id == null || knownPlayer(id) == null) return reply(404,"This Minecraft player was not found.");
            if (!(data.get("revision") instanceof String revision) || !revision.matches("[0-9a-f]{64}"))
                return reply(400,"Reload this script before saving.");
            boolean remove = path.endsWith("/delete");
            var edits = new LinkedHashMap<String,Object>();
            String configPath = ROOT + "." + id + "." + FIELD;
            if (remove) edits.put(configPath,null);
            else if (data.get("fields") instanceof Map<?,?> fields)
                edits.put(configPath,compile(id,fields.get(FIELD)).blocks());
            else return reply(400,"Choose a ScriptBlocks workspace.");
            var saved = file.saveValuesStrict(edits,revision);
            if (!saved.success()) return reply(409,saved.message());
            reload();
            return new EditorWebResponse(200,"application/json; charset=utf-8",JSON.toJson(Map.of(
                "message",remove ? "Removed script." : "Saved script.","editorQuery",playerQuery(id,true))));
        } catch (IllegalArgumentException | com.google.gson.JsonParseException invalid) {
            return reply(400,invalid.getMessage());
        }
    }

    private static EditorWebResponse reply(int status,String message) {
        return new EditorWebResponse(status,"text/plain; charset=utf-8",message == null ? "Could not save this script." : message);
    }
}

package dev.stemcraft.service;

import com.google.gson.Gson;
import dev.stemcraft.api.service.editor.EditorWebContext;
import dev.stemcraft.api.service.editor.EditorWebModule;
import dev.stemcraft.api.service.editor.EditorWebResponse;
import dev.stemcraft.api.service.editor.WebView;
import dev.stemcraft.api.service.editor.WebViewBadge;
import dev.stemcraft.api.service.editor.WebViewButton;
import dev.stemcraft.api.service.editor.WebViewComponent;
import dev.stemcraft.api.service.editor.WebViewEmpty;
import dev.stemcraft.api.service.editor.WebViewField;
import dev.stemcraft.api.service.editor.WebViewFields;
import dev.stemcraft.api.service.editor.WebViewForm;
import dev.stemcraft.api.service.editor.WebViewItem;
import dev.stemcraft.api.service.editor.WebViewList;
import dev.stemcraft.api.service.editor.WebViewNotice;
import dev.stemcraft.api.service.editor.WebViewPanel;
import dev.stemcraft.api.service.editor.WebViewSubview;
import dev.stemcraft.api.service.editor.WebViewTabs;
import dev.stemcraft.api.service.web.WebServiceRequest;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Player profiles and the separate, shared Player Script workspace. */
final class PlayerScriptEditor implements EditorWebModule {
    static final String ID = "players";
    static final String PERMISSION = "stemcraft.playerscripts.manage";
    private static final Map<String,String> SCRIPT_QUERY = Map.of("section","scripts");
    private static final int MAX_REQUEST_BYTES = 128_000;
    private static final Gson JSON = new Gson();

    private final SharedPlayerScript script;

    PlayerScriptEditor(SharedPlayerScript script) {
        this.script = script;
    }

    /** A validated workshop session needs no player identity; linked sessions do. */
    static boolean allows(boolean workshopSession,UUID sessionOwner,Player actor) {
        return workshopSession || (sessionOwner != null && actor != null && sessionOwner.equals(actor.getUniqueId()) &&
            actor.isOnline() && !actor.hasMetadata("NPC") && actor.hasPermission(PERMISSION));
    }

    @Override public @NotNull String id() { return ID; }
    @Override public @NotNull String title() { return "Players"; }
    @Override public @NotNull String icon() { return "users"; }
    @Override public @NotNull String description() { return "Manage players and their shared script."; }
    @Override public @NotNull String readPermission() { return PERMISSION; }

    @Override public @NotNull WebView view(@NotNull EditorWebContext context,@NotNull WebServiceRequest request) {
        if (!context.canWriteModule(ID)) return new WebView(ID,title(),"",false,
            List.of(new WebViewEmpty("Your editor session does not have access to Players.")));
        String selected = request.queryParam("player");
        if (selected != null && !selected.isBlank()) return profile(uuid(selected));
        if ("scripts".equals(request.queryParam("section"))) return scriptView();
        return playerList();
    }

    private static WebViewTabs tabs(boolean scripts) {
        return new WebViewTabs(List.of(
            new WebViewTabs.Tab("players","Players",WebViewButton.navigate("players","Players",Map.of()),!scripts),
            new WebViewTabs.Tab("scripts","Player Script",WebViewButton.navigate("scripts","Player Script",SCRIPT_QUERY),scripts)));
    }

    private WebView scriptView() {
        var components = new ArrayList<WebViewComponent>();
        components.add(tabs(true));
        if (!script.available()) {
            components.add(new WebViewEmpty("Player Script is unavailable. Check the server log."));
            return new WebView(ID,title(),"",false,components);
        }

        components.add(new WebViewNotice("Every player runs their own copy of this script while online. "
            + "Their variables are separate and reset when they leave."));
        var payload = Map.<String,Object>of("revision",script.revision());
        var buttons = new ArrayList<WebViewButton>();
        if (script.hasError()) components.add(
            new WebViewNotice("The saved script has an error and isn’t running. Save a new script to replace it."));
        buttons.add(new WebViewButton("request","save-player-script","Save script","primary","scripts/save","POST",payload,
            Map.of(),null,Map.of()));
        if (!script.blocks().isEmpty() || script.hasError()) buttons.add(
            new WebViewButton("request","clear-player-script","Remove script","danger","scripts/delete","POST",payload,
                Map.of(),null,Map.of(),"Remove the shared script for all players?"));
        components.add(new WebViewForm("player-script-form",List.of(script.workspace()),List.of(),buttons,1,"fields",false,""));
        return new WebView(ID,title(),"",true,components);
    }

    private WebView playerList() {
        Map<UUID,OfflinePlayer> players = new LinkedHashMap<>();
        for (OfflinePlayer offline : Bukkit.getOfflinePlayers()) {
            if (offline.getName() != null && known(offline)) players.put(offline.getUniqueId(),offline);
        }
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (!online.hasMetadata("NPC")) players.put(online.getUniqueId(),online);
        }
        List<WebViewItem> rows = players.values().stream()
            .sorted(Comparator.<OfflinePlayer,Boolean>comparing(OfflinePlayer::isOnline).reversed()
                .thenComparing(PlayerScriptEditor::name,String.CASE_INSENSITIVE_ORDER)
                .thenComparing(OfflinePlayer::getUniqueId))
            .map(player -> {
                UUID id = player.getUniqueId();
                boolean online = player.isOnline();
                var status = new WebViewBadge(online ? "Online" : "Offline",online ? "success" : "default");
                return new WebViewItem(id.toString(),name(player),"",List.of(status),
                    WebViewButton.navigate(id.toString(),"Open player",Map.of("player",id.toString())));
            }).toList();
        return new WebView(ID,title(),"",false,List.of(tabs(false),
            new WebViewList("",rows,true,"Find a player","No players found.")));
    }

    private WebView profile(UUID id) {
        OfflinePlayer target = id == null ? null : Bukkit.getOfflinePlayer(id);
        var components = new ArrayList<WebViewComponent>();
        components.add(tabs(false));
        components.add(new WebViewSubview("",WebViewButton.navigate("back","All players",Map.of())));
        if (target == null || !known(target)) {
            components.add(new WebViewEmpty("This Minecraft player was not found."));
            return new WebView(ID,title(),"",false,components);
        }
        String name = name(target);
        components.add(new WebViewPanel("Player details",1,List.of(new WebViewFields(List.of(
            WebViewField.readOnlyText("player-name","Minecraft name",name),
            WebViewField.readOnlyText("player-id","Player UUID",id.toString()),
            WebViewField.readOnlyText("player-status","Status",target.isOnline() ? "Online" : "Offline")),2))));
        return new WebView(ID,name,"",false,components);
    }

    private static String name(OfflinePlayer player) {
        return player.getName() == null ? player.getUniqueId().toString() : player.getName();
    }

    private static boolean known(OfflinePlayer player) {
        Player online = player.getPlayer();
        return online != null ? !online.hasMetadata("NPC") : player.hasPlayedBefore();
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
        if (!context.canWriteModule(ID)) return reply(403,"Your editor session does not have access to Player Script.");
        if (!"POST".equalsIgnoreCase(request.method())) return reply(405,"Method not allowed.");
        boolean remove = "/scripts/delete".equals(path);
        if (!remove && !"/scripts/save".equals(path)) return reply(404,"Not found.");
        if (request.body().length > MAX_REQUEST_BYTES) return reply(413,"This script is too large.");
        if (!script.available()) return reply(503,"Player Script is unavailable.");
        try {
            Map<?,?> data = JSON.fromJson(request.bodyAsString(),Map.class);
            if (data == null || data.containsKey("player") ||
                !(data.get("revision") instanceof String revision) || !revision.matches("[0-9a-f]{64}"))
                return reply(400,"Reload the Player Script tab before saving.");
            if (remove) script.delete(revision);
            else if (data.get("fields") instanceof Map<?,?> fields && fields.get("blocks") instanceof List<?> blocks)
                script.save(blocks,revision);
            else return reply(400,"Choose a ScriptBlocks workspace.");
            return new EditorWebResponse(200,"application/json; charset=utf-8",JSON.toJson(Map.of(
                "message",remove ? "Removed script." : "Saved script.","editorQuery",SCRIPT_QUERY)));
        } catch (SharedPlayerScript.RevisionConflict conflict) {
            return reply(409,conflict.getMessage());
        } catch (IllegalArgumentException | com.google.gson.JsonParseException invalid) {
            return reply(400,invalid.getMessage());
        }
    }

    private static EditorWebResponse reply(int status,String message) {
        return new EditorWebResponse(status,"text/plain; charset=utf-8",message == null ? "Could not save this script." : message);
    }
}

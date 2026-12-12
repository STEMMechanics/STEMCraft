package dev.stemcraft.service;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.minigame.MiniGameArena;
import dev.stemcraft.api.service.editor.*;
import dev.stemcraft.api.service.web.WebServiceRequest;
import dev.stemcraft.minigame.BaseMiniGame;
import dev.stemcraft.minigame.MinigameEditorDefinition;
import dev.stemcraft.minigame.MinigameEditorDefinition.Setting;
import org.jetbrains.annotations.NotNull;

import java.util.*;

/** Navigation, forms and checked saves shared by all game-owned editor definitions. */
final class MinigameSettingsEditor implements EditorWebModule {
    static final String ID = "minigames";
    static final String PERMISSION = "stemcraft.editor.settings";
    private static final Gson JSON = new Gson();
    private final STEMCraftAPI api;
    private final Map<String, MinigameEditorDefinition> games = new TreeMap<>();

    MinigameSettingsEditor(STEMCraftAPI api) { this.api = api; }
    void register(MinigameEditorDefinition game) { if (game.file() != null) games.put(game.id(), game); }
    void clear() { games.clear(); }

    @Override public @NotNull String id() { return ID; }
    @Override public @NotNull String title() { return "Minigames"; }
    @Override public @NotNull String icon() { return "gamepad"; }
    @Override public @NotNull String description() { return "Edit the rules and settings for each minigame."; }
    @Override public @NotNull String readPermission() { return PERMISSION; }
    @Override public @NotNull String writePermission() { return PERMISSION; }

    @Override public @NotNull WebView view(@NotNull EditorWebContext context, @NotNull WebServiceRequest request) {
        String gameId = request.queryParam("game");
        String arenaId = request.queryParam("arena");
        MinigameEditorDefinition game = gameId == null ? null : games.get(gameId);
        if (game == null) {
            List<WebViewItem> entries = games.values().stream().sorted(Comparator.comparing(MinigameEditorDefinition::title))
                .map(g -> new WebViewItem(g.id(), g.title(), purpose(g.id()), List.of(),
                    WebViewButton.navigate("game-" + g.id(), "Open " + g.title(), Map.of("game", g.id())))).toList();
            return new WebView(ID, title(), "Pick a game to change its rules or edit a place where it’s played.",
                context.writable(), List.of(new WebViewPanel("Choose a game", 1,
                    List.of(new WebViewCards(entries, 3, "No minigames are set up yet.", "Find a minigame")))))
                .withSidebarItems(sidebar(null));
        }

        List<WebViewComponent> panels = new ArrayList<>();
        Target selected = arenaId == null ? new Target(game, null) : target(game, arenaId);
        if (arenaId != null && selected == null) panels.add(new WebViewNotice("That arena is no longer available."));
        String heading = selected == null || selected.arena() == null ? game.title() : selected.arena().getName();
        if (selected != null && selected.arena() != null) {
            panels.add(new WebViewSubview(heading, WebViewButton.navigate("arena-back", "Back to " + game.title(), Map.of("game", game.id()))));
        } else {
            panels.add(new WebViewSubview(heading, WebViewButton.navigate("games-back", "All minigames", Map.of())));
        }
        List<WebViewComponent> arenaPanels = new ArrayList<>();
        if (selected == null || selected.arena() == null) {
            var live = api.minigames().get(game.id());
            List<WebViewItem> entries = live == null ? List.of() : live.arenas().stream().filter(arena -> target(game, arena.id()) != null)
                .sorted(Comparator.comparing(MiniGameArena::getName))
                .map(arena -> new WebViewItem(arena.id(), arena.getName(), "Change the rules for just this arena.", List.of(),
                    WebViewButton.navigate("arena-" + arena.id(), "Open " + arena.getName(),
                        Map.of("game", game.id(), "arena", arena.id())))).toList();
            if (!game.arenaFields().isEmpty()) arenaPanels.add(new WebViewPanel("Where you play",
                "Each arena is a map or course. Pick one to edit its own rules.", 1,
                List.of(new WebViewCards(entries, 3, "No arenas yet. Set one up in Minecraft first.", "Find an arena"))));
        }
        if (selected != null) {
            var fields = SettingsFields.panels(game.file(), selected.prefix(), selected.fields());
            if (!fields.isEmpty()) {
                WebViewButton save = new WebViewButton("request", "save-settings", "Save settings", "primary", "save", "POST",
                    Map.of("game", game.id(), "arena", arenaId == null ? "" : arenaId, "revision", game.file().revision()),
                    Map.of(), null, Map.of());
                panels.add(new WebViewPanel(selected.arena() == null ? "Rules for this game" : "Rules for this arena", status(game), 1,
                    List.of(new WebViewForm("minigame-settings", List.of(), fields, context.writable() ? List.of(save) : List.of(),
                        2, "fields", false, "")), List.of(), ""));
            }
        }
        panels.addAll(arenaPanels);
        String intro = selected != null && selected.arena() != null
            ? "Change how " + game.title() + " plays here without changing its other arenas."
            : purpose(game.id());
        return new WebView(ID, heading, intro, context.writable(), panels).withSidebarItems(sidebar(game.id()));
    }

    private List<WebViewSidebarItem> sidebar(String active) {
        return games.values().stream().sorted(Comparator.comparing(MinigameEditorDefinition::title)).map(game -> new WebViewSidebarItem(game.id(), game.title(), "gamepad",
            WebViewButton.navigate("game-" + game.id(), game.title(), Map.of("game", game.id())), game.id().equals(active))).toList();
    }

    private static String purpose(String game) {
        return switch (game) {
            case "bedwars" -> "Protect your team’s bed and break the others.";
            case "boatrace" -> "Race boats through a course.";
            case "bridge" -> "Cross the bridge and score for your team.";
            case "floorshuffle" -> "React quickly as the floor changes.";
            case "horserace" -> "Race horses through a course.";
            case "minecartrace" -> "Race minecarts along a track.";
            case "minefield" -> "Make it across the field without hitting a mine.";
            case "mobarena" -> "Fight waves of Minecraft mobs.";
            case "mobshooter" -> "Aim at mobs to score points.";
            case "nightfall" -> "Survive the night as a team.";
            case "parkour" -> "Jump through a course to reach the finish.";
            case "punchthebat" -> "Find and punch the bats.";
            case "quake" -> "Move fast and outscore the other players.";
            case "skyblock" -> "Survive and build on an island in the sky.";
            case "tntrun" -> "Keep moving as the floor falls away.";
            case "volcano" -> "Stay safe as the lava rises.";
            default -> "Choose this game to see its rules and arenas.";
        };
    }

    @Override public @NotNull EditorWebResponse handle(@NotNull EditorWebContext context, @NotNull String path,
                                                        @NotNull WebServiceRequest request) {
        if (!context.writable()) return text(403, "This editor is read-only.");
        if (!"/save".equals(path) || !"POST".equalsIgnoreCase(request.method())) return text(405, "Action not available.");
        if (request.body().length > 16384) return text(413, "The settings request is too large.");
        try {
            Map<?, ?> body = JSON.fromJson(request.bodyAsString(), Map.class);
            if (body == null || !(body.get("fields") instanceof Map<?, ?> fields) || fields.isEmpty()
                    || !(body.get("revision") instanceof String revision) || revision.isBlank())
                return text(400, "Reload these settings before saving.");
            MinigameEditorDefinition game = games.get(Objects.toString(body.get("game"), ""));
            if (game == null) return text(404, "That minigame is not available.");
            String id = Objects.toString(body.get("arena"), "");
            Target selected = id.isBlank() ? new Target(game, null) : target(game, id);
            if (selected == null) return text(404, "That arena is no longer available.");
            if (game.file().isDirty())
                return text(409, "This minigame has unsaved changes. Save them in Minecraft first, then reload the editor.");
            var allowed = SettingsFields.available(game.file(), selected.prefix(), selected.fields());
            var values = SettingsFields.values(allowed, fields);
            game.validate(new MinigameEditorDefinition.Edits(game.file(), selected.prefix(), values));
            // Reject a stale Form as a whole; coupled fields must not merge against a newer counterpart.
            if (!revision.equals(game.file().revision()))
                return text(409, "These settings changed elsewhere. Reload before saving.");
            var result = game.file().saveValuesStrict(SettingsFields.patch(game.file(), selected.prefix(), allowed, values), revision);
            if (!result.success()) return text(result.hasConflicts() ? 409 : 400, result.message());
            return json(result.changed() ? "Settings saved. " + status(game) : "No changes to save.");
        } catch (JsonParseException | IllegalArgumentException exception) {
            return text(400, exception instanceof JsonParseException ? "The settings could not be read." : exception.getMessage());
        }
    }

    private Target target(MinigameEditorDefinition game, String id) {
        if (!id.matches("[a-zA-Z0-9_-]+") || !game.file().contains("arenas." + id)) return null;
        var live = api.minigames().get(game.id());
        if (live == null) return null;
        return live.arenas().stream().filter(arena -> arena.id().equals(id)).findFirst().map(arena -> new Target(game, arena)).orElse(null);
    }

    private String status(MinigameEditorDefinition game) {
        ConfigFile root = api.config().load("config.yml", false);
        if (root != null && !root.getBoolean("live-config.minigames", true))
            return "Saving won’t change the game yet. An admin needs to reload or restart the server.";
        var live = api.minigames().get(game.id());
        return live != null && live.arenas().stream().allMatch(BaseMiniGame::canReloadArena)
            ? "The arenas are empty now. After saving, the new rules will be ready for the next game."
            : "Anyone playing now keeps the old rules. The new rules apply once all arenas for this game are empty.";
    }

    static EditorWebResponse text(int code, String message) {
        return new EditorWebResponse(code, "text/plain; charset=utf-8", message);
    }

    static EditorWebResponse json(String message) {
        return new EditorWebResponse(200, "application/json; charset=utf-8", JSON.toJson(Map.of("message", message)));
    }

    private record Target(MinigameEditorDefinition game, MiniGameArena arena) {
        String prefix() { return arena == null ? "" : "arenas." + arena.id(); }
        List<Setting> fields() { return arena == null ? game.gameFields() : game.arenaFields(); }
    }
}

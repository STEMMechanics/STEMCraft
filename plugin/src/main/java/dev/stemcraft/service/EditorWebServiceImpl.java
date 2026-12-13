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
import dev.stemcraft.api.command.CommandContext;
import dev.stemcraft.api.service.config.ConfigChangeEvent;
import dev.stemcraft.api.service.config.ConfigSubscription;
import dev.stemcraft.api.service.editor.EditorWebContext;
import dev.stemcraft.api.service.editor.EditorWebModule;
import dev.stemcraft.api.service.editor.EditorWebResponse;
import dev.stemcraft.api.service.editor.EditorWebService;
import dev.stemcraft.api.service.editor.WebView;
import dev.stemcraft.api.service.editor.WebViewBadge;
import dev.stemcraft.api.service.editor.WebViewButton;
import dev.stemcraft.api.service.editor.WebViewCards;
import dev.stemcraft.api.service.editor.WebViewComponent;
import dev.stemcraft.api.service.editor.WebViewDialog;
import dev.stemcraft.api.service.editor.WebViewDataEditor;
import dev.stemcraft.api.service.editor.WebViewDocumentPicker;
import dev.stemcraft.api.service.editor.WebViewEmpty;
import dev.stemcraft.api.service.editor.WebViewField;
import dev.stemcraft.api.service.rules.ScriptContext;
import dev.stemcraft.service.rules.ScriptBlockReference;
import dev.stemcraft.api.service.editor.WebViewFields;
import dev.stemcraft.api.service.editor.WebViewForm;
import dev.stemcraft.api.service.editor.WebViewItem;
import dev.stemcraft.api.service.editor.WebViewLoading;
import dev.stemcraft.api.service.editor.WebViewList;
import dev.stemcraft.api.service.editor.WebViewMetadata;
import dev.stemcraft.api.service.editor.WebViewNotice;
import dev.stemcraft.api.service.editor.WebViewOption;
import dev.stemcraft.api.service.editor.WebViewPanel;
import dev.stemcraft.api.service.editor.WebViewRepeater;
import dev.stemcraft.api.service.editor.WebViewRules;
import dev.stemcraft.api.service.editor.WebViewSubview;
import dev.stemcraft.api.service.editor.WebViewTable;
import dev.stemcraft.api.service.editor.WebViewTabs;
import dev.stemcraft.api.service.editor.WebViewValidation;
import dev.stemcraft.api.service.web.WebServiceRequest;
import dev.stemcraft.api.service.web.WebServiceStream;
import dev.stemcraft.service.web.WebPageComponents;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.logging.Level;

/** Shared private web editor hub and module registry. */
public final class EditorWebServiceImpl extends BaseService implements EditorWebService {
    private static final String EDITOR_PATH = "/editor";
    private static final String SESSION_COOKIE_NAME = "stemcraft_editor_session";
    private static final long SESSION_COOKIE_MAX_AGE_SECONDS = TimeUnit.DAYS.toSeconds(30);
    static final String BLOCK_REFERENCE_PATH = EDITOR_PATH + "/block-reference";
    private static final String LOCAL_LOGIN_PATH = EDITOR_PATH + "/local-login";
    private static final long LOCAL_SESSION_SECONDS = TimeUnit.HOURS.toSeconds(1);
    private static final Set<String> LOCAL_MODULES = Set.of("quests", "items", "loot", "packs", "components", "worlds", "server", "scope-scripts", MinigameSettingsEditor.ID, ServerSettingsEditor.ID, PlayerScriptEditor.ID);
    private static final Session OPEN_PREVIEW = new Session(Long.MAX_VALUE, null,
        Set.of("quests", "items", "loot", "components"), Set.of());
    private static final String LOCAL_LOGIN_PAGE = """
        <!doctype html><html lang="en"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <title>STEMCraft local editor</title>
        <link rel="stylesheet" href="/assets/site.css"></head>
        <body class="editor-login"><main class="editor-login-card">
        <img src="/assets/logo.png" alt="STEMCraft" width="180">
        <p class="editor-login-kicker">MINECRAFT LAB</p>
        <h1>Open the editor</h1>
        <p class="editor-login-status" role="status">Facilitator access on this computer only.</p>
        <form method="post" action="/editor/local-login">
        <label for="code">Local editor code</label>
        <input id="code" name="code" type="password" autocomplete="off" required maxlength="128">
        <button class="button primary" type="submit">Open editor</button>
        </form></main></body></html>
        """;
    private static final String SESSION_FILE_NAME = "editor-sessions.yml";
    private static final long SESSION_LIFETIME_MILLIS = TimeUnit.HOURS.toMillis(24);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();
    private final Map<String, EditorWebModule> modules = new ConcurrentHashMap<>();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, PersistentSession> playerSessions = new ConcurrentHashMap<>();
    private final String configRevisionEpoch = UUID.randomUUID().toString();
    private final java.util.concurrent.atomic.AtomicLong configRevision = new java.util.concurrent.atomic.AtomicLong();
    private final Set<EditorEventClient> configEventClients = ConcurrentHashMap.newKeySet();
    private final File sessionFile;
    private String editorPage;
    private String previewPage;
    private String noAuthPage;
    private MinigameSettingsEditor minigameSettings;
    public void registerMinigameSettings(dev.stemcraft.minigame.MinigameEditorDefinition definition) {
        minigameSettings.register(definition);
    }

    private volatile LocalAccess localAccess = new LocalAccess("link", "");
    private record LocalAccess(String type, String code) { }
    private volatile boolean consoleEnabled;
    private final java.util.concurrent.atomic.AtomicBoolean consoleBusy = new java.util.concurrent.atomic.AtomicBoolean();
    private ConfigSubscription configChangeSubscription;

    public EditorWebServiceImpl(STEMCraft plugin, STEMCraftAPI api) {
        super(plugin, api, "editor-web");
        sessionFile = new File(plugin.getDataFolder(), SESSION_FILE_NAME);
    }

    @Override
    public void onEnable() {
        String version = plugin.getPluginMeta().getVersion();
        editorPage = WebPageComponents.editorPage(false, false, false, version);
        previewPage = WebPageComponents.editorPage(true, false, false, version);
        noAuthPage = WebPageComponents.editorPage(false, true, false, version);
        configureLocalAccess();
        loadPersistentSessions();
        registerComponentsModule();
        minigameSettings = new MinigameSettingsEditor(api);
        registerModule(minigameSettings);
        registerModule(new ServerSettingsEditor(api));
        registerModule(new dev.stemcraft.service.world.WorldsEditor(plugin, api));
        api.web().registerEndpointHandler(EDITOR_PATH, this::handleRequest);
        api.web().registerStreamingEndpointHandler(EDITOR_PATH, this::handleConfigStream);
        configChangeSubscription = api.config().onAnyChange(this::publishConfigChange);
        api.commands().create("editor")
            .description("Open the STEMCraft editor")
            .usage("/editor [logout]")
            .tabCompletion("logout")
            .executor((unused, command, context) -> {
                if (!context.args().isEmpty()) {
                    if (context.args().size() == 1 && "logout".equalsIgnoreCase(context.args().getFirst())) {
                        logoutEditor(context);
                    } else {
                        context.returnError("Usage: /editor [logout]");
                    }
                    return;
                }
                openEditor(context);
            })
            .register(plugin);
    }

    @Override
    public void onReload() {
        super.onReload();
        configureLocalAccess();
        sessions.entrySet().removeIf(entry -> entry.getValue().local());
    }

    private void configureLocalAccess() {
        var root = getRootConfigSection();
        String authType = java.util.Objects.toString(root.getString("web-server.editor.auth-type", ""), "")
            .trim().toLowerCase(java.util.Locale.ROOT);
        String code = java.util.Objects.toString(root.getString("web-server.editor.code", ""), "").trim();
        if (authType.isEmpty()) {
            // Older test servers still work until their config is moved explicitly.
            boolean legacy = getConfigSection().getBoolean("local-test.enabled", false);
            authType = legacy ? "code" : "link";
            if (legacy) code = java.util.Objects.toString(getConfigSection().getString("local-test.code", ""), "").trim();
        }
        if ("code".equals(authType) && !code.matches("[A-Fa-f0-9]{32,128}")) {
            plugin.getLogger().warning("[editor-web] Invalid local editor code; falling back to private links.");
            authType = "link";
        } else if (!Set.of("link", "code", "open", "none").contains(authType)) {
            plugin.getLogger().warning("[editor-web] Unknown editor auth-type; falling back to private links.");
            authType = "link";
        }
        if ("none".equals(authType)) {
            var publicUrl = root.getString("web-server.public-url", "");
            var bind = root.getString("web-server.ip", "127.0.0.1");
            if ((publicUrl != null && !publicUrl.isBlank()) || (!"127.0.0.1".equals(bind) && !"::1".equals(bind))) {
                plugin.getLogger().severe("[editor-web] auth-type: none: anyone who can reach this editor can edit the server. Isolate the listener or use auth-type: link.");
            }
        }
        localAccess = new LocalAccess(authType, "code".equals(authType) ? code : "");
        consoleEnabled = root.getBoolean("web-server.editor.console-enabled", false);
    }

    @Override
    public void onDisable() {
        sessions.clear();
        playerSessions.clear();
        modules.clear();
        if (minigameSettings != null) minigameSettings.clear();
        if (configChangeSubscription != null) configChangeSubscription.close();
        configChangeSubscription = null;
        configEventClients.clear();
    }

    @Override
    public void registerModule(@NotNull EditorWebModule module) {
        String id = normalizeModuleId(module.id());
        modules.put(id, module);
    }

    @Override
    public void unregisterModule(@NotNull EditorWebModule module) {
        modules.remove(normalizeModuleId(module.id()), module);
    }

    private void registerComponentsModule() {
        registerModule(new EditorWebModule() {
            @Override public @NotNull String id() { return "components"; }
            @Override public @NotNull String title() { return "Components"; }
            @Override public @NotNull String icon() { return "components"; }
            @Override public @NotNull String description() { return "Review the shared editor building blocks."; }
            @Override public @NotNull String readPermission() { return ""; }
            @Override public @NotNull WebView view(@NotNull EditorWebContext context,
                                                         @NotNull WebServiceRequest request) {
                if ("example.yml".equals(request.queryParam("file"))) {
                    return new WebView("components", "Example configuration", "", false, List.of(
                        new WebViewSubview("Example configuration", WebViewButton.navigate("back-to-components", "Back", Map.of())),
                        new WebViewPanel("Typed data editor", 1, List.of(new WebViewDataEditor("example", "Example values", 2)))
                    ), Map.of("example", Map.of("pack", Map.of("enabled", true, "description", "A component-rendered configuration"),
                        "threshold", 12, "names", List.of("Starter", "Advanced"))));
                }
                return typedComponentShowcaseView();
            }
            @Override public @NotNull EditorWebResponse handle(@NotNull EditorWebContext context, @NotNull String path,
                                                                 @NotNull WebServiceRequest request) {
                if (!"/data".equals(path) || !"GET".equalsIgnoreCase(request.method())) {
                    return new EditorWebResponse(405, "text/plain; charset=utf-8", "Method not allowed");
                }
                return jsonResponse(200, Map.of("kind", "components"));
            }
        });
    }

    private @NotNull WebView typedComponentShowcaseView() {
        WebViewDialog dialog = new WebViewDialog("Dialog component", "Done", List.of(
            WebViewField.text("example", "Example field", "Type something…", false, null)));
        List<WebViewButton> buttons = List.of(
            WebViewButton.display("primary", "Primary action", "primary"),
            WebViewButton.display("secondary", "Secondary action", "default"),
            WebViewButton.display("good", "Enabled", "good"),
            WebViewButton.display("warning", "Warning", "warn"),
            WebViewButton.display("danger", "Delete", "danger"),
            WebViewButton.previewDialog("dialog", "Dialog", "default", dialog)
        );
        List<WebViewField> fields = List.of(
            WebViewField.text("text", "Text field", "Example value", false, null),
            new WebViewField("select", "select", "Select", "second", "", false, null,
                List.of(new WebViewOption("first", "First option"), new WebViewOption("second", "Second option"))),
            WebViewField.suggestion("suggestion", "Suggestions", "Choose or type…",
                List.of(new WebViewOption("first", "First suggestion"), new WebViewOption("second", "Second suggestion")), false),
            WebViewField.textarea("long-text", "Long text", "A shared editor field with the site theme.", true),
            WebViewField.checkbox("toggle", "Toggle switch", true),
            new WebViewField("range", "range", "Range slider", "65", "", false, null, List.of(),
                Map.of("min", "0", "max", "100", "step", "1"), true)
        );
        List<WebViewItem> items = List.of(
            new WebViewItem("selected", "Selected item", "items/example", List.of(new WebViewBadge("Selected", "good")), null),
            new WebViewItem("another", "Another item", "items/another", List.of(new WebViewBadge("Draft", "warn")), null)
        );
        List<WebViewComponent> components = List.of(
            new WebViewPanel("Actions and fields", "Three-column field layout", 1,
                List.of(new WebViewFields(fields, 3)), buttons, "Buttons, statuses and dialog"),
            new WebViewPanel("Tabs", 1, List.of(new WebViewTabs(List.of(
                new WebViewTabs.Tab("overview", "Overview", WebViewButton.display("overview", "Overview", "default"), true),
                new WebViewTabs.Tab("settings", "Settings", WebViewButton.display("settings", "Settings", "default"), false),
                new WebViewTabs.Tab("history", "History", WebViewButton.display("history", "History", "default"), false))))),
            new WebViewPanel("Cards and lists", 2, List.of(
                new WebViewCards(items, 2), new WebViewList("Searchable list", items, true, "Filter items", "No matching items."))),
            new WebViewPanel("Tree", 1, List.of(new dev.stemcraft.api.service.editor.WebViewTree(
                "Quest dependencies", List.of(new dev.stemcraft.api.service.editor.WebViewTree.Node(
                    "starter", "Starter quest", "No prerequisites", List.of(new WebViewBadge("Enabled", "good")),
                    List.of(new dev.stemcraft.api.service.editor.WebViewTree.Node("follow-up", "Follow-up quest",
                        "Requires Starter quest", List.of(), List.of(), WebViewButton.display("tree-follow-up", "Open", "default"), false)),
                    WebViewButton.display("tree-starter", "Open", "default"), true)), true, "No tree entries."))),
            new WebViewPanel("Form and repeater", 1, List.of(
                new WebViewForm("component-form", fields, List.of(),
                    List.of(WebViewButton.display("submit", "Submit example", "primary")), 3, "", false, ""),
                new WebViewRepeater("showcase.entries", "Repeatable entries", "Entry", "Add entry",
                    List.of(WebViewField.text("name", "Name", "Entry name", false, null),
                        WebViewField.checkbox("enabled", "Enabled", true)),
                    Map.of("name", "New entry", "enabled", true), 2, true)
            )),
            new WebViewPanel("Subview", 1, List.of(new WebViewSubview("Example detail view",
                WebViewButton.navigate("back-to-components", "Back", Map.of())))),
            new WebViewPanel("Tables", 1, List.of(new WebViewTable("Example", List.of(
                new WebViewTable.Column("name", "Name"), new WebViewTable.Column("state", "State")), List.of(
                Map.of("name", "Example row", "state", "Ready"), Map.of("name", "Another row", "state", "Draft"))))),
            new WebViewPanel("Structured data editor", 1, List.of(new WebViewDataEditor("showcase.config", "Example YAML data", 2))),
            new WebViewPanel("Validation and detail", 1, List.of(
                new WebViewValidation(List.of("example.yml.items.example must be a mapping."), "No validation issues."),
                new WebViewMetadata(List.of("example-pack"), true),
                new WebViewRules(List.of(new WebViewRules.Rule("DIAMOND × 1-2 (100%)", "block: DIAMOND_ORE", "Drop"))),
                new WebViewDocumentPicker("components", "", List.of(new WebViewOption("example.yml", "Example file"))),
                new WebViewNotice("A non-blocking notice."), new WebViewLoading("Loading state"),
                new WebViewEmpty("Empty state content appears here.")))
        );
        return new WebView("components", "Components", "Review the shared WebView building blocks.", false, components,
            Map.of("showcase", Map.of("entries", List.of(Map.of("name", "Example entry", "enabled", true)),
                "config", Map.of("pack", Map.of("enabled", true, "description", "Example content pack"),
                    "font_images", Map.of("mail", Map.of("file", "font/mail.png", "ascent", 8, "height", 8))),
                "misc", List.of("first", "second"))));
    }

    public @NotNull String createSession(@NotNull CommandSender sender) {
        cleanupSessions();
        List<String> visible = modules.values().stream()
            .filter(module -> !PlayerScriptEditor.ID.equals(module.id()) || sender instanceof Player)
            .filter(module -> hasPermission(sender, module.readPermission()))
            .map(module -> normalizeModuleId(module.id()))
            .sorted()
            .toList();
        if (visible.isEmpty()) {
            if (sender instanceof Player player) revokePlayerSession(player.getUniqueId());
            return "";
        }
        Set<String> writable = modules.values().stream()
            .filter(module -> visible.contains(normalizeModuleId(module.id())))
            .filter(module -> hasPermission(sender, module.writePermission()))
            .map(module -> normalizeModuleId(module.id()))
            .collect(Collectors.toUnmodifiableSet());
        if (sender instanceof Player player) {
            return createPlayerSession(player.getUniqueId(), Set.copyOf(visible), writable);
        }
        String token = newToken();
        sessions.put(token, new Session(System.currentTimeMillis() + SESSION_LIFETIME_MILLIS,
            null, Set.copyOf(visible), writable));
        return editorUrl(token);
    }

    private void openEditor(CommandContext context) {
        boolean noLogin = "none".equals(localAccess.type());
        String url = noLogin ? api.web().getPublicUrl() + EDITOR_PATH : createSession(context.getSender());
        if (url.isBlank()) {
            context.returnError("No web editors are available for your permissions.");
            return;
        }
        context.getSender().sendMessage(Component.text("STEMCraft Workshop: ", NamedTextColor.YELLOW)
            .append(Component.text(url, NamedTextColor.AQUA)
                .clickEvent(ClickEvent.openUrl(url))
                .hoverEvent(HoverEvent.showText(Component.text("Open the STEMCraft editor")))));
        if (noLogin) return;
        if (context.getSender() instanceof Player) {
            context.getSender().sendMessage(Component.text(
                "This link stays logged in until you use /editor logout.", NamedTextColor.GRAY));
        } else {
            context.getSender().sendMessage(Component.text(
                "This private link expires in 24 hours or when the server restarts.", NamedTextColor.GRAY));
        }
    }

    private void logoutEditor(CommandContext context) {
        if (!(context.getSender() instanceof Player player)) {
            context.returnError("Only players have persistent editor sessions.");
            return;
        }
        if (!revokePlayerSession(player.getUniqueId())) {
            context.returnInfo("You do not have a persistent editor session.");
            return;
        }
        context.returnSuccess("Your editor session has been logged out. Use /editor to create a new link.");
    }

    private Object handleRequest(WebServiceRequest request) {
        String path = request.path();
        if (path.equals(LocalEditorConsole.PATH) || path.startsWith(LocalEditorConsole.PATH + "/"))
            return handleConsole(request);
        if (BLOCK_REFERENCE_PATH.equals(path)) return blockReference(request);
        if (LOCAL_LOGIN_PATH.equals(path)) return handleLocalLogin(request);
        if (path.equals(EDITOR_PATH) || path.equals(EDITOR_PATH + "/")) {
            Session session = requestSession(request);
            boolean noAuth = isNoAuthRequest(request);
            if (session == null) {
                if ("GET".equalsIgnoreCase(request.method()) && localAccessAllowed(request)) {
                    return response(new EditorWebResponse(200, "text/html; charset=utf-8", LOCAL_LOGIN_PAGE),
                        Map.of("X-Frame-Options", "DENY"));
                }
                return response(new EditorWebResponse(403, "text/plain; charset=utf-8",
                    "none".equals(localAccess.type()) ? "Open the editor using its configured address."
                        : "Open your private editor link to sign in."));
            }
            return "GET".equalsIgnoreCase(request.method())
                ? response(new EditorWebResponse(200, "text/html; charset=utf-8",
                    canUseConsole(request)
                        ? WebPageComponents.editorPage(false, noAuth, true, plugin.getPluginMeta().getVersion())
                        : session == OPEN_PREVIEW ? previewPage : noAuth ? noAuthPage : editorPage),
                    session == OPEN_PREVIEW || noAuth ? Map.of("X-Frame-Options", "DENY") : Map.of())
                : response(new EditorWebResponse(405, "text/plain; charset=utf-8", "Method not allowed"));
        }
        if (!path.startsWith(EDITOR_PATH + "/")) {
            return response(new EditorWebResponse(404, "text/plain; charset=utf-8", "Not found"));
        }
        String tail = path.substring((EDITOR_PATH + "/").length());
        String[] parts = tail.split("/", -1);
        if (parts.length == 0 || parts[0].isBlank()) {
            return response(new EditorWebResponse(404, "text/plain; charset=utf-8", "Open a private editor link."));
        }

        if (!"api".equalsIgnoreCase(parts[0])) {
            if (parts.length > 1 && !(parts.length == 2 && parts[1].isBlank())) {
                return response(new EditorWebResponse(404, "text/plain; charset=utf-8", "Not found"));
            }
            Session loginSession = validSession(parts[0]);
            if (loginSession == null || loginSession.local()) return response(new EditorWebResponse(403, "text/plain; charset=utf-8", "Not permitted"));
            return "GET".equalsIgnoreCase(request.method())
                ? redirectToCleanEditor(request, parts[0])
                : response(new EditorWebResponse(405, "text/plain; charset=utf-8", "Method not allowed"));
        }

        String token = cookieToken(request);
        Session session = requestSession(request);
        if (session == null) return response(new EditorWebResponse(403, "text/plain; charset=utf-8", "Not permitted"));

        if (parts.length == 0 || !"api".equalsIgnoreCase(parts[0])) {
            return response(new EditorWebResponse(404, "text/plain; charset=utf-8", "Not found"));
        }

        if (!matchesEditorVersion(request)) {
            return response(new EditorWebResponse(409, "text/plain; charset=utf-8",
                "The editor was updated. Reload this page before continuing."));
        }

        if (parts.length == 2 && "revision".equals(parts[1])) {
            if (!"GET".equalsIgnoreCase(request.method()))
                return response(new EditorWebResponse(405, "text/plain; charset=utf-8", "Method not allowed"));
            // An opaque signal only. All actual page data still goes through the module permission check.
            return response(jsonResponse(200, Map.of("revision", configRevisionEpoch + ":" + configRevision.get())),
                Map.of("Cache-Control", "no-store"));
        }

        int moduleIndex = 1;
        if (parts.length == moduleIndex + 1 && "modules".equalsIgnoreCase(parts[moduleIndex])) {
            return response(jsonResponse(200, visibleModules(session)));
        }

        int relativePathIndex = moduleIndex + 1;
        if (parts.length <= relativePathIndex) {
            return response(new EditorWebResponse(404, "text/plain; charset=utf-8", "Module required"));
        }
        String moduleId = normalizeModuleId(parts[moduleIndex]);
        if (!session.modules().contains(moduleId))
            return response(new EditorWebResponse(403, "text/plain; charset=utf-8", "This editor is not available in this link"));
        EditorWebModule module = modules.get(moduleId);
        if (module == null) return response(new EditorWebResponse(404, "text/plain; charset=utf-8", "Editor module not found"));
        String relativePath = "/" + String.join("/", java.util.Arrays.copyOfRange(parts, relativePathIndex, parts.length));
        EditorWebContext context = new EditorWebContext(isNoAuthRequest(request) ? "local-no-auth" : session == OPEN_PREVIEW ? "local-preview" : token,
            session.writable().contains(moduleId), session.writable());
        try {
            if (PlayerScriptEditor.ID.equals(moduleId)) {
                return onServerThread(() -> {
                    if (!canManagePlayerScriptsOnServerThread(session))
                        return response(new EditorWebResponse(403, "text/plain; charset=utf-8",
                            "Sign in with a private player link and stay online to manage player scripts."));
                    if ("/view".equals(relativePath) && "GET".equalsIgnoreCase(request.method()))
                        return response(jsonResponse(200, module.view(context, request).toMap()));
                    return response(module.handle(context, relativePath, request));
                });
            }
            if ("/view".equals(relativePath) && "GET".equalsIgnoreCase(request.method())) {
                WebView view = onServerThread(() -> module.view(context, request));
                return response(jsonResponse(200, view.toMap()));
            }
            EditorWebResponse result = onServerThread(() -> module.handle(context, relativePath, request));
            return response(result);
        } catch (Exception exception) {
            String detail = exception.getMessage() == null || exception.getMessage().isBlank()
                ? exception.getClass().getSimpleName() : exception.getMessage();
            plugin.getLogger().log(Level.SEVERE, "[editor-web] Module '" + moduleId + "' failed while handling "
                + request.method() + " " + relativePath + ".", exception);
            return response(new EditorWebResponse(500, "text/plain; charset=utf-8",
                module.title() + " editor failed: " + detail));
        }
    }

    private Object blockReference(WebServiceRequest request) {
        if (!"GET".equalsIgnoreCase(request.method()))
            return response(new EditorWebResponse(405, "text/plain; charset=utf-8", "Method not allowed"), Map.of("Allow", "GET"));
        if (requestSession(request) == null)
            return response(new EditorWebResponse(403, "text/plain; charset=utf-8", "Open the editor and sign in to view the block reference."));
        try {
            return onServerThread(() -> {
                var scripts = api.rules().scriptBlocks();
                var fields = ScriptBlockReference.itemAndMobProfiles(scripts);
                fields.put("World", ScopeScriptBlocks.workspace(api, ScopeScriptBlocks.WORLD,
                    new ScriptContext("minecraft:world", "reference", Set.of("world")), List.of()));
                fields.put("Server", ScopeScriptBlocks.workspace(api, ScopeScriptBlocks.SERVER,
                    new ScriptContext("minecraft:server", "reference", Set.of()), List.of()));
                fields.put("Player", ScopeScriptBlocks.workspace(api, ScopeScriptBlocks.PLAYER,
                    new ScriptContext("minecraft:player", "reference",
                        Set.of("player", "block", "mob", "location", "from", "to")), List.of()));
                var citizens = ScriptBlockReference.citizens(scripts);
                if (citizens != null) fields.put("Citizens NPC", citizens);
                Map<String, Map<String, String>> profiles = new LinkedHashMap<>();
                fields.forEach((name, field) -> profiles.put(name, field.attributes()));
                return response(new EditorWebResponse(200, "text/html; charset=utf-8",
                    WebPageComponents.blockReferencePage(GSON.toJson(profiles))), Map.of("X-Frame-Options", "DENY"));
            });
        } catch (Exception exception) {
            plugin.getLogger().log(Level.WARNING, "Could not open the ScriptBlocks reference.", exception);
            return response(new EditorWebResponse(500, "text/plain; charset=utf-8", "The ScriptBlocks reference could not open."));
        }
    }

    private boolean consoleAvailable(WebServiceRequest request) {
        WebServiceImpl web = plugin.web();
        return consoleEnabled && web != null && directLocalTransport(request, web.localEditorOrigin());
    }

    private boolean canUseConsole(WebServiceRequest request) {
        if (!consoleAvailable(request)) return false;
        String mode = localAccess.type();
        Session session = validSession(cookieToken(request));
        boolean code = session != null && session.local();
        if (!"link".equals(mode)) return LocalEditorConsole.allows(mode,code,false);
        if (session == null || session.playerId() == null || session.local()) return false;
        try {
            return onServerThread(() -> {
                Player player = Bukkit.getPlayer(session.playerId());
                return LocalEditorConsole.allows(mode,false,player != null && player.hasPermission(LocalEditorConsole.PERMISSION));
            });
        } catch (Exception ignored) {
            return false;
        }
    }

    private Object handleConsole(WebServiceRequest request) {
        if (!consoleAvailable(request)) return consoleResponse(404, "Not found");
        if (!canUseConsole(request)) return consoleResponse(403, "Sign in to the editor with console access.");
        if (LocalEditorConsole.PATH.equals(request.path()) && "GET".equals(request.method())) {
            String fetchSite = request.firstHeader("Sec-Fetch-Site");
            if (!directLocalRequest(request) || (fetchSite != null && !Set.of("none", "same-origin").contains(fetchSite)))
                return consoleResponse(403,"Open the console from the local editor.");
            return response(new EditorWebResponse(200, "text/html; charset=utf-8", WebPageComponents.consolePage()), consoleHeaders());
        }
        if (!LocalEditorConsole.permitsAction(request, plugin.web().localEditorOrigin()))
            return consoleResponse(403, "Browser request rejected. Open the console from the local editor.");
        if ((LocalEditorConsole.PATH + "/log").equals(request.path())) {
            try {
                return consoleResponse(200, LocalEditorConsole.tail(java.nio.file.Path.of("logs", "latest.log")));
            } catch (IOException ignored) {
                return consoleResponse(503, "The server log is not available.");
            }
        }
        if (!(LocalEditorConsole.PATH + "/command").equals(request.path())) return consoleResponse(404, "Not found");
        String command = LocalEditorConsole.command(request);
        if (command.isEmpty()) return consoleResponse(400, "Enter one Minecraft command on a single line.");
        if (!consoleBusy.compareAndSet(false, true)) return consoleResponse(429, "A console command is still running.");
        try {
            // Dispatch on the game thread as Minecraft's console. This never invokes an OS shell.
            boolean handled = onServerThread(() -> {
                if (!canUseConsole(request)) return false;
                String label = command.split("\\s+", 2)[0];
                plugin.getLogger().info("[web-console] Dispatched command: " + label);
                return Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
            });
            return consoleResponse(handled ? 200 : 400, handled ? "Command sent." : "Minecraft did not handle that command.");
        } catch (Exception ignored) {
            return consoleResponse(503, "Could not confirm the command. Check the log before retrying.");
        } finally {
            consoleBusy.set(false);
        }
    }

    private static Map<String, String> consoleHeaders() {
        return Map.of("X-Frame-Options", "DENY", "Referrer-Policy", "same-origin",
            "Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; frame-ancestors 'none'; form-action 'none'; base-uri 'none'");
    }

    private static Object consoleResponse(int status, String body) {
        return response(new EditorWebResponse(status,"text/plain; charset=utf-8",body),consoleHeaders());
    }

    private Session requestSession(WebServiceRequest request) {
        if (isNoAuthRequest(request)) {
            Set<String> allModules = Set.copyOf(modules.keySet());
            return new Session(Long.MAX_VALUE, null, allModules, allModules, true);
        }
        Session session = validSession(cookieToken(request));
        if (session != null && (!session.local() || localAccessAllowed(request))) return session;
        if ("open".equals(localAccess.type()) && "GET".equalsIgnoreCase(request.method())
            && isPreviewPath(request.path()) && directLocalRequest(request)) return OPEN_PREVIEW;
        return null;
    }

    private boolean isNoAuthRequest(WebServiceRequest request) {
        if (!"none".equals(localAccess.type())) return false;
        var web = plugin.web();
        return web != null && NoLoginEditorAccess.permits(request, web.editorListener(),
            web.configuredEditorUrl(), WebPageComponents.editorVersion());
    }

    static boolean matchesEditorVersion(WebServiceRequest request) {
        String received = request.firstHeader("X-STEMCraft-Editor-Version");
        if (received == null) {
            // Keep the authenticated API usable by non-browser clients. Browser
            // tabs must identify the frontend that will render or write the data.
            return request.firstHeader("Sec-Fetch-Site") == null;
        }
        return WebPageComponents.editorVersion().equals(received);
    }

    private static boolean isPreviewPath(String path) {
        if (EDITOR_PATH.equals(path) || (EDITOR_PATH + "/").equals(path)
            || BLOCK_REFERENCE_PATH.equals(path) || (EDITOR_PATH + "/api/modules").equals(path)) return true;
        return OPEN_PREVIEW.modules().stream().anyMatch(id -> (EDITOR_PATH + "/api/" + id + "/view").equals(path));
    }

    private boolean directLocalRequest(WebServiceRequest request) {
        WebServiceImpl web = plugin.web();
        return web != null && permitsLocalRequest(request, web.localEditorOrigin());
    }

    private boolean localAccessAllowed(WebServiceRequest request) {
        return "code".equals(localAccess.type()) && directLocalRequest(request);
    }

    static boolean directLocalTransport(WebServiceRequest request, String origin) {
        return origin.startsWith("http://127.0.0.1:") && request.remoteAddress().startsWith("/127.0.0.1:")
            && origin.substring("http://".length()).equals(request.firstHeader("Host"))
            && request.headers().keySet().stream().map(name -> name.toLowerCase(java.util.Locale.ROOT))
                .noneMatch(name -> name.equals("forwarded") || name.equals("via") || name.startsWith("x-forwarded-"));
    }

    static boolean permitsLocalRequest(WebServiceRequest request, String origin) {
        if (!directLocalTransport(request,origin)) return false;
        String suppliedOrigin = request.firstHeader("Origin");
        if ("GET".equalsIgnoreCase(request.method())) return suppliedOrigin == null || origin.equals(suppliedOrigin);
        return origin.equals(suppliedOrigin);
    }

    private Object handleLocalLogin(WebServiceRequest request) {
        if (!localAccessAllowed(request) || !"POST".equalsIgnoreCase(request.method())) {
            return response(new EditorWebResponse(403, "text/plain; charset=utf-8", "Not permitted"));
        }
        String expected = localAccess.code();
        String form = request.bodyAsString();
        String type = request.firstHeader("Content-Type");
        if (type == null || !type.split(";", 2)[0].trim().equalsIgnoreCase("application/x-www-form-urlencoded")
            || form.length() > 160 || !form.startsWith("code=")) {
            return response(new EditorWebResponse(400, "text/plain; charset=utf-8", "Invalid local editor sign-in."));
        }
        String supplied;
        try {
            supplied = URLDecoder.decode(form.substring(5), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException badEncoding) {
            supplied = "";
        }
        if (expected.isEmpty() || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
            supplied.getBytes(StandardCharsets.UTF_8))) {
            return response(new EditorWebResponse(403, "text/html; charset=utf-8",
                LOCAL_LOGIN_PAGE.replace("Facilitator access on this computer only.", "Code not accepted. Try again.")),
                Map.of("X-Frame-Options", "DENY"));
        }
        Set<String> visible = LOCAL_MODULES.stream().filter(modules::containsKey).collect(Collectors.toUnmodifiableSet());
        String token = newToken();
        sessions.put(token, new Session(System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(LOCAL_SESSION_SECONDS),
            null, visible, visible, true));
        return response(new EditorWebResponse(303, "text/plain; charset=utf-8", "Local editor session established."),
            Map.of("Location", EDITOR_PATH, "Set-Cookie", SESSION_COOKIE_NAME + "=" + token + "; Path=" + EDITOR_PATH
                + "; Max-Age=" + LOCAL_SESSION_SECONDS + "; HttpOnly; SameSite=Strict"));
    }

    /** Streams ConfigService events to authenticated editor tabs without owning a watcher. */
    private boolean handleConfigStream(WebServiceRequest request, WebServiceStream stream) throws IOException {
        if (!"GET".equalsIgnoreCase(request.method())) return false;
        String path = request.path();
        if (!path.startsWith(EDITOR_PATH + "/")) return false;
        String[] parts = path.substring((EDITOR_PATH + "/").length()).split("/", -1);
        if (parts.length != 2 || !"api".equalsIgnoreCase(parts[0]) || !"events".equalsIgnoreCase(parts[1])) return false;
        String token = cookieToken(request);
        Session session = requestSession(request);
        if (session == null) return false;

        EditorEventClient client = new EditorEventClient();
        configEventClients.add(client);
        try {
            stream.send("ready", "{}");
            while (stream.isOpen() && validSession(token) != null) {
                String payload = client.events.poll(20L, TimeUnit.SECONDS);
                if (payload == null) stream.send("keepalive", "{}");
                else stream.send("config.change", session.local() ? "{}" : payload);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } finally {
            configEventClients.remove(client);
        }
        return true;
    }

    private void publishConfigChange(ConfigChangeEvent event) {
        // A config event is only a refresh signal. The global stream must not expose
        // paths, old values, or new values from config files outside the session's modules.
        configRevision.incrementAndGet();
        for (EditorEventClient client : configEventClients) client.offer("{}");
    }

    private static boolean canManagePlayerScriptsOnServerThread(Session session) {
        if (!session.writable().contains(PlayerScriptEditor.ID)) return false;
        // requestSession already checked the explicit no-login or local-code policy.
        UUID playerId = session.playerId();
        return PlayerScriptEditor.allows(session.local(), playerId, playerId == null ? null : Bukkit.getPlayer(playerId));
    }

    private boolean hasPlayerScriptAccess(Session session) {
        if (!session.writable().contains(PlayerScriptEditor.ID)) return false;
        if (session.local()) return true;
        try { return onServerThread(() -> canManagePlayerScriptsOnServerThread(session)); }
        catch (Exception unavailable) { return false; }
    }

    private List<Map<String, Object>> visibleModules(Session session) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (String id : session.modules()) {
            if (PlayerScriptEditor.ID.equals(id) && !hasPlayerScriptAccess(session)) continue;
            EditorWebModule module = modules.get(id);
            if (module == null) continue;
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("id", id);
            if ("components".equals(id) || "scope-scripts".equals(id)) value.put("hiddenFromNavigation", true);
            value.put("title", module.title());
            value.put("icon", module.icon());
            value.put("description", module.description());
            value.put("writable", session.writable().contains(id));
            result.add(value);
        }
        result.sort(java.util.Comparator.comparing(value -> String.valueOf(value.get("title")), String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    private Session validSession(String token) {
        cleanupSessions();
        Session session = sessions.get(token);
        return session != null && session.expiresAt() >= System.currentTimeMillis() ? session : null;
    }

    private void cleanupSessions() {
        long now = System.currentTimeMillis();
        sessions.entrySet().removeIf(entry -> entry.getValue().expiresAt() < now);
    }

    private String createPlayerSession(UUID playerId, Set<String> visible, Set<String> writable) {
        PersistentSession existing = playerSessions.get(playerId);
        String token = existing == null ? newToken() : existing.token();
        PersistentSession updated = new PersistentSession(token, Set.copyOf(visible), Set.copyOf(writable));
        playerSessions.put(playerId, updated);
        sessions.put(token, new Session(Long.MAX_VALUE, playerId, updated.modules(), updated.writable()));
        savePersistentSessions();
        return editorUrl(token);
    }

    private boolean revokePlayerSession(UUID playerId) {
        PersistentSession removed = playerSessions.remove(playerId);
        if (removed == null) return false;
        sessions.remove(removed.token());
        savePersistentSessions();
        return true;
    }

    private String newToken() {
        String token;
        do {
            byte[] bytes = new byte[24];
            SECURE_RANDOM.nextBytes(bytes);
            token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        } while (sessions.containsKey(token));
        return token;
    }

    private String editorUrl(String token) {
        return api.web().getPublicUrl() + EDITOR_PATH + "/" + token;
    }

    private void loadPersistentSessions() {
        if (!sessionFile.isFile()) return;
        YamlConfiguration config = YamlConfiguration.loadConfiguration(sessionFile);
        ConfigurationSection players = config.getConfigurationSection("players");
        if (players == null) return;
        for (String rawId : players.getKeys(false)) {
            UUID playerId;
            try {
                playerId = UUID.fromString(rawId);
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            String path = "players." + rawId;
            String token = config.getString(path + ".token", "");
            if (!isToken(token)) continue;
            Set<String> storedVisible = storedModules(config.getStringList(path + ".modules"));
            Set<String> writable = storedModules(config.getStringList(path + ".writable"));
            if (storedVisible.isEmpty()) continue;
            Set<String> visible = new java.util.LinkedHashSet<>(storedVisible);
            visible.add("components");
            PersistentSession persistent = new PersistentSession(token, Set.copyOf(visible), writable);
            playerSessions.put(playerId, persistent);
            sessions.put(token, new Session(Long.MAX_VALUE, playerId, persistent.modules(), writable));
        }
    }

    private void savePersistentSessions() {
        YamlConfiguration config = new YamlConfiguration();
        playerSessions.forEach((playerId, session) -> {
            String path = "players." + playerId;
            config.set(path + ".token", session.token());
            config.set(path + ".modules", session.modules().stream().sorted().toList());
            config.set(path + ".writable", session.writable().stream().sorted().toList());
        });
        try {
            File parent = sessionFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                plugin.getLogger().warning("Could not create the editor session directory.");
                return;
            }
            config.save(sessionFile);
        } catch (IOException exception) {
            plugin.getLogger().warning("Could not save editor sessions: " + exception.getMessage());
        }
    }

    private static Set<String> storedModules(List<String> values) {
        Set<String> result = new java.util.LinkedHashSet<>();
        for (String value : values) {
            try {
                result.add(normalizeModuleId(value));
            } catch (IllegalArgumentException ignored) {
                // Ignore invalid module IDs from a manually edited session file.
            }
        }
        return Set.copyOf(result);
    }

    private static boolean isToken(String token) {
        return token != null && token.length() >= 24 && token.matches("[A-Za-z0-9_-]+");
    }

    private static final class EditorEventClient {
        private final BlockingQueue<String> events = new LinkedBlockingQueue<>(64);

        private void offer(String payload) {
            if (!events.offer(payload)) {
                events.poll();
                events.offer(payload);
            }
        }
    }

    private static boolean hasPermission(CommandSender sender, String permission) {
        return permission == null || permission.isBlank() || sender.hasPermission(permission);
    }

    private static String normalizeModuleId(String id) {
        if (id == null || !id.trim().matches("[A-Za-z0-9][A-Za-z0-9_-]*"))
            throw new IllegalArgumentException("Invalid editor module ID");
        return id.trim().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
    }

    private Map<String, Object> redirectToCleanEditor(WebServiceRequest request, String token) {
        return response(new EditorWebResponse(303, "text/plain; charset=utf-8", "Editor session established."),
            Map.of(
                "Location", EDITOR_PATH,
                "Set-Cookie", sessionCookie(request, token)
            ));
    }

    private String sessionCookie(WebServiceRequest request, String token) {
        StringBuilder cookie = new StringBuilder(SESSION_COOKIE_NAME)
            .append('=').append(token)
            .append("; Path=").append(EDITOR_PATH)
            .append("; Max-Age=").append(SESSION_COOKIE_MAX_AGE_SECONDS)
            .append("; HttpOnly; SameSite=Lax");
        if (isSecureRequest(request)) cookie.append("; Secure");
        return cookie.toString();
    }

    private boolean isSecureRequest(WebServiceRequest request) {
        String forwarded = request.firstHeader("X-Forwarded-Proto");
        if (forwarded != null && forwarded.toLowerCase(java.util.Locale.ROOT).startsWith("https")) return true;
        if (request.uri().toLowerCase(java.util.Locale.ROOT).startsWith("https://")) return true;
        try {
            return api.web().getPublicUrl().toLowerCase(java.util.Locale.ROOT).startsWith("https://");
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static String cookieToken(WebServiceRequest request) {
        String cookieHeader = request.firstHeader("Cookie");
        if (cookieHeader == null) return "";
        for (String part : cookieHeader.split(";")) {
            String[] pair = part.trim().split("=", 2);
            if (pair.length == 2 && SESSION_COOKIE_NAME.equals(pair[0].trim())) {
                String token = pair[1].trim();
                return isToken(token) ? token : "";
            }
        }
        return "";
    }

    private static Map<String, Object> response(EditorWebResponse result) {
        return response(result, Map.of());
    }

    private static Map<String, Object> response(EditorWebResponse result, Map<String, String> additionalHeaders) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("responseCode", result.status());
        response.put("contentType", result.contentType());
        response.put("body", result.body());
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Cache-Control", "no-store");
        headers.put("X-STEMCraft-Editor-Version", WebPageComponents.editorVersion());
        headers.put("X-Content-Type-Options", "nosniff");
        headers.put("Content-Security-Policy", "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self' data:");
        headers.putAll(additionalHeaders);
        response.put("headers", headers);
        return response;
    }

    private static EditorWebResponse jsonResponse(int status, Object value) {
        return new EditorWebResponse(status, "application/json; charset=utf-8", GSON.toJson(value));
    }

    private <T> T onServerThread(Callable<T> task) throws Exception {
        if (Bukkit.isPrimaryThread()) return task.call();
        return Bukkit.getScheduler().callSyncMethod(plugin, task).get(10, TimeUnit.SECONDS);
    }

    private record Session(long expiresAt, UUID playerId, Set<String> modules, Set<String> writable, boolean local) {
        private Session(long expiresAt, UUID playerId, Set<String> modules, Set<String> writable) {
            this(expiresAt, playerId, modules, writable, false);
        }
    }
    private record PersistentSession(String token, Set<String> modules, Set<String> writable) { }
}

/*
 * STEMCraft - Minecraft Plugin
 * Copyright (C) 2026 James Collins
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package dev.stemcraft.service.web;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared server-owned page components.
 *
 * <p>Pages are assembled from components here so the web service does not
 * depend on checked-in HTML documents.  Feature services provide data and
 * component definitions, while this class owns the common document shell.</p>
 */
public final class WebPageComponents {
    private WebPageComponents() { }

    public static final List<String> VERSIONED_EDITOR_ASSETS = List.of("editor.js", "editor.css", "site.css", "rules-editor.js",
        "rules-editor.css", "block-reference.js", "block-reference.css", "logo-wide.png", "logo-square.png", "console.js", "console.css", "vendor/blockly/blockly_compressed.js", "vendor/blockly/en.js");
    private static final String EDITOR_VERSION = hashEditorAssets();

    public static String editorVersion() {
        return EDITOR_VERSION;
    }

    private static String hashEditorAssets() {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String name : VERSIONED_EDITOR_ASSETS) {
                try (var asset = WebPageComponents.class.getResourceAsStream("/www/assets/" + name)) {
                    if (asset == null) throw new IOException("Missing editor asset: " + name);
                    digest.update(asset.readAllBytes());
                }
            }
            return HexFormat.of().formatHex(digest.digest()).substring(0, 20);
        } catch (IOException | NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Could not version the bundled editor assets", exception);
        }
    }

    private static String editorAsset(String name) {
        return "/assets/" + name + "?v=" + EDITOR_VERSION;
    }

    public static @NotNull String landingPage(@NotNull String javaAddress,
                                               @NotNull String bedrockAddress,
                                               @NotNull String aboutUrl,
                                               @NotNull String discordUrl) {
        Node navigation = node("nav").attr("class", "landing-nav").attr("aria-label", "STEMCraft navigation");
        if (!aboutUrl.isBlank()) navigation.child(link(aboutUrl, "About STEMCraft"));
        if (!discordUrl.isBlank()) navigation.child(link(discordUrl, "Discord"));

        Node connectionGrid = node("div").attr("class", "connection-grid");
        if (!javaAddress.isBlank()) connectionGrid.child(connectionCard(
            "Java Edition", javaAddress, "Use this address in Minecraft Java Edition.",
            "M4 7h16v10H4zM8 4v3M16 4v3M8 12h.01M12 12h.01M16 12h.01M8 15h.01M12 15h.01M16 15h.01"));
        if (!bedrockAddress.isBlank()) connectionGrid.child(connectionCard(
            "Bedrock Edition", bedrockAddress, "Use this address on Minecraft Bedrock.",
            "m12 3 8 4.5v9L12 21l-8-4.5v-9L12 3ZM4 7.5 12 12l8-4.5M12 12v9"));
        if (javaAddress.isBlank() && bedrockAddress.isBlank()) {
            connectionGrid.child(node("p").attr("class", "landing-unconfigured")
                .text("Connection details are not configured for this web service."));
        }

        Node landingActions = node("div").attr("class", "landing-actions")
            .child(node("a").attr("class", "landing-button primary").attr("href", "#connect").text("Join the server"));
        if (!aboutUrl.isBlank()) landingActions.child(link(aboutUrl, "Read the join guide", "landing-button"));
        Node hero = node("section").attr("class", "landing-hero").attr("aria-labelledby", "welcome-title")
            .child(node("p").attr("class", "eyebrow").text("STEMMechanics · Minecraft"))
            .child(node("h1").attr("id", "welcome-title").text("Build. Experiment. Create."))
            .child(node("p").attr("class", "landing-intro").text(
                "Keep building between workshops in STEMCraft — a shared Minecraft world for curious makers, creative projects and new adventures."))
            .child(landingActions);
        Node connect = node("section").attr("class", "landing-connect").attr("id", "connect").attr("aria-labelledby", "connect-title")
            .child(node("div").attr("class", "section-heading")
                .child(node("div")
                    .child(node("p").attr("class", "eyebrow").text("Connection details"))
                    .child(node("h2").attr("id", "connect-title").text("Join STEMCraft"))))
            .child(connectionGrid);
        Node landingLinks = node("nav").attr("class", "landing-links").attr("aria-label", "STEMCraft links")
            .child(node("a").attr("href", "/status").text("Server status"));
        if (!aboutUrl.isBlank()) landingLinks.child(link(aboutUrl, "Server information"));
        if (!discordUrl.isBlank()) landingLinks.child(link(discordUrl, "Discord"));
        Node footer = node("footer").attr("class", "landing-footer")
            .child(node("p").text("Build something brilliant."))
            .child(landingLinks);
        Node main = node("main").attr("class", "landing-shell")
            .child(node("header").attr("class", "landing-header")
                .child(node("a").attr("class", "landing-brand").attr("href", "/")
                    .attr("aria-label", "STEMCraft home")
                    .child(node("img").attr("src", "/assets/logo.png").attr("alt", "STEMCraft")))
                .child(navigation))
            .child(node("div").attr("class", "landing-grid").child(hero).child(connect))
            .child(footer);
        Node document = node("html").attr("lang", "en")
            .child(head("STEMCraft", true))
            .child(node("body").attr("class", "landing-page")
                .child(node("picture").attr("class", "landing-background").attr("aria-hidden", "true")
                    .child(node("source").attr("srcset", "/assets/background.webp").attr("type", "image/webp"))
                    .child(node("img").attr("src", "/assets/background.png").attr("alt", "")))
                .child(main));
        return "<!doctype html>\n" + document.render();
    }

    public static @NotNull String consolePage() {
        return """
            <!doctype html><html lang="en"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>STEMCraft server console</title>
            <link rel="stylesheet" href="%s">
            <script src="%s" defer></script></head>
            <body><main><a href="/editor">Back to the editor</a><h1>STEMCraft server console</h1>
            <p id="status" role="status">Connecting…</p>
            <section id="console" hidden>
            <h2>Recent server output</h2>
            <pre id="log" tabindex="0" aria-label="Recent server output"></pre>
            <form id="run"><label for="command">Minecraft command</label>
            <div class="row"><input id="command" type="text" maxlength="1024" autocomplete="off" spellcheck="false" required>
            <button>Send</button></div></form></section></main></body></html>
            """.formatted(editorAsset("console.css"),editorAsset("console.js"));
    }

    public static @NotNull String editorPage() {
        return editorPage(false);
    }

    public static @NotNull String editorPage(boolean preview) {
        return editorPage(preview, false);
    }

    public static @NotNull String editorPage(boolean preview, boolean noAuth) {
        return editorPage(preview, noAuth, false);
    }

    public static @NotNull String editorPage(boolean preview, boolean noAuth, boolean console) {
        return editorPage(preview, noAuth, console, "");
    }

    public static @NotNull String editorPage(boolean preview, boolean noAuth, boolean console,
                                             @NotNull String pluginVersion) {
        String sidebarCollapse = "M4 5h16v14H4z M9 5v14m7-10-3 3 3 3";
        String sidebarExpand = "M4 5h16v14H4z M9 5v14m4-10 3 3-3 3";
        Node navigation = node("nav").attr("id", "moduleNav").attr("class", "module-nav").attr("aria-label", "Editor pages")
            .child(node("div").attr("id", "moduleNavGroups").attr("class", "module-nav-groups"));
        Node sidebar = node("aside").attr("id", "editorSidebar").attr("class", "sidebar")
            .child(node("div").attr("class", "sidebar-brand")
                .child(node("a").attr("class", "sidebar-logo-link").attr("href", "/")
                    .attr("aria-label", "STEMCraft home")
                    .child(node("img").attr("class", "sidebar-logo").attr("src", editorAsset("logo-wide.png")).attr("alt", ""))
                    .child(node("img").attr("class", "sidebar-square-logo")
                        .attr("src", editorAsset("logo-square.png")).attr("width", "40").attr("height", "40").attr("alt", ""))))
            .child(navigation);
        if (console) navigation.child(node("a").attr("class", "module-nav-link sidebar-console").attr("href", "/editor/console")
            .attr("target", "_blank").attr("rel", "noopener noreferrer").attr("aria-label", "Server console").attr("title", "Server console")
            .child(node("span").attr("class", "module-icon").attr("aria-hidden", "true")
                .child(node("svg").attr("class", "ui-icon module-icon-svg").attr("viewBox", "0 0 24 24").attr("focusable", "false")
                    .child(node("path").attr("d", "M4 5h16v14H4z M7 9l3 3-3 3m6 0h4"))))
            .child(node("span").text("Server console")));
        Node sidebarTools = node("div").attr("class", "sidebar-tools").attr("role", "group").attr("aria-label", "Sidebar controls")
            .child(iconButton("sidebarRailToggle", "Collapse editor menu", sidebarCollapse, "sidebar-rail-toggle"))
            .child(iconButton("sidebarClose", "Close editor menu", sidebarCollapse, "sidebar-close"));
        Node mobileMenu = node("div").attr("class", "sidebar-mobile-tools")
            .child(iconButton("sidebarToggle", "Open editor menu", sidebarExpand, "sidebar-toggle"));
        if (!pluginVersion.isBlank()) sidebarTools.child(sidebarVersion(pluginVersion));
        sidebar.child(sidebarTools);
        Node workspace = node("section").attr("id", "workspace").attr("class", "workspace")
            .child(node("div").attr("class", "loading").attr("role", "status")
                .child(node("span").attr("class", "loading-spinner").attr("aria-hidden", "true"))
                .child(node("span").text("Loading editor…")));
        Node main = node("main").attr("class", "main")
            .child(node("header").attr("class", "topbar")
                .child(node("div").attr("class", "topbar-leading")
                    .child(node("div").attr("id", "topbarBack").attr("hidden", "hidden")))
                .child(node("div").attr("class", "topbar-content")
                    .child(node("h1").attr("id", "pageTitle").attr("tabindex", "-1").text("STEMCraft Editor")))
                .child(node("div").attr("id", "topbarActions").attr("class", "topbar-actions")));
        if (preview) main.child(node("p").attr("class", "notice show").text("Local preview. Changes cannot be saved."));
        main.child(workspace);
        Node app = node("div").attr("class", "app editor-shell")
            .child(sidebar)
            .child(node("div").attr("id", "sidebarBackdrop").attr("class", "backdrop").attr("aria-hidden", "true"))
            .child(main)
            .child(mobileMenu);
        Node document = node("html").attr("lang", "en")
            .child(head("STEMCraft Editor", false, false)
                .child(node("link").attr("rel", "stylesheet").attr("href", editorAsset("editor.css")))
                .child(node("link").attr("rel", "stylesheet").attr("href", editorAsset("site.css")))
                .child(node("link").attr("rel", "stylesheet").attr("href", editorAsset("rules-editor.css"))))
            .child(node("body").attr("class", "editor-page").attr("data-editor-version", EDITOR_VERSION)
                .attr("data-editor-preview", preview ? "true" : null)
                .child(app)
                .child(node("div").attr("id", "editorToasts").attr("class", "editor-toasts")
                    .attr("role", "region").attr("aria-label", "Notifications"))
                .child(node("div").attr("id", "editorToastStatus").attr("class", "editor-toast-live")
                    .attr("role", "status").attr("aria-live", "polite").attr("aria-atomic", "true"))
                .child(node("div").attr("id", "editorToastAlert").attr("class", "editor-toast-live")
                    .attr("role", "alert").attr("aria-atomic", "true"))
                .child(node("dialog").attr("id", "editor-dialog").attr("class", "editor-dialog")
                    .attr("aria-labelledby", "editor-dialog-title"))
                .child(node("script").attr("src", editorAsset("vendor/blockly/blockly_compressed.js")).attr("defer", "defer"))
                .child(node("script").attr("src", editorAsset("vendor/blockly/en.js")).attr("defer", "defer"))
                .child(node("script").attr("src", editorAsset("rules-editor.js")).attr("defer", "defer"))
                .child(node("script").attr("src", editorAsset("editor.js")).attr("defer", "defer")));
        return "<!doctype html>\n" + document.render();
    }

    public static @NotNull String blockReferencePage(@NotNull String profilesJson) {
        return "<!doctype html>\n" + node("html").attr("lang", "en")
            .child(head("ScriptBlocks Reference", false, false)
                .child(node("link").attr("rel", "stylesheet").attr("href", editorAsset("site.css")))
                .child(node("link").attr("rel", "stylesheet").attr("href", editorAsset("block-reference.css"))))
            .child(node("body").attr("class", "block-reference")
                .child(node("main").attr("id", "block-reference").attr("data-profiles", profilesJson)
                    .child(node("p").attr("class", "reference-eyebrow").text("STEMCraft · ScriptBlocks"))
                    .child(node("h1").text("Block reference"))
                    .child(node("p").text("Find what a block does, what fits in its slots, what it gives back and which editors can use it."))
                    .child(node("p").attr("class", "reference-tip").text("Looking for Wait? Use Control in a regular custom item, such as an emerald, under When player uses this item. It isn’t a potion, armour, sword or shield block."))
                    .child(node("div").attr("id", "reference-filters"))
                    .child(node("p").attr("id", "reference-status").attr("role", "status").text("Loading blocks…"))
                    .child(node("div").attr("id", "reference-results")))
                .child(node("script").attr("src", editorAsset("vendor/blockly/blockly_compressed.js")).attr("defer", "defer"))
                .child(node("script").attr("src", editorAsset("vendor/blockly/en.js")).attr("defer", "defer"))
                .child(node("script").attr("src", editorAsset("rules-editor.js")).attr("defer", "defer"))
                .child(node("script").attr("src", editorAsset("block-reference.js")).attr("defer", "defer")))
            .render();
    }

    private static @NotNull Node sidebarVersion(@NotNull String pluginVersion) {
        return node("span").attr("class", "sidebar-version").attr("title", "STEMCraft " + pluginVersion)
            .text(pluginVersion);
    }

    private static @NotNull Node head(@NotNull String title, boolean description) {
        return head(title, description, true);
    }

    private static @NotNull Node head(@NotNull String title, boolean description, boolean includeSiteStyles) {
        Node head = node("head")
            .child(node("meta").attr("charset", "utf-8"))
            .child(node("meta").attr("name", "viewport").attr("content", "width=device-width, initial-scale=1"));
        if (description) head.child(node("meta").attr("name", "description")
            .attr("content", "STEMCraft Minecraft server by STEMMechanics"));
        head.child(node("title").text(title));
        if (includeSiteStyles) head.child(node("link").attr("rel", "stylesheet").attr("href", "/assets/site.css"));
        return head;
    }

    private static @NotNull Node connectionCard(@NotNull String edition, @NotNull String address,
                                                 @NotNull String description, @NotNull String iconPath) {
        return node("article").attr("class", "connection-card")
            .child(node("span").attr("class", "connection-card-icon").attr("aria-hidden", "true")
                .child(node("svg").attr("viewBox", "0 0 24 24").attr("focusable", "false")
                    .child(node("path").attr("d", iconPath))))
            .child(node("div")
                .child(node("span").attr("class", "edition-label").text(edition))
                .child(node("code").text(address))
                .child(node("p").text(description)));
    }

    private static @NotNull Node iconButton(@NotNull String id, @NotNull String label, @NotNull String path,
                                             @NotNull String extraClass) {
        String classes = "icon-button" + (extraClass.isBlank() ? "" : " " + extraClass);
        boolean toggle = !id.equals("sidebarClose");
        Node button = node("button").attr("id", id).attr("class", classes).attr("type", "button")
            .attr("aria-label", label).attr("title", label).attr("aria-expanded", toggle ? "false" : null)
            .attr("aria-controls", "editorSidebar")
            .child(node("svg").attr("class", "icon-button-svg").attr("viewBox", "0 0 24 24")
                .attr("focusable", "false").attr("aria-hidden", "true")
                .child(node("path").attr("d", path)));
        return button;
    }

    private static @NotNull Node link(@NotNull String href, @NotNull String text) {
        return link(href, text, "");
    }

    private static @NotNull Node link(@NotNull String href, @NotNull String text, @NotNull String extraClass) {
        return node("a").attr("href", href).attr("class", extraClass).text(text);
    }

    private static @NotNull Node node(@NotNull String tag) {
        return new Node(tag);
    }

    private static final class Node {
        private static final List<String> VOID_TAGS = List.of("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr");
        private final String tag;
        private final Map<String, String> attributes = new LinkedHashMap<>();
        private final List<Node> children = new java.util.ArrayList<>();
        private String text;

        private Node(@NotNull String tag) { this.tag = tag; }

        private Node attr(@NotNull String name, String value) {
            if (value != null && !value.isBlank()) attributes.put(name, value);
            return this;
        }

        private Node child(@NotNull Node child) {
            children.add(child);
            return this;
        }

        private Node text(@NotNull String value) {
            text = value;
            return this;
        }

        private String render() {
            StringBuilder output = new StringBuilder("<").append(tag);
            attributes.forEach((name, value) -> output.append(' ').append(name).append("=\"")
                .append(escape(value)).append('"'));
            output.append('>');
            if (text != null) output.append(escape(text));
            children.forEach(child -> output.append(child.render()));
            if (!VOID_TAGS.contains(tag)) output.append("</").append(tag).append('>');
            return output.toString();
        }

        private static String escape(@NotNull String value) {
            return value.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
        }
    }
}

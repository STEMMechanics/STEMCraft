package dev.stemcraft.service;

import dev.stemcraft.api.service.editor.EditorWebContext;
import dev.stemcraft.api.service.editor.EditorWebModule;
import dev.stemcraft.api.service.editor.EditorWebResponse;
import dev.stemcraft.api.service.editor.WebView;
import dev.stemcraft.api.service.editor.WebViewButton;
import dev.stemcraft.api.service.editor.WebViewComponent;
import dev.stemcraft.api.service.editor.WebViewField;
import dev.stemcraft.api.service.editor.WebViewFields;
import dev.stemcraft.api.service.editor.WebViewPanel;
import dev.stemcraft.api.service.editor.WebViewTabs;
import dev.stemcraft.api.service.web.WebServiceRequest;
import org.bukkit.Bukkit;
import org.jetbrains.annotations.NotNull;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The server profile: read-only health snapshot and pack-backed server scripts. */
final class ServerScriptEditor implements EditorWebModule {
    static final String ID = "server";
    private final ScopeScriptBlocks scopes;

    ServerScriptEditor(ScopeScriptBlocks scopes) { this.scopes = scopes; }

    @Override public @NotNull String id() { return ID; }
    @Override public @NotNull String title() { return "Server"; }
    @Override public @NotNull String icon() { return "server"; }
    @Override public @NotNull String description() { return "See server health and manage server scripts."; }
    @Override public @NotNull String readPermission() { return scopes.readPermission(); }
    @Override public @NotNull String writePermission() { return scopes.writePermission(); }

    @Override public @NotNull WebView view(@NotNull EditorWebContext context,@NotNull WebServiceRequest request) {
        boolean scripts = "scripts".equals(request.queryParam("section"));
        var tabs = tabs(scripts);
        if (scripts) {
            WebView view = scopes.serverView(context,request);
            var components = new ArrayList<WebViewComponent>(List.of(tabs));
            components.addAll(view.components());
            return new WebView(ID,view.title(),view.description(),view.writable(),components,view.state(),
                view.topbarActions(),view.sidebarItems());
        }
        double[] tps = Bukkit.getTPS();
        var fields = List.of(
            WebViewField.readOnlyText("online","Players online",Bukkit.getOnlinePlayers().size() + " / " + Bukkit.getMaxPlayers()),
            WebViewField.readOnlyText("uptime","Server uptime",uptime(ManagementFactory.getRuntimeMXBean().getUptime())),
            WebViewField.readOnlyText("tps","Ticks per second",rate(tps.length == 0 ? Double.NaN : tps[0]))
                .withHelp("One-minute average. A healthy server runs at about 20 ticks per second."));
        return new WebView(ID,title(),"A snapshot of the server when this page opened.",false,List.of(tabs,
            new WebViewPanel("Server health",1,List.of(new WebViewFields(fields,3)))));
    }

    private static WebViewTabs tabs(boolean scripts) {
        return new WebViewTabs(List.of(
            new WebViewTabs.Tab("overview","Overview",WebViewButton.navigate("overview","Overview",Map.of()),!scripts),
            new WebViewTabs.Tab("scripts","Scripts",WebViewButton.navigate("scripts","Scripts",Map.of("section","scripts")),scripts)));
    }

    static String uptime(long millis) {
        long seconds = Math.max(0,millis / 1000);
        if (seconds < 60) return seconds + "s";
        long days = seconds / 86400;
        long hours = seconds / 3600 % 24;
        long minutes = seconds / 60 % 60;
        if (days > 0) return days + "d " + hours + "h " + minutes + "m";
        return hours > 0 ? hours + "h " + minutes + "m" : minutes + "m";
    }

    static String rate(double value) {
        return Double.isFinite(value) && value >= 0 ? String.format(Locale.ROOT,"%.1f / 20",Math.min(value,20)) : "Unavailable";
    }

    @Override public @NotNull EditorWebResponse handle(@NotNull EditorWebContext context,@NotNull String path,
                                                        @NotNull WebServiceRequest request) {
        return scopes.serverHandle(context,path,request);
    }
}

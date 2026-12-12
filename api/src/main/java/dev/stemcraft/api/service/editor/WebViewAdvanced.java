package dev.stemcraft.api.service.editor;

import org.jetbrains.annotations.NotNull;
import java.util.List;
import java.util.Map;

/** Optional controls shown in a popup or inline disclosure; fields still belong to the original form. */
public record WebViewAdvanced(@NotNull String title,
                              @NotNull List<WebViewComponent> children, boolean inline) implements WebViewComponent {
    public WebViewAdvanced(@NotNull String title, @NotNull List<WebViewComponent> children) {
        this(title, children, false);
    }
    public WebViewAdvanced { children = List.copyOf(children); }
    @Override public @NotNull String type() { return "advanced"; }
    @Override public @NotNull Map<String, Object> properties() {
        return WebViewComponent.properties("title", title, "children", WebViewComponent.definitions(children), "inline", inline);
    }
}

package dev.stemcraft.api.service.editor;

import org.jetbrains.annotations.NotNull;
import java.util.List;
import java.util.Map;

/** Optional controls shown in a shared popup; fields still belong to the original form. */
public record WebViewAdvanced(@NotNull String title,
                              @NotNull List<WebViewComponent> children) implements WebViewComponent {
    public WebViewAdvanced { children = List.copyOf(children); }
    @Override public @NotNull String type() { return "advanced"; }
    @Override public @NotNull Map<String, Object> properties() {
        return WebViewComponent.properties("title", title, "children", WebViewComponent.definitions(children));
    }
}

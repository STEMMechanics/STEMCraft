package dev.stemcraft.api.service.editor;

import org.jetbrains.annotations.NotNull;
import java.util.List;
import java.util.Map;

/** A short visual menu of starting points, including a blank option if supported. */
public record WebViewStarters(@NotNull List<Starter> starters) implements WebViewComponent {
    public WebViewStarters { starters = List.copyOf(starters); }
    public record Starter(String title, String description, String icon, WebViewButton action) {}
    @Override public @NotNull String type() { return "starters"; }
    @Override public @NotNull Map<String, Object> properties() {
        return WebViewComponent.properties("starters", starters);
    }
}

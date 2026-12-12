package dev.stemcraft.api.service.rules;

import org.jetbrains.annotations.NotNull;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Immutable shape of a validated rule block. Profiles define its arguments and children. */
public record RuleBlock(@NotNull String type, @NotNull Map<String, Object> args, @NotNull List<RuleBlock> children,
                        @NotNull List<RuleBlock> otherwise) {
    public RuleBlock(String type, Map<String, Object> args, List<RuleBlock> children) {
        this(type, args, children, List.of());
    }
    public RuleBlock {
        args = Map.copyOf(args);
        children = List.copyOf(children);
        otherwise = List.copyOf(otherwise);
    }

    public int number(String id) { return ((Number) args.get(id)).intValue(); }
    public String text(String id) { return String.valueOf(args.get(id)); }

    public @NotNull Map<String, Object> serialize() {
        Map<String, Object> row = new LinkedHashMap<>(args);
        row.put("type", type);
        if (!children.isEmpty()) row.put("children", children.stream().map(RuleBlock::serialize).toList());
        if (!otherwise.isEmpty()) row.put("otherwise", otherwise.stream().map(RuleBlock::serialize).toList());
        return row;
    }
}

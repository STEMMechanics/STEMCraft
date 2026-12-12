package dev.stemcraft.service;

import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.service.editor.*;
import dev.stemcraft.minigame.MinigameEditorDefinition.Setting;

import java.util.*;

final class SettingsFields {
    private SettingsFields() {}

    static String path(String prefix, String key) { return prefix.isEmpty() ? key : prefix + "." + key; }

    static List<Setting> available(ConfigFile file, String prefix, List<Setting> settings) {
        return settings.stream().filter(s -> s.fallback() != null || file.contains(path(prefix, s.key()))).toList();
    }

    static Object read(ConfigFile file, String prefix, Setting setting) {
        String path = path(prefix, setting.key());
        if (!file.contains(path)) return setting.fallback();
        return switch (setting.kind()) {
            case INTEGER -> file.getInt(path);
            case DECIMAL -> file.getDouble(path);
            case TOGGLE -> file.getBoolean(path);
            case CHOICE, TEXT -> file.getString(path);
        };
    }

    static List<WebViewComponent> panels(ConfigFile file, String prefix, List<Setting> settings) {
        Map<String, List<WebViewField>> groups = new LinkedHashMap<>();
        for (Setting s : available(file, prefix, settings)) {
            Object value = read(file, prefix, s);
            WebViewField field = switch (s.kind()) {
                case INTEGER -> WebViewField.number(s.key(), s.label(), value.toString(), "", true,
                    Integer.toString((int)s.min()), Integer.toString((int)s.max()), "1");
                case DECIMAL -> WebViewField.number(s.key(), s.label(), value.toString(), "", true,
                    String.valueOf(s.min()), String.valueOf(s.max()), "any");
                case TOGGLE -> WebViewField.checkbox(s.key(), s.label(), Boolean.TRUE.equals(value));
                case TEXT -> new WebViewField("text", s.key(), s.label(), value.toString(), "", true, null,
                    List.of(), Map.of("maxlength", Integer.toString((int)s.max())), false);
                case CHOICE -> WebViewField.select(s.key(), s.label(), s.choices().stream()
                    .map(option -> new WebViewOption(option, option.charAt(0) + option.substring(1).toLowerCase(Locale.ROOT)))
                    .toList()).withValue(value.toString());
            };
            groups.computeIfAbsent(s.group(), ignored -> new ArrayList<>()).add(field.withHelp(s.hint()));
        }
        List<WebViewComponent> panels = new ArrayList<>();
        groups.forEach((group, fields) -> {
            if ("Advanced".equals(group)) panels.add(new WebViewAdvanced("Advanced options", List.of(new WebViewFields(fields, 2))));
            else panels.add(new WebViewPanel(group, 1, List.of(new WebViewFields(fields, 2))));
        });
        return panels;
    }

    static Map<String, Object> values(List<Setting> allowed, Map<?, ?> submitted) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (var entry : submitted.entrySet()) {
            Setting field = allowed.stream().filter(option -> option.key().equals(entry.getKey())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("That setting isn’t available here."));
            Object value = entry.getValue();
            switch (field.kind()) {
                case INTEGER, DECIMAL -> {
                    boolean whole = field.kind() == dev.stemcraft.minigame.MinigameEditorDefinition.Kind.INTEGER;
                    if (!(value instanceof Number n) || !Double.isFinite(n.doubleValue()) || n.doubleValue() < field.min()
                        || n.doubleValue() > field.max() || (whole && n.doubleValue() != n.intValue()))
                        throw new IllegalArgumentException(field.label() + ": enter " + (whole ? "a whole number" : "a number")
                            + " between " + field.min() + " and " + field.max() + ".");
                    if (whole) result.put(field.key(), n.intValue());
                    else result.put(field.key(), n.doubleValue());
                }
                case TOGGLE -> {
                    if (!(value instanceof Boolean)) throw new IllegalArgumentException(field.label() + ": choose on or off.");
                    result.put(field.key(), value);
                }
                case TEXT -> {
                    if (!(value instanceof String text) || text.isBlank() || text.length() > field.max()
                        || text.chars().anyMatch(Character::isISOControl))
                        throw new IllegalArgumentException(field.label() + ": enter a name up to " + (int)field.max() + " characters.");
                    result.put(field.key(), text.trim());
                }
                case CHOICE -> {
                    if (!field.choices().contains(value)) throw new IllegalArgumentException(field.label() + ": choose an option from the list.");
                    result.put(field.key(), value);
                }
            }
        }
        return result;
    }

    static Map<String, Object> patch(ConfigFile file, String prefix, List<Setting> allowed, Map<String, Object> values) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Setting setting : allowed) {
            if (!values.containsKey(setting.key())) continue;
            String path = path(prefix, setting.key());
            Object value = values.get(setting.key());
            if (!file.contains(path) && Objects.equals(setting.fallback(), value)) continue;
            result.put(path, value);
        }
        return result;
    }

    static void orderedPair(ConfigFile file, String prefix, List<Setting> allowed, Map<String, Object> incoming,
                            String low, String high, String error) {
        if (!incoming.containsKey(low) && !incoming.containsKey(high)) return;
        Setting smaller = allowed.stream().filter(s -> s.key().equals(low)).findFirst().orElse(null);
        Setting larger = allowed.stream().filter(s -> s.key().equals(high)).findFirst().orElse(null);
        Object a = incoming.containsKey(low) ? incoming.get(low) : smaller == null ? null : read(file, prefix, smaller);
        Object b = incoming.containsKey(high) ? incoming.get(high) : larger == null ? null : read(file, prefix, larger);
        if (a instanceof Number x && b instanceof Number y && x.doubleValue() > y.doubleValue())
            throw new IllegalArgumentException(error);
    }
}

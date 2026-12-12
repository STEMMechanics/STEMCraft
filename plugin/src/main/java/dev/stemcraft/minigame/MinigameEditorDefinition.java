package dev.stemcraft.minigame;

import dev.stemcraft.api.config.ConfigFile;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Settings that a minigame owner explicitly exposes to the shared browser editor. */
public record MinigameEditorDefinition(String id, String title, ConfigFile file,
                                       List<Setting> arenaFields, List<Setting> gameFields, Consumer<Edits> validation) {
    public MinigameEditorDefinition(String id, String title, ConfigFile file, List<Setting> arenaFields) {
        this(id, title, file, arenaFields, List.of(), edits -> {});
    }

    public MinigameEditorDefinition(String id, String title, ConfigFile file, List<Setting> arenaFields, List<Setting> gameFields) {
        this(id, title, file, arenaFields, gameFields, edits -> {});
    }

    public void validate(Edits edits) {
        if (edits.values().containsKey("min-players") && edits.file().contains(edits.path("max-players")))
            edits.ascending("min-players", 1, "max-players", 1, "Minimum players cannot exceed the arena’s maximum.");
        validation.accept(edits);
    }

    public record Edits(ConfigFile file, String prefix, Map<String, Object> values) {
        String path(String key) { return prefix.isBlank() ? key : prefix + "." + key; }
        public double number(String key, double fallback) {
            if (values.get(key) instanceof Number value) return value.doubleValue();
            String path = path(key);
            return file.contains(path) ? file.getDouble(path, fallback) : fallback;
        }
        public void ascending(String min, double minDefault, String max, double maxDefault, String message) {
            if ((values.containsKey(min) || values.containsKey(max)) && number(min, minDefault) > number(max, maxDefault))
                throw new IllegalArgumentException(message);
        }
    }

    /** Reward settings shared by games that call configureRewards. */
    public static List<Setting> rewards(ConfigFile file) {
        if (file == null) return List.of();
        boolean randomize = !file.contains("rewards.team_randomized") || file.getBoolean("rewards.team_randomized");
        return List.of(Setting.toggle("rewards.team-randomized", "Randomly split team prizes", "Rewards", randomize),
            Setting.integer("rewards.mail.delay-ticks", "Reward mail delay (ticks)", "Rewards", 0, 72000, 300)
                .help("There are 20 ticks in a second."),
            Setting.text("rewards.mail.from", "Reward sender name", "Rewards", 80),
            Setting.text("rewards.mail.message", "Reward message", "Rewards", 260));
    }

    public MinigameEditorDefinition {
        arenaFields = List.copyOf(arenaFields);
        gameFields = List.copyOf(gameFields);
    }

    public enum Kind { INTEGER, DECIMAL, TOGGLE, TEXT, CHOICE }

    public record Setting(String key, String label, String group, Kind kind, double min, double max,
                          Object fallback, String hint, List<String> choices) {
        public static Setting integer(String key, String label, String group, int min, int max) {
            return integer(key, label, group, min, max, null);
        }
        public static Setting integer(String key, String label, String group, int min, int max, Integer fallback) {
            return new Setting(key, label, group, Kind.INTEGER, min, max, fallback, "", List.of());
        }
        public static Setting decimal(String key, String label, String group, double min, double max, double fallback) {
            return new Setting(key, label, group, Kind.DECIMAL, min, max, fallback, "", List.of());
        }
        public static Setting toggle(String key, String label, String group, boolean fallback) {
            return new Setting(key, label, group, Kind.TOGGLE, 0, 0, fallback, "", List.of());
        }
        public static Setting text(String key, String label, String group, int length) {
            return new Setting(key, label, group, Kind.TEXT, 1, length, null, "", List.of());
        }
        public static Setting choice(String key, String label, String group, String fallback, String... choices) {
            return new Setting(key, label, group, Kind.CHOICE, 0, 0, fallback, "", List.of(choices));
        }
        public Setting help(String description) {
            return new Setting(key, label, group, kind, min, max, fallback, description, choices);
        }
    }
}

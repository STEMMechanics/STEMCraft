package dev.stemcraft.service.rules;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

/** Persistent, explicit workshop progress; unrelated to permissions or player profile fields. */
final class RulePlayerData {
    static final String PROGRESS = "player-progress:";
    static final String TEAM = "player-team";
    static final String ROUND_TEAM = "round-team:";
    static final int MAX_VALUE = 100;
    private static final int MAX_KEYS = 64;
    private static final NamespacedKey ROOT = new NamespacedKey("stemcraft","scriptblocks_progress");

    private RulePlayerData() {}

    static String key(Object input) {
        if (input instanceof String value && value.matches("[a-z][a-z0-9_-]{0,23}:[a-z][a-z0-9_/-]{0,39}"))
            return value;
        throw new IllegalArgumentException("Use a progress key like reef:checkpoint or museum:tour.");
    }

    private static NamespacedKey storageKey(String input) {
        return NamespacedKey.fromString(key(input));
    }

    static String progress(Player player,String key) {
        var data = player.getPersistentDataContainer().get(ROOT,PersistentDataType.TAG_CONTAINER);
        return data == null ? "" : data.getOrDefault(storageKey(key),PersistentDataType.STRING,"");
    }

    static void progress(Player player,String key,String value) {
        var storage = player.getPersistentDataContainer();
        var field = storageKey(key);
        var data = storage.get(ROOT,PersistentDataType.TAG_CONTAINER);
        if (value.length() > MAX_VALUE) throw new IllegalArgumentException("Progress values use up to 100 characters.");
        if (value.isEmpty()) {
            if (data == null || !data.has(field)) return;
            data.remove(field);
        } else {
            if (data == null) data = storage.getAdapterContext().newPersistentDataContainer();
            if (value.equals(data.get(field,PersistentDataType.STRING))) return;
            if (!data.has(field) && data.getKeys().size() >= MAX_KEYS)
                throw new IllegalArgumentException("This player has reached the 64-key ScriptBlocks progress limit.");
            data.set(field,PersistentDataType.STRING,value);
        }
        if (data.isEmpty()) storage.remove(ROOT);
        else storage.set(ROOT,PersistentDataType.TAG_CONTAINER,data);
    }

    static String team(Player player) {
        var manager = Bukkit.getScoreboardManager();
        if (manager == null) return "";
        var team = manager.getMainScoreboard().getEntryTeam(player.getName());
        return team == null ? "" : team.getName();
    }
}

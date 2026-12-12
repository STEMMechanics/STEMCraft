package dev.stemcraft.service.rules;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

/** Explicit ScriptBlocks player progress and read-only team lookups. */
public final class RulePlayerData {
    static final String PROGRESS = "player-progress:";
    public static final String TEAM = "player-team";
    public static final String ROUND_TEAM = "round-team:";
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

    public static java.util.List<String> activeEffects(Object target) {
        if (!(target instanceof Player player) || !player.isOnline()) return java.util.List.of();
        return player.getActivePotionEffects().stream().map(effect -> effect.getType().getKey())
            .map(key -> "minecraft".equals(key.getNamespace()) ? key.getKey() : key.toString())
            .distinct().sorted().toList();
    }

    public static boolean hasEffect(Object target,String name) {
        if (!(target instanceof Player player) || !player.isOnline()) return false;
        var key = RuleEffectNames.itemKey(name);
        if (key == null) return false;
        var effect = org.bukkit.Registry.MOB_EFFECT.get(key);
        return effect != null && player.hasPotionEffect(effect);
    }

    public static boolean isCrouching(Object target) {
        return target instanceof Player player && player.isOnline() && player.isSneaking();
    }

    public static String team(Player player) {
        if (player == null) return "";
        var manager = Bukkit.getScoreboardManager();
        if (manager == null) return "";
        var team = manager.getMainScoreboard().getEntryTeam(player.getName());
        return team == null ? "" : team.getName();
    }

    public static String roundTeam(Player player,String id) {
        return player == null ? "" : ScriptGameActions.roundTeam(player,id);
    }
}

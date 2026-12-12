package dev.stemcraft.service.rules;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.LivingEntity;
import org.bukkit.persistence.PersistentDataType;

import java.util.Map;

/** Give each entity its own ScriptBlocks variables, without persisting live object references. */
public final class MobProgramVariables {
    private static final NamespacedKey KEY = new NamespacedKey("stemcraft","mob_script_variables");
    private static final int MAX_STORAGE = 8_192;
    private static final int MAX_KEYS = 24;
    private static final int MAX_TEXT = 512;
    private static final Gson JSON = new Gson();

    private MobProgramVariables() {}

    public static RuleVariables load(LivingEntity mob) {
        return decode(mob.getPersistentDataContainer().get(KEY,PersistentDataType.STRING));
    }

    public static void save(LivingEntity mob,RuleVariables variables) {
        var data = mob.getPersistentDataContainer();
        var encoded = encode(variables);
        if ("{}".equals(encoded)) {
            if (data.has(KEY)) data.remove(KEY);
        } else if (!encoded.equals(data.get(KEY,PersistentDataType.STRING))) data.set(KEY,PersistentDataType.STRING,encoded);
    }

    static RuleVariables decode(String encoded) {
        var state = new RuleVariables();
        if (encoded == null || encoded.length() > MAX_STORAGE) return state;
        try {
            var json = JsonParser.parseString(encoded);
            if (!json.isJsonObject()) return state;
            int count = 0;
            for (var entry : json.getAsJsonObject().entrySet()) {
                if (++count > MAX_KEYS) break;
                if (!entry.getKey().matches("[a-z][a-z0-9_-]{0,23}") || !entry.getValue().isJsonPrimitive()) continue;
                var value = entry.getValue().getAsJsonPrimitive();
                if (value.isBoolean()) state.set(entry.getKey(),RuleVariables.bool(value.getAsBoolean()));
                else if (value.isNumber()) state.set(entry.getKey(),RuleVariables.number(value.getAsDouble()));
                else if (value.getAsString().length() <= MAX_TEXT) state.set(entry.getKey(),RuleVariables.text(value.getAsString()));
            }
        } catch (JsonParseException | IllegalArgumentException malformed) {
            return new RuleVariables();
        }
        return state;
    }

    static String encode(RuleVariables state) {
        var values = new java.util.TreeMap<String,Object>();
        int chars = 2;
        for (Map.Entry<String,RuleVariables.Value> entry : state.scalarValues().entrySet()) {
            if (values.size() >= MAX_KEYS) break;
            var variable = entry.getValue();
            if (variable.type() == RuleVariables.Type.TEXT && RuleVariables.display(variable).length() > MAX_TEXT) continue;
            int next = JSON.toJson(entry.getKey()).length()+1+JSON.toJson(variable.data()).length()+(values.isEmpty() ? 0 : 1);
            if (chars+next > MAX_STORAGE) continue;
            values.put(entry.getKey(),variable.data());
            chars += next;
        }
        return JSON.toJson(values);
    }
}

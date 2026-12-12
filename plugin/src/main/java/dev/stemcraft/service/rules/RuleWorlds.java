package dev.stemcraft.service.rules;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.World;

/** Queries already-loaded worlds; a script never loads a world as a side effect. */
public final class RuleWorlds {
    private RuleWorlds() { }

    public static World loaded(String name) {
        var world = Bukkit.getWorld(name);
        if (world != null || !name.contains(":")) return world;
        var key = NamespacedKey.fromString(name);
        return key == null ? null : Bukkit.getWorld(key);
    }

    public static String text(World world, String property) {
        if (world == null) return null;
        return switch (property) {
            case "name" -> world.getName();
            case "dimension" -> switch (world.getEnvironment()) {
                case NORMAL -> "minecraft:overworld";
                case NETHER -> "minecraft:the_nether";
                case THE_END -> "minecraft:the_end";
                default -> world.getKey().asString();
            };
            case "weather" -> world.isThundering() ? "thunder" : world.hasStorm() ? "rain" : "clear";
            default -> null;
        };
    }
}

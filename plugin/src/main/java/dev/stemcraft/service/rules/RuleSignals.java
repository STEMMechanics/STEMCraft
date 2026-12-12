package dev.stemcraft.service.rules;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Entity;

import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Small, non-destructive signals at an explicit location. Every editor uses these same limits. */
public final class RuleSignals {
    public static final Set<String> ACTIONS = Set.of("play-sound", "show-particles");

    private static final Map<String, Sound> SOUNDS = Map.of(
        "chime", Sound.BLOCK_NOTE_BLOCK_CHIME,
        "bell", Sound.BLOCK_NOTE_BLOCK_BELL,
        "pling", Sound.BLOCK_NOTE_BLOCK_PLING,
        "pop", Sound.ENTITY_ITEM_PICKUP,
        "level up", Sound.ENTITY_PLAYER_LEVELUP);
    private static final Map<String, Particle> PARTICLES = Map.of(
        "sparkles", Particle.END_ROD,
        "hearts", Particle.HEART,
        "happy", Particle.HAPPY_VILLAGER,
        "poof", Particle.POOF,
        "cloud", Particle.CLOUD);

    private static final double MAX_DISTANCE = 32;
    // Main-thread only. A timer or a loop cannot drown out the whole workshop.
    private static final int SOUND_INTERVAL = 5;
    private static final int MAX_BURSTS_PER_TICK = 8;
    private static final Map<UUID, Integer> lastSound = new HashMap<>();
    private static int currentTick;
    private static int bursts;
    private static int lastPrune;

    private RuleSignals() {}

    static List<Map<String, Object>> catalogue(List<String> contexts) {
        return List.of(
            spec("play-sound", "play sound", "sound", List.of("chime", "bell", "pling", "pop", "level up"), contexts),
            spec("show-particles", "show particles", "particle", List.of("sparkles", "hearts", "happy", "poof", "cloud"), contexts));
    }

    private static Map<String, Object> spec(String id, String label, String field, List<String> choices, List<String> contexts) {
        return Map.of("id", id, "label", label, "category", "action", "contexts", contexts, "children", "",
            "fields", List.of(
                Map.of("id", field, "kind", "choice", "label", "", "initial", choices.getFirst(), "choices", choices),
                Map.of("id", "position", "kind", "position", "label", "at")));
    }

    public static Map<String, Object> validate(String action, Map<?, ?> row, boolean ordinaryItem) {
        var canonical = new LinkedHashMap<String,Object>();
        switch (action) {
            case "play-sound" -> canonical.put("sound", choice(row.get("sound"), SOUNDS.keySet(), "sound"));
            case "show-particles" -> canonical.put("particle", choice(row.get("particle"), PARTICLES.keySet(), "particle"));
            default -> throw new IllegalArgumentException("Unknown signal action.");
        }
        canonical.put("position", ordinaryItem
            ? RulePositions.normalizeItemLocation(row.get("position")) : RulePositions.normalize(row.get("position")));
        return Map.copyOf(canonical);
    }

    private static String choice(Object value, Set<String> options, String field) {
        if (value instanceof String name && options.contains(name)) return name;
        throw new IllegalArgumentException("Choose a " + field + " from the list.");
    }

    public static void run(String action, Map<String,Object> args, Entity anchor, RulePositions.Point point) {
        Location at = RuleMobActions.loadedLocation(anchor, point);
        if (at == null) return;
        // Item scripts must not signal distant players. Actorless event scripts supply a world-bound
        // location chip explicitly; no chunk is loaded as a side effect.
        if (anchor != null && (!anchor.getWorld().equals(at.getWorld())
            || anchor.getLocation().distanceSquared(at) > MAX_DISTANCE * MAX_DISTANCE)) return;
        int tick = Bukkit.getCurrentTick();
        if (tick != currentTick) {
            currentTick = tick;
            bursts = 0;
        }
        if (bursts >= MAX_BURSTS_PER_TICK) return;
        bursts++;
        if (tick - lastPrune >= 100) {
            lastSound.values().removeIf(previous -> tick - previous >= SOUND_INTERVAL);
            lastPrune = tick;
        }
        // Send only to nearby players and keep the effect quiet and brief.
        for (var player : at.getNearbyPlayers(12)) {
            if (player.getLocation().distanceSquared(at) > 144) continue;
            switch (action) {
                case "play-sound" -> {
                    UUID id = player.getUniqueId();
                    Integer previous = lastSound.get(id);
                    if (previous != null && tick - previous < SOUND_INTERVAL) continue;
                    lastSound.put(id,tick);
                    player.playSound(at, SOUNDS.get(args.get("sound")), SoundCategory.PLAYERS, .6f, 1);
                }
                case "show-particles" -> player.spawnParticle(PARTICLES.get(args.get("particle")), at, 8, .25, .25, .25, .02);
                default -> throw new IllegalArgumentException("Unknown signal action.");
            }
        }
    }
}

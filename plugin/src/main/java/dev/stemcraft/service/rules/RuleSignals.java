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
import java.util.Locale;
import java.util.function.Function;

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
        "cloud", Particle.CLOUD, "flame", Particle.FLAME);

    private static final Map<String, String> SOUND_IDS = Map.of(
        "block.note_block.chime", "chime", "block.note_block.bell", "bell",
        "block.note_block.pling", "pling", "entity.item.pickup", "pop", "entity.player.levelup", "level up");
    private static final Map<String, String> PARTICLE_IDS = Map.of(
        "end_rod", "sparkles", "heart", "hearts", "happy_villager", "happy");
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
            spec("play-sound", "play sound", "sound", "chime", contexts),
            spec("show-particles", "show particles", "particle", "sparkles", contexts));
    }

    private static Map<String, Object> spec(String id, String label, String field, String initial, List<String> contexts) {
        return Map.of("id", id, "label", label, "category", "action", "contexts", contexts, "children", "",
            "fields", List.of(
                Map.of("id", field, "kind", "action-message", "label", "", "initial", initial),
                Map.of("id", "position", "kind", "position", "label", "at")));
    }

    public static Map<String, Object> validate(String action, Map<?, ?> row, boolean ordinaryItem) {
        var canonical = new LinkedHashMap<String,Object>();
        switch (action) {
            case "play-sound" -> canonical.put("sound", source(row.get("sound"), true, ordinaryItem));
            case "show-particles" -> canonical.put("particle", source(row.get("particle"), false, ordinaryItem));
            default -> throw new IllegalArgumentException("Unknown signal action.");
        }
        canonical.put("position", ordinaryItem
            ? RulePositions.normalizeItemLocation(row.get("position")) : RulePositions.normalize(row.get("position")));
        return Map.copyOf(canonical);
    }

    private static Object source(Object value, boolean sound, boolean ordinaryItem) {
        if (value instanceof String literal) {
            String approved = id(literal,sound);
            if (approved == null) throw new IllegalArgumentException(sound
                ? "Use chime, bell, pling, pop, or level up."
                : "Use sparkles, hearts, happy, poof, cloud, or flame.");
            return approved;
        }
        return ordinaryItem ? RuleExpressions.basicTextOperand(value) : RuleExpressions.textOperand(value);
    }

    static String id(String value, boolean sound) {
        if (value == null || value.length() > 80) return null;
        String name = value.strip().toLowerCase(Locale.ROOT);
        if (name.startsWith("minecraft:")) name = name.substring("minecraft:".length());
        var names = sound ? SOUND_IDS : PARTICLE_IDS;
        name = names.getOrDefault(name, sound ? name.replace('_', ' ') : name);
        return (sound ? SOUNDS.keySet() : PARTICLES.keySet()).contains(name) ? name : null;
    }

    public static void run(String action, Map<String,Object> args, Entity anchor, RulePositions.Point point) {
        run(action,args,anchor,point,value -> value instanceof String literal ? literal : null);
    }

    public static void run(String action, Map<String,Object> args, Entity anchor, RulePositions.Point point,
                           Function<Object,String> text) {
        boolean sound = "play-sound".equals(action);
        String selected = id(text.apply(args.get(sound ? "sound" : "particle")),sound);
        if (selected == null) return;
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
                    player.playSound(at, SOUNDS.get(selected), SoundCategory.PLAYERS, .6f, 1);
                }
                case "show-particles" -> player.spawnParticle(PARTICLES.get(selected), at, 8, .25, .25, .25, .02);
                default -> throw new IllegalArgumentException("Unknown signal action.");
            }
        }
    }
}

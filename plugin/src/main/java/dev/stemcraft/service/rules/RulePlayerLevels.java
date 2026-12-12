package dev.stemcraft.service.rules;

import org.bukkit.entity.Player;

import java.util.Set;

/** Air is measured in ticks; food is measured in hunger points (two per drumstick). */
public final class RulePlayerLevels {
    public static final Set<String> REPORTERS = Set.of("player-air", "player-max-air", "player-food", "player-max-food");
    public static final Set<String> SETTERS = Set.of("set-player-air", "set-player-food", RulePlayerFire.ACTION);
    private RulePlayerLevels() {}

    public static double read(String reporter, Object target) {
        if (!(target instanceof Player player)) return Double.NaN;
        return switch (reporter) {
            case "player-air" -> player.getRemainingAir();
            case "player-max-air" -> player.getMaximumAir();
            case "player-food" -> player.getFoodLevel();
            case "player-max-food" -> 20;
            default -> Double.NaN;
        };
    }

    public static void write(String setter, Object target, double value) {
        if (!(target instanceof Player player) || !player.isOnline() || player.isDead()) return;
        if (!Double.isFinite(value)) throw new IllegalArgumentException("Connect a valid number.");
        if ("set-player-air".equals(setter)) player.setRemainingAir(clamp(value,player.getMaximumAir()));
        else if ("set-player-food".equals(setter)) {
            int points = clamp(value,20);
            player.setFoodLevel(points);
            // Saturation cannot exceed the new food level.
            if (player.getSaturation() > points) player.setSaturation(points);
        }
    }

    static int clamp(double value, int max) {
        return (int) Math.round(Math.clamp(value,0,Math.max(0,max)));
    }
}

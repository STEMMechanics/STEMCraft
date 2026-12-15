package dev.stemcraft.feature;

import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Owns the per-player clock only while the region rule applies. */
final class RegionTimeLock {
    private record Clock(long offset, boolean relative, long lockedTicks) {}

    private final Map<UUID, Clock> clocks = new HashMap<>();

    static Long parse(String value) {
        if (value == null) return null;
        return switch (value) {
            case "day" -> 1000L;
            case "noon" -> 6000L;
            case "night" -> 13000L;
            case "midnight" -> 18000L;
            default -> parseTicks(value);
        };
    }

    private static Long parseTicks(String value) {
        if (!value.matches("[0-9]{1,5}")) return null;
        long ticks = Long.parseLong(value);
        return ticks < 24000 ? ticks : null;
    }

    void apply(Player player, Long ticks) {
        if (ticks == null) {
            clear(player);
            return;
        }
        UUID id = player.getUniqueId();
        Clock previous = clocks.get(id);
        if (previous == null) {
            clocks.put(id, new Clock(player.getPlayerTimeOffset(), player.isPlayerTimeRelative(), ticks));
        } else if (previous.lockedTicks() == ticks && !player.isPlayerTimeRelative()
                && player.getPlayerTimeOffset() == ticks) {
            return;
        } else {
            clocks.put(id, new Clock(previous.offset(), previous.relative(), ticks));
        }
        player.setPlayerTime(ticks, false);
    }

    void clear(Player player) {
        Clock previous = clocks.remove(player.getUniqueId());
        if (previous == null || player.isPlayerTimeRelative() || player.getPlayerTimeOffset() != previous.lockedTicks()) {
            // A different feature replaced the lock, so leave its clock alone.
            return;
        }
        if (previous.relative() && previous.offset() == 0) player.resetPlayerTime();
        else player.setPlayerTime(previous.offset(), previous.relative());
    }
}

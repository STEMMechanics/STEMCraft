package dev.stemcraft.api.service.protection;

import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.time.Duration;
import java.util.function.BiPredicate;

public interface ProtectionService {

    boolean request(@NotNull Player player, @NotNull Duration duration, @NotNull ProtectionRequest request);

    default boolean request(@NotNull Player player, @NotNull ProtectionType type, @NotNull Duration duration) {
        return request(player, duration, new ProtectionRequest(type, null, null, null));
    }

    void clear(@NotNull Player player, @NotNull ProtectionType type);

    boolean isProtected(@NotNull Player player, @NotNull ProtectionType type);

    void registerRule(@NotNull String id, @NotNull ProtectionRule rule);

    void unregisterRule(@NotNull String id);

    /**
     * Registers a scoped exception to STEMCraft's Creative entity right-click restriction.
     * Return true only for interactions your feature explicitly permits. Other protection checks still apply.
     * Register and unregister on the server thread, using a key owned by your plugin.
     */
    default void registerCreativeEntityInteractionExemption(@NotNull NamespacedKey id,
            @NotNull BiPredicate<Player, Entity> exemption) { }

    /** Removes the exception when your feature or plugin disables. */
    default void unregisterCreativeEntityInteractionExemption(@NotNull NamespacedKey id) { }

    /**
     * Returns whether any registered rule exempts this exact interaction from the Creative restriction.
     * This does not grant a permission or authorize the interaction against other restrictions.
     */
    default boolean isCreativeEntityInteractionExempt(@NotNull Player player, @NotNull Entity target) {
        return false;
    }
}

package dev.stemcraft.service;

import org.bukkit.entity.Player;

/** Client-reported ground contact for movement effects, not a permissions or safety check. */
public final class PlayerGroundContact {
    private PlayerGroundContact() {}

    @SuppressWarnings("deprecation")
    public static boolean reportedGrounded(Player player) {
        // Keep Paper's movement signal so slabs, carpets and ledges retain their existing behaviour.
        // Geometric standability checks are not equivalent to what a player just reported.
        return player.isOnGround();
    }
}

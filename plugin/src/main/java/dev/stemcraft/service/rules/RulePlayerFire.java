package dev.stemcraft.service.rules;

import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityCombustEvent;

/** Applies bounded fire ticks without bypassing the normal combustion veto. */
public final class RulePlayerFire {
    public static final String ACTION = "set-player-on-fire";
    public static final int MAX_SECONDS = 30;
    private static final int TICKS_PER_SECOND = 20;

    private RulePlayerFire() {}

    public static void ignite(Entity source,Object target,double seconds) {
        if (target instanceof Player player) igniteLiving(source,player,seconds);
    }

    public static void igniteLiving(Entity source,LivingEntity target,double seconds) {
        if (target == null || target.isDead() || !Double.isFinite(seconds) || seconds <= 0
            || target instanceof Player player && (!player.isOnline() || player.getGameMode() == GameMode.SPECTATOR)) return;
        boolean attributed = source != null && !source.equals(target);
        if (attributed && (!source.getWorld().equals(target.getWorld())
            || source instanceof Player && target instanceof Player && !Boolean.TRUE.equals(target.getWorld().getGameRuleValue(GameRules.PVP)))) return;
        float duration = (float) Math.min(MAX_SECONDS,seconds);
        if (target.getFireTicks() >= ticks(duration)) return;
        EntityCombustEvent event = attributed
            ? new EntityCombustByEntityEvent(source,target,duration) : new EntityCombustEvent(target,duration);
        if (!event.callEvent() || !Float.isFinite(event.getDuration()) || event.getDuration() <= 0) return;
        // Never extinguish or shorten an existing fire, including one set by a listener.
        int requested = ticks(Math.min(MAX_SECONDS,event.getDuration()));
        if (target.getFireTicks() < requested) target.setFireTicks(requested);
    }

    private static int ticks(float seconds) {
        return Math.max(1,Math.round(seconds * TICKS_PER_SECOND));
    }
}

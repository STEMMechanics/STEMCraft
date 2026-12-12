package dev.stemcraft.service.rules;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** The same Bukkit signals can be scoped by world, server, or a particular script owner. */
public final class MobScriptEvents implements Listener {
    public record Signal(String event, LivingEntity mob, Entity other, EntityDamageEvent damage, Location location,
                         List<org.bukkit.inventory.ItemStack> drops) {}

    private static final List<Consumer<Signal>> listeners = new CopyOnWriteArrayList<>();
    private static boolean dispatching;
    private final JavaPlugin plugin;

    public MobScriptEvents(JavaPlugin plugin) {
        this.plugin = plugin;
        plugin.getServer().getPluginManager().registerEvents(this,plugin);
    }

    public static AutoCloseable listen(Consumer<Signal> consumer) {
        listeners.add(consumer);
        return () -> listeners.remove(consumer);
    }

    private void publish(Signal signal) {
        if (dispatching || AttachedScripts.running()) return;
        dispatching = true;
        try {
            for (var listener : listeners) {
                try { listener.accept(signal); }
                catch (RuntimeException problem) {
                    plugin.getLogger().warning("Mob ScriptBlocks: " + problem.getMessage());
                }
            }
        } finally {
            dispatching = false;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void spawned(CreatureSpawnEvent event) {
        if (listeners.isEmpty() || dispatching || AttachedScripts.running() || !(event.getEntity() instanceof Mob mob)) return;
        // The spawn event is raised before the entity has been added to the world.
        var at = mob.getLocation();
        plugin.getServer().getScheduler().runTask(plugin,() -> {
            if (!event.isCancelled() && RuleMobActions.exists(mob))
                publish(new Signal("mob-spawned",mob,null,null,at,List.of()));
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void damaged(EntityDamageEvent event) {
        if (listeners.isEmpty() || dispatching) return;
        Entity attacker = event instanceof EntityDamageByEntityEvent hit ? hit.getDamager() : null;
        if (attacker instanceof Projectile projectile && projectile.getShooter() instanceof Entity shooter) attacker = shooter;
        if (attacker instanceof Mob mob)
            publish(new Signal("mob-attacked",mob,event.getEntity(),event,mob.getLocation(),List.of()));
        if (!event.isCancelled() && event.getEntity() instanceof Mob mob)
            publish(new Signal("mob-hurt",mob,attacker,event,mob.getLocation(),List.of()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void split(org.bukkit.event.entity.EntityTransformEvent event) {
        if (event.getTransformReason() != org.bukkit.event.entity.EntityTransformEvent.TransformReason.SPLIT
            || !(event.getEntity() instanceof org.bukkit.entity.Slime parent)
            || RuleMobActions.tagOf(parent).isEmpty()) return;
        // Children are staged by Paper before they enter the world.
        for (Entity child : event.getTransformedEntities()) {
            if (child instanceof org.bukkit.entity.Slime) {
                RuleMobSpawns.inheritOwnership(parent,child);
                RuleMobActions.inheritGroup(parent,child);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void shot(ProjectileLaunchEvent event) {
        if (listeners.isEmpty() || !(event.getEntity().getShooter() instanceof Mob mob)) return;
        publish(new Signal("mob-shot-projectile",mob,event.getEntity(),null,mob.getLocation(),List.of()));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void died(EntityDeathEvent event) {
        if (!listeners.isEmpty() && event.getEntity() instanceof Mob mob)
            publish(new Signal("mob-died",mob,mob.getKiller(),null,mob.getLocation(),event.getDrops()));
    }
}

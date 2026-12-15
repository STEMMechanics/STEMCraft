package dev.stemcraft.service.world.journal;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.inventory.ItemStack;

import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** A narrow receipt for a completed pickup, never a claim over anything in the player's inventory. */
final class JournalSurvivalPickupAudit {
    static final String ACTION = "survival-drop-pickup";
    private static final int MAX_PENDING = 128;

    static final String DEATH_ACTION="death-drop-pickup";
    record Origin(UUID world, UUID item, String stack, String action, String description, int tick) {}
    private final Map<UUID,Origin> drops=new HashMap<>();

    // Keep individual observations separate from the all-or-nothing authority to reverse a death.
    void track(Origin origin) {
        if (origin==null) return;
        if (drops.size()>=512) drops.values().removeIf(o->expired(o,origin.tick()));
        if (drops.size()<512) drops.put(origin.item(),origin);
    }

    private static boolean expired(Origin origin,int tick) {
        return Integer.toUnsignedLong(tick-origin.tick())>2400;
    }

    Origin take(UUID item,JournalSurvivalBreak.Proof block,int tick) {
        var drop=drops.remove(item);
        if (block==null) return drop==null || expired(drop,tick) ? null : drop;
        if (drop!=null) return null;
        var cell=block.cell();
        return new Origin(cell.world(),block.item(),block.stack(),ACTION,
            "break @ "+cell.x()+","+cell.y()+","+cell.z()+" ("+block.id()+")",block.tick());
    }

    private record Witness(Origin origin, Player player, String mode, int tick,
                           ItemStack item, ItemStack[] inventory) {}

    final JournalPickupTrail trail=new JournalPickupTrail();
    private final Map<UUID, Witness> pending = new HashMap<>();

    void witness(EntityPickupItemEvent event, Origin origin, int tick) {
        if (!Bukkit.isPrimaryThread() || !(event.getEntity() instanceof Player player)) return;
        pending.values().removeIf(witness -> witness.tick() != tick);
        if (origin == null || event.isCancelled() || event.getRemaining() != 0
                || !player.isOnline() || !origin.world().equals(player.getWorld().getUID())
                || pending.size() >= MAX_PENDING) return;
        var entity = event.getItem();
        var stack = entity.getItemStack();
        if (!origin.item().equals(entity.getUniqueId()) || !origin.world().equals(entity.getWorld().getUID())
                || !origin.stack().equals(Base64.getEncoder().encodeToString(stack.serializeAsBytes()))) return;
        // The caller invalidates the original break proof on the first attempt. Another attempt for this item
        // removes this witness before considering a replacement, even if the second attempt was cancelled.
        pending.put(origin.item(), new Witness(origin, player, player.getGameMode().name(), tick,
                stack.clone(), snapshot(player)));
    }

    JournalEntityAudit.Entry completed(EntityRemoveEvent event, int tick, long time) {
        if (!Bukkit.isPrimaryThread()) return null;
        var entity = event.getEntity();
        var witness = pending.remove(entity.getUniqueId());
        if (witness == null || event.getCause() != EntityRemoveEvent.Cause.PICKUP || witness.tick() != tick) return null;
        var player = witness.player();
        var origin = witness.origin();
        if (!player.isOnline() || Bukkit.getPlayer(player.getUniqueId()) != player
                || !origin.world().equals(player.getWorld().getUID())
                || !origin.world().equals(entity.getWorld().getUID())
                || !witness.mode().equals(player.getGameMode().name())) return null;
        int slot = receivingSlot(witness.item(), witness.inventory(), snapshot(player));
        if (slot < 0) return null;
        trail.received(player,origin.item(),slot,time);
        var at = entity.getLocation();
        String material = witness.item().getType().getKey().toString();
        String description = "+" + witness.item().getAmount() + " " + material + " into " + (slot == 40 ? "offhand" : "inventory slot " + slot)
                + "; " + origin.description();
        return new JournalEntityAudit.Entry(0, origin.world(), time, at.getBlockX(), at.getBlockY(), at.getBlockZ(),
                origin.item(), "minecraft:item", origin.action(), description, player.getName(), player.getUniqueId(), witness.mode());
    }

    void forgetDrop(UUID item) { drops.remove(item); }
    void invalidate(UUID item) { forgetDrop(item); pending.remove(item); }
    void clearWorld(UUID world) {
        trail.clearWorld(world);
        drops.values().removeIf(o->o.world().equals(world));
        pending.values().removeIf(w -> w.origin().world().equals(world));
    }
    void clear() { trail.clear(); drops.clear(); pending.clear(); }

    private static ItemStack[] snapshot(Player player) {
        return Arrays.stream(player.getInventory().getContents())
                .map(item -> item == null || item.getType().isAir() ? null : item.clone()).toArray(ItemStack[]::new);
    }

    static int receivingSlot(ItemStack item, ItemStack[] before, ItemStack[] after) {
        // Paper 26.3 adds body and saddle equipment past offhand; verify these too, but never accept them.
        if (item.getAmount() < 1 || (before.length != 41 && before.length != 43)
                || after.length != before.length) return -1;
        int slot = -1;
        for (int i = 0; i < before.length; i++) {
            var old = before[i];
            var next = after[i];
            if (Objects.equals(old, next)) continue;
            // Player storage and offhand can receive normal pickups; armour cannot.
            if (slot >= 0 || (i >= 36 && i != 40) || next == null || !next.isSimilar(item)
                    || (old != null && !old.isSimilar(item))
                    || next.getAmount() != (old == null ? 0 : old.getAmount()) + item.getAmount()) return -1;
            slot = i;
        }
        return slot;
    }
}

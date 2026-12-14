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

    private record Witness(JournalSurvivalBreak.Proof origin, Player player, String mode, int tick,
                           ItemStack item, ItemStack[] inventory) {}

    private final Map<UUID, Witness> pending = new HashMap<>();

    void witness(EntityPickupItemEvent event, JournalSurvivalBreak.Proof origin, int tick) {
        if (!Bukkit.isPrimaryThread() || !(event.getEntity() instanceof Player player)) return;
        pending.values().removeIf(witness -> witness.tick() != tick);
        if (origin == null || event.isCancelled() || event.getRemaining() != 0
                || !player.isOnline() || !origin.cell().world().equals(player.getWorld().getUID())
                || pending.size() >= MAX_PENDING) return;
        var entity = event.getItem();
        var stack = entity.getItemStack();
        if (!origin.item().equals(entity.getUniqueId()) || !origin.cell().world().equals(entity.getWorld().getUID())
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
                || !origin.cell().world().equals(player.getWorld().getUID())
                || !origin.cell().world().equals(entity.getWorld().getUID())
                || !witness.mode().equals(player.getGameMode().name())) return null;
        int slot = receivingSlot(witness.item(), witness.inventory(), snapshot(player));
        if (slot < 0) return null;
        var at = entity.getLocation();
        var source = origin.cell();
        String material = witness.item().getType().getKey().toString();
        String description = "+1 " + material + " into " + (slot == 40 ? "offhand" : "inventory slot " + slot)
                + "; break @ " + source.x() + "," + source.y() + "," + source.z() + " (" + origin.id() + ")";
        return new JournalEntityAudit.Entry(0, source.world(), time, at.getBlockX(), at.getBlockY(), at.getBlockZ(),
                origin.item(), "minecraft:item", ACTION, description, player.getName(), player.getUniqueId(), witness.mode());
    }

    void invalidate(UUID item) { pending.remove(item); }
    void clearWorld(UUID world) { pending.values().removeIf(w -> w.origin().cell().world().equals(world)); }
    void clear() { pending.clear(); }

    private static ItemStack[] snapshot(Player player) {
        return Arrays.stream(player.getInventory().getContents())
                .map(item -> item == null || item.getType().isAir() ? null : item.clone()).toArray(ItemStack[]::new);
    }

    static int receivingSlot(ItemStack item, ItemStack[] before, ItemStack[] after) {
        // Paper 26.3 adds body and saddle equipment past offhand; verify these too, but never accept them.
        if (item.getAmount() != 1 || (before.length != 41 && before.length != 43)
                || after.length != before.length) return -1;
        int slot = -1;
        for (int i = 0; i < before.length; i++) {
            var old = before[i];
            var next = after[i];
            if (Objects.equals(old, next)) continue;
            // Player storage and offhand can receive normal pickups; armour cannot.
            if (slot >= 0 || (i >= 36 && i != 40) || next == null || !next.isSimilar(item)
                    || (old != null && !old.isSimilar(item))
                    || next.getAmount() != (old == null ? 1 : old.getAmount() + 1)) return -1;
            slot = i;
        }
        return slot;
    }
}

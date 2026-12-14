package dev.stemcraft.service.rules;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.bukkit.inventory.EquipmentSlot;

/** At most one suspended run per player, armour slot and event stack. */
public final class ArmourWaits {
    private record Key(UUID player, EquipmentSlot slot, Object stack) {
        @Override public boolean equals(Object other) {
            return other instanceof Key key && player.equals(key.player) && slot == key.slot && stack == key.stack;
        }

        @Override public int hashCode() {
            return Objects.hash(player,slot,System.identityHashCode(stack));
        }
    }
    private record Pending(long due, BooleanSupplier stillWearing, Runnable resume) { }

    private final Map<Key,Pending> pending = new HashMap<>();
    private long tick;

    public RuleWait.Delay begin(UUID player, EquipmentSlot slot, Object stack, BooleanSupplier stillWearing) {
        var key = new Key(player,slot,stack);
        if (pending.containsKey(key)) return null;
        return (ticks,resume) -> {
            if (stillWearing.getAsBoolean()) pending.put(key,new Pending(tick + ticks,stillWearing,resume));
        };
    }

    public void tick(Consumer<RuntimeException> onError) {
        tick++;
        // A continuation can schedule its next Wait or trigger code that clears the queue.
        for (var entry : Map.copyOf(pending).entrySet()) {
            var key = entry.getKey();
            var value = entry.getValue();
            if (pending.get(key) != value) continue;
            try {
                if (!value.stillWearing().getAsBoolean()) pending.remove(key,value);
                else if (value.due() <= tick) {
                    pending.remove(key,value);
                    value.resume().run();
                }
            } catch (RuntimeException failure) {
                pending.remove(key,value);
                onError.accept(failure);
            }
        }
    }

    public void clear(UUID player) {
        pending.keySet().removeIf(key -> key.player().equals(player));
    }

    public void clear() {
        pending.clear();
    }
}

package dev.stemcraft.service.world.journal;

import io.papermc.paper.event.block.BlockBreakBlockEvent;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.HashMap;
import java.util.UUID;

/** Correlates supported vanilla washouts to their exact item entity, never a nearby lookalike. */
final class JournalWaterDrops {
    private static final NamespacedKey MARKER=new NamespacedKey("stemcraft","journal_washout_drop");
    private static final int MAX_PROOFS=1024;
    private static final int TTL_TICKS=4800;
    private record Key(UUID spill,JournalWaterOrigins.Cell cell) {}
    private record Pending(UUID marker,JournalWaterOrigins.Cell source,String blockData,Material material,int tick) {}
    record Proof(UUID spill,JournalWaterOrigins.Cell cell,UUID entity,Material material,int tick) {}

    private final HashMap<Key,Pending> pending=new HashMap<>();
    private final HashMap<Key,Proof> proofs=new HashMap<>();

    void expect(UUID spill,JournalWaterOrigins.Cell cell,JournalWaterOrigins.Cell source,String blockData,int tick) {
        var material=JournalWaterRollback.washoutDrop(blockData);
        if (material==null) return;
        pending.values().removeIf(p -> p.tick()!=tick);
        proofs.values().removeIf(p -> Integer.toUnsignedLong(tick-p.tick())>TTL_TICKS);
        var key=new Key(spill,cell);
        if (pending.size()<MAX_PROOFS && proofs.size()<MAX_PROOFS && !proofs.containsKey(key))
            pending.putIfAbsent(key,new Pending(UUID.randomUUID(),source,blockData,material,tick));
    }

    void breaking(BlockBreakBlockEvent event,JournalWaterOrigins.Cell cell,JournalWaterOrigins.Cell source,int tick) {
        if (event.getDrops().size()!=1) return;
        for (var entry:pending.entrySet()) {
            var expectation=entry.getValue();
            if (!entry.getKey().cell().equals(cell) || !expectation.source().equals(source) || expectation.tick()!=tick
                || !expectation.blockData().equals(event.getBlock().getBlockData().getAsString())) continue;
            if (!plainDrop(event.getDrops().getFirst(),expectation.material())) return;
            var tagged=event.getDrops().getFirst().clone();
            if (tagged.editPersistentDataContainer(data -> data.set(MARKER,PersistentDataType.STRING,expectation.marker().toString())))
                event.getDrops().set(0,tagged);
            return;
        }
    }

    void spawning(ItemSpawnEvent event,int tick) {
        var entity=event.getEntity();
        var stack=entity.getItemStack();
        String marker=stack.getPersistentDataContainer().get(MARKER,PersistentDataType.STRING);
        if (marker==null) return;
        var clean=stack.clone();
        if (!clean.editPersistentDataContainer(data -> data.remove(MARKER))) return;
        entity.setItemStack(clean);
        var iterator=pending.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry=iterator.next();
            var expectation=entry.getValue();
            if (!expectation.marker().toString().equals(marker)) continue;
            var key=entry.getKey();
            iterator.remove();
            if (!event.isCancelled() && expectation.tick()==tick && plainDrop(clean,expectation.material())
                && key.cell().world().equals(entity.getWorld().getUID())) {
                proofs.put(key,new Proof(key.spill(),key.cell(),entity.getUniqueId(),expectation.material(),tick));
            }
            return;
        }
    }

    Proof proof(UUID spill,JournalWaterOrigins.Cell cell,int tick) {
        var key=new Key(spill,cell);
        var proof=proofs.get(key);
        if (proof!=null && Integer.toUnsignedLong(tick-proof.tick())<=TTL_TICKS) return proof;
        proofs.remove(key);
        return null;
    }

    static Item live(Proof proof,World world) {
        if (!proof.cell().world().equals(world.getUID())) return null;
        if (!(Bukkit.getEntity(proof.entity()) instanceof Item item) || !item.isValid() || item.isDead()
            || !world.equals(item.getWorld()) || !plainDrop(item.getItemStack(),proof.material())) return null;
        var at=item.getLocation();
        if (!world.isChunkLoaded(at.getBlockX()>>4,at.getBlockZ()>>4)) return null;
        return item;
    }

    private static boolean plainDrop(ItemStack stack,Material material) {
        return stack.getType()==material && stack.getAmount()==1 && !stack.hasItemMeta();
    }

    void invalidate(UUID entity) { proofs.values().removeIf(p -> p.entity().equals(entity)); }
    void clearWorld(UUID world) {
        pending.keySet().removeIf(k -> k.cell().world().equals(world));
        proofs.keySet().removeIf(k -> k.cell().world().equals(world));
    }
    void clear() { pending.clear(); proofs.clear(); }
}

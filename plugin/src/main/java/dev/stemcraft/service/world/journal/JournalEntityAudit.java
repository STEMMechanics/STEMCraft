package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDeathEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

/** Read-only exact entity identity for a bounded set of deliberate spawns and observed mob deaths. */
final class JournalEntityAudit {
    private static final int MAX_PENDING=256, MAX_TRACKED=1024;
    private static final long TRACK_MS=20*60*1_000L;
    record DeathInventory(int slots,String contents) {}
    record Entry(long operation,UUID world,long time,int x,int y,int z,UUID entity,String kind,
                 String action,String cause,String actor,UUID player,String mode,DeathInventory inventory) {
        Entry(long operation,UUID world,long time,int x,int y,int z,UUID entity,String kind,
              String action,String cause,String actor,UUID player,String mode) {
            this(operation,world,time,x,y,z,entity,kind,action,cause,actor,player,mode,null);
        }
    }
    private final STEMCraftAPI api;
    private final JournalStore store;
    private final List<Entry> pending=new ArrayList<>();
    private final LinkedHashMap<UUID,Seen> spawns=new LinkedHashMap<>();
    private record Seen(UUID world,long time) {}
    private boolean warned,queued;

    JournalEntityAudit(STEMCraftAPI api,JournalStore store) { this.api=api; this.store=store; }

    void spawn(CreatureSpawnEvent event) {
        if (event.isCancelled()) return;
        switch (event.getSpawnReason()) {
            case SPAWNER_EGG,DISPENSE_EGG,BREEDING,COMMAND -> {
                var entity=event.getEntity();
                long now=System.currentTimeMillis();
                spawns.values().removeIf(seen -> now-seen.time()>TRACK_MS);
                if (spawns.size()>=MAX_TRACKED) spawns.pollFirstEntry();
                spawns.put(entity.getUniqueId(),new Seen(entity.getWorld().getUID(),now));
                capture(entity,"entity-spawn",event.getSpawnReason().name(),null,now);
            }
            default -> {}
        }
    }

    void death(EntityDeathEvent event) {
        if (event.isCancelled() || event.getEntity() instanceof Player) return;
        var entity=event.getEntity();
        var previous=spawns.remove(entity.getUniqueId());
        var source=event.getDamageSource();
        var player=source.getCausingEntity() instanceof Player p ? p : null;
        long now=System.currentTimeMillis();
        if (player==null && (previous==null || now-previous.time()>TRACK_MS
            || !previous.world().equals(entity.getWorld().getUID()))) return;
        capture(entity,"entity-death",source.getDamageType().getKey().toString(),player,now);
    }

    private void capture(Entity entity,String action,String cause,Player actor,long time) {
        var at=entity.getLocation();
        enqueue(new Entry(0,entity.getWorld().getUID(),time,at.getBlockX(),at.getBlockY(),at.getBlockZ(),
            entity.getUniqueId(),entity.getType().getKey().toString(),action,cause,actor==null?null:actor.getName(),
            actor==null?null:actor.getUniqueId(),actor==null?null:actor.getGameMode().name()));
    }

    void enqueue(Entry entry) {
        if (entry==null) return;
        if (pending.size()>=MAX_PENDING) {
            if (!warned) api.messages().warn("Entity audit limit reached; some entity events were skipped.");
            warned=true;
            return;
        }
        pending.add(entry);
        if (!queued) {
            queued=true;
            api.tasks().runLater(1,this::flush);
        }
    }

    void flush() {
        queued=false;
        if (pending.isEmpty()) return;
        var batch=List.copyOf(pending);
        pending.clear();
        try { store.appendEntities(batch); }
        catch (IllegalStateException failure) {
            api.messages().warn("Entity audit could not save a batch; historical entity coverage is incomplete.",failure);
        }
    }

    void forgetWorld(UUID world) {
        spawns.values().removeIf(seen -> seen.world().equals(world));
        pending.removeIf(entry -> entry.world().equals(world));
    }

    void clear() { spawns.clear(); pending.clear(); queued=false; warned=false; }
}

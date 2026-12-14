package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Item;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDropItemEvent;

import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;

/** Proves one ordinary Survival break using Paper's exact block-to-item entity event. */
final class JournalSurvivalBreak {
    static final String ACTION="survival-break-drop";
    private static final int MAX_CAPTURES=512, TTL=4_800;
    private static final int[][] FACES={{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};
    private record Pending(UUID id,UUID player,Cell cell,String original,int tick) {}
    record Proof(UUID id,UUID player,Cell cell,String original,UUID item,String stack,int tick) {}
    record Candidate(long operation,Proof proof,Plan plan) {}

    private final Map<Cell,Pending> pending=new HashMap<>();
    private final Map<UUID,Proof> proofs=new HashMap<>();

    UUID begin(BlockBreakEvent event,int tick) {
        if (event.isCancelled() || event.getPlayer().getGameMode()!=GameMode.SURVIVAL || !event.isDropItems()
            || event.getExpToDrop()!=0) return null;
        var block=event.getBlock();
        String data=block.getBlockData().getAsString();
        if (!JournalPlacementRollback.isPlain(data) || !hasStableNeighbors(block)) return null;
        pending.values().removeIf(c -> c.tick()!=tick);
        proofs.values().removeIf(c -> expired(c.tick(),tick));
        var cell=new Cell(block.getWorld().getUID(),block.getX(),block.getY(),block.getZ());
        if (pending.size()>=MAX_CAPTURES || proofs.size()>=MAX_CAPTURES || pending.containsKey(cell)) {
            pending.remove(cell);
            return null;
        }
        UUID id=UUID.randomUUID();
        pending.put(cell,new Pending(id,event.getPlayer().getUniqueId(),cell,data,tick));
        return id;
    }

    void drops(BlockDropItemEvent event,int tick) {
        var block=event.getBlockState();
        var cell=new Cell(block.getWorld().getUID(),block.getX(),block.getY(),block.getZ());
        var p=pending.remove(cell);
        if (p==null || event.isCancelled() || p.tick()!=tick || !p.player().equals(event.getPlayer().getUniqueId())
            || !p.original().equals(block.getBlockData().getAsString()) || event.getItems().size()!=1) return;
        var item=event.getItems().getFirst();
        var stack=item.getItemStack();
        if (stack.getAmount()!=1 || stack.hasItemMeta() || !expectedDrop(p.original(),stack.getType().getKey().toString())) return;
        proofs.put(p.id(),new Proof(p.id(),p.player(),cell,p.original(),item.getUniqueId(),
            Base64.getEncoder().encodeToString(stack.serializeAsBytes()),tick));
    }

    static boolean expectedDrop(String original,String actual) {
        return original.equals(actual)
            || "minecraft:stone".equals(original) && "minecraft:cobblestone".equals(actual)
            || "minecraft:deepslate".equals(original) && "minecraft:cobbled_deepslate".equals(actual);
    }

    private static boolean hasStableNeighbors(Block block) {
        var world=block.getWorld();
        for (var face:FACES) {
            int x=block.getX()+face[0],y=block.getY()+face[1],z=block.getZ()+face[2];
            if (y<world.getMinHeight() || y>=world.getMaxHeight() || !world.isChunkLoaded(x>>4,z>>4)) return false;
            var data=world.getBlockAt(x,y,z).getBlockData().getAsString();
            if (!JournalWaterRollback.air(data) && !JournalPlacementRollback.isPlain(data)) return false;
        }
        return true;
    }

    private static boolean expired(int capture,int now) { return Integer.toUnsignedLong(now-capture)>TTL; }
    boolean observed(UUID cause,int tick) { return proof(cause,tick)!=null; }
    private Proof proof(UUID cause,int tick) {
        var p=proofs.get(cause);
        if (p!=null && !expired(p.tick(),tick)) return p;
        proofs.remove(cause);
        return null;
    }
    void invalidate(UUID id) { proofs.values().removeIf(p -> p.item().equals(id)); }
    void clearWorld(UUID world) {
        pending.keySet().removeIf(c -> c.world().equals(world));
        proofs.values().removeIf(p -> p.cell().world().equals(world));
    }
    void clear() { pending.clear(); proofs.clear(); }

    private static Item current(World world,Proof p) {
        if (!(Bukkit.getEntity(p.item()) instanceof Item item) || !item.isValid() || item.isDead()
            || !world.equals(item.getWorld())
            || !p.stack().equals(Base64.getEncoder().encodeToString(item.getItemStack().serializeAsBytes()))) return null;
        var at=item.getLocation();
        return world.isChunkLoaded(at.getBlockX()>>4,at.getBlockZ()>>4) ? item : null;
    }

    Candidate preview(World world,JournalStore store,long operation,long captureSince) {
        var entries=store.find(new JournalStore.Filter(world.getUID(),captureSince,null,null,"SURVIVAL",null,null,null,
            ACTION,operation),0,2);
        if (entries.size()!=1) throw unsupported();
        var row=entries.getFirst();
        var before=row.change();
        var p=proof(row.incidentId(),Bukkit.getCurrentTick());
        var cell=new Cell(world.getUID(),before.x(),before.y(),before.z());
        if (p==null || !before.reversible() || !p.cell().equals(cell) || !p.original().equals(before.before())
            || !JournalWaterRollback.air(before.after()) || before.beforeItems()!=null || before.afterItems()!=null
            || current(world,p)==null) throw unsupported();
        if (!store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,cell.x(),cell.y(),cell.z()),
            operation,1).isEmpty()) throw new IllegalArgumentException("A newer change touches this broken block.");
        var access=new JournalPlacementRollback(world);
        var change=new Change(cell,before.after(),before.before());
        if (!before.after().equals(access.read(cell)) || !access.canWriteIgnoring(change,Set.of(p.item())))
            throw new IllegalArgumentException("The broken position is no longer safe to restore.");
        return new Candidate(operation,p,new Plan(List.of(change),List.of(row.id()),Map.of()));
    }

    void apply(STEMCraftAPI api,JournalStore store,World world,Candidate candidate,String actor,UUID player,String mode) {
        if (!Bukkit.isPrimaryThread() || Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording())
            throw new IllegalArgumentException("Survival block rollback requires the main thread and no active recording.");
        var proof=candidate.proof();
        var position=proof.cell();
        var builder=new JournalPlacementRollback(world);
        var access=new JournalRollbackExecutor.WorldAccess() {
            @Override public String read(Cell cell) { return builder.read(cell); }
            @Override public boolean canWrite(Change change) { return builder.canWriteIgnoring(change,Set.of(proof.item())); }
            @Override public void write(Cell cell,String replacement) { builder.write(cell,replacement); }
        };
        var drop=new JournalRollbackIntents.Drop(proof.item(),position.x(),position.y(),position.z(),
            Base64.getDecoder().decode(proof.stack()));
        var durable=new JournalRollbackIntents(api,world.getUID(),(connection,plan) -> store.append(connection,
            world.getUID(),System.currentTimeMillis(),actor,player,mode,"journal-survival-break-rollback",plan.changes().stream()
                .map(c -> new JournalStore.Change(c.cell().x(),c.cell().y(),c.cell().z(),c.expected(),c.replacement(),null,null,false))
                .toList()),List.of(drop));
        JournalRollbackExecutor.apply(UUID.randomUUID(),candidate.plan(),access,durable,1,() -> {
            var item=current(world,proof);
            if (item==null) throw new IllegalStateException("The original item changed after saving recovery evidence.");
            item.remove();
            if (item.isValid() && !item.isDead()) throw new IllegalStateException("Could not remove the original item.");
            proofs.remove(proof.id());
        });
    }

    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("The original one-item Survival drop was not proved, is no longer live, or changed.");
    }
}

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
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;

/** Proves ordinary Survival breaks using Paper's exact block-to-item entity event. */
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
        if (!JournalBuildingBlocks.supported(data) || !hasStableNeighbors(block)) return null;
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
        if (!JournalBuildingBlocks.supported(original) || original.contains("_slab[type=double,")) return false;
        int properties=original.indexOf('[');
        String block=properties<0 ? original : original.substring(0,properties);
        return block.equals(actual)
            || "minecraft:stone".equals(block) && "minecraft:cobblestone".equals(actual)
            || "minecraft:deepslate".equals(block) && "minecraft:cobbled_deepslate".equals(actual);
    }

    private static boolean hasStableNeighbors(Block block) {
        var world=block.getWorld();
        for (var face:FACES) {
            int x=block.getX()+face[0],y=block.getY()+face[1],z=block.getZ()+face[2];
            if (y<world.getMinHeight() || y>=world.getMaxHeight() || !world.isChunkLoaded(x>>4,z>>4)) return false;
            var data=world.getBlockAt(x,y,z).getBlockData().getAsString();
            if (!JournalWaterRollback.air(data) && !JournalBuildingBlocks.supported(data)) return false;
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
    Proof pickupProof(UUID item,int tick) {
        return proofs.values().stream().filter(p -> p.item().equals(item) && !expired(p.tick(),tick))
            .findFirst().orElse(null);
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

    /** Only an entire selection of distinct, witnessed breaks can reclaim items in a general rollback. */
    List<Proof> batch(World world,List<JournalStore.Entry> rows) {
        if (rows.isEmpty() || rows.size()>JournalPlainRecovery.MAX_BUILD_CHANGES) return List.of();
        var items=new HashSet<UUID>();
        var cells=new HashSet<Cell>();
        var result=new ArrayList<Proof>();
        int tick=Bukkit.getCurrentTick();
        for (var row:rows) {
            if (!ACTION.equals(row.action()) || !JournalPlacementRollback.blocksOnly(row)) return List.of();
            var c=row.change();
            var p=proof(row.incidentId(),tick);
            if (p==null || !p.cell().equals(new Cell(world.getUID(),c.x(),c.y(),c.z()))
                || !p.original().equals(c.before()) || current(world,p)==null
                || !items.add(p.item()) || !cells.add(p.cell())) return List.of();
            result.add(p);
        }
        return List.copyOf(result);
    }

    void apply(STEMCraftAPI api,JournalStore store,World world,Candidate candidate,String actor,UUID player,String mode) {
        apply(api,store,world,candidate.plan(),List.of(candidate.proof()),actor,player,mode);
    }

    void apply(STEMCraftAPI api,JournalStore store,World world,Plan plan,List<Proof> selected,String actor,UUID player,String mode) {
        if (!Bukkit.isPrimaryThread() || Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording())
            throw new IllegalArgumentException("Survival block rollback requires the main thread and no active recording.");
        var byCell=new HashMap<Cell,Proof>();
        var ids=new HashSet<UUID>();
        var drops=new ArrayList<JournalRollbackIntents.Drop>();
        for (var p:selected) {
            var position=p.cell();
            if (byCell.put(position,p)!=null || !ids.add(p.item()) || current(world,p)==null) throw unsupported();
            drops.add(new JournalRollbackIntents.Drop(p.item(),position.x(),position.y(),position.z(),
                Base64.getDecoder().decode(p.stack())));
        }
        if (plan.changes().size()!=selected.size() || !plan.skippedOperations().isEmpty()) throw unsupported();
        for (var change:plan.changes()) {
            var p=byCell.get(change.cell());
            if (p==null || !JournalWaterRollback.air(change.expected()) || !change.replacement().equals(p.original()))
                throw unsupported();
        }
        var builder=new JournalPlacementRollback(world);
        var access=new JournalRollbackExecutor.WorldAccess() {
            @Override public String read(Cell cell) { return builder.read(cell); }
            @Override public boolean canWrite(Change change) { return builder.canWriteIgnoring(change,ids); }
            @Override public void write(Cell cell,String replacement) { builder.write(cell,replacement); }
        };
        var durable=new JournalDropSettlement(api,store,world,actor,player,mode,drops);
        JournalRollbackExecutor.apply(UUID.randomUUID(),plan,access,durable,JournalPlainRecovery.MAX_BUILD_CHANGES,() -> {
            if (selected.stream().anyMatch(p -> current(world,p)==null)) throw unsupported();
            for (var p:selected) {
                var item=current(world,p);
                if (item==null) throw unsupported();
                item.remove();
                if (item.isValid() && !item.isDead()) throw new IllegalStateException("Could not remove the original item.");
                proofs.remove(p.id());
            }
        });
    }

    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("The original one-item Survival drop was not proved, is no longer live, or changed.");
    }
}

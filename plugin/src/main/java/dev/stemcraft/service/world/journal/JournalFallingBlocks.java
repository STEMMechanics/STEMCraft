package dev.stemcraft.service.world.journal;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.FallingBlock;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;

/** Matches one falling entity's stable starting and landing positions, never a mere material guess. */
final class JournalFallingBlocks {
    private static final int MAX_PENDING=512;
    private static final long MAX_FALL_TICKS=600;
    static final String ACTION="falling-block";
    private static final Set<String> MATERIALS=Set.of("minecraft:sand","minecraft:red_sand","minecraft:gravel");
    private static final Set<String> AIR=Set.of("minecraft:air","minecraft:cave_air","minecraft:void_air");
    private record Start(Cell source,String material,long time) {}
    private record Landing(Start start,Cell destination,String before) {}
    private final Map<UUID,Start> falling=new HashMap<>();
    private final Map<UUID,Landing> landings=new HashMap<>();
    private final Predicate<World> enabled;
    private final Consumer<JournalStore.PendingOperation> append;
    private final BiConsumer<UUID,String> gap;
    private final BiConsumer<Long,Runnable> later;

    JournalFallingBlocks(Predicate<World> enabled,Consumer<JournalStore.PendingOperation> append,
                         BiConsumer<UUID,String> gap,BiConsumer<Long,Runnable> later) {
        this.enabled=enabled; this.append=append; this.gap=gap; this.later=later;
    }
    /** Returns false for unrelated entity changes, which retain ordinary audit handling. */
    boolean capture(EntityChangeBlockEvent event) {
        if (!(event.getEntity() instanceof FallingBlock entity)) return false;
        Block block=event.getBlock();
        World world=block.getWorld();
        String material=entity.getBlockData().getAsString();
        if (!supported(material) || !enabled.test(world)) return false;
        UUID entityId=entity.getUniqueId();
        Cell cell=new Cell(world.getUID(),block.getX(),block.getY(),block.getZ());
        String old=block.getBlockData().getAsString();
        String next=event.getBlockData().getAsString();
        if (air(next) && material.equals(old)) {
            if (falling.size()+landings.size()>=MAX_PENDING || falling.containsKey(entityId) || landings.containsKey(entityId)) {
                gap.accept(cell.world(),"falling-block capture limit or duplicate source");
                return false;
            }
            if (blockedCell(cell)) {
                invalidate(cell);
                gap.accept(cell.world(),"overlapping falling-block movements");
                return false;
            }
            var start=new Start(cell,old,System.currentTimeMillis());
            falling.put(entityId,start);
            // Expire on a scheduler tick, not inside the next captured block event.
            later.accept(MAX_FALL_TICKS,() -> {
                if (falling.remove(entityId,start)) persistUnlinkedSource(start);
            });
            return true;
        }
        Start start=falling.remove(entityId);
        if (start==null) return false;
        if (!material.equals(next) || !air(old) || !sameColumnDown(start.source(),cell) || blockedCell(cell)) {
            gap.accept(start.source().world(),"unverified falling-block destination");
            later.accept(1L,() -> persistUnlinkedSource(start));
            return false;
        }
        var landing=new Landing(start,cell,old);
        landings.put(entityId,landing);
        later.accept(1L,() -> finish(entityId,landing));
        return true;
    }
    /** Call before passing ordinary observations that could disturb an outstanding source or landing. */
    void invalidate(Cell cell) {
        falling.values().removeIf(start -> {
            if (!start.source().equals(cell)) return false;
            gap.accept(cell.world(),"a second edit touched a falling-block source");
            return true;
        });
        landings.values().removeIf(land -> {
            if (!land.start().source().equals(cell) && !land.destination().equals(cell)) return false;
            gap.accept(cell.world(),"a second edit touched a falling-block move");
            return true;
        });
    }
    void forgetWorld(UUID world) {
        falling.values().removeIf(start -> start.source().world().equals(world));
        landings.values().removeIf(landing -> landing.start().source().world().equals(world));
    }

    boolean blocksApply(UUID world) {
        return falling.values().stream().anyMatch(start -> start.source().world().equals(world))
            || landings.values().stream().anyMatch(land -> land.start().source().world().equals(world));
    }
    private void persistUnlinkedSource(Start start) {
        Cell source=start.source();
        World world=Bukkit.getWorld(source.world());
        if (world==null || !loaded(world,source)) {
            gap.accept(source.world(),"falling source was unloaded before it could be verified");
            return;
        }
        String after=state(world,source);
        if (!air(after)) {
            gap.accept(source.world(),"unlinked falling source did not remain clear");
            return;
        }
        emit(new JournalStore.PendingOperation(source.world(),start.time(),null,null,null,"falling-unlinked",List.of(
            new JournalStore.Change(source.x(),source.y(),source.z(),start.material(),after,null,null,false))));
    }
    private void emit(JournalStore.PendingOperation operation) {
        try { append.accept(operation); }
        catch (RuntimeException error) { gap.accept(operation.world(),"could not persist falling-block history"); }
    }
    private boolean blockedCell(Cell position) {
        return falling.values().stream().anyMatch(start -> start.source().equals(position))
            || landings.values().stream().anyMatch(land -> land.start().source().equals(position) || land.destination().equals(position));
    }
    private void finish(UUID id,Landing landing) {
        if (!landings.remove(id,landing)) return;
        Start start=landing.start();
        UUID worldId=start.source().world();
        World world=Bukkit.getWorld(worldId);
        if (world==null || !loaded(world,start.source()) || !loaded(world,landing.destination())) {
            gap.accept(worldId,"falling-block chunks unloaded before verification");
            return;
        }
        String sourceAfter=state(world,start.source()),destinationAfter=state(world,landing.destination());
        if (!air(sourceAfter) || !start.material().equals(destinationAfter)) {
            gap.accept(worldId,"falling-block source or destination did not match after landing");
            return;
        }
        emit(new JournalStore.PendingOperation(worldId,start.time(),null,null,null,ACTION,List.of(
            row(start.source(),start.material(),sourceAfter),row(landing.destination(),landing.before(),destinationAfter))));
    }
    private static JournalStore.Change row(Cell cell,String before,String after) {
        return new JournalStore.Change(cell.x(),cell.y(),cell.z(),before,after,null,null,true);
    }
    private static boolean loaded(World world,Cell cell) { return world.isChunkLoaded(cell.x()>>4,cell.z()>>4); }
    private static String state(World world,Cell cell) { return world.getBlockAt(cell.x(),cell.y(),cell.z()).getBlockData().getAsString(); }

    static boolean supported(String state) { return MATERIALS.contains(state); }
    static boolean transition(String before,String after) {
        return (supported(before) && air(after)) || (air(before) && supported(after));
    }
    static boolean sameColumnDown(Cell source,Cell destination) {
        return source.world().equals(destination.world()) && source.x()==destination.x() && source.z()==destination.z()
            && source.y()>destination.y();
    }
    private static boolean air(String state) { return AIR.contains(state); }

    /** Keep the exact pair and remove the landed copy before restoring the original copy. */
    static Optional<List<Change>> order(List<Change> changes) {
        var removes=new ArrayList<Change>();
        var restores=new ArrayList<Change>();
        var others=new ArrayList<Change>();
        Set<Cell> unique=new HashSet<>();
        for (var change:changes) {
            if (!unique.add(change.cell())) return Optional.empty();
            String before=change.expected(),after=change.replacement();
            if (!supported(before) && !supported(after)) { others.add(change); continue; }
            if (!transition(before,after)) return Optional.empty();
            (supported(before) ? removes : restores).add(change);
        }
        if (removes.size()!=restores.size()) return Optional.empty();
        // Reordering unrelated container, fluid or block writes would invalidate their own safety assumptions.
        if (!removes.isEmpty() && !others.isEmpty()) return Optional.empty();
        if (removes.isEmpty()) return Optional.of(List.copyOf(changes));
        for (var restore:restores) {
            long matches=removes.stream().filter(remove -> paired(restore,remove)).count();
            if (matches!=1) return Optional.empty();
        }
        for (var remove:removes) {
            long matches=restores.stream().filter(restore -> paired(restore,remove)).count();
            if (matches!=1) return Optional.empty();
        }
        removes.addAll(restores);
        return Optional.of(List.copyOf(removes));
    }
    private static boolean paired(Change restore,Change remove) {
        return restore.replacement().equals(remove.expected()) && sameColumnDown(restore.cell(),remove.cell());
    }
}

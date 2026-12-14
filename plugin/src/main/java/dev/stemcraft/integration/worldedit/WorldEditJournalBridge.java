package dev.stemcraft.integration.worldedit;

import com.sk89q.worldedit.EditSession.Stage;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.event.extent.EditSessionEvent;
import com.sk89q.worldedit.entity.BaseEntity;
import com.sk89q.worldedit.entity.Entity;
import com.sk89q.worldedit.util.Location;
import com.sk89q.worldedit.world.biome.BiomeType;
import com.sk89q.worldedit.extent.AbstractDelegateExtent;
import com.sk89q.worldedit.extent.Extent;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.util.eventbus.Subscribe;
import com.sk89q.worldedit.world.block.BlockStateHolder;
import org.bukkit.Bukkit;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/** Optional observer. Never changes permission decisions, write payloads or edit results. */
public final class WorldEditJournalBridge implements AutoCloseable {
    public record Actor(UUID id,String name,String gameMode) {}
    public record Cell(int x,int y,int z,String before,String after,byte[] beforeMetadata,byte[] afterMetadata,boolean reversible) {
        public Cell {
            beforeMetadata=copy(beforeMetadata);
            afterMetadata=copy(afterMetadata);
        }
        public Cell(int x,int y,int z,String before,String after) { this(x,y,z,before,after,null,null,false); }
        @Override public byte[] beforeMetadata() { return copy(beforeMetadata); }
        @Override public byte[] afterMetadata() { return copy(afterMetadata); }
        public int metadataBytes() {
            return (beforeMetadata==null ? 0 : beforeMetadata.length)+(afterMetadata==null ? 0 : afterMetadata.length);
        }
        private static byte[] copy(byte[] metadata) { return metadata==null ? null : metadata.clone(); }
    }
    public record Batch(UUID world,Actor actor,long time,String source,List<Cell> cells) {
        public Batch { cells=List.copyOf(cells); }
    }
    public interface Sink {
        /** May be invoked by a FAWE worker; enqueue immutable data only. */
        void batch(Batch batch);
        void gap(UUID world,String reason);
        /** Acquire before a hooked asynchronous chunk write; completion may be on a different worker. */
        Runnable beginFaweWrite(UUID world);
    }
    private final Sink sink;
    private final ClassLoader fawe;
    private final Thread mainThread=Thread.currentThread();
    private volatile Map<String,UUID> worlds=Map.of();
    private final Function<UUID,String> modeOnMainThread;
    private volatile boolean active;

    public WorldEditJournalBridge(ClassLoader fawe,Sink sink,Function<UUID,String> modeOnMainThread) {
        this.fawe=fawe;
        this.sink=sink;
        this.modeOnMainThread=modeOnMainThread;
    }

    /** Publish immutable name/UUID snapshots from the server thread. */
    public void updateTargets(Map<String,UUID> worlds) { this.worlds=Map.copyOf(worlds); }
    public void start() {
        WorldEdit.getInstance().getEventBus().register(this);
        active=true;
    }
    @Override public void close() {
        active=false;
        WorldEdit.getInstance().getEventBus().unregister(this);
    }

    @Subscribe
    public void onSession(EditSessionEvent event) {
        if (!active || event.getStage()!=Stage.BEFORE_CHANGE || event.getWorld()==null) return;
        UUID world=worlds.get(event.getWorld().getName());
        if (world==null) return;
        Actor actor=null;
        if (event.getActor() instanceof com.sk89q.worldedit.entity.Player player) {
            UUID id=player.getUniqueId();
            // Worker snapshots are not guaranteed to reflect the exact mode at edit time.
            actor=new Actor(id,player.getName(),null);
        }
        if (fawe!=null) {
            final Actor editActor=actor;
            try {
                if (FaweJournalPostProcessor.install(fawe,event.getExtent(),cells -> {
                    if (active) sink.batch(new Batch(world,editActor,System.currentTimeMillis(),"fawe",cells));
                },reason -> { if (active) sink.gap(world,reason); },
                    () -> active ? sink.beginFaweWrite(world) : () -> {})) return;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                // An audit extension must not stop FAWE from applying the user's edit.
            }
            sink.gap(world,"FAWE queue observer unavailable for this edit session.");
            return;
        }
        event.setExtent(new ObservedExtent(event.getExtent(),world,actor));
    }

    private static boolean sameBlock(String editor,String observed) {
        return editor.equals(observed) || Bukkit.createBlockData(editor).equals(Bukkit.createBlockData(observed));
    }

    private final class ObservedExtent extends AbstractDelegateExtent {
        private final UUID world;
        private final Actor actor;
        private ObservedExtent(Extent delegate,UUID world,Actor actor) {
            super(delegate); this.world=world; this.actor=actor;
        }
        @Override public <T extends BlockStateHolder<T>> boolean setBlock(BlockVector3 pos,T value) throws WorldEditException {
            if (!active) return super.setBlock(pos,value);
            if (Thread.currentThread()!=mainThread) {
                sink.gap(world,"An asynchronous standard WorldEdit change could not be observed safely.");
                return super.setBlock(pos,value);
            }
            String before=null;
            WorldEditTileSnapshot.Sample beforeTile=null;
            boolean tiles=false;
            try {
                var original=getExtent().getFullBlock(pos);
                before=original.toImmutableState().getAsString();
                tiles=original.hasNbtData() || value.toBaseBlock().hasNbtData() || WorldEditTileSnapshot.candidate(before)
                    || WorldEditTileSnapshot.candidate(value.toImmutableState().getAsString());
                if (tiles) beforeTile=WorldEditTileSnapshot.at(world,pos.x(),pos.y(),pos.z()).orElse(null);
            }
            catch (RuntimeException | LinkageError ignored) { sink.gap(world,"Could not read a WorldEdit starting block."); }
            boolean applied;
            try { applied=super.setBlock(pos,value); }
            catch (WorldEditException | RuntimeException error) {
                sink.gap(world,"A WorldEdit write threw before its final state could be verified.");
                throw error;
            }
            if (before==null) return applied;
            if (!applied) {
                if (tiles) {
                    try {
                        var observed=WorldEditTileSnapshot.at(world,pos.x(),pos.y(),pos.z()).orElse(null);
                        if (beforeTile==null || observed==null || !beforeTile.block().equals(observed.block())
                            || !Arrays.equals(beforeTile.metadata(),observed.metadata()))
                            sink.gap(world,"WorldEdit reported a failed tile write with an unclear final state.");
                    } catch (RuntimeException | LinkageError ignored) {
                        sink.gap(world,"WorldEdit's failed tile write could not be verified.");
                    }
                }
                return applied;
            }
            try {
                String after=getExtent().getBlock(pos).getAsString();
                Actor attributed=actor==null ? null : new Actor(actor.id(),actor.name(),modeOnMainThread.apply(actor.id()));
                Cell change=null;
                if (tiles) {
                    var afterTile=WorldEditTileSnapshot.at(world,pos.x(),pos.y(),pos.z()).orElse(null);
                    if (beforeTile==null || afterTile==null
                        || !sameBlock(before,beforeTile.block()) || !sameBlock(after,afterTile.block())) {
                        sink.gap(world,"WorldEdit tile change could not be verified in the live world.");
                    } else if (!before.equals(after) || !Arrays.equals(beforeTile.metadata(),afterTile.metadata())) {
                        boolean safe=beforeTile.block().equals(afterTile.block()) && WorldEditTileSnapshot.isSign(beforeTile.metadata())
                            && WorldEditTileSnapshot.isSign(afterTile.metadata());
                        change=new Cell(pos.x(),pos.y(),pos.z(),beforeTile.block(),afterTile.block(),beforeTile.metadata(),afterTile.metadata(),safe);
                    } else {
                        // An editor can buffer a tile update beyond this callback. Do not log that as observed.
                        sink.gap(world,"WorldEdit returned before any supported tile delta could be verified.");
                    }
                }
                if (change==null && !before.equals(after)) change=new Cell(pos.x(),pos.y(),pos.z(),before,after);
                if (change!=null) sink.batch(new Batch(world,attributed,System.currentTimeMillis(),"worldedit",List.of(change)));
            } catch (RuntimeException | LinkageError ignored) {
                sink.gap(world,"Could not read a WorldEdit ending block.");
            }
            return applied;
        }
        @Override public boolean setBiome(BlockVector3 pos,BiomeType biome) {
            var result=super.setBiome(pos,biome);
            if (active && result) sink.gap(world,"WorldEdit biome changes are not audited.");
            return result;
        }
        @Override public Entity createEntity(Location location,BaseEntity entity) {
            var result=super.createEntity(location,entity);
            if (active && result!=null) sink.gap(world,"WorldEdit entity changes are not audited.");
            return result;
        }
    }
}

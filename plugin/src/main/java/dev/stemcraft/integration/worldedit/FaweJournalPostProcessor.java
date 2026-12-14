package dev.stemcraft.integration.worldedit;

import com.sk89q.worldedit.extent.AbstractDelegateExtent;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.extent.Extent;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;
import dev.stemcraft.integration.worldedit.WorldEditJournalBridge.Cell;

/** Reflective compatibility adapter: no FAWE types in STEMCraft's linkage surface. */
final class FaweJournalPostProcessor {
    private static final String Q="com.fastasyncworldedit.core.queue.";
    private static final int MAX_CHUNK_CHANGES=32768;
    private static final int MAX_TILES=64;
    // That adapter stores original tile keys as world coordinates, not local chunk coordinates.
    private static final String VERIFIED_COPY="com.sk89q.worldedit.bukkit.adapter.impl.fawe.v26_3.PaperweightGetBlocks_Copy";
    private FaweJournalPostProcessor() {}

    static boolean install(ClassLoader loader,Extent initial,Consumer<List<Cell>> sink,Consumer<String> gap,
                           Supplier<Runnable> beginWrite)
        throws ReflectiveOperationException {
        Class<?> queue=loader.loadClass(Q+"IQueueExtent");
        Extent extent=initial;
        for (int i=0;i<8 && !queue.isInstance(extent) && extent instanceof AbstractDelegateExtent delegate;i++)
            extent=delegate.getExtent();
        if (!queue.isInstance(extent)) return false;
        Class<?> processor=loader.loadClass(Q+"IBatchProcessor");
        Class<?> chunk=loader.loadClass(Q+"IChunk");
        Class<?> get=loader.loadClass(Q+"IChunkGet");
        Class<?> set=loader.loadClass(Q+"IChunkSet");
        Object scope=loader.loadClass("com.fastasyncworldedit.core.extent.processor.ProcessorScope").getField("READING_BLOCKS").get(null);
        int reserved=((Number)loader.loadClass("com.sk89q.worldedit.world.block.BlockTypesCache$ReservedIDs")
            .getField("__RESERVED__").get(null)).intValue();
        Method installBefore=extent.getClass().getMethod("addProcessor",processor);
        Method installAfter=extent.getClass().getMethod("addPostProcessor",processor);
        if (installBefore.isDefault() || installAfter.isDefault()
            || !installBefore.canAccess(extent) || !installAfter.canAccess(extent)) return false;
        Method cx=chunk.getMethod("getX"),cz=chunk.getMethod("getZ");
        Method lo=set.getMethod("getMinSectionPosition"),hi=set.getMethod("getMaxSectionPosition");
        Method layer=set.getMethod("loadIfPresent",int.class);
        Method before=get.getMethod("getBlock",int.class,int.class,int.class);
        Method after=set.getMethod("getBlock",int.class,int.class,int.class);
        Method oldTiles=get.getMethod("tiles"),tiles=set.getMethod("tiles"),entities=set.getMethod("getEntities"),removed=set.getMethod("getEntityRemoves");
        Method hasBiomes=set.getMethod("hasBiomes");
        Method state=before.getReturnType().getMethod("getAsString");
        var pending=new IdentityHashMap<Object,ArrayDeque<Runnable>>();
        Object proxy=Proxy.newProxyInstance(loader,new Class<?>[]{processor},(self,method,args) -> {
            switch (method.getName()) {
                case "getScope": return scope;
                case "processSet": {
                    if (args[2]==null) return null;
                    // Do not hold a monitor while waiting for the short, synchronous journal write.
                    Runnable release;
                    try { release=beginWrite.get(); }
                    catch (RuntimeException error) {
                        gap.accept("FAWE could not acquire its before-write permit.");
                        throw error;
                    }
                    synchronized (pending) {
                        pending.computeIfAbsent(args[0], ignored -> new ArrayDeque<>()).addLast(release);
                    }
                    return args[2];
                }
                case "postProcess", "postProcessSet": {
                    Runnable release;
                    synchronized (pending) {
                        var permits=pending.get(args[0]);
                        release=permits==null ? null : permits.pollFirst();
                        if (permits!=null && permits.isEmpty()) pending.remove(args[0]);
                    }
                    try {
                        if (release==null) gap.accept("FAWE finished a write without the matching before-write callback.");
                        Object changes=args[2];
                        if (changes==null)
                            return method.getReturnType()==void.class ? null : CompletableFuture.completedFuture(null);
                        Map<?,?> submittedTiles=(Map<?,?>)tiles.invoke(changes);
                        Object copy=args[1];
                        boolean verifiedCopy=copy!=null && copy.getClass().getName().equals(VERIFIED_COPY);
                        Map<?,?> originalTiles=verifiedCopy ? (Map<?,?>)oldTiles.invoke(copy) : Map.of();
                        boolean tileLimit=submittedTiles.size()>MAX_TILES || originalTiles.size()>MAX_TILES;
                        Set<BlockVector3> checkedTiles=new HashSet<>();
                        Set<BlockVector3> checkedOriginalTiles=new HashSet<>();
                        if (!((Collection<?>)entities.invoke(changes)).isEmpty()
                            || !((Collection<?>)removed.invoke(changes)).isEmpty() || Boolean.TRUE.equals(hasBiomes.invoke(changes)))
                            gap.accept("FAWE edit included entities or biomes that are not audited.");
                        int chunkX=(int)cx.invoke(args[0]),chunkZ=(int)cz.invoke(args[0]);
                        int low=(int)lo.invoke(changes),high=(int)hi.invoke(changes);
                        if (high<low || high-low>64) throw new IllegalStateException("Unsupported FAWE section bounds");
                        var rows=new ArrayList<Cell>();
                        boolean relevantTile=false;
                        for (int section=low;section<=high;section++) {
                            char[] blocks=(char[])layer.invoke(changes,section);
                            if (blocks==null) continue;
                            if (blocks.length!=4096) throw new IllegalStateException("Unexpected FAWE chunk section length");
                            for (int i=0;i<blocks.length;i++) {
                                if (blocks[i]==reserved) continue;
                                int x=i&15,y=(section<<4)+(i>>8),z=(i>>4)&15;
                                String oldState=(String)state.invoke(before.invoke(args[1],x,y,z));
                                String newState=(String)state.invoke(after.invoke(changes,x,y,z));
                                var local=BlockVector3.at(x,y,z);
                                Object submitted=submittedTiles.get(local);
                                int wx=(chunkX<<4)+x,wz=(chunkZ<<4)+z;
                                boolean same=oldState.equals(newState);
                                Cell cell=null;
                                if (submitted!=null && !tileLimit && verifiedCopy && release!=null && same && WorldEditTileSnapshot.supportsSameBlockEdit(oldState)) {
                                    var originalPosition=BlockVector3.at(wx,y,wz);
                                    Object original=originalTiles.get(originalPosition);
                                    try {
                                        byte[] oldTile=WorldEditTileSnapshot.readFaweTile(oldState,original);
                                        byte[] newTile=WorldEditTileSnapshot.readFaweTile(newState,submitted);
                                        checkedTiles.add(local);
                                        checkedOriginalTiles.add(originalPosition);
                                        // Preserve even no-op snapshots until the server thread proves the queued final state.
                                        cell=new Cell(wx,y,wz,oldState,newState,oldTile,newTile,true);
                                    } catch (ReflectiveOperationException | RuntimeException | LinkageError unsupported) {
                                        relevantTile=true;
                                    }
                                }
                                if (!same && (WorldEditTileSnapshot.candidate(oldState) || WorldEditTileSnapshot.candidate(newState)))
                                    relevantTile=true;
                                if (cell==null && !same) {
                                    boolean clean=verifiedCopy && release!=null && !tileLimit && submitted==null
                                        && !originalTiles.containsKey(BlockVector3.at(wx,y,wz));
                                    cell=new Cell(wx,y,wz,oldState,newState,null,null,clean);
                                }
                                if (cell==null) continue;
                                if (rows.size()==MAX_CHUNK_CHANGES) throw new IllegalStateException("FAWE audit chunk limit exceeded");
                                rows.add(cell);
                            }
                        }
                        if (relevantTile || submittedTiles.size()!=checkedTiles.size()
                            || originalTiles.size()!=checkedOriginalTiles.size())
                            gap.accept("FAWE changed tile data without a provable supported before/after snapshot.");
                        if (!rows.isEmpty()) sink.accept(List.copyOf(rows));
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                        gap.accept("FAWE chunk could not be audited ("+error.getClass().getSimpleName()+").");
                    } finally {
                        if (release!=null) release.run();
                    }
                    return method.getReturnType()==void.class ? null : CompletableFuture.completedFuture(null);
                }
                case "toString": return "STEMCraft FAWE journal observer";
                case "hashCode": return System.identityHashCode(self);
                case "equals": return self==args[0];
                default: return InvocationHandler.invokeDefault(self,method,args==null ? new Object[0] : args);
            }
        });
        // Attach the completion side first. Never acquire a permit if it cannot be released.
        return installAfter.invoke(extent,proxy)==extent && installBefore.invoke(extent,proxy)==extent;
    }
}

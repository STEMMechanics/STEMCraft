package dev.stemcraft.integration.worldedit;

import com.sk89q.worldedit.extent.Extent;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.world.biome.BiomeType;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Predicate;

/** Uses FAWE's queue processor without a compile or runtime dependency on FAWE. */
final class FaweModeProtection {
    private static final String QUEUE = "com.fastasyncworldedit.core.queue.";

    private FaweModeProtection() { }

    static boolean install(ClassLoader loader, Extent extent, Predicate<BlockVector3> boundary, Runnable notice)
        throws ReflectiveOperationException {
        Class<?> queueType = loader.loadClass(QUEUE + "IQueueExtent");
        Object queue = extent;
        if (!queueType.isInstance(queue) && extent instanceof com.sk89q.worldedit.extent.AbstractDelegateExtent delegate) {
            // ParallelQueueExtent shares the holder of its underlying queue with its workers.
            queue = delegate.getExtent();
        }
        if (!queueType.isInstance(queue)) return false;

        Class<?> regionType = loader.loadClass("com.sk89q.worldedit.regions.Region");
        Class<?> processorType = loader.loadClass(QUEUE + "IBatchProcessor");
        Class<?> chunk = loader.loadClass(QUEUE + "IChunk");
        Class<?> get = loader.loadClass(QUEUE + "IChunkGet");
        Class<?> set = loader.loadClass(QUEUE + "IChunkSet");
        Method processSet = regionType.getMethod("processSet", chunk, get, set);
        Method trimNbt = processorType.getMethod("trimNBT", set, Function.class, Function.class);
        Method chunkX = chunk.getMethod("getX");
        Method chunkZ = chunk.getMethod("getZ");
        Method getBiomes = set.getMethod("getBiomes");
        Method minSection = set.getMethod("getMinSectionPosition");
        Method entityRemoves = set.getMethod("getEntityRemoves");
        Method addProcessor = queueType.getMethod("addProcessor", processorType);
        BlockVector3 min = extent.getMinimumPoint();
        BlockVector3 max = extent.getMaximumPoint();
        AtomicBoolean notified = new AtomicBoolean();
        Runnable warn = () -> {
            if (notified.compareAndSet(false, true)) notice.run();
        };

        Object processor = Proxy.newProxyInstance(loader, new Class<?>[] {regionType}, (proxy, method, args) -> {
            if (method.equals(processSet)) {
                try {
                    // Native clipping handles queued blocks, including FAST and parallel writes.
                    Object result = InvocationHandler.invokeDefault(proxy, method, args);
                    if (result == null) return null;
                    int x = ((Number) chunkX.invoke(args[0])).intValue() << 4;
                    int z = ((Number) chunkZ.invoke(args[0])).intValue() << 4;
                    // Also trim tile/entity-only edits with no pending block section.
                    Function<BlockVector3, Boolean> keepEntity = p -> allowed(boundary, p.x(), p.y(), p.z(), warn);
                    Function<BlockVector3, Boolean> keepTile = p -> allowed(boundary, x + p.x(), p.y(), z + p.z(), warn);
                    trimNbt.invoke(proxy, result, keepEntity, keepTile);
                    clipBiomes(boundary, (BiomeType[][]) getBiomes.invoke(result),
                        ((Number) minSection.invoke(result)).intValue(), x, z, warn);
                    // A queued removal supplies UUIDs but no position. Don't remove entities
                    // unless their coordinates can be checked (placed entities are clipped above).
                    Set<?> removals = (Set<?>) entityRemoves.invoke(result);
                    if (removals != null && !removals.isEmpty()) {
                        removals.clear();
                        warn.run();
                    }
                    return result;
                } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
                    // An unknown queue shape must not flush its unchecked chunk.
                    warn.run();
                    return null;
                }
            }

            return switch (method.getName()) {
                case "contains" -> {
                    if (args.length == 1) {
                        BlockVector3 p = (BlockVector3) args[0];
                        yield allowed(boundary, p.x(), p.y(), p.z(), warn);
                    }
                    // Do not reject an entire column when some of its heights may be permitted.
                    yield args.length == 2 || allowed(boundary, (int) args[0], (int) args[1], (int) args[2], warn);
                }
                // Corners alone can't prove an entire section is allowed (overlapping regions).
                case "containsEntireCuboid", "isGlobal" -> false;
                case "getMinimumPoint" -> min;
                case "getMaximumPoint" -> max;
                case "toString" -> "STEMCraft game-mode boundary";
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> {
                    if (!method.isDefault()) throw new UnsupportedOperationException(method.toString());
                    yield InvocationHandler.invokeDefault(proxy, method, args == null ? new Object[0] : args);
                }
            };
        });
        // The native queue, unlike a generic extent, actually registers the processor.
        if (queue.getClass().getMethod("addProcessor", processorType).isDefault()) {
            return false;
        }
        Object installed = addProcessor.invoke(queue, processor);
        return installed == queue;
    }

    private static boolean allowed(Predicate<BlockVector3> boundary, int x, int y, int z, Runnable warn) {
        if (boundary.test(BlockVector3.at(x, y, z))) return true;
        warn.run();
        return false;
    }

    private static void clipBiomes(Predicate<BlockVector3> boundary, BiomeType[][] biomes, int minSection,
                                   int x, int z, Runnable warn) {
        if (biomes == null) return;
        for (int section = 0; section < biomes.length; section++) {
            BiomeType[] layer = biomes[section];
            if (layer == null) continue;
            for (int cell = 0; cell < layer.length; cell++) {
                if (layer[cell] == null) continue;
                int bx = x + ((cell & 3) << 2);
                int bz = z + (((cell >> 2) & 3) << 2);
                int by = ((section + minSection) << 4) + ((cell >> 4) << 2);
                if (!wholeBiomeCellAllowed(boundary, bx, by, bz)) {
                    layer[cell] = null;
                    warn.run();
                }
            }
        }
    }

    private static boolean wholeBiomeCellAllowed(Predicate<BlockVector3> boundary, int x, int y, int z) {
        for (int dx = 0; dx < 4; dx++) {
            for (int dy = 0; dy < 4; dy++) {
                for (int dz = 0; dz < 4; dz++) {
                    if (!boundary.test(BlockVector3.at(x + dx, y + dy, z + dz))) return false;
                }
            }
        }
        return true;
    }
}

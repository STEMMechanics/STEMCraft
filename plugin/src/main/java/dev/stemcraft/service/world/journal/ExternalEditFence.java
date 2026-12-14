package dev.stemcraft.service.world.journal;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.StampedLock;

/** Coordinates a synchronous journal apply with the FAWE chunks observed by both queue hooks. */
final class ExternalEditFence {
    interface Permit extends AutoCloseable {
        @Override void close();
    }

    private static final class Gate {
        final StampedLock lock=new StampedLock();
        volatile Thread rollbackThread;
    }
    private final ConcurrentHashMap<UUID,Gate> worlds=new ConcurrentHashMap<>();

    Permit beginChunk(UUID world) {
        var gate=worlds.computeIfAbsent(world,ignored -> new Gate());
        if (gate.rollbackThread==Thread.currentThread()) {
            // A re-entrant edit on the rollback thread cannot safely wait on itself.
            throw new IllegalStateException("FAWE attempted a nested write during journal rollback.");
        }
        long stamp=gate.lock.readLock();
        var closed=new AtomicBoolean();
        // FAWE can complete the write on a different worker.
        return () -> { if (closed.compareAndSet(false,true)) gate.lock.unlockRead(stamp); };
    }

    Permit tryRollback(UUID world) {
        var gate=worlds.computeIfAbsent(world,ignored -> new Gate());
        long stamp=gate.lock.tryWriteLock();
        if (stamp==0) return null;
        gate.rollbackThread=Thread.currentThread();
        return () -> {
            gate.rollbackThread=null;
            gate.lock.unlockWrite(stamp);
        };
    }

    boolean hasWrites(UUID world) {
        var gate=worlds.get(world);
        return gate!=null && gate.lock.getReadLockCount()!=0;
    }
}

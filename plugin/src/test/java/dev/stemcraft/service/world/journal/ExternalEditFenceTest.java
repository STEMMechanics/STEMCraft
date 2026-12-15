package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ExternalEditFenceTest {
    @Test void rollbackRefusesActiveObservedChunksUntilAllCallbacksFinish() throws Exception {
        var fence=new ExternalEditFence();
        var world=UUID.randomUUID();
        var a=fence.beginChunk(world);
        var b=fence.beginChunk(world);
        assertTrue(fence.hasWrites(world));
        assertNull(fence.tryRollback(world));
        try (var other=fence.tryRollback(UUID.randomUUID())) { assertNotNull(other); }
        try (var worker=Executors.newSingleThreadExecutor()) {
            worker.submit(a::close).get(3,TimeUnit.SECONDS);
            assertNull(fence.tryRollback(world));
            worker.submit(b::close).get(3,TimeUnit.SECONDS);
            b.close(); // repeated after-write handling must not release another permit
            assertFalse(fence.hasWrites(world));
            try (var ready=fence.tryRollback(world)) { assertNotNull(ready); }
        }
    }

    @Test void newChunkWaitsDuringApplyAndResumesAfterThePermitCloses() throws Exception {
        var fence=new ExternalEditFence();
        var world=UUID.randomUUID();
        var started=new CountDownLatch(1);
        var entered=new CountDownLatch(1);
        try (var workers=Executors.newSingleThreadExecutor()) {
            var rollback=fence.tryRollback(world);
            assertNotNull(rollback);
            var chunk=workers.submit(() -> {
                started.countDown();
                try (var permit=fence.beginChunk(world)) {
                    assertNotNull(permit);
                    entered.countDown();
                }
            });
            try {
                assertTrue(started.await(3,TimeUnit.SECONDS));
                assertFalse(entered.await(100,TimeUnit.MILLISECONDS));
                assertThrows(IllegalStateException.class,() -> fence.beginChunk(world));
            } finally { rollback.close(); }
            chunk.get(3,TimeUnit.SECONDS);
            assertEquals(0,entered.getCount());
        }
    }
}

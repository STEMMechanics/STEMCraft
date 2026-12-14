package dev.stemcraft.service.world.journal;

import dev.stemcraft.integration.worldedit.WorldEditJournalBridge;
import java.util.Collections;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExternalJournalQueueTest {
    @Test void overflowReportsGapWithoutSplittingOperationsOrLosingPreviousBatch() {
        var queue=new ExternalJournalQueue();
        var world=UUID.randomUUID();
        var cell=new WorldEditJournalBridge.Cell(-16,-64,-1,"minecraft:air","minecraft:stone");
        var small=new WorldEditJournalBridge.Batch(world,null,1,"worldedit",Collections.nCopies(2,cell));
        var large=new WorldEditJournalBridge.Batch(world,null,2,"fawe",Collections.nCopies(32768,cell));
        queue.batch(small);
        queue.batch(large);
        assertEquals(java.util.List.of(small),queue.drain());
        assertTrue(queue.drainGaps().containsKey(world));
        queue.batch(large);
        assertEquals(java.util.List.of(large),queue.drain());
        assertTrue(queue.drainGaps().isEmpty());
    }
}

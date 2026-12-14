package dev.stemcraft.service.world.journal;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.entity.Mob;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JournalMobSettlementTest {
    @Test
    void unloadedChunkIsNotEvidenceOfRemoval() {
        var world=mock(World.class);
        var worldId=UUID.randomUUID();
        when(world.getUID()).thenReturn(worldId);
        UUID entity=UUID.randomUUID();
        var record=receipt(worldId,entity,entity);
        try (var bukkit=mockStatic(Bukkit.class)) {
            assertFalse(JournalMobSettlement.verifiedRemoval(world,record));
            verify(world,never()).getChunkAt(-2,2);
            bukkit.verifyNoInteractions();
        }
    }

    @Test
    void requiresEntitiesLoadedAndExactUuidAbsent() {
        var world=mock(World.class);
        var chunk=mock(Chunk.class);
        var worldId=UUID.randomUUID();
        var entity=UUID.randomUUID();
        when(world.getUID()).thenReturn(worldId);
        when(world.isChunkLoaded(-2,2)).thenReturn(true);
        when(world.getChunkAt(-2,2)).thenReturn(chunk);
        try (var bukkit=mockStatic(Bukkit.class)) {
            assertFalse(JournalMobSettlement.verifiedRemoval(world,receipt(worldId,entity,entity)));
            bukkit.verifyNoInteractions();
            when(chunk.isEntitiesLoaded()).thenReturn(true);
            var mob=mock(Mob.class);
            bukkit.when(() -> Bukkit.getEntity(entity)).thenReturn(mob).thenReturn(null);
            assertFalse(JournalMobSettlement.verifiedRemoval(world,receipt(worldId,entity,entity)));
            assertTrue(JournalMobSettlement.verifiedRemoval(world,receipt(worldId,entity,entity)));
            assertFalse(JournalMobSettlement.verifiedRemoval(world,receipt(worldId,entity,UUID.randomUUID())));
            assertFalse(JournalMobSettlement.verifiedRemoval(world,receipt(UUID.randomUUID(),entity,entity)));
        }
    }

    private static JournalMobSettlement.Receipt receipt(UUID world,UUID original,UUID result) {
        return new JournalMobSettlement.Receipt(UUID.randomUUID(),world,original,result,
            JournalMobSettlement.State.REMOVED,0,-17,64,32,"minecraft:cow",1,null,null,null);
    }
}

package dev.stemcraft.feature;

import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RegionSpawningFlagsTest {
    @Test
    void classifiesOnlyExplicitNaturalAndCommandSpawnReasons() {
        assertEquals("natural-spawning", RegionsFeature.spawnFlag(SpawnReason.NATURAL));
        assertEquals("natural-spawning", RegionsFeature.spawnFlag(SpawnReason.valueOf("CHUNK_GEN")));
        assertEquals("command-spawning", RegionsFeature.spawnFlag(SpawnReason.COMMAND));
        assertEquals("mob-spawning", RegionsFeature.spawnFlag(SpawnReason.CUSTOM));
        assertEquals("mob-spawning", RegionsFeature.spawnFlag(SpawnReason.SPAWNER_EGG));
        assertEquals("mob-spawning", RegionsFeature.spawnFlag(SpawnReason.SPAWNER));
    }
}

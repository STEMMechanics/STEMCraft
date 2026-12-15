package dev.stemcraft.service.world.journal;

import java.util.HashSet;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.plugin.java.JavaPlugin;

/** Disposable Paper read-back check. The damage fixtures exercise the actual journal commands. */
public final class BuildingBlockCatalogue extends JavaPlugin {
    @Override public void onEnable() {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            try {
                var world = Bukkit.getWorlds().getFirst();
                world.getChunkAt(0, 0);
                verify(world.getBlockAt(6, 210, 6));
            } finally {
                Bukkit.shutdown();
            }
        }, 40);
    }

    private void verify(Block block) {
        if (!block.getType().isAir()) throw new IllegalStateException("Expected an empty test cell");
        var materials = new HashSet<Material>();
        var states = new HashSet<String>();
        var initial = block.getBlockData();
        try {
            for (String data : JournalBuildingBlocks.STATES) {
                block.setBlockData(Bukkit.createBlockData(data), false);
                String actual = block.getBlockData().getAsString();
                // Pre-axis journal rows also accept bare deepslate.
                String expected = data.equals("minecraft:deepslate") ? "minecraft:deepslate[axis=y]" : data;
                if (!actual.equals(expected) || !JournalBuildingBlocks.supported(actual) || block.getState() instanceof TileState)
                    throw new IllegalStateException("Unexpected state for " + data + " read back as " + actual);
                materials.add(block.getType());
                states.add(actual);
            }
        } finally {
            block.setBlockData(initial, false);
        }
        getLogger().info("STEM_BUILDING_CATALOGUE_PASS materials=" + materials.size() + " states=" + states.size());
    }
}

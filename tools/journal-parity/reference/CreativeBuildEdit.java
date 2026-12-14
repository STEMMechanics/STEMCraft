package dev.stemcraft.service.world.journal;

import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.world.block.BlockTypes;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.plugin.java.JavaPlugin;

final class CreativeBuildEdit {
    static void clear(JavaPlugin plugin,World world,CreativeBuildScene scene,Runnable done) {
        var actor=BukkitAdapter.adapt(scene.actor());
        var target=BukkitAdapter.adapt(world);
        Runnable work=()->{
            var builder=WorldEdit.getInstance().newEditSessionBuilder().world(target).actor(actor);
            if (CreativeBuildScene.FAWE) builder.allowedRegions(new com.sk89q.worldedit.regions.Region[]{new com.sk89q.worldedit.regions.CuboidRegion(
                        BlockVector3.at(2,CreativeBuildScene.Y,3),BlockVector3.at(13,CreativeBuildScene.Y,10))}).fastMode(true);
            try (var edit=builder.build()) {
                for (int x=2;x<14;x++) for (int z=3;z<11;z++)
                    edit.setBlock(BlockVector3.at(x,CreativeBuildScene.Y,z),BlockTypes.AIR.getDefaultState());
                if (CreativeBuildScene.FAWE) edit.flushSession();
            } catch (Throwable e) {
                plugin.getLogger().log(java.util.logging.Level.SEVERE,"BUILD_EDIT_FAILED",e);
                Bukkit.getScheduler().runTask(plugin,Bukkit::shutdown);
                return;
            }
            Bukkit.getScheduler().runTaskLater(plugin,()->{
                try {
                    scene.verify(false);
                    plugin.getLogger().info("BUILD_EDIT_CLEARED_96");
                    done.run();
                } catch (Throwable e) {
                    plugin.getLogger().log(java.util.logging.Level.SEVERE,"BUILD_EDIT_FAILED",e);
                    Bukkit.shutdown();
                }
            },60);
        };
        if (CreativeBuildScene.FAWE) Bukkit.getScheduler().runTaskAsynchronously(plugin,work);
        else work.run();
    }
}

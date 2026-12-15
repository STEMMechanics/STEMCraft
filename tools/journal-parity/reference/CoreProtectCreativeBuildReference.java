package dev.stemcraft.service.world.journal;

import java.util.List;
import org.bukkit.*;
import static dev.stemcraft.service.world.journal.CreativeBuildScene.*;
import org.bukkit.plugin.java.JavaPlugin;
import net.coreprotect.CoreProtect;

public final class CoreProtectCreativeBuildReference extends JavaPlugin {
    private CreativeBuildScene scene;
    private Location centre;

    @Override public void onEnable() {
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            var world=Bukkit.getWorlds().getFirst();
            centre=new Location(world,8,CreativeBuildScene.Y,7);
            scene=new CreativeBuildScene(world);
            if (RESTART.equals("rollback")) {
                scene.verify(PLACE);
                apply(true);
                return;
            }
            if (EDITOR) {
                CreativeBuildEdit.clear(this,world,scene,()->Bukkit.getScheduler().runTaskLater(this,()->apply(true),160));
                return;
            }
            scene.change();
            Bukkit.getScheduler().runTaskLater(this,()->{
                if (RESTART.equals("seed")) scene.finish();
                else apply(true);
            },160);
        }),40);
    }
    private void apply(boolean rollback) {
        var api=CoreProtect.getInstance().getAPI();
        var names=List.of(CreativeBuildScene.NAME);
        Bukkit.getScheduler().runTaskAsynchronously(this,()->{
            try {
                if (rollback) api.performRollback(300,names,null,null,null,List.of(0,1),12,centre);
                else api.performRestore(300,names,null,null,null,List.of(0,1),12,centre);
                Bukkit.getScheduler().runTaskLater(this,()->step(()->{
                    scene.verify(rollback!=PLACE);
                    getLogger().info(rollback?"CP_CREATIVE_ROLLBACK_96_EXACT":"CP_CREATIVE_RESTORE_96_EXACT");
                    if(rollback) apply(false); else scene.finish();
                }),80);
            } catch(Throwable e) {
                Bukkit.getScheduler().runTask(this,()->step(()->{throw new IllegalStateException(e);}));
            }
        });
    }
    private void step(Runnable task) {
        try {task.run();} catch(Throwable e) {
            getLogger().log(java.util.logging.Level.SEVERE,"CP_BUILD_FAILED",e);
            Bukkit.shutdown();
        }
    }
}

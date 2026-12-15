package dev.stemcraft.service.world.journal;

import java.util.List;
import org.bukkit.*;
import static dev.stemcraft.service.world.journal.DamageScene.*;
import org.bukkit.plugin.java.JavaPlugin;
import net.coreprotect.CoreProtect;

public final class CoreProtectDamageReference extends JavaPlugin {
    private DamageScene scene;
    private Location centre;

    @Override public void onEnable() {
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            var world=Bukkit.getWorlds().getFirst();
            scene=new DamageScene(world);
            centre=scene.centre();
            scene.damage();
            getLogger().info("CP_DAMAGE_DESTROYED "+scene.destroyed());
            Bukkit.getScheduler().runTaskLater(this,()->step(()->{scene.snapshot();apply(true);}),160);
        }),40);
    }
    private void apply(boolean rollback) {
        var api=CoreProtect.getInstance().getAPI();
        var names=List.of(BLAST ? "#tnt" : NAME);
        Bukkit.getScheduler().runTaskAsynchronously(this,()->{
            try {
                if (rollback) api.performRollback(300,names,null,null,null,List.of(0,1),12,centre);
                else api.performRestore(300,names,null,null,null,List.of(0,1),12,centre);
                Bukkit.getScheduler().runTaskLater(this,()->step(()->{
                    scene.verify(rollback,false);
                    getLogger().info(rollback?"CP_DAMAGE_ROLLBACK_16_EXACT":"CP_DAMAGE_RESTORE_16_EXACT");
                    if(rollback) apply(false); else scene.finish();
                }),80);
            } catch(Throwable e) {
                Bukkit.getScheduler().runTask(this,()->step(()->{throw new IllegalStateException(e);}));
            }
        });
    }
    private void step(Runnable task) {
        try {task.run();} catch(Throwable e) {
            getLogger().log(java.util.logging.Level.SEVERE,"CP_DAMAGE_FAILED",e);
            Bukkit.shutdown();
        }
    }
}

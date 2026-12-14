package dev.stemcraft.parity;

import net.coreprotect.CoreProtect;
import net.coreprotect.CoreProtectAPI;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.plugin.java.JavaPlugin;
import java.util.List;

/** Real Paper block physics with only the audit backend under test on this world. */
public final class CoreProtectStickyLateralReference extends JavaPlugin {
    private World world;
    private CoreProtectAPI audit;
    private static final int Y=200;
    private static final boolean POWERED=Boolean.getBoolean("stem.parity.keep-piston-powered");
    @Override public void onEnable() {
        Bukkit.getScheduler().runTaskLater(this,() -> step(this::seed),40);
    }
    private void seed() {
        world=Bukkit.getWorlds().getFirst();
        audit=CoreProtect.getInstance().getAPI();
        if (!audit.isEnabled() || audit.APIVersion()!=13) throw new IllegalStateException("Expected CoreProtect API 13");
        world.getChunkAt(0,0);
        world.setChunkForceLoaded(0,0,true);
        world.addPluginChunkTicket(0,0,this);
        for (int x=2;x<13;x++) for (int z=2;z<13;z++) {
            block(x,Y-1,z).setType(Material.AIR,false);
            block(x,Y+1,z).setType(Material.AIR,false);
            block(x,Y,z).setType(Material.AIR,false);
        }
        block(3,Y,4).setType(Material.REDSTONE_BLOCK,false);
        block(4,Y,4).setBlockData(Bukkit.createBlockData("minecraft:sticky_piston[extended=true,facing=east]"),false);
        block(5,Y,4).setBlockData(Bukkit.createBlockData("minecraft:piston_head[facing=east,short=false,type=sticky]"),false);
        block(6,Y,4).setType(Material.SLIME_BLOCK,false);
        world.getBlockAt(6,Y,5).setType(Material.GOLD_BLOCK,false);
        Bukkit.getScheduler().runTaskLater(this,() -> block(3,Y,4).setType(Material.AIR,true),5);
        Bukkit.getScheduler().runTaskLater(this,() -> step(this::query),140);
    }
    private void query() {
        require(block(5,Y,4).getType()==Material.SLIME_BLOCK && block(6,Y,4).getType().isAir()
            && world.getBlockAt(5,Y,5).getType()==Material.GOLD_BLOCK && world.getBlockAt(6,Y,5).getType().isAir(),"Sticky piston did not pull.");
        var centre=new Location(world,5,Y,4);
        Bukkit.getScheduler().runTaskAsynchronously(this,() -> {
            try {
                var lookup=audit.performLookup(300,List.of("#piston"),null,null,null,List.of(0,1),8,centre);
                getLogger().info("PISTON_LOOKUP count="+(lookup==null ? "null" : lookup.size()));
                if (lookup!=null) for (var row:lookup) getLogger().info("PISTON_LOG "+String.join("|",row));
                require(lookup!=null && !lookup.isEmpty(),"CoreProtect did not return piston rows.");
                var applied=audit.performRollback(300,List.of("#piston"),null,null,null,List.of(0,1),8,centre);
                getLogger().info("PISTON_COREPROTECT_APPLY count="+(applied==null ? "null" : applied.size()));
                Bukkit.getScheduler().runTaskLater(this,() -> step(() -> {
                    getLogger().info("PISTON_AFTER powered="+POWERED+" base="+block(4,Y,4).getBlockData().getAsString()+" source="+block(5,Y,4).getType()+" destination="+block(6,Y,4).getType());
                    require(block(5,Y,4).getType().isAir() && block(6,Y,4).getType()==Material.SLIME_BLOCK
                        && world.getBlockAt(5,Y,5).getType().isAir() && world.getBlockAt(6,Y,5).getType()==Material.GOLD_BLOCK,"Reference did not restore the piston move.");
                    getLogger().info("CP_STICKY_LATERAL_PARITY_BASELINE_OK");
                    Bukkit.shutdown();
                }),40);
            } catch(Throwable error) {
                Bukkit.getScheduler().runTask(this,() -> step(() -> {throw new IllegalStateException(error);}));
            }
        });
    }
    private Block block(int x,int y,int z) { return world.getBlockAt(x,y,z); }
    private void step(Runnable step) {
        try { step.run(); } catch(Throwable error) {
            getLogger().log(java.util.logging.Level.SEVERE,"CP_PARITY_BASELINE_FAILED",error);
            Bukkit.shutdown();
        }
    }
    private static void require(boolean ok,String message) { if (!ok) throw new IllegalStateException(message); }
}

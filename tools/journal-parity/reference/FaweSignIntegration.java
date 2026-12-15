package dev.stemcraft.integration.worldedit;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.plugin.java.JavaPlugin;
import net.kyori.adventure.text.Component;
import java.util.*;
import java.util.concurrent.*;
public final class FaweSignIntegration extends JavaPlugin {
    private final Queue<WorldEditJournalBridge.Batch> batches=new ConcurrentLinkedQueue<>();
    private final Queue<String> gaps=new ConcurrentLinkedQueue<>();
    private volatile Throwable writeError;
    private volatile boolean editorFinished;
    private WorldEditJournalBridge bridge;
    private World world;
    private int y;
    private int attempts;
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,()->check(this::seed),40); }
    private void seed() {
        world=Bukkit.getWorlds().getFirst();
        y=world.getMinHeight()+12;
        world.getChunkAt(2,2).addPluginChunkTicket(this);
        sign(35,"before",DyeColor.BLUE,false);
        sign(38,"after",DyeColor.ORANGE,true);
        var fawe=Bukkit.getPluginManager().getPlugin("FastAsyncWorldEdit");
        bridge=new WorldEditJournalBridge(fawe.getClass().getClassLoader(),new WorldEditJournalBridge.Sink() {
            public void batch(WorldEditJournalBridge.Batch batch) { batches.add(batch); }
            public void gap(UUID id,String reason) { gaps.add(reason); }
            public Runnable beginFaweWrite(UUID id) { return () -> {}; }
        },id -> null);
        bridge.updateTargets(Map.of(world.getName(),world.getUID()));
        bridge.start();
        var editWorld=BukkitAdapter.adapt(world);
        var shape=editWorld.getFullBlock(BlockVector3.at(38,y,35));
        getLogger().info("SMOKE_TAG "+shape.getNbtData());
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            try (var edit=WorldEdit.getInstance().newEditSessionBuilder().world(editWorld).fastMode(true).build()) {
                edit.setBlock(BlockVector3.at(35,y,35),shape);
                edit.flushSession();
            } catch (Throwable error) { writeError=error; }
            editorFinished=true;
        });
        later();
    }
    private void sign(int x,String name,DyeColor color,boolean wax) {
        world.getBlockAt(x,y-1,35).setType(Material.STONE,false);
        var block=world.getBlockAt(x,y,35);
        block.setType(Material.OAK_SIGN,false);
        var sign=(Sign)block.getState();
        sign.getSide(Side.FRONT).line(0,Component.text(name+" front"));
        sign.getSide(Side.BACK).line(2,Component.text(name+" back"));
        sign.getSide(Side.FRONT).setColor(color);
        sign.getSide(Side.BACK).setGlowingText(wax);
        sign.setWaxed(wax);
        if (!sign.update(true,false)) throw new AssertionError("seed sign");
    }
    private void later() { Bukkit.getScheduler().runTaskLater(this,()->check(this::finish),20); }
    private void finish() {
        if (writeError!=null) throw new AssertionError("FAWE write failed",writeError);
        if (!editorFinished && attempts++<15) { later(); return; }
        getLogger().info("SMOKE_BATCHES "+batches+" GAPS "+gaps);
        WorldEditJournalBridge.Cell row=null;
        for (var batch:batches) for (var cell:batch.cells())
            if (cell.x()==35 && cell.y()==y && cell.z()==35 && cell.reversible()) row=cell;
        if (row==null && attempts++<15) { later(); return; }
        if (row==null || !gaps.isEmpty() || WorldEditTileSnapshot.verifyFaweTile(world.getUID(),row).isEmpty())
            throw new AssertionError("FAWE before/final sign wasn't verified: "+gaps);
        var block=world.getBlockAt(35,y,35);
        var old=WorldEditTileSnapshot.decode(row.beforeMetadata());
        if (!old.front().lines().getFirst().equals(Component.text("before front")) || !old.back().lines().get(2).equals(Component.text("before back"))
            || old.front().dye()!=DyeColor.BLUE || old.wax()) throw new AssertionError("Before sign incorrectly captured: "+old);
        WorldEditTileSnapshot.restoreSign((Sign)block.getState(),row.beforeMetadata());
        var restored=(Sign)block.getState();
        if (!Arrays.equals(row.beforeMetadata(),WorldEditTileSnapshot.signState(restored).orElseThrow()))
            throw new AssertionError("Real Paper sign failed exact supported-state restore");
        getLogger().info("FAWE_SIGN_SMOKE_PASS old text both faces, dye, glow and wax restored");
        Bukkit.shutdown();
    }
    private void check(Runnable action) {
        try { action.run(); }
        catch (Throwable error) { getLogger().log(java.util.logging.Level.SEVERE,"FAWE_SIGN_SMOKE_FAIL",error); Bukkit.shutdown(); }
    }
    @Override public void onDisable() { if (bridge!=null) bridge.close(); }
}

package dev.stemcraft.service.world.journal;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.command.CommandContext;
import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.service.config.ConfigService;
import dev.stemcraft.api.service.database.DatabaseService;
import dev.stemcraft.api.database.DatabaseTransaction;
import dev.stemcraft.api.service.event.EventService;
import dev.stemcraft.api.service.event.EventHandler;
import dev.stemcraft.api.service.task.TaskService;
import dev.stemcraft.api.service.message.MessageService;
import dev.stemcraft.api.service.world.WorldService;
import dev.stemcraft.integration.worldedit.WorldEditTileSnapshot;
import org.bukkit.event.*;
import java.lang.reflect.*;
import java.sql.*;
import java.time.Instant;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Banner;
import org.bukkit.block.banner.Pattern;
import org.bukkit.block.banner.PatternType;
import org.bukkit.plugin.java.JavaPlugin;
import net.kyori.adventure.text.Component;
import java.util.*;
import java.util.concurrent.*;
public final class FaweBannerJournalIntegration extends JavaPlugin {
    private volatile Throwable writeError;
    private volatile boolean editorFinished;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private Instant since;
    private byte[] original;
    private byte[] neighbor;
    private final List<String> messages=new ArrayList<>();
    private World world;
    private int y;
    private int attempts;
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,()->check(this::seed),40); }
    private void seed() throws Exception {
        world=Bukkit.getWorlds().getFirst();
        y=world.getMinHeight()+12;
        world.getChunkAt(2,2).addPluginChunkTicket(this);
        banner(35,DyeColor.BLUE,false);
        banner(36,DyeColor.GREEN,true);
        banner(38,DyeColor.ORANGE,true);
        neighbor=WorldEditTileSnapshot.typedTileState(world.getBlockAt(36,y,35).getState()).orElseThrow();
        data=new org.sqlite.JDBC().connect("jdbc:sqlite:fawe-banner-"+(Boolean.getBoolean("stem.fawe.wall-banner") ? "wall" : "standing")+"-journal.db",new Properties());
        var config=proxy(ConfigFile.class,(m,a) -> switch(m.getName()) {
            case "get" -> List.of(world.getName());
            case "getBoolean" -> a[1]; case "getInt" -> a[1]; default -> null;
        });
        var worlds=proxy(WorldService.class,(m,a) -> proxy(m.getReturnType(),(name,values) -> false));
        var api=proxy(STEMCraftAPI.class,(m,a) -> switch(m.getName()) {
            case "config" -> proxy(ConfigService.class,(method,values) -> config);
            case "worlds" -> worlds;
            case "database" -> proxy(DatabaseService.class,(method,values) -> {
                ((DatabaseTransaction)values[0]).execute(data); return true;
            });
            case "tasks" -> proxy(TaskService.class,(method,values) -> {
                if (method.getName().equals("runLater")) Bukkit.getScheduler().runTaskLater(this,(Runnable)values[1],(long)values[0]); return null;
            });
            case "events" -> proxy(EventService.class,(method,values) -> {
                Listener listener=new Listener(){};
                Bukkit.getPluginManager().registerEvent((Class)values[0],listener,(EventPriority)values[2],
                    (l,e) -> ((EventHandler)values[1]).handle(e),this,(boolean)values[3]);
                return listener;
            });
            case "messages" -> proxy(MessageService.class,(method,values) -> {
                getLogger().info("Journal "+method.getName()+": "+Arrays.toString(values)); return null;
            });
            default -> null;
        });
        journal=new WorldJournal(api); journal.start(); store=new JournalStore(api);
        since=Instant.now();
        original=WorldEditTileSnapshot.typedTileState((Banner)world.getBlockAt(35,y,35).getState()).orElseThrow();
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
    private void banner(int x,DyeColor color,boolean extra) {
        world.getBlockAt(x,y-1,35).setType(Material.STONE,false);
        var block=world.getBlockAt(x,y,35);
        if (Boolean.getBoolean("stem.fawe.wall-banner")) {
            world.getBlockAt(x,y,36).setType(Material.STONE,false);
            block.setBlockData(Bukkit.createBlockData("minecraft:white_wall_banner[facing=north]"),false);
        } else block.setType(Material.WHITE_BANNER,false);
        var banner=(Banner)block.getState();
        banner.addPattern(new Pattern(color,PatternType.STRIPE_CENTER));
        if (extra) banner.addPattern(new Pattern(DyeColor.BLACK,PatternType.CREEPER));
        if (!banner.update(true,false)) throw new AssertionError("seed banner");
    }
    private void later() { Bukkit.getScheduler().runTaskLater(this,()->check(this::finish),20); }
    private void finish() {
        if (writeError!=null) throw new AssertionError("FAWE write failed",writeError);
        if (!editorFinished && attempts++<15) { later(); return; }
        journal.flush();
        var history=store.find(new JournalStore.Filter(world.getUID(),since.toEpochMilli(),null,null,null,35,y,35),0,10);
        if (history.isEmpty() && attempts++<15) { later(); return; }
        check(Arrays.equals(neighbor,WorldEditTileSnapshot.typedTileState(
            world.getBlockAt(36,y,35).getState()).orElseThrow()),"FAWE modified neighbouring banner");
        check(store.find(new JournalStore.Filter(world.getUID(),since.toEpochMilli(),null,null,null,36,y,35),0,10)
            .isEmpty(),"Unchanged neighbouring banner was journaled");
        check(history.size()==1, "Unexpected FAWE history: "+history);
        var row=history.getFirst();
        check(row.action().equals("fawe") && row.change().reversible()
            && Arrays.equals(row.change().beforeItems(),original) && row.change().afterItems()!=null,
            "Missing typed journal snapshots: "+row);
        var block=world.getBlockAt(35,y,35);
        byte[] pasted=WorldEditTileSnapshot.typedTileState((Banner)block.getState()).orElseThrow();
        check(Arrays.equals(row.change().afterItems(),pasted), "Persisted after-state does not match actual banner");
        getLogger().info("STEM_FAWE_BANNER_JOURNAL_OPERATION "+row.operation());
        execute("audit","rollback","since:"+since,"operation:"+row.operation(),"world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.contains("Journal preview: 1 block positions to restore; 0 skipped.")),messages.toString());
        check(Arrays.equals(pasted,WorldEditTileSnapshot.typedTileState((Banner)block.getState()).orElseThrow()),"Preview mutated the banner");
        if (messages.stream().anyMatch(s -> s.contains("External edits are pending or recently observed")) && attempts++<15) { later(); return; }
        execute("audit","confirm","world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.contains("Restored 1 block positions.")),messages.toString());
        check(Arrays.equals(original,WorldEditTileSnapshot.typedTileState((Banner)block.getState()).orElseThrow()),"Restored banner patterns did not match original.");
        check(!store.find(new JournalStore.Filter(world.getUID(),since.toEpochMilli(),null,null,null,35,y,35),0,10).getFirst().action().equals("fawe"),"Rollback was not recorded");
        check(Arrays.equals(neighbor,WorldEditTileSnapshot.typedTileState(
            world.getBlockAt(36,y,35).getState()).orElseThrow()),"Rollback modified neighbouring banner");
        getLogger().info("STEM_FAWE_BANNER_SQLITE_COMMAND_PASS exact ordered patterns restored; neighbour intact");

        Bukkit.shutdown();
    }
    private void execute(String... args) {
        messages.clear();
        journal.execute(proxy(CommandContext.class,(m,a) -> switch(m.getName()) {
            case "isConsole","hasPermission" -> true; case "isPlayer" -> false;
            case "getSender" -> Bukkit.getConsoleSender(); case "getSenderName" -> "CONSOLE"; case "numArgs" -> args.length;
            case "getArg" -> (int)a[0]<args.length ? args[(int)a[0]] : a[1];
            case "info","warn","error" -> { messages.add(String.valueOf(a[0])); getLogger().info("Command "+m.getName()+": "+a[0]); yield null; }
            default -> null;
        }));
    }
    private void check(Checked act) {
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_FAWE_BANNER_SQLITE_COMMAND_FAIL",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

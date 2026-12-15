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
import org.bukkit.*;
import static dev.stemcraft.service.world.journal.CreativeBuildScene.*;
import org.bukkit.event.*;
import org.bukkit.plugin.java.JavaPlugin;
import java.lang.reflect.*;
import java.sql.*;
import java.util.*;

public final class StemcraftCreativeBuildReference extends JavaPlugin {
    private World world;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private final List<String> messages=new ArrayList<>();
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,() -> step(this::seed),40); }

    @Override public void onDisable() {
        if (journal!=null) journal.stop();
        try { if (data!=null) data.close(); }
        catch (SQLException e) { throw new IllegalStateException(e); }
    }

    @SuppressWarnings({"unchecked","rawtypes"})
    private void seed() throws Exception {
        world=Bukkit.getWorlds().getFirst();
        world.getChunkAt(0,0); world.setChunkForceLoaded(0,0,true); world.addPluginChunkTicket(0,0,this);
        data=new org.sqlite.JDBC().connect(RESTART.isEmpty() ? "jdbc:sqlite::memory:" : "jdbc:sqlite:creative.sqlite",new Properties());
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
                    (l,e) -> { if (((Class)values[0]).isInstance(e)) ((EventHandler)values[1]).handle(e); },this,(boolean)values[3]);
                return listener;
            });
            case "messages" -> proxy(MessageService.class,(method,values) -> {
                getLogger().info("Journal "+method.getName()+": "+Arrays.toString(values)); return null;
            });
            default -> null;
        });
        journal=new WorldJournal(api); journal.start(); store=new JournalStore(api);
        var scene=new CreativeBuildScene(world);
        var start=java.time.Instant.now();
        if (RESTART.equals("seed")) execute("record","checkpoint","before","world:"+world.getName());
        if (RESTART.equals("undo")) {
            scene.verify(!PLACE);
            undo(scene);
            return;
        }
        if (RESTART.equals("gap")) {
            scene.verify(PLACE);
            execute("audit","disable","world:"+world.getName());
            execute("audit","enable","world:"+world.getName());
            scene.finish();
            return;
        }
        if (RESTART.equals("blocked")) {
            scene.verify(PLACE);
            execute("audit","rollback","player:"+NAME,"since:1d","world:"+world.getName());
            check(messages.stream().anyMatch(m->m.contains("break in recording")),messages.toString());
            execute("audit","confirm","world:"+world.getName());
            scene.verify(PLACE);
            getLogger().info("STEM_RESTART_CAPTURE_GAP_REFUSED");
            scene.finish();
            return;
        }
        if (RESTART.equals("rollback")) {
            scene.verify(PLACE);
            execute("record","rewind","before","world:"+world.getName());
            check(messages.stream().anyMatch(m->m.contains("96 block positions"))
                && messages.stream().anyMatch(m->m.contains("audit confirm")),messages.toString());
            scene.verify(PLACE);
            getLogger().info("STEM_RESTART_CHECKPOINT_PREVIEW_96");
            verify(scene,start.minusSeconds(86400));
            return;
        }
        if (EDITOR) CreativeBuildEdit.clear(this,world,scene,()->{
            journal.flush();
            Bukkit.getScheduler().runTaskLater(this,()->step(()->verify(scene,start)),60);
        });
        else {
            scene.change();
            Bukkit.getScheduler().runTaskLater(this,()->step(()->verify(scene,start)),10);
        }
    }
    private void verify(CreativeBuildScene scene,java.time.Instant start) {
        journal.flush();
        var filter=new JournalStore.Filter(world.getUID(),null,null,CreativeBuildScene.NAME,
            EDITOR ? null : "CREATIVE",null,null,null,EDITOR ? (FAWE ? "fawe" : "worldedit") : PLACE ? "place" : "break",null);
        var rows=store.find(filter,0,150);
        check(rows.size()==96,"Expected 96 attributed block edits, found "+rows.size());
        if (RESTART.equals("seed")) {
            scene.verify(PLACE);
            getLogger().info("STEM_RESTART_SAVED_96");
            scene.finish();
            return;
        }
        String[] args={"audit","rollback","player:"+CreativeBuildScene.NAME,"since:"+start,"world:"+world.getName()};
        execute(args);
        scene.verify(PLACE);
        check(messages.stream().anyMatch(m->m.contains("96 block positions") && m.contains("0 skipped"))
            && messages.stream().anyMatch(m->m.contains("audit confirm")),messages.toString());
        var prior=scene.block(17).getBlockData();
        scene.block(17).setType(Material.DIAMOND_BLOCK,false);
        execute("audit","confirm","world:"+world.getName());
        check(scene.block(17).getType()==Material.DIAMOND_BLOCK && store.recovery(world.getUID())==null,"Stale confirm wrote");
        scene.block(17).setBlockData(prior,false);
        scene.verify(PLACE);
        execute(args);
        execute("audit","confirm","world:"+world.getName());
        scene.verify(!PLACE);
        getLogger().info("STEM_CREATIVE_ROLLBACK_96_EXACT_STALE_REFUSED");
        if (RESTART.equals("rollback")) scene.finish();
        else undo(scene);
    }
    private void undo(CreativeBuildScene scene) {
        var inverse=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,
            JournalPlacementRollback.APPLIED_ACTION,null),0,150);
        check(inverse.size()==96,"Incomplete audit");
        execute("audit","undo","operation:"+inverse.getFirst().operation(),"world:"+world.getName());
        scene.verify(!PLACE);
        execute("audit","confirm","world:"+world.getName());
        scene.verify(PLACE);
        check(store.recovery(world.getUID())==null,"Unexpected pending intent");
        getLogger().info("STEM_CREATIVE_UNDO_96_EXACT");
        scene.finish();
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
    private void step(Checked act) {
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_CREATIVE_BUILD_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

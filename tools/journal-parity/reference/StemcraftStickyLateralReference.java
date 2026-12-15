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
import org.bukkit.block.Block;
import org.bukkit.event.*;
import org.bukkit.plugin.java.JavaPlugin;
import java.lang.reflect.*;
import java.sql.*;
import java.util.*;

public final class StemcraftStickyLateralReference extends JavaPlugin {
    private World world;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private static final int Y=200;
    private final List<String> messages=new ArrayList<>();
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,() -> step(this::seed),40); }

    @SuppressWarnings({"unchecked","rawtypes"})
    private void seed() throws Exception {
        world=Bukkit.getWorlds().getFirst();
        world.getChunkAt(0,0); world.setChunkForceLoaded(0,0,true); world.addPluginChunkTicket(0,0,this);
        data=new org.sqlite.JDBC().connect("jdbc:sqlite::memory:",new Properties());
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
        for (int x=2;x<9;x++) for (int z=2;z<7;z++) {
            world.getBlockAt(x,Y-1,z).setType(Material.AIR,false);
            world.getBlockAt(x,Y+1,z).setType(Material.AIR,false);
            world.getBlockAt(x,Y,z).setType(Material.AIR,false);
        }
        world.getBlockAt(3,Y,4).setType(Material.REDSTONE_BLOCK,false);
        block(4).setBlockData(Bukkit.createBlockData("minecraft:sticky_piston[extended=true,facing=east]"),false);
        block(5).setBlockData(Bukkit.createBlockData("minecraft:piston_head[facing=east,short=false,type=sticky]"),false);
        block(6).setType(Material.SLIME_BLOCK,false);
        world.getBlockAt(6,Y,5).setType(Material.GOLD_BLOCK,false);
        Bukkit.getScheduler().runTaskLater(this,() -> world.getBlockAt(3,Y,4).setType(Material.AIR,true),5);
        Bukkit.getScheduler().runTaskLater(this,() -> step(() -> {
            check(block(5).getType()==Material.SLIME_BLOCK && block(6).getType().isAir()
                && world.getBlockAt(5,Y,5).getType()==Material.GOLD_BLOCK && world.getBlockAt(6,Y,5).getType().isAir(),"Paper did not pull test payload.");
            journal.flush();
            var history=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,"piston-retract",null),0,40);
            for (var row:history) getLogger().info("PISTON_AUDIT "+row.action()+" "+row.change());
            var row=history.stream().filter(e -> e.action().equals("piston-retract") && e.change().reversible()).findFirst().orElseThrow();
            verify(row.operation());
        }),140);
    }

    private void verify(long operation) {
        execute("audit","piston","operation:"+operation,"world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.contains("Piston preview: 4 positions")),messages.toString());
        execute("audit","confirm","world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.startsWith("Restored 4")),messages.toString());
        Bukkit.getScheduler().runTaskLater(this,() -> step(() -> {
            getLogger().info("STEM_STICKY_PISTON_AFTER source="+block(5).getType()+" destination="+block(6).getType());
            check(block(5).getType().isAir() && block(6).getType()==Material.SLIME_BLOCK
                && world.getBlockAt(5,Y,5).getType().isAir() && world.getBlockAt(6,Y,5).getType()==Material.GOLD_BLOCK,"Payload did not match reference.");
            getLogger().info("STEM_STICKY_LATERAL_MATCHED_COREPROTECT_REFERENCE");
            Bukkit.shutdown();
        }),40);
    }

    private Block block(int x) { return world.getBlockAt(x,Y,4); }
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_STICKY_PISTON_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

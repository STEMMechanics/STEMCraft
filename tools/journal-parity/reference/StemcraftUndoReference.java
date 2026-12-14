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

public final class StemcraftUndoReference extends JavaPlugin {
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
            world.getBlockAt(x,Y-1,z).setType(Material.STONE,false);
            world.getBlockAt(x,Y,z).setType(Material.AIR,false);
        }
        world.getBlockAt(4,Y,4).setType(Material.STONE,false);
        var start=java.time.Instant.now();
        store.appendBatch(List.of(new JournalStore.PendingOperation(world.getUID(),start.toEpochMilli(),"TestBuilder",
            UUID.randomUUID(),"SURVIVAL","place",List.of(new JournalStore.Change(4,Y,4,
                "minecraft:air","minecraft:stone",null,null,true)))));
        var places=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,4,Y,4,"place",null),0,2);
        check(places.size()==1,"Expected one seeded placement operation.");
        execute("audit","rollback","since:"+start,"operation:"+places.getFirst().operation(),"world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.contains("1 block positions") && s.contains("0 skipped")),messages.toString());
        execute("audit","confirm","world:"+world.getName());
        check(world.getBlockAt(4,Y,4).getType().isAir(),messages.toString());
        var completed=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,4,Y,4,"journal-rollback",null),0,2);
        check(completed.size()==1,"Expected one recorded rollback.");
        execute("audit","undo","operation:"+completed.getFirst().operation(),"world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.contains("1 block positions") && s.contains("0 skipped")),messages.toString());
        execute("audit","confirm","world:"+world.getName());
        check(world.getBlockAt(4,Y,4).getType()==Material.STONE,messages.toString());
        execute("audit","undo","operation:"+completed.getFirst().operation(),"world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.contains("0 block positions") && s.contains("1 skipped")),messages.toString());
        getLogger().info("STEM_PLAIN_ROLLBACK_UNDO_PASSED");
        execute("audit","recovery","world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.startsWith("No unfinished rollback")),messages.toString());
        UUID interrupted=UUID.randomUUID();
        var cell=new JournalRollbackPlanner.Cell(world.getUID(),4,Y,4);
        var plan=new JournalRollbackPlanner.Plan(List.of(new JournalRollbackPlanner.Change(cell,"minecraft:stone","minecraft:air")),
            List.of(),Map.of());
        new JournalRollbackIntents(api,world.getUID(),(connection,saved) -> {}).prepare(interrupted,plan);
        execute("audit","recovery","world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.contains(interrupted.toString()))
            && messages.stream().anyMatch(s -> s.contains("Blocks: 1 before"))
            && store.recovery(world.getUID())!=null && world.getBlockAt(4,Y,4).getType()==Material.STONE,
            messages.toString());
        getLogger().info("STEM_RECOVERY_STATUS_READ_ONLY_PASSED");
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
    private void step(Checked act) {
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_UNDO_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

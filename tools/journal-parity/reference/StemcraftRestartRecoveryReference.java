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

public final class StemcraftRestartRecoveryReference extends JavaPlugin {
    private World world;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private static final int Y=200;
    private static final UUID FIXTURE=UUID.fromString("e4da9541-4f68-42ff-8919-f9f765669dc7");
    private static final String STAGE=System.getProperty("stem.parity.recovery-stage","prepare");
    private final List<String> messages=new ArrayList<>();
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,() -> step(this::seed),40); }

    @SuppressWarnings({"unchecked","rawtypes"})
    private void seed() throws Exception {
        world=Bukkit.getWorlds().getFirst();
        world.getChunkAt(0,0); world.setChunkForceLoaded(0,0,true); world.addPluginChunkTicket(0,0,this);
        data=new org.sqlite.JDBC().connect("jdbc:sqlite:"+new java.io.File(getDataFolder().getParentFile(),"restart-recovery.db").getCanonicalPath(),new Properties());
        var config=proxy(ConfigFile.class,(m,a) -> switch(m.getName()) {
            case "get" -> List.of(world.getName());
            case "getBoolean" -> a[1]; case "getInt" -> a[1]; default -> null;
        });
        var worlds=proxy(WorldService.class,(m,a) -> proxy(m.getReturnType(),(name,values) -> false));
        var api=proxy(STEMCraftAPI.class,(m,a) -> switch(m.getName()) {
            case "config" -> proxy(ConfigService.class,(method,values) -> config);
            case "worlds" -> worlds;
            case "database" -> proxy(DatabaseService.class,(method,values) -> {
                data.setAutoCommit(false);
                try {
                    ((DatabaseTransaction)values[0]).execute(data);
                    data.commit();
                    return true;
                } catch (SQLException ex) {
                    data.rollback();
                    getLogger().warning(ex.toString());
                    return false;
                } finally { data.setAutoCommit(true); }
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
        if ("prepare".equals(STAGE)) {
            for (int x=2;x<9;x++) for (int z=2;z<7;z++) {
                world.getBlockAt(x,Y-1,z).setType(Material.STONE,false);
                world.getBlockAt(x,Y,z).setType(Material.AIR,false);
            }
            world.getBlockAt(4,Y,4).setType(Material.STONE,false);
            world.getBlockAt(5,Y,4).setType(Material.DIRT,false);
            var first=new JournalRollbackPlanner.Cell(world.getUID(),4,Y,4);
            var second=new JournalRollbackPlanner.Cell(world.getUID(),5,Y,4);
            var plan=new JournalRollbackPlanner.Plan(List.of(new JournalRollbackPlanner.Change(first,"minecraft:stone","minecraft:air"),
                new JournalRollbackPlanner.Change(second,"minecraft:dirt","minecraft:air")),List.of(),Map.of());
            new JournalRollbackIntents(api,world.getUID(),(connection,saved) -> {},true).prepare(FIXTURE,plan);
            // Simulate only the first write reaching the world before an interruption.
            world.getBlockAt(4,Y,4).setType(Material.AIR,false);
            world.save(true);
            check(store.recovery(world.getUID()).id().equals(FIXTURE),"No persisted recovery intent.");
            getLogger().info("STEM_RESTART_RECOVERY_PARTIAL_STATE_SAVED");
        } else if ("repair".equals(STAGE)) {
            check(world.getBlockAt(4,Y,4).getType().isAir() && world.getBlockAt(5,Y,4).getType()==Material.DIRT,
                "The saved partial state did not survive server restart.");
            execute("audit","recovery-preview","world:"+world.getName());
            var preview=messages.stream().filter(x -> x.contains("preview:")).findFirst().orElseThrow(() ->
                new IllegalStateException(messages.toString()));
            check(messages.stream().anyMatch(x -> x.contains("restore 1 of 2")),messages.toString());
            check(world.getBlockAt(4,Y,4).getType().isAir(),"Preview should not write blocks.");
            execute("audit","recovery-confirm","world:"+world.getName(),"preview:"+preview.substring(preview.indexOf("preview:")+8));
            check(messages.stream().anyMatch(x -> x.contains("the recovery lock is clear")),messages.toString());
            check(world.getBlockAt(4,Y,4).getType()==Material.STONE && world.getBlockAt(5,Y,4).getType()==Material.DIRT,
                "Confirm did not put back the original blocks.");
            check(store.recovery(world.getUID())==null,"Recovery guard still exists.");
            getLogger().info("STEM_RESTART_RECOVERY_CONFIRMED");
        } else {
            check(world.getBlockAt(4,Y,4).getType()==Material.STONE && world.getBlockAt(5,Y,4).getType()==Material.DIRT,
                "Repaired world did not survive a second restart.");
            check(store.recovery(world.getUID())==null,"Recovery lock returned after restart.");
            var rows=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,
                "journal-recovery-cancel",null),0,5);
            check(rows.size()==2 && rows.stream().noneMatch(row -> row.change().reversible()),"Recovery audit missing.");
            getLogger().info("STEM_RESTART_RECOVERY_WORLD_AND_SQLITE_VERIFIED");
        }
        data.close();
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_RESTART_RECOVERY_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

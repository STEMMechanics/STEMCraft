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

public final class StemcraftEnvironmentSettlementReference extends JavaPlugin {
    private World world;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private static final int Y=200;
    private static final boolean VERIFY=Boolean.getBoolean("stem.verify.environment.settlement");
    private boolean armed;
    private boolean injected;
    private List<String> original;
    private final java.nio.file.Path evidence=java.nio.file.Path.of("original-blocks.txt");
    private final List<String> messages=new ArrayList<>();
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,() -> step(this::seed),40); }

    @SuppressWarnings({"unchecked","rawtypes"})
    private void seed() throws Exception {
        world=Bukkit.getWorlds().getFirst();
        world.getChunkAt(0,0); world.setChunkForceLoaded(0,0,true); world.addPluginChunkTicket(0,0,this);
        data=new org.sqlite.JDBC().connect("jdbc:sqlite:environment-restart-audit.sqlite",new Properties());
        data.setAutoCommit(false);
        var config=proxy(ConfigFile.class,(m,a) -> switch(m.getName()) {
            case "get" -> List.of(world.getName());
            case "getBoolean" -> a[1]; case "getInt" -> a[1]; default -> null;
        });
        var worlds=proxy(WorldService.class,(m,a) -> proxy(m.getReturnType(),(name,values) -> false));
        var api=proxy(STEMCraftAPI.class,(m,a) -> switch(m.getName()) {
            case "config" -> proxy(ConfigService.class,(method,values) -> config);
            case "worlds" -> worlds;
            case "database" -> proxy(DatabaseService.class,(method,values) -> {
                try {
                    ((DatabaseTransaction)values[0]).execute(data);
                    if (armed && !injected && count("journal-piston-rollback")>0) {
                        data.rollback(); injected=true; return false;
                    }
                    data.commit(); return true;
                } catch(SQLException failure) {
                    data.rollback(); getLogger().log(java.util.logging.Level.SEVERE,"Fixture transaction failed",failure); return false;
                }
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
        if (VERIFY) { verifyRestart(); return; }
        for (int x=2;x<9;x++) for (int y=Y-7;y<=Y+8;y++) for (int z=2;z<7;z++)
            world.getBlockAt(x,y,z).setType(Material.AIR,false);
        block(4).setBlockData(Bukkit.createBlockData("minecraft:piston[extended=false,facing=east]"),true);
        for (int y=Y-5;y<=Y+6;y++) world.getBlockAt(5,y,4).setType(Material.SLIME_BLOCK,false);
        original=shape();
        Bukkit.getScheduler().runTaskLater(this,() -> world.getBlockAt(3,Y,4).setType(Material.REDSTONE_BLOCK,true),5);
        Bukkit.getScheduler().runTaskLater(this,() -> step(() -> {
            for (int y=Y-5;y<=Y+6;y++)
                check(world.getBlockAt(6,y,4).getType()==Material.SLIME_BLOCK,"Paper did not move 12 blocks.");
            check(!shape().equals(original),"Native movement did not alter the original snapshot.");
            journal.flush();
            var history=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,"piston-extend",null),0,40);
            for (var row:history) getLogger().info("PISTON_AUDIT "+row.action()+" "+row.change());
            var row=history.stream().filter(e -> e.action().equals("piston-extend") && e.change().reversible()).findFirst().orElseThrow();
            check(history.stream().filter(e -> e.operation()==row.operation() && e.change().reversible()).count()==25,
                "Complete 25-row operation not captured");
            execute("audit","piston","operation:"+row.operation(),"world:"+world.getName());
            check(messages.stream().anyMatch(s -> s.contains("Depower")),messages.toString());
            world.getBlockAt(3,Y,4).setType(Material.AIR,true);
            Bukkit.getScheduler().runTaskLater(this,() -> step(() -> verify(row.operation())),80);
        }),80);
    }

    private void verify(long operation) throws Exception {
        execute("audit","piston","operation:"+operation,"world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.contains("Piston preview: 24 positions")),messages.toString());
        armed=true;
        execute("audit","confirm","world:"+world.getName());
        armed=false;
        check(injected && store.recovery(world.getUID())!=null && shape().equals(original),messages.toString());
        java.nio.file.Files.write(evidence,original);
        getLogger().info("STEM_ENVIRONMENT_SETTLEMENT_SEEDED");
        Runtime.getRuntime().halt(91);
    }

    private void verifyRestart() throws Exception {
        var expected=java.nio.file.Files.readAllLines(evidence);
        check(expected.equals(shape()),"Paper did not reload the restored footprint.");
        check(store.recovery(world.getUID())!=null && count("journal-piston-rollback")==0,"Missing interrupted audit record.");
        execute("audit","recovery-preview","world:"+world.getName());
        check(messages.stream().anyMatch(s->s.contains("environment matches")),messages.toString());
        var line=messages.stream().filter(s->s.contains("preview:")).reduce((a,b)->b).orElseThrow();
        execute("audit","recovery-confirm","world:"+world.getName(),line.substring(line.lastIndexOf("preview:")));
        check(store.recovery(world.getUID())==null && count("journal-piston-rollback")==1
            && count("journal-environment-reconciled")==1 && expected.equals(shape()),messages.toString());
        data.commit();
        getLogger().info("STEM_ENVIRONMENT_SETTLEMENT_RESTART_PASS");
        Bukkit.shutdown();
    }
    private int count(String action) throws SQLException {
        try(var q=data.prepareStatement("SELECT count(*) FROM world_journal_operations WHERE action=?")) {
            q.setString(1,action);
            try(var rows=q.executeQuery()) { return rows.next()?rows.getInt(1):0; }
        }
    }

    private List<String> shape() {
        var result=new ArrayList<String>();
        for (int x=2;x<9;x++) for (int y=Y-7;y<=Y+8;y++) for (int z=2;z<7;z++)
            result.add(world.getBlockAt(x,y,z).getBlockData().getAsString());
        return result;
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_ENVIRONMENT_SETTLEMENT_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

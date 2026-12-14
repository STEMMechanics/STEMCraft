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

public final class StemcraftMobRemovalSettlementReference extends JavaPlugin {
    private World world;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private static final int Y=200;
    private static final boolean PIG=Boolean.getBoolean("journal.mob.pig");
    private static final String MOB=PIG ? "pig" : "cow";
    private static final boolean VERIFY=Boolean.getBoolean("journal.mob.verify");
    private static final boolean UNPROVED=Boolean.getBoolean("journal.mob.unproved");
    private boolean armed, injected;
    private final java.nio.file.Path state=java.nio.file.Path.of("mob-removal.properties");
    private final List<String> messages=new ArrayList<>();
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,() -> step(this::seed),40); }

    @SuppressWarnings({"unchecked","rawtypes"})
    private void seed() throws Exception {
        world=Bukkit.getWorlds().getFirst();
        world.getChunkAt(0,0); world.setChunkForceLoaded(0,0,true); world.addPluginChunkTicket(0,0,this);
        data=new org.sqlite.JDBC().connect("jdbc:sqlite:mob-removal.db",new Properties());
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
                    if (armed && !injected && (UNPROVED ? rows("world_journal_recovery_mob_receipt","1=1")==1
                        : rows("world_journal_operations","action='entity-remove-complete'")==1)) {
                        data.rollback(); injected=true; return false;
                    }
                    data.commit(); return true;
                } catch(SQLException failure) {
                    data.rollback();
                    getLogger().log(java.util.logging.Level.SEVERE,"Test transaction failed",failure); return false;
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
        if (VERIFY) { verify(); return; }
        for (int x=2;x<9;x++) for (int z=2;z<7;z++) {
            world.getBlockAt(x,Y-1,z).setType(Material.STONE,false);
            world.getBlockAt(x,Y,z).setType(Material.AIR,false);
        }
        var cow=spawn(4.5,
            org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.SPAWNER_EGG);
        var decoy=spawn(5.5,
            org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.NATURAL);
        var changed=spawn(6.5,
            org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.COMMAND);
        execute("audit","entities","type:"+MOB,"world:"+world.getName());
        var rows=store.entities(world.getUID(),null,"minecraft:"+MOB,null,null,10);
        long operation=rows.stream().filter(r -> r.entity().equals(cow.getUniqueId())).findFirst().orElseThrow().operation();
        long changedOp=rows.stream().filter(r -> r.entity().equals(changed.getUniqueId())).findFirst().orElseThrow().operation();
        execute("audit","entity-remove","operation:"+operation,"world:"+world.getName());
        var token=preview();
        check(cow.isValid() && decoy.isValid(),"Preview removed a cow.");
        Bukkit.getScheduler().runTaskLater(this,() -> step(() -> confirm(cow,decoy,changed,changedOp,token)),40);
    }

    private org.bukkit.entity.Animals spawn(double x,org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason reason) {
        var at=new Location(world,x,Y,4.5);
        return PIG ? world.spawn(at,org.bukkit.entity.Pig.class,reason)
            : world.spawn(at,org.bukkit.entity.Cow.class,reason);
    }

    private void confirm(org.bukkit.entity.Animals cow,org.bukkit.entity.Animals decoy,org.bukkit.entity.Animals changed,
                         long changedOp,String token) {
        try {
            var properties=new Properties();
            properties.setProperty("target",cow.getUniqueId().toString());
            properties.setProperty("decoy",decoy.getUniqueId().toString());
            properties.setProperty("other",changed.getUniqueId().toString());
            try(var out=java.nio.file.Files.newOutputStream(state)) { properties.store(out,"Exact native mob IDs"); }
            armed=true;
            execute("audit","entity-confirm","preview:"+token,"world:"+world.getName());
            armed=false;
            check(injected, "Did not intercept the intended transaction: "+messages);
            check(Bukkit.getEntity(cow.getUniqueId())==null && decoy.isValid() && changed.isValid(),"Wrong entity removed.");
            noDrops();
            check(store.recovery(world.getUID())!=null,"Missing recovery lock.");
            check(rows("world_journal_recovery_mob_receipt","1=1")== (UNPROVED ? 0 : 1),"Wrong receipt state.");
            check(rows("world_journal_operations","action='entity-remove-complete'")==0,"Completion should have failed.");
            getLogger().info("STEM_MOB_REMOVE_HALTING "+(UNPROVED ? "UNPROVED" : "SAVED"));
            System.out.flush();
            Runtime.getRuntime().halt(91); // Only the disposable test JVM, after the intentional audit failure.
        } catch(Exception e) { throw new IllegalStateException(e); }
    }

    private int rows(String table,String predicate) throws SQLException {
        if (!JournalStore.hasTable(data,table)) return 0;
        try(var stmt=data.createStatement(); var r=stmt.executeQuery("SELECT count(*) FROM "+table+" WHERE "+predicate)) {
            return r.next()?r.getInt(1):0;
        }
    }

    private void verify() throws Exception {
        var ids=new Properties();
        try(var in=java.nio.file.Files.newInputStream(state)) { ids.load(in); }
        UUID target=UUID.fromString(ids.getProperty("target"));
        UUID decoy=UUID.fromString(ids.getProperty("decoy"));
        UUID other=UUID.fromString(ids.getProperty("other"));
        check(world.getChunkAt(0,0).isEntitiesLoaded() && Bukkit.getEntity(target)==null,"Original entity chunk was not loaded or target returned.");
        var a=Bukkit.getEntity(decoy);
        var b=Bukkit.getEntity(other);
        check(a!=null && a.isValid() && b!=null && b.isValid(),"An unrelated mob did not survive restart.");
        noDrops();
        execute("audit","recovery-preview","world:"+world.getName());
        if (UNPROVED) {
            check(messages.stream().anyMatch(m -> m.contains("no confirmed result")),messages.toString());
            check(store.recovery(world.getUID())!=null,"Missing receipt did not preserve the lock.");
            check(rows("world_journal_operations","action='entity-remove-complete'")==0,"Guessed the outcome from absence.");
            getLogger().info("STEM_MOB_REMOVE_RESTART_UNPROVED_REFUSED");
        } else {
            check(messages.stream().anyMatch(m -> m.contains("Mob removal saved")),messages.toString());
            String token=messages.stream().filter(m -> m.contains("recovery-confirm") && m.contains("preview:"))
                .map(m -> m.substring(m.lastIndexOf("preview:")+8).trim()).findFirst().orElseThrow();
            execute("audit","recovery-confirm","preview:"+token,"world:"+world.getName());
            check(store.recovery(world.getUID())==null && rows("world_journal_operations","action='entity-remove-complete'")==1
                && rows("world_journal_operations","action='entity-remove-reconciled'")==1,messages.toString());
            check(Bukkit.getEntity(target)==null && Bukkit.getEntity(decoy)==a && Bukkit.getEntity(other)==b,"Recovery modified entities.");
            noDrops();
            getLogger().info("STEM_MOB_REMOVE_RESTART_SAVED_RECONCILED");
        }
        Bukkit.shutdown();
    }

    private void noDrops() {
        check(world.getNearbyEntities(new Location(world,5.5,Y,4.5),5,5,5).stream().noneMatch(e -> e instanceof org.bukkit.entity.Item),
            "Removal emitted drops.");
    }

    private String preview() {
        return messages.stream().filter(m -> m.contains("entity-confirm world:")).findFirst().map(m -> m.substring(m.lastIndexOf("preview:")+8))
            .filter(m -> m.matches("[0-9a-f-]{36}")).orElseThrow(() -> new IllegalStateException(messages.toString()));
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_MOB_AUDIT_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

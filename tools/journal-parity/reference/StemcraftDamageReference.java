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
import static dev.stemcraft.service.world.journal.DamageScene.*;
import org.bukkit.event.*;
import org.bukkit.plugin.java.JavaPlugin;
import java.lang.reflect.*;
import java.sql.*;
import java.util.*;

public final class StemcraftDamageReference extends JavaPlugin {
    private static final String INTERRUPT=System.getProperty("stem.parity.interrupt","");
    private static final boolean RESTART=Boolean.getBoolean("stem.parity.restart");
    private static final String HISTORY=System.getProperty("stem.parity.history","");
    private boolean armed,interrupted;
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
        data=new org.sqlite.JDBC().connect("jdbc:sqlite:damage.sqlite",new Properties());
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
                    if (armed && !interrupted && ("before".equals(INTERRUPT)
                        ? JournalStore.hasTable(data,"world_journal_recovery_verified_drops")
                        : "after".equals(INTERRUPT) && auditCount()>0)) {
                        data.rollback();
                        interrupted=true;
                        return false;
                    }
                    data.commit();
                    return true;
                } catch(SQLException error) {
                    data.rollback();
                    throw error;
                }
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
        if (RESTART) { verifyRestart(); return; }
        if (HISTORY.equals("rollback")) {
            var saved=new DamageScene(world,true);
            saved.snapshot();
            verify(saved);
            return;
        }
        var scene=new DamageScene(world);
        scene.damage();
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            scene.snapshot();
            if (DEPOSIT) {
                Bukkit.getScheduler().runTaskLater(this,()->step(()->{
                    scene.deposit();
                    Bukkit.getScheduler().runTaskLater(this,()->step(()->{
                        scene.closeChest();
                        verify(scene);
                    }),5);
                }),5);
            } else Bukkit.getScheduler().runTaskLater(this,()->step(()->verify(scene)),5);
        }),80);
    }

    private void verify(DamageScene scene) throws Exception {
        journal.flush();
        if (!HISTORY.isEmpty()) {
            var path=java.nio.file.Path.of("saved-items.txt");
            var stacks=scene.items().entrySet().stream().map(Object::toString).sorted().toList();
            if (HISTORY.equals("seed")) {
                java.nio.file.Files.write(path,stacks);
                getLogger().info("STEM_SAVED_DROPS_16");
                scene.finish();
                return;
            }
            check(java.nio.file.Files.readAllLines(path).equals(stacks),"Saved UUIDs or stacks changed");
        }
        if (DEPOSIT) {
            var linked=store.entities(world.getUID(),NAME,"minecraft:item",null,null,30).stream()
                .anyMatch(row->row.entity().equals(scene.pickedUp) && row.action().equals(JournalPickupTrail.ACTION));
            check(linked,"Missing original item link after merged deposit");
            getLogger().info("STEM_DAMAGE_MERGED_CHEST_TRAIL");
        }
        var selection=BLAST ? "action:explosion" : "player:"+NAME;
        String[] args={"audit","rollback",selection,"since:5m","drops:keep","world:"+world.getName()};
        execute("audit","rollback",selection,"since:5m","world:"+world.getName());
        if (!BLAST && !PICKUP && !MIXED && HISTORY.isEmpty()) {
            check(messages.stream().anyMatch(m->m.contains("16 original loose drops"))
                && messages.stream().anyMatch(m->m.contains("audit confirm")),messages.toString());
            scene.verify(false,false);
            if (Boolean.getBoolean("stem.parity.replace")) {
                var original=scene.loose().getFirst();
                var stack=original.getItemStack().clone();
                var at=original.getLocation();
                original.remove();
                world.dropItem(at,stack);
                scene.snapshot();
                execute("audit","confirm","world:"+world.getName());
                scene.verify(false,false);
                check(store.recovery(world.getUID())==null,"Unexpected pending intent");
                getLogger().info("STEM_DAMAGE_IDENTICAL_SWAP_REFUSED_16");
            } else {
                var items=scene.loose().stream().map(i->i.getUniqueId().toString()).toList();
                armed=true;
                execute("audit","confirm","world:"+world.getName());
                armed=false;
                scene.verify(true,true);
                if (!INTERRUPT.isEmpty()) {
                    var pending=store.recovery(world.getUID());
                    check(interrupted && pending!=null && pending.drops()==16 && pending.cells().size()==16,"Missing lock");
                    var witness=new ArrayList<>(items);
                    witness.add(pending.id().toString());
                    witness.addAll(sample());
                    java.nio.file.Files.write(java.nio.file.Path.of("damage-witness.txt"),witness);
                    getLogger().info("STEM_DAMAGE_INTERRUPTED_"+INTERRUPT);
                    Runtime.getRuntime().halt(72);
                }
                check(store.recovery(world.getUID())==null,"Unexpected pending intent");
                getLogger().info("STEM_DAMAGE_RECLAIM_16_EXACT");
            }
            scene.finish();
            return;
        }
        if (MIXED && !BLAST && HISTORY.isEmpty()) {
            check(messages.stream().anyMatch(m->m.contains("16 original loose drops")),messages.toString());
            scene.verify(false,false);
        } else check(messages.stream().noneMatch(m->m.contains("audit confirm")),messages.toString());
        execute(args);
        scene.verify(false,false);
        check(messages.stream().anyMatch(m->m.contains(scene.destroyed()+" block positions") && m.contains(DEPOSIT ? "2 skipped" : "0 skipped"))
            && messages.stream().anyMatch(m->m.contains("Blocks only"))
            && messages.stream().anyMatch(m->m.contains("audit confirm")),messages.toString());
        var changed=scene.damagedBlock();
        changed.setType(Material.DIAMOND_BLOCK,false);
        execute("audit","confirm","world:"+world.getName());
        check(changed.getType()==Material.DIAMOND_BLOCK && store.recovery(world.getUID())==null,"Stale confirm wrote");
        changed.setType(Material.AIR,false);
        scene.verify(false,false);
        execute(args);
        execute("audit","confirm","world:"+world.getName());
        scene.verify(true,false);
        getLogger().info("STEM_DAMAGE_ROLLBACK_16_EXACT_STALE_REFUSED destroyed="+scene.destroyed());
        var inverse=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,
            JournalPlacementRollback.BLOCK_ONLY_ACTION,null),0,20);
        check(inverse.size()==scene.destroyed(),"Incomplete audit");
        execute("audit","undo","operation:"+inverse.getFirst().operation(),"world:"+world.getName());
        scene.verify(true,false);
        execute("audit","confirm","world:"+world.getName());
        scene.verify(false,false);
        check(store.recovery(world.getUID())==null,"Unexpected pending intent");
        getLogger().info("STEM_DAMAGE_UNDO_16_EXACT");
        scene.finish();
    }

    private int auditCount() throws SQLException {
        try(var query=data.createStatement();
            var rows=query.executeQuery("SELECT COUNT(*) FROM world_journal_operations WHERE action='journal-survival-break-rollback'")) {
            rows.next();
            return rows.getInt(1);
        }
    }
    private List<String> sample() {
        var cells=new ArrayList<String>();
        for(int i=0;i<16;i++) cells.add(world.getBlockAt(6+i%4,Y,6+i/4).getBlockData().getAsString());
        cells.add(world.getBlockAt(3,Y,7).getBlockData().getAsString());
        return cells;
    }
    private void verifyRestart() throws Exception {
        var saved=java.nio.file.Files.readAllLines(java.nio.file.Path.of("damage-witness.txt"));
        var pending=store.recovery(world.getUID());
        check(pending!=null && pending.id().toString().equals(saved.get(16)) && auditCount()==0,"Missing unresolved batch");
        check(saved.subList(17,34).equals(sample()),"Blocks changed over restart");
        var items=saved.subList(0,16).stream().map(UUID::fromString).toList();
        check(items.stream().noneMatch(id->Bukkit.getEntity(id)!=null),"Removed item reappeared");
        execute("audit","recovery-preview","world:"+world.getName());
        if ("before".equals(INTERRUPT)) {
            check(messages.stream().noneMatch(m->m.contains("preview:")) && store.recovery(world.getUID())!=null
                && auditCount()==0,"Unverified world unlocked");
            getLogger().info("STEM_DAMAGE_NO_RECEIPT_LOCKED");
        } else {
            String line=messages.stream().filter(m->m.contains("preview:")).reduce((a,b)->b).orElseThrow();
            execute("audit","recovery-confirm","world:"+world.getName(),line.substring(line.lastIndexOf("preview:")));
            check(store.recovery(world.getUID())==null && auditCount()==1,"Receipt not settled exactly once");
            getLogger().info("STEM_DAMAGE_RECEIPT_COMPLETED");
        }
        check(saved.subList(17,34).equals(sample()) && items.stream().noneMatch(id->Bukkit.getEntity(id)!=null),"World replay");
        getLogger().info("STEM_DAMAGE_RESTART_UNCHANGED_16");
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_DAMAGE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

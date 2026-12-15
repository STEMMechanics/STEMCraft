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

public final class StemcraftChestShellSettlementReference extends JavaPlugin {
    private World world;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private static final int Y=200;
    private static final boolean VERIFY=Boolean.getBoolean("journal.shell.verify");
    private static final boolean UNPROVED=Boolean.getBoolean("journal.shell.unproved");
    private boolean armed, injected;
    private final List<String> messages=new ArrayList<>();
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,() -> step(this::seed),40); }

    @SuppressWarnings({"unchecked","rawtypes"})
    private void seed() throws Exception {
        world=Bukkit.getWorlds().getFirst();
        world.getChunkAt(0,0); world.setChunkForceLoaded(0,0,true); world.addPluginChunkTicket(0,0,this);
        data=new org.sqlite.JDBC().connect("jdbc:sqlite:shell-settlement.db",new Properties());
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
                    if (armed && !injected && (UNPROVED ? rows("world_journal_recovery_verified_tiles","1=1")==1
                        : rows("world_journal_operations","action='journal-rollback'")==1)) {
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
            for(int y=Y;y<=Y+1;y++) world.getBlockAt(x,y,z).setType(Material.AIR,false);
        }
        world.getBlockAt(7,Y,4).setType(Material.DIAMOND_BLOCK,false);
        var at=java.time.Instant.now();
        var old=new org.bukkit.inventory.ItemStack[27];
        old[0]=new org.bukkit.inventory.ItemStack(Material.GOLD_INGOT,5);
        var drop=world.dropItem(new Location(world,6.5,Y+0.2,4.5),old[0]);
        drop.setVelocity(new org.bukkit.util.Vector());
        drop.setGravity(false);
        java.nio.file.Files.writeString(java.nio.file.Path.of("shell-original-drop.txt"),drop.getUniqueId().toString());
        store.appendBatch(List.of(new JournalStore.PendingOperation(world.getUID(),at.toEpochMilli(),"TestBuilder",
            UUID.randomUUID(),"CREATIVE",JournalEmptyChest.NO_DROPS_EXPLOSION,List.of(
                new JournalStore.Change(4,Y,4,SHELL,"minecraft:air",
                    org.bukkit.inventory.ItemStack.serializeItemsAsBytes(old),null,true)))));
        var rows=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,4,Y,4,JournalEmptyChest.NO_DROPS_EXPLOSION,null),0,5);
        check(!rows.isEmpty(),"Expected one seeded zero-yield chest record.");
        execute("audit","rollback","since:"+at,"operation:"+rows.getFirst().operation(),"world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.contains("1 block positions") && s.contains("0 skipped")),messages.toString());
        armed=true;
        execute("audit","confirm","world:"+world.getName());
        armed=false;
        check(injected, "Did not intercept the intended transaction: "+messages);
        exactFootprint();
        check(store.recovery(world.getUID())!=null,"Missing recovery lock.");
        check(rows("world_journal_recovery_verified_tiles","1=1")== (UNPROVED ? 0 : 1),"Wrong receipt state.");
        check(rows("world_journal_operations","action='journal-rollback'")==0,"Completion should have failed.");
        getLogger().info("STEM_CHEST_SHELL_SETTLEMENT_HALTING "+(UNPROVED ? "UNPROVED" : "SAVED"));
        System.out.flush();
        Runtime.getRuntime().halt(91); // Disposable process after intentional audit failure.
    }

    private static final String SHELL="minecraft:chest[facing=west,type=single,waterlogged=false]";

    private void exactFootprint() throws Exception {
        var state=world.getBlockAt(4,Y,4).getState();
        check(JournalEmptyChest.ordinary(state) && state instanceof org.bukkit.block.Chest chest
            && chest.getBlockData().getAsString().equals(SHELL) && chest.getSnapshotInventory().isEmpty()
            && world.getBlockAt(7,Y,4).getType()==Material.DIAMOND_BLOCK,"Wrong saved empty shell or changed neighbor.");
        var dropId=UUID.fromString(java.nio.file.Files.readString(java.nio.file.Path.of("shell-original-drop.txt")));
        check(Bukkit.getEntity(dropId) instanceof org.bukkit.entity.Item item && item.getItemStack().getAmount()==5
            && item.getItemStack().getType()==Material.GOLD_INGOT,"Original drop was changed or replaced.");
    }

    private int rows(String table,String predicate) throws SQLException {
        if (!JournalStore.hasTable(data,table)) return 0;
        try(var stmt=data.createStatement(); var r=stmt.executeQuery("SELECT count(*) FROM "+table+" WHERE "+predicate)) {
            return r.next()?r.getInt(1):0;
        }
    }

    private void verify() throws Exception {
        exactFootprint();
        execute("audit","recovery-preview","world:"+world.getName());
        if (UNPROVED) {
            check(messages.stream().noneMatch(m -> m.contains("recovery-confirm")),messages.toString());
            check(store.recovery(world.getUID())!=null && rows("world_journal_operations","action='journal-rollback'")==0,
                "Missing receipt did not preserve the lock.");
            getLogger().info("STEM_CHEST_SHELL_SETTLEMENT_RESTART_UNPROVED_REFUSED");
        } else {
            check(messages.stream().anyMatch(m -> m.contains("The empty chest matches")),messages.toString());
            var shell=(org.bukkit.block.Chest)world.getBlockAt(4,Y,4).getState();
            shell.customName(net.kyori.adventure.text.Component.text("Renamed after preview"));
            check(shell.update(false,false),"Could not persist changed name in live state.");
            execute("audit","recovery-confirm","preview:"+previewToken,"world:"+world.getName());
            check(store.recovery(world.getUID())!=null && rows("world_journal_operations","action='journal-rollback'")==0
                && ((org.bukkit.block.Chest)world.getBlockAt(4,Y,4).getState()).customName()!=null,
                "Stale confirmation changed the chest or ignored custom metadata.");
            shell=(org.bukkit.block.Chest)world.getBlockAt(4,Y,4).getState();
            shell.customName(null);
            check(shell.update(false,false),"Could not reset name for fresh preview.");
            execute("audit","recovery-preview","world:"+world.getName());
            execute("audit","recovery-confirm","preview:"+previewToken,"world:"+world.getName());
            check(store.recovery(world.getUID())==null && rows("world_journal_operations","action='journal-rollback'")==1
                && rows("world_journal_operations","action='journal-chest-shell-reconciled'")==1,messages.toString());
            exactFootprint();
            getLogger().info("STEM_CHEST_SHELL_SETTLEMENT_RESTART_SAVED_RECONCILED");
        }
        Bukkit.shutdown();
    }

    private String previewToken;
    private void execute(String... args) {
        messages.clear();
        previewToken=null;
        journal.execute(proxy(CommandContext.class,(m,a) -> switch(m.getName()) {
            case "isConsole","hasPermission" -> true; case "isPlayer" -> false;
            case "getSender" -> Bukkit.getConsoleSender(); case "getSenderName" -> "CONSOLE"; case "numArgs" -> args.length;
            case "getArg" -> (int)a[0]<args.length ? args[(int)a[0]] : a[1];
            case "info","warn","error" -> { String line=String.valueOf(a[0]); messages.add(line);
                if (line.contains("recovery-confirm") && line.contains("preview:"))
                    previewToken=line.substring(line.lastIndexOf("preview:")+8).trim();
                getLogger().info("Command "+m.getName()+": "+a[0]); yield null; }
            default -> null;
        }));
    }
    private void step(Checked act) {
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_CHEST_SHELL_SETTLEMENT_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

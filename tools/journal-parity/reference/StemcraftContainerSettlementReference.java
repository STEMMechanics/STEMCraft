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
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.inventory.*;
import org.bukkit.plugin.java.JavaPlugin;
import java.lang.reflect.*;
import java.sql.*;
import java.util.*;

public final class StemcraftContainerSettlementReference extends JavaPlugin {
    private World world;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private static final int Y=200;
    private static final boolean VERIFY=Boolean.getBoolean("stem.verify.hopper.settlement");
    private final List<String> messages=new ArrayList<>();
    private boolean armed;
    private boolean injected;
    private java.time.Instant since;
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,() -> step(this::seed),40); }

    @SuppressWarnings({"unchecked","rawtypes"})
    private void seed() throws Exception {
        world=Bukkit.getWorlds().getFirst();
        world.getChunkAt(0,0); world.setChunkForceLoaded(0,0,true); world.addPluginChunkTicket(0,0,this);
        data=new org.sqlite.JDBC().connect("jdbc:sqlite:hopper-restart-audit-v5.sqlite",new Properties());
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
                    if (armed && !injected && count("journal-rollback")>0) {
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
                    (l,e) -> { if (((Class)values[0]).isInstance(e)) ((EventHandler)values[1]).handle(e); },this,(boolean)values[3]);
                return listener;
            });
            case "messages" -> proxy(MessageService.class,(method,values) -> {
                getLogger().info("Journal "+method.getName()+": "+Arrays.toString(values)); return null;
            });
            default -> null;
        });
        journal=new WorldJournal(api); journal.start(); store=new JournalStore(api);
        if (VERIFY) { verifyRestart(); return; }
        since=java.time.Instant.now();
        var source=world.getBlockAt(4,Y+1,4);
        var hopper=world.getBlockAt(4,Y,4);
        source.setType(Material.CHEST,false);
        hopper.setBlockData(Bukkit.createBlockData("minecraft:hopper[enabled=false,facing=down]"),false);
        world.getBlockAt(5,Y,4).setType(Material.REDSTONE_BLOCK,true);
        var chest=(org.bukkit.block.Chest)source.getState();
        var receiver=(org.bukkit.block.Hopper)hopper.getState();
        chest.getBlockInventory().setItem(2,stack(Material.IRON_INGOT,15,"Audited hopper source"));
        receiver.getInventory().setItem(4,stack(Material.GOLD_INGOT,3,"Untouched destination slot"));
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            var level=((org.bukkit.craftbukkit.CraftWorld)world).getHandle();
            var tile=(net.minecraft.world.level.block.entity.Hopper)level.getBlockEntity(new net.minecraft.core.BlockPos(4,Y,4));
            check(net.minecraft.world.level.block.entity.HopperBlockEntity.suckInItems(level,tile),"Native hopper transfer failed");
            check(chest.getBlockInventory().getItem(2).getAmount()==14
                && receiver.getInventory().getItem(0).getAmount()==1,"Native endpoint counts changed unexpectedly.");
            Bukkit.getScheduler().runTaskLater(this,()->step(this::rollback),10);
        }),10);
    }

    private void rollback() throws Exception {
        journal.flush();
        var rows=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,"container-transfer",null),0,7);
        check(rows.size()==2 && rows.getFirst().operation()==rows.getLast().operation(),"Missing exact hopper event pair: "+rows);
        var source=rows.stream().filter(row->row.change().y()==Y+1).findFirst().orElseThrow();
        check(org.bukkit.inventory.ItemStack.deserializeItemsFromBytes(source.change().beforeItems())[2].getAmount()==15,
            "Early hopper witness did not record the exact source before Paper's temporary one-item view.");
        execute("audit","rollback","since:"+since,"operation:"+rows.getFirst().operation(),"world:"+world.getName());
        check(messages.stream().anyMatch(m->m.contains("Journal preview: 2 block positions to restore; 0 skipped.")),messages.toString());
        armed=true;
        execute("audit","confirm","world:"+world.getName());
        armed=false;
        check(injected && store.recovery(world.getUID())!=null && store.recovery(world.getUID()).cells().size()==2,messages.toString());
        exact();
        getLogger().info("STEM_CONTAINER_SETTLEMENT_SEEDED");
        Runtime.getRuntime().halt(91);
    }

    private void verifyRestart() throws Exception {
        exact();
        check(store.recovery(world.getUID())!=null && count("journal-rollback")==0,"Expected a pending saved container result.");
        execute("audit","recovery-preview","world:"+world.getName());
        var confirmation=token();
        var hopper=(org.bukkit.block.Hopper)world.getBlockAt(4,Y,4).getState();
        hopper.getInventory().setItem(4,stack(Material.GOLD_INGOT,4,"Untouched destination slot"));
        execute("audit","recovery-confirm","world:"+world.getName(),confirmation);
        check(store.recovery(world.getUID())!=null && hopper.getInventory().getItem(4).getAmount()==4,
            "Stale receipt changed the inventory or unlocked the rollback.");
        hopper.getInventory().setItem(4,stack(Material.GOLD_INGOT,3,"Untouched destination slot"));
        execute("audit","recovery-preview","world:"+world.getName());
        execute("audit","recovery-confirm","world:"+world.getName(),token());
        check(store.recovery(world.getUID())==null && count("journal-rollback")==1
            && count("journal-container-reconciled")==1,messages.toString());
        exact();
        data.commit();
        getLogger().info("STEM_CONTAINER_SETTLEMENT_RESTART_PASS");
        Bukkit.shutdown();
    }

    private void exact() {
        var chest=(org.bukkit.block.Chest)world.getBlockAt(4,Y+1,4).getState();
        var hopper=(org.bukkit.block.Hopper)world.getBlockAt(4,Y,4).getState();
        check(stack(Material.IRON_INGOT,15,"Audited hopper source").equals(chest.getBlockInventory().getItem(2))
            && hopper.getInventory().getItem(0)==null
            && stack(Material.GOLD_INGOT,3,"Untouched destination slot").equals(hopper.getInventory().getItem(4)),
            "Native saved hopper/chest inventories were not exact.");
    }
    private int count(String action) throws SQLException {
        try(var q=data.prepareStatement("SELECT count(*) FROM world_journal_operations WHERE action=?")) {
            q.setString(1,action);
            try(var rows=q.executeQuery()) { return rows.next()?rows.getInt(1):0; }
        }
    }
    private String token() {
        var line=messages.stream().filter(s->s.contains("preview:")).reduce((a,b)->b).orElseThrow(
            ()->new IllegalStateException(messages.toString()));
        return line.substring(line.lastIndexOf("preview:"));
    }
    private static org.bukkit.inventory.ItemStack stack(Material type,int amount,String label) {
        var item=new org.bukkit.inventory.ItemStack(type,amount);
        item.editMeta(meta->meta.displayName(net.kyori.adventure.text.Component.text(label)));
        return item;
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_CONTAINER_SETTLEMENT_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

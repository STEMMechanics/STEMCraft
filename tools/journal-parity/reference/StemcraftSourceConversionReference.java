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

public final class StemcraftSourceConversionReference extends JavaPlugin {
    private World world;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private static final int Y=200;
    private static final String MODE=System.getProperty("stem.parity.basin-mode","rollback");
    private static final boolean BRANCH=Boolean.getBoolean("stem.parity.basin-branch");
    private static final int[][] BRANCH_CELLS={{4,5},{5,5},{6,5},{7,5},{8,5},{9,5},
        {5,6},{5,7},{5,8},{5,9},{6,6},{7,6}};

    private final List<String> messages=new ArrayList<>();
    private static final Material WASHED=Material.valueOf(System.getProperty("stem.parity.washed","TORCH"));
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
                    (l,e) -> { if (((Class)values[0]).isInstance(e)) ((EventHandler)values[1]).handle(e); },this,(boolean)values[3]);
                return listener;
            });
            case "messages" -> proxy(MessageService.class,(method,values) -> {
                getLogger().info("Journal "+method.getName()+": "+Arrays.toString(values)); return null;
            });
            default -> null;
        });
        journal=new WorldJournal(api); journal.start(); store=new JournalStore(api);
        for (int z:new int[]{4,8,12}) for(int x=3;x<=7;x++) for(int dz=-1;dz<=1;dz++) {
            world.getBlockAt(x,Y-1,z+dz).setType(Material.STONE,false);
            world.getBlockAt(x,Y,z+dz).setType(x==3||x==7||dz!=0?Material.STONE:Material.AIR,false);
            world.getBlockAt(x,Y+1,z+dz).setType(Material.AIR,false);
        }
        for (int z:new int[]{4,8,12}) for(int x=4;x<=6;x++) source("Bucket"+x,world.getBlockAt(x,Y,z));
        world.setGameRule(GameRules.WATER_SOURCE_CONVERSION,true);
        Bukkit.getScheduler().runTaskLater(this,()->step(this::verify),45);
    }

    private void source(String name,Block source) {
        var id=UUID.randomUUID();
        Player player=proxy(Player.class,(m,a) -> switch(m.getName()) {
            case "getUniqueId" -> id; case "getName" -> name; case "getGameMode" -> GameMode.SURVIVAL;
            case "getWorld" -> world; default -> null;
        });
        Bukkit.getPluginManager().callEvent(new PlayerBucketEmptyEvent(player,source,source.getRelative(BlockFace.DOWN),BlockFace.UP,
            Material.WATER_BUCKET,new ItemStack(Material.BUCKET),EquipmentSlot.HAND));
        source.setType(Material.WATER,true);
    }

    private void verify() {
        journal.flush();
        check(level(5,4)==0 && level(5,8)==0 && level(5,12)==0,"Expected three independent sources in each basin.");
        var chosen=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,5,Y,4,"bucket-empty",null),0,2);
        check(chosen.size()==1,"No recorded center source.");
        var operation="operation:"+chosen.getFirst().operation();
        execute("audit","basin",operation,"world:"+world.getName());
        check(messages.stream().anyMatch(line->line.contains("can recreate")) && level(5,4)==0,messages.toString());
        world.getBlockAt(5,Y,8).setType(Material.AIR,true);
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            check(level(5,8)==0,"Native conversion did not recreate the center source.");
            world.setGameRule(GameRules.WATER_SOURCE_CONVERSION,false);
            world.getBlockAt(5,Y,12).setType(Material.AIR,true);
            execute("audit","basin",operation,"world:"+world.getName());
            check(messages.stream().anyMatch(line->line.contains("Basin preview:")),messages.toString());
            execute("audit","confirm","world:"+world.getName());
            check(messages.stream().anyMatch(line->line.contains("preserved the other recorded water sources")),messages.toString());
            Bukkit.getScheduler().runTaskLater(this,()->step(()->{
                check(level(5,12)==1 && level(5,4)==1 && level(4,4)==0 && level(6,4)==0,
                    "Guarded rollback did not match independent vanilla with conversion disabled.");
                getLogger().info("STEM_SOURCE_CONVERSION_NATIVE_PASS");
                Bukkit.shutdown();
            }),45);
        }),45);
    }

    private int level(int x,int z) {
        return JournalWaterRollback.level(world.getBlockAt(x,Y,z).getBlockData().getAsString());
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_SOURCE_CONVERSION_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

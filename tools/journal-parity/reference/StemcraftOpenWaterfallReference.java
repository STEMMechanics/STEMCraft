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

public final class StemcraftOpenWaterfallReference extends JavaPlugin {
    private World world;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private static final int Y=200;
    private static final boolean DROPS=Boolean.getBoolean("stem.parity.flood-drops");
    private static final boolean LOSE_DROP=Boolean.getBoolean("stem.parity.flood-lose-drop");
    private static final String SECOND=System.getProperty("stem.parity.second-spill","none");
    private final List<String> messages=new ArrayList<>();
    private static final Material WASHED=Material.valueOf(System.getProperty("stem.parity.washed","TORCH"));
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,() -> step(this::seed),40); }

    @SuppressWarnings({"unchecked","rawtypes"})
    private void seed() throws Exception {
        world=Bukkit.getWorlds().getFirst();
        for(int x=-1;x<=4;x++) for(int z=-1;z<=1;z++) world.addPluginChunkTicket(x,z,this);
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
        world.setGameRule(GameRules.BLOCK_DROPS,false);
        for (int origin:new int[]{8,56}) {
            for(int x=-10;x<=10;x++) for(int z=-10;z<=10;z++) {
                world.getBlockAt(origin+x,Y-1,4+z).setType(Material.STONE,false);
                for(int dy=0;dy<=4;dy++) world.getBlockAt(origin+x,Y+dy,4+z).setType(Material.AIR,false);
            }
            world.getBlockAt(origin+1,Y+2,4).setType(Material.STONE,false);
            source(origin==8?"Rollback":"Vanilla",world.getBlockAt(origin,Y+2,4));
        }
        Bukkit.getScheduler().runTaskLater(this,() -> step(this::verify),180);
    }

    private void source(String name,Block source) {
        var id=UUID.randomUUID();
        Player player=proxy(Player.class,(m,a) -> switch(m.getName()) {
            case "getUniqueId" -> id; case "getName" -> name; case "getGameMode" -> GameMode.SURVIVAL;
            case "getWorld" -> world; default -> null;
        });
        Bukkit.getPluginManager().callEvent(new PlayerBucketEmptyEvent(player,source,source.getRelative(BlockFace.EAST),BlockFace.WEST,
            Material.WATER_BUCKET,new ItemStack(Material.BUCKET),EquipmentSlot.HAND));
        source.setType(Material.WATER,true);
    }

    private List<String> cells(int origin) {
        var result=new ArrayList<String>();
        for(int x=-10;x<=10;x++) for(int z=-10;z<=10;z++) for(int y=-1;y<=4;y++)
            result.add(world.getBlockAt(origin+x,Y+y,4+z).getBlockData().getAsString());
        return result;
    }

    private void verify() {
        var wet=cells(8);
        check(wet.equals(cells(56)), "Initial native fields differ");
        check(world.getBlockAt(8,Y+1,4).getType()==Material.WATER,"No waterfall");
        long count=wet.stream().filter(v->v.startsWith("minecraft:water")).count();
        check(count>50,"No open flood: "+count);
        journal.flush();
        var rows=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,8,Y+2,4,
            "bucket-empty",null),0,10);
        check(rows.size()==1,"Expected one source: "+rows);
        execute("audit","water","operation:"+rows.getFirst().operation(),"world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.contains("Water rollback preview:")),messages.toString());
        check(wet.equals(cells(8)),"Preview wrote blocks");
        execute("audit","confirm","world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.startsWith("Drained ")),messages.toString());
        check(wet.equals(cells(56)),"Rollback changed control");
        world.getBlockAt(56,Y+2,4).setType(Material.AIR,true);
        Bukkit.getScheduler().runTaskLater(this,() -> step(() -> {
            check(cells(8).equals(cells(56)), "Rollback differs from vanilla source removal");
            check(cells(8).stream().noneMatch(v->v.startsWith("minecraft:water")),"Water remained");
            getLogger().info("STEM_OPEN_WATERFALL_MATCH_VANILLA cells="+count);
            Bukkit.shutdown();
        }),180);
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_OPEN_WATERFALL_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

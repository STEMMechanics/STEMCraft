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

public final class StemcraftThreeSourceReference extends JavaPlugin {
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
                    (l,e) -> ((EventHandler)values[1]).handle(e),this,(boolean)values[3]);
                return listener;
            });
            case "messages" -> proxy(MessageService.class,(method,values) -> {
                getLogger().info("Journal "+method.getName()+": "+Arrays.toString(values)); return null;
            });
            default -> null;
        });
        journal=new WorldJournal(api); journal.start(); store=new JournalStore(api);
        for (int x=3;x<=9;x++) for (int z=4;z<=6;z++) {
            world.getBlockAt(x,Y-1,z).setType(Material.STONE,false);
            world.getBlockAt(x,Y,z).setType(x==3 || x==9 || z!=5 ? Material.STONE : Material.AIR,false);
            world.getBlockAt(x,Y+1,z).setType(Material.AIR,false);
        }
        if (BRANCH) {
            for(int x=3;x<=10;x++) for(int z=4;z<=10;z++) {
                world.getBlockAt(x,Y-1,z).setType(Material.STONE,false);
                world.getBlockAt(x,Y,z).setType(Material.STONE,false);
                world.getBlockAt(x,Y+1,z).setType(Material.AIR,false);
            }
            for (var pos:BRANCH_CELLS) world.getBlockAt(pos[0],Y,pos[1]).setType(Material.AIR,false);
        }
        if (!"native-single".equals(MODE)) source("FirstTester",block(4));
        source("OtherTester",block(BRANCH ? 9 : 8));
        if (BRANCH) source("ThirdTester",world.getBlockAt(5,Y,9));
        Bukkit.getScheduler().runTaskLater(this,() -> step(this::verify),180);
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

    private List<String> states() {
        if (BRANCH) return Arrays.stream(BRANCH_CELLS).map(pos -> world.getBlockAt(pos[0],Y,pos[1])
            .getBlockData().getAsString()).toList();
        return java.util.stream.IntStream.rangeClosed(4,8).mapToObj(x -> block(x).getBlockData().getAsString()).toList();
    }

    private void verify() {
        var single=levels(BRANCH ? new int[]{5,4,3,2,1,0,3,2,1,0,4,3} : new int[]{4,3,2,1,0});
        if ("native-single".equals(MODE)) {
            check(states().equals(single),"Unexpected remaining-source physics: "+states());
            getLogger().info("STEM_BASIN_NATIVE_SINGLE_REFERENCE "+states());
            Bukkit.shutdown();
            return;
        }
        var original=states();
        check(original.equals(levels(BRANCH ? new int[]{0,1,2,2,1,0,2,2,1,0,3,3} : new int[]{0,1,2,1,0})),original.toString());
        journal.flush();
        var roots=store.find(new JournalStore.Filter(world.getUID(),null,null,"FirstTester",null,4,Y,5,"bucket-empty",null),0,5);
        for(int x=4;x<=8;x++) {
            var history=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,x,Y,5),0,40);
            for(var row:history) getLogger().info("BASIN_AUDIT #"+row.operation()+" "+row.action()+" "+row.change());
        }
        check(roots.size()==1,"No unique first bucket: "+roots);
        execute("audit","basin","operation:"+roots.getFirst().operation(),"world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.contains("Basin preview:")),messages.toString());
        check(original.equals(states()),"Preview changed the basin.");
        if ("unsafe-boundary".equals(MODE)) world.getBlockAt(6,Y,4).setType(Material.AIR,false);
        execute("audit","confirm","world:"+world.getName());
        if ("unsafe-boundary".equals(MODE)) {
            check(messages.stream().anyMatch(s -> s.contains("Cannot prove")),messages.toString());
            check(original.equals(states()),"Unsafe confirmation changed the basin.");
            getLogger().info("STEM_BASIN_UNSAFE_BOUNDARY_REFUSED");
            Bukkit.shutdown();
            return;
        }
        check(messages.stream().anyMatch(s -> s.contains("preserved the other recorded water sources")),messages.toString());
        Bukkit.getScheduler().runTaskLater(this,() -> step(() -> {
            check(single.equals(states()),"Remaining source result not equal to vanilla: "+states());
            getLogger().info("STEM_THREE_SOURCES_KEPT_TWO "+states());
            Bukkit.shutdown();
        }),40);
    }

    private static List<String> levels(int[] vals) {
        return Arrays.stream(vals).mapToObj(n -> n<0 ? "minecraft:air" : "minecraft:water[level="+n+"]").toList();
    }

    private Block block(int x) { return world.getBlockAt(x,Y,5); }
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_BASIN_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

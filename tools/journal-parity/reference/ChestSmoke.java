package dev.stemcraft.service.world.journal;
import java.util.*;
import java.lang.reflect.*;
import java.sql.*;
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
import org.bukkit.event.*;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.entity.*;
import org.bukkit.inventory.*;
import org.bukkit.plugin.java.JavaPlugin;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;
public final class ChestSmoke extends JavaPlugin implements Listener {
  @org.bukkit.event.EventHandler(priority=EventPriority.HIGHEST)
  public void tnt(org.bukkit.event.entity.EntityExplodeEvent e) {
    if(e.getEntity() instanceof TNTPrimed) {
      getLogger().info("STEM_CHEST_TNT vanilla yield="+e.getYield()+" affected="+e.blockList());
      e.setYield(0f);
    }
  }
  World world; WorldJournal journal; JournalStore store; Connection data;
  final List<String> messages=new ArrayList<>();
  long start;
  @Override public void onEnable() {
    Bukkit.getScheduler().runTaskLater(this, () -> checked(this::prepare), 35L);
  }
  @SuppressWarnings({"rawtypes","unchecked"})
  void prepare() {
    World w=Bukkit.getWorlds().getFirst(); world=w; w.getChunkAt(0,0); w.addPluginChunkTicket(0,0,this); w.setChunkForceLoaded(0,0,true);
    Bukkit.getPluginManager().registerEvents(this,this);
    w.getNearbyEntities(new Location(w,3,251,3),12,12,12).forEach(e->{ if(e instanceof Item || e instanceof TNTPrimed) e.remove(); });
    try { start=System.currentTimeMillis();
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

    } catch(SQLException e) { throw new IllegalStateException(e); }
    for(int x=0;x<8;x++) for(int z=0;z<8;z++) w.getBlockAt(x,249,z).setType(Material.OBSIDIAN,false);
    Block b=w.getBlockAt(3,251,3); b.setType(Material.CHEST,false);
    var chest=(Chest)b.getState(); check(JournalEmptyChest.ordinary(chest),"plain chest attestation");
    var before=b.getBlockData().getAsString(); check(JournalEmptyChest.shell(before),"canonical state "+before);
    var item=new ItemStack(Material.IRON_INGOT,5); item.editMeta(m -> m.setDisplayName("Journal Iron"));
    chest.getBlockInventory().setItem(0,item);
    Bukkit.getScheduler().runTaskLater(this,()->checked(()->{
      var location=b.getLocation().add(.5,1,.5);
      var tnt=w.spawn(location,TNTPrimed.class,entity->{entity.setFuseTicks(200);entity.setGravity(false);});
      check(w.createExplosion(location,4f,false,true,tnt),"native explosion canceled");
      tnt.remove();
    }),30L);
    Bukkit.getScheduler().runTaskLater(this,()->checked(()->restore(w,b,before)), 70L);
  }
  void restore(World w,Block b,String before) {
    check(b.getType().isAir(),"TNT did not destroy chest");
    Map<UUID,Integer> drops=iron(w,b); check(drops.values().stream().mapToInt(Integer::intValue).sum()==5,"TNT contents: "+drops);
    check(w.getNearbyEntities(b.getLocation(),8,8,8).stream().noneMatch(e -> e instanceof Item i && i.getItemStack().getType()==Material.CHEST),"zero yield dropped a chest shell");
    var access=new JournalPlacementRollback(w);
    var cell=new Cell(w.getUID(),b.getX(),b.getY(),b.getZ());
    String next=JournalInventoryState.encode(before,JournalEmptyChest.emptyContents());
    var change=new Change(cell,access.read(cell),next);
    check(JournalEmptyChest.restoration(change),"not a safe empty chest change");
    check(access.canWrite(change),"unsafe surroundings in test");
    journal.flush();
    var rows=store.find(new JournalStore.Filter(w.getUID(),null,null,null,null,null,null,null),0,256);
    getLogger().info("STEM_CHEST_AUDIT "+rows);
    var row=rows.stream().filter(e -> e.action().equals(JournalEmptyChest.NO_DROPS_EXPLOSION) && e.change().reversible()).findFirst().orElseThrow();
    execute("audit","rollback","operation:"+row.operation(),"since:"+java.time.Instant.ofEpochMilli(row.time()),"world:"+w.getName());
    check(messages.stream().anyMatch(m->m.contains("Review, then")),messages.toString());
    execute("audit","confirm","world:"+w.getName());
    check(messages.stream().anyMatch(m->m.startsWith("Restored 1")),messages.toString());
    check(next.equals(access.read(cell)),"wrong after state");
    check(((Chest)b.getState()).getBlockInventory().isEmpty(),"chest replayed items");
    check(drops.equals(iron(w,b)),"drop identities or amounts changed");
    getLogger().info("STEM_EMPTY_CHEST_NATIVE_OK empty=27 dropTotal=5 ids="+drops.keySet());
    Bukkit.shutdown();
  }
  static Map<UUID,Integer> iron(World w,Block b) {
    var map=new HashMap<UUID,Integer>();
    w.getNearbyEntities(b.getLocation(),8,8,8).forEach(e->{if(e instanceof Item i && i.getItemStack().getType()==Material.IRON_INGOT) map.put(i.getUniqueId(),i.getItemStack().getAmount());});
    return map;
  }
  void checked(Runnable r) { try {r.run();} catch(Throwable e) {getLogger().log(java.util.logging.Level.SEVERE,"STEM_EMPTY_CHEST_NATIVE_FAILED",e); Bukkit.shutdown();} }
  static void check(boolean ok,String reason) {if (!ok) throw new AssertionError(reason);}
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
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

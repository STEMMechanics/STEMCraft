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

public final class StemcraftWallTorchFloodReference extends JavaPlugin {
    private World world;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private static final int Y=200;
    private static final boolean DROPS=Boolean.getBoolean("stem.parity.flood-drops");
    private static final boolean LOSE_DROP=Boolean.getBoolean("stem.parity.flood-lose-drop");
    private static final String SECOND=System.getProperty("stem.parity.second-spill","none");
    private final List<String> messages=new ArrayList<>();
    private static final Material WASHED=Material.valueOf(System.getProperty("stem.parity.washed","WALL_TORCH"));
    private static final Material ITEM=WASHED==Material.WALL_TORCH ? Material.TORCH : Material.SOUL_TORCH;
    private static final boolean LOSE_SUPPORT=Boolean.getBoolean("stem.parity.flood-lose-support");
    private List<String> dry;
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
        world.setGameRule(GameRules.BLOCK_DROPS,DROPS);
        for (int x=3;x<=9;x++) for (int z=4;z<=6;z++) {
            world.getBlockAt(x,Y-1,z).setType(Material.STONE,false);
            world.getBlockAt(x,Y,z).setType(x==3 || x==9 || z!=5 ? Material.STONE : Material.AIR,false);
        }
        var fixture=(org.bukkit.block.data.Directional)Bukkit.createBlockData(WASHED);
        fixture.setFacing(BlockFace.SOUTH);
        block(6).setBlockData(fixture,true);
        check(fixture.isSupported(block(6)),"wall torch fixture has no support");
        dry=shape();
        source("FloodTester",block(4));
        if ("mixed".equals(SECOND)) {
            source("OtherTester",block(8));
        } else if ("separate".equals(SECOND)) {
            for (int x=3;x<=9;x++) for (int z=9;z<=11;z++) {
                world.getBlockAt(x,Y-1,z).setType(Material.STONE,false);
                world.getBlockAt(x,Y,z).setType(x==3 || x==9 || z!=10 ? Material.STONE : Material.AIR,false);
            }
            source("OtherTester",world.getBlockAt(4,Y,10));
        }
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

    private List<org.bukkit.entity.Item> drops() {
        var area=new org.bukkit.util.BoundingBox(2,Y-1,3,11,Y+4,8);
        return world.getNearbyEntities(area).stream().filter(org.bukkit.entity.Item.class::isInstance)
            .map(org.bukkit.entity.Item.class::cast).filter(item -> item.getItemStack().getType()==ITEM).toList();
    }

    private void verify() {
        check(block(6).getType()==Material.WATER,"Paper did not wash away the torch.");
        journal.flush();
        if ("mixed".equals(SECOND)) {
            var buckets=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,"bucket-empty",null),0,10);
            check(buckets.size()==2,"Expected two distinct observed bucket sources.");
            for (var bucket:buckets) {
                execute("audit","water","operation:"+bucket.operation(),"world:"+world.getName());
                check(messages.stream().anyMatch(s -> s.contains("mixed with other water")),messages.toString());
            }
            check(block(4).getType()==Material.WATER && block(8).getType()==Material.WATER,"Overlapping sources were modified.");
            getLogger().info("STEM_FLOOD_MIXED_ORIGINS_REFUSED");
            Bukkit.shutdown();
            return;
        }
        var filter=new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,DROPS ? "flow-washout-drop" : "flow-washout",null);
        var rows=store.find(filter,0,10);
        for (var row:rows) getLogger().info("FLOOD_AUDIT "+row.action()+" "+row.change());
        check(rows.size()==1 && rows.getFirst().change().reversible(),"Missing attested torch washout");
        execute("audit","water","operation:"+rows.getFirst().operation(),"world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.contains("Water rollback preview:")),messages.toString());
        if (DROPS) check(drops().size()==1 && drops().getFirst().getItemStack().getAmount()==1
            && !drops().getFirst().getItemStack().hasItemMeta(),"Expected one unmodified torch drop.");
        var original = DROPS ? drops().getFirst() : null;
        if (LOSE_SUPPORT) {
            var wall=world.getBlockAt(6,Y,4);
            wall.setType(Material.AIR,false);
            execute("audit","confirm","world:"+world.getName());
            check(messages.stream().anyMatch(s -> s.contains("cannot safely be restored")),messages.toString());
            check(block(4).getType()==Material.WATER && block(6).getType()==Material.WATER && original.isValid(),
                "Unsupported reattachment wrote blocks or took an item.");
            getLogger().info("STEM_WALL_TORCH_MISSING_SUPPORT_REFUSED_"+WASHED);
            Bukkit.shutdown();
            return;
        }
        if (LOSE_DROP) {
            original.remove();
            var lookalike=world.dropItem(new Location(world,6.5,Y+0.6,5.5),new ItemStack(ITEM));
            execute("audit","confirm","world:"+world.getName());
            check(messages.stream().anyMatch(s -> s.contains("no longer available")),messages.toString());
            check(block(4).getType()==Material.WATER && block(6).getType()==Material.WATER,"Rollback changed blocks after the drop vanished.");
            check(lookalike.isValid(),"Refusal consumed unrelated matching item");
            getLogger().info("STEM_WALL_TORCH_MISSING_ORIGINAL_REFUSED_"+WASHED);
            Bukkit.shutdown();
            return;
        }
        execute("audit","confirm","world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.startsWith("Drained ")),messages.toString());
        Bukkit.getScheduler().runTaskLater(this,() -> step(() -> {
            getLogger().info("STEM_FLOOD_AFTER source="+block(4).getType()+" torch="+block(6).getType()+" far="+block(8).getType());
            check(block(4).getType().isAir() && block(6).getType()==WASHED && block(8).getType().isAir(),
                "Reference outcome not matched.");
            var area=new org.bukkit.util.BoundingBox(3,Y-1,4,10,Y+4,7);
            check(world.getNearbyEntities(area).stream().noneMatch(e -> e instanceof org.bukkit.entity.Item),
                "Rollback spawned a dropped item.");
            if ("separate".equals(SECOND)) {
                check(world.getBlockAt(4,Y,10).getType()==Material.WATER
                    && world.getBlockAt(8,Y,10).getType()==Material.WATER,"The other spill changed.");
                getLogger().info("STEM_FLOOD_SEPARATE_SOURCE_UNCHANGED");
            }
            check(shape().equals(dry),"Native block-data snapshot mismatch: "+shape());
            check(!DROPS || !original.isValid(),"Rollback did not reclaim the exact native drop entity.");
            getLogger().info("STEM_WALL_TORCH_EXACT_NATIVE_RESTORE_"+WASHED);
            Bukkit.shutdown();
        }),40);
    }

    private List<String> shape() {
        var shape=new ArrayList<String>();
        for(int x=3;x<=9;x++) for(int y=Y-1;y<=Y+1;y++) for(int z=4;z<=6;z++)
            shape.add(world.getBlockAt(x,y,z).getBlockData().getAsString());
        return shape;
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_FLOOD_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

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

public final class StemcraftLogFireReference extends JavaPlugin {
    private World world;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private static final int Y=200;
    private static final boolean WOOL=Boolean.getBoolean("journal.fire.wool");
    private List<String> original;
    private final List<String> messages=new ArrayList<>();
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
        world.setGameRule(GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER,-1);
        world.setStorm(false);
        world.setThundering(false);
        for (int x=2;x<14;x++) for (int y=Y-5;y<=Y+8;y++) for (int z=2;z<14;z++)
            world.getBlockAt(x,y,z).setType(Material.AIR,false);
        var root=world.getBlockAt(7,Y,7);
        for (int x=5;x<=9;x++) {
            world.getBlockAt(x,Y-1,7).setType(Material.NETHERRACK,false);
            world.getBlockAt(x,Y+1,7).setType(Material.STONE,false);
            world.getBlockAt(x,Y,6).setType(Material.STONE,false);
            world.getBlockAt(x,Y,8).setType(Material.STONE,false);
        }
        world.getBlockAt(5,Y,7).setType(Material.STONE,false);
        world.getBlockAt(9,Y,7).setType(Material.STONE,false);
        world.getBlockAt(6,Y,7).setBlockData(Bukkit.createBlockData(WOOL ? "minecraft:cyan_wool" : "minecraft:oak_log[axis=x]"),false);
        world.getBlockAt(8,Y,7).setBlockData(Bukkit.createBlockData(WOOL ? "minecraft:orange_wool" : "minecraft:birch_log[axis=z]"),false);
        original=shape();

        // Only the human actor/root is a fixture. Paper itself performs spreading,
        // fuel destruction, replacement, aging and extinguishing on later ticks.
        var actor=proxy(org.bukkit.entity.Player.class,(m,a) -> switch(m.getName()) {
            case "getName" -> "NativeFireFixture";
            case "getUniqueId" -> new UUID(3,4);
            case "getGameMode" -> GameMode.SURVIVAL;
            default -> null;
        });
        Bukkit.getPluginManager().callEvent(new org.bukkit.event.block.BlockIgniteEvent(root,
            org.bukkit.event.block.BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL,actor));
        root.setType(Material.FIRE,true);
        awaitBurns(240);
    }

    private void awaitBurns(int remaining) {
        Bukkit.getScheduler().runTaskLater(this,() -> step(() -> {
            journal.flush();
            var burns=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,"fire-burn",null),0,100);
            if (burns.stream().filter(e -> e.change().before().contains(WOOL ? "_wool" : "_log[axis=") && e.incidentId()!=null).count()<2) {
                check(remaining>0,"Paper did not produce two attributed native log burns: "+burns);
                awaitBurns(remaining-1);
                return;
            }
            // Freeze later fire ticks, then let the queue settle before checking its causal boundary.
            world.setGameRule(GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER,0);
            Bukkit.getScheduler().runTaskLater(this,() -> step(this::verify),5);
        }),8);
    }

    private void verify() {
        journal.flush();
        var rows=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,"fire-root",null),0,2);
        long op=rows.getFirst().operation();
        for (var e:store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,null,null,rows.getFirst().incidentId()),0,100)) {
            var c=e.change(); getLogger().info("FIREDBG "+e.action()+" "+c+" live="+world.getBlockAt(c.x(),c.y(),c.z()).getBlockData().getAsString());
        }
        check(!shape().equals(original),"Native fire did not change the fixture");
        String[] preview={"audit","fire","operation:"+op,"world:"+world.getName()};
        var ambiguous=world.getBlockAt(7,Y+4,7);
        check(ambiguous.getType().isAir(),"Unexpected tracked fire at the ambiguity probe.");
        ambiguous.setType(Material.FIRE,false);
        var ambiguousShape=shape();
        execute(preview);
        check(messages.stream().anyMatch(s -> s.contains("borders untracked fire")),messages.toString());
        execute("audit","confirm","world:"+world.getName());
        check(shape().equals(ambiguousShape),"Refusal changed blocks.");
        ambiguous.setType(Material.AIR,false);
        execute(preview);
        check(messages.stream().anyMatch(s -> s.startsWith("Journal fire preview:")),messages.toString());
        execute("audit","confirm","world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.contains("positions in one fire incident")),messages.toString());
        check(shape().equals(original),"Burned log orientation or the surrounding native block data did not match the pristine reference.");
        getLogger().info("STEM_LOG_FIRE_MATCHED_NATIVE_AND_REFUSED_UNTRACKED_BOUNDARY");
        Bukkit.shutdown();
    }

    private List<String> shape() {
        var result=new ArrayList<String>();
        for (int x=2;x<14;x++) for (int y=Y-5;y<=Y+8;y++) for (int z=2;z<14;z++)
            result.add(world.getBlockAt(x,y,z).getBlockData().getAsString());
        return result;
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_LOG_FIRE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

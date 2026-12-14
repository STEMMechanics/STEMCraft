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

public final class StemcraftDropSettlementReference extends JavaPlugin {
    private World world;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private static final int Y=200;
    private static final boolean VERIFY=Boolean.getBoolean("stem.verify.drop.settlement");
    private boolean armed;
    private boolean failedOnce;
    private final java.nio.file.Path evidence=java.nio.file.Path.of("drop-restart-evidence.properties");
    private final List<String> messages=new ArrayList<>();
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,() -> step(this::seed),40); }

    @SuppressWarnings({"unchecked","rawtypes"})
    private void seed() throws Exception {
        world=Bukkit.getWorlds().getFirst();
        world.getChunkAt(0,0); world.setChunkForceLoaded(0,0,true); world.addPluginChunkTicket(0,0,this);
        data=new org.sqlite.JDBC().connect("jdbc:sqlite:drop-restart-audit.sqlite",new Properties());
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
                    if (armed && !failedOnce && count("journal-survival-break-rollback")>0) {
                        data.rollback(); failedOnce=true; return false;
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
        if (VERIFY) verify(); else datapath();
    }

    private void datapath() throws Exception {
        var server=((org.bukkit.craftbukkit.CraftServer)Bukkit.getServer()).getServer();
        var level=((org.bukkit.craftbukkit.CraftWorld)world).getHandle();
        var profile=new com.mojang.authlib.GameProfile(UUID.randomUUID(),"HotbarFixture");
        var nms=new net.minecraft.server.level.ServerPlayer(server,level,profile,net.minecraft.server.level.ClientInformation.createDefault());
        nms.setPos(3.5,Y+1,3.5);
        var connection=new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        connection.channel=new io.netty.channel.embedded.EmbeddedChannel();
        nms.connection=new net.minecraft.server.network.ServerGamePacketListenerImpl(server,connection,nms,
            net.minecraft.server.network.CommonListenerCookie.createInitial(profile,false));
        server.getPlayerList().getPlayersByUUID().put(profile.id(),nms);
        var player=nms.getBukkitEntity();
        nms.joining=false;
        nms.valid=true; // Fixture substitutes for registration by the ordinary login/world lifecycle.
        nms.setHealth(20f);
        player.setGameMode(GameMode.SURVIVAL);
        nms.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());
        try {
            check(player.isOnline() && Bukkit.getPlayer(player.getUniqueId())==player,"Embedded player not online.");
            player.getInventory().setItemInMainHand(new org.bukkit.inventory.ItemStack(Material.DIAMOND_PICKAXE));
            for(int x=2;x<13;x++) for(int z=2;z<8;z++) {
                world.getBlockAt(x,Y-1,z).setType(Material.STONE,false);
                world.getBlockAt(x,Y,z).setType(Material.AIR,false);
                world.getBlockAt(x,Y+1,z).setType(Material.AIR,false);
            }
            attempt(nms,4,()->{
                server.getPlayerList().getPlayersByUUID().remove(profile.id());
                connection.channel.close();
                Bukkit.shutdown();
            });
        } catch(Throwable error) {
            server.getPlayerList().getPlayersByUUID().remove(profile.id());
            connection.channel.close();
            throw error;
        }
    }

    private void attempt(net.minecraft.server.level.ServerPlayer nms,int x,Runnable done) {
        world.getBlockAt(x,Y,4).setType(Material.STONE,false);
        nms.setPos(x-1.5,Y,4.5);
        check(nms.gameMode.destroyBlock(new net.minecraft.core.BlockPos(x,Y,4)),"The native Survival break did not succeed.");
        nms.setPos(0.5,Y,0.5);
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            journal.flush();
            var rows=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,x,Y,4,
                JournalSurvivalBreak.ACTION,null),0,2);
            check(rows.size()==1 && rows.getFirst().change().reversible(),"No exact Survival audit witness: "+rows);
            var drops=world.getNearbyEntities(new org.bukkit.util.BoundingBox(x-2,Y-1,2,x+3,Y+3,7)).stream()
                .filter(org.bukkit.entity.Item.class::isInstance).map(org.bukkit.entity.Item.class::cast)
                .filter(i -> i.getItemStack().getType()==Material.COBBLESTONE).toList();
            check(drops.size()==1 && drops.getFirst().getItemStack().getAmount()==1,"Expected one original cobblestone drop.");
            execute("audit","reclaim","operation:"+rows.getFirst().operation(),"world:"+world.getName());
            check(messages.stream().anyMatch(line -> line.contains("Survival preview:")),messages.toString());
            check(world.getBlockAt(x,Y,4).getType().isAir(),"Preview unexpectedly wrote the block.");
            var original=drops.getFirst();
            armed=true;
            execute("audit","confirm","world:"+world.getName());
            armed=false;
            var recovery=store.recovery(world.getUID());
            check(failedOnce && recovery!=null && world.getBlockAt(x,Y,4).getType()==Material.STONE
                && !original.isValid(),"No saved block/item state and unresolved recovery: "+messages);
            var p=new Properties();
            p.setProperty("intent",recovery.id().toString()); p.setProperty("item",original.getUniqueId().toString());
            try(var out=java.nio.file.Files.newOutputStream(evidence)){p.store(out,"Exact native witness");}
            getLogger().info("STEM_DROP_SETTLEMENT_SEEDED");
            done.run();
        }),10);
    }

    private int count(String action) throws SQLException {
        try(var q=data.prepareStatement("SELECT count(*) FROM world_journal_operations WHERE action=?")) {
            q.setString(1,action);
            try(var rows=q.executeQuery()) { return rows.next()?rows.getInt(1):0; }
        }
    }

    private void verify() throws Exception {
        var p=new Properties();
        try(var in=java.nio.file.Files.newInputStream(evidence)){p.load(in);}
        var recovery=store.recovery(world.getUID());
        check(recovery!=null && recovery.id().toString().equals(p.getProperty("intent")),"Same SQLite lock not loaded.");
        check(world.getBlockAt(4,Y,4).getType()==Material.STONE && Bukkit.getEntity(UUID.fromString(p.getProperty("item")))==null,
            "The exact world result was not saved.");
        execute("audit","recovery-preview","world:"+world.getName());
        check(messages.stream().anyMatch(s->s.contains("Block restore and item reclaim saved")),messages.toString());
        var line=messages.stream().filter(s->s.contains("preview:")).reduce((a,b)->b).orElseThrow();
        execute("audit","recovery-confirm","world:"+world.getName(),line.substring(line.lastIndexOf("preview:")));
        check(store.recovery(world.getUID())==null && count("journal-survival-break-rollback")==1
            && count("journal-drop-reconciled")==1,"Audit or lock not settled: "+messages);
        check(world.getBlockAt(4,Y,4).getType()==Material.STONE && Bukkit.getEntity(UUID.fromString(p.getProperty("item")))==null,
            "Reconciliation changed the block or item.");
        data.commit();
        getLogger().info("STEM_DROP_SETTLEMENT_RESTART_PASS");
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_DROP_SETTLEMENT_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

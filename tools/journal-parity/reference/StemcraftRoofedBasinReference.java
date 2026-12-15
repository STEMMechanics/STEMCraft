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

public final class StemcraftRoofedBasinReference extends JavaPlugin {
    private static final boolean LOWER=Boolean.getBoolean("stem.parity.lower");
    private static final boolean CASCADE=Boolean.getBoolean("stem.parity.cascade");
    private static final boolean STEP=CASCADE || LOWER || Boolean.getBoolean("stem.parity.step");
    private static final int DEPTH=CASCADE ? Integer.getInteger("stem.parity.depth",2) : STEP ? 1 : 0;
    private static final int END=STEP ? 6+2*DEPTH : 8;
    private World world;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private static final int Y=200;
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
                    (l,e) -> { if (((Class)values[0]).isInstance(e)) ((EventHandler)values[1]).handle(e); },this,(boolean)values[3]);
                return listener;
            });
            case "messages" -> proxy(MessageService.class,(method,values) -> {
                getLogger().info("Journal "+method.getName()+": "+Arrays.toString(values)); return null;
            });
            default -> null;
        });
        journal=new WorldJournal(api); journal.start(); store=new JournalStore(api);
        datapath();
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
        check(player.isOnline(),"Embedded player not online");
        var done=(Runnable)()->{
            server.getPlayerList().getPlayersByUUID().remove(profile.id());
            connection.channel.close();
            Bukkit.shutdown();
        };
        // Set up two identical channels; the second gets only native bucket pickup after settling.
        for (int z : new int[]{5,10}) {
            for (int x=3;x<=END+1;x++) for (int y=Y-DEPTH-1;y<=Y+1;y++) for (int dz=-1;dz<=1;dz++)
                world.getBlockAt(x,y,z+dz).setType(dz==0 && (STEP ? (y<=Y && y>=Y-DEPTH && x>=4+2*(Y-y) && x<=6+2*(Y-y)) : y==Y && x>=4 && x<=8) ? Material.AIR : Material.STONE,false);
            fill(nms,4,z);
            fill(nms,END,z);
        }
        Bukkit.getScheduler().runTaskLater(this,()->step(()->compare(nms,done)),150);
    }

    private void fill(net.minecraft.server.level.ServerPlayer player,int x,int z) {
        var position=new net.minecraft.core.BlockPos(x,x==END ? Y-DEPTH : Y,z);
        var side=net.minecraft.core.Direction.UP;
        var hand=net.minecraft.world.InteractionHand.MAIN_HAND;
        var hit=new net.minecraft.world.phys.BlockHitResult(new net.minecraft.world.phys.Vec3(x+0.5,position.getY()+0.75,z+0.5),side,position,false);
        var stack=new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WATER_BUCKET);
        player.setItemInHand(hand,stack);
        check(((net.minecraft.world.item.BucketItem)stack.getItem()).emptyContents(player,player.level(),
            position,hit,side,position,stack,hand),"Native bucket placement failed");
    }

    private void compare(net.minecraft.server.level.ServerPlayer actor,Runnable done) {
        journal.flush();
        var roots=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,4,Y,5,"bucket-empty",null),0,2);
        check(roots.size()==1 && roots.getFirst().incidentId()!=null,"Native selected bucket absent: "+roots);
        var preserved=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,END,Y-DEPTH,5,"bucket-empty",null),0,2);
        check(preserved.size()==1 && preserved.getFirst().incidentId()!=null
            && !preserved.getFirst().incidentId().equals(roots.getFirst().incidentId()),"No independently recorded source.");
        check(shape(5).equals(shape(10)),"Native full two-source fixtures diverged.");
        var center=world.getBlockAt(6,Y,5).getBlockData().getAsString();
        check(center.equals("minecraft:water[level=2]"),"Paper did not fill the roofed channel.");
        var control=new net.minecraft.core.BlockPos(LOWER?END:4,LOWER?Y-DEPTH:Y,10);
        var water=actor.level().getBlockState(control);
        var got=((net.minecraft.world.level.block.BucketPickup)water.getBlock()).pickupBlock(actor,actor.level(),control,water);
        check(got.is(net.minecraft.world.item.Items.WATER_BUCKET),"Native control bucket pickup failed.");
        if (STEP) getLogger().info("STEP_FULL "+shape(5));
        String[] preview={"audit","basin","operation:"+(LOWER?preserved:roots).getFirst().operation(),"world:"+world.getName()};
        var before=shape(5);
        execute(preview);
        check(messages.stream().anyMatch(s -> s.contains("Basin preview:")),messages.toString());
        check(shape(5).equals(before),"Preview wrote to the channel.");
        var cap=world.getBlockAt(6,Y+1,5);
        cap.setBlockData(Bukkit.createBlockData("minecraft:oak_slab[type=bottom,waterlogged=true]"),false);
        var unsafe=shape(5);
        execute("audit","confirm","world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.contains("Cannot prove")),messages.toString());
        check(shape(5).equals(unsafe),"Unsafe confirmation changed water or roof.");
        getLogger().info("STEM_ROOFED_BASIN_WATERLOGGED_ROOF_REFUSED");
        cap.setType(Material.STONE,false);
        execute(preview);
        check(messages.stream().anyMatch(s -> s.contains("Basin preview:")),messages.toString());
        execute("audit","confirm","world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.contains("preserved the other recorded water sources")),messages.toString());
        Bukkit.getScheduler().runTaskLater(this,()->step(()-> {
            check(world.getBlockAt(LOWER?END:4,LOWER?Y-DEPTH:Y,10).getBlockData().getAsString().equals(LOWER?"minecraft:water[level=2]":STEP?"minecraft:air":"minecraft:water[level=4]"),
                "Native control has not settled.");
            check(world.getBlockAt(LOWER?4:END,LOWER?Y:Y-DEPTH,5).getBlockData().getAsString().equals("minecraft:water[level=0]"),
                "The other source changed.");
            var repaired=shape(5);
            var nativeControl=shape(10);
            for (int i=0;i<repaired.size();i++)
                check(repaired.get(i).equals(nativeControl.get(i)),"Cell "+i+" differs from the native control: "
                    +repaired.get(i)+" vs "+nativeControl.get(i));
            if (CASCADE) getLogger().info("STEM_CASCADE_MATCHED_NATIVE_"+shape(5).size()+"_CELLS lower="+LOWER);
            else getLogger().info(LOWER?"STEM_LOWER_REMOVED_UPPER_PRESERVED_ALL_84_CELLS":STEP?"STEM_STEP_BASIN_MATCHED_NATIVE_REMAINING_SOURCE_ALL_84_CELLS":"STEM_ROOFED_BASIN_MATCHED_NATIVE_REMAINING_SOURCE_ALL_63_CELLS");
            done.run();
        }),DEPTH>2 ? 300 : 100);
    }

    private List<String> shape(int centerZ) {
        var out=new ArrayList<String>();
        for (int x=3;x<=END+1;x++) for (int y=Y-DEPTH-1;y<=Y+1;y++) for (int z=centerZ-1;z<=centerZ+1;z++)
            out.add(world.getBlockAt(x,y,z).getBlockData().getAsString());
        return out;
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_ROOFED_BASIN_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

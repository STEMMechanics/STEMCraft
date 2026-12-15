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

public final class StemcraftWaterloggedStairsReference extends JavaPlugin {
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
        attempt(nms,4,org.bukkit.block.data.Bisected.Half.BOTTOM,()->attempt(nms,11,org.bukkit.block.data.Bisected.Half.TOP,done));
    }

    private void attempt(net.minecraft.server.level.ServerPlayer player,int x,org.bukkit.block.data.Bisected.Half type,Runnable done) {
        for(int dz=0;dz<3;dz++) for(int dx=-1;dx<=3;dx++) {
            int z=4+dz;
            world.getBlockAt(x+dx,Y-1,z).setType(Material.STONE,false);
            world.getBlockAt(x+dx,Y,z).setType(dx==-1||dx==3||dz!=1?Material.STONE:Material.AIR,false);
            world.getBlockAt(x+dx,Y+1,z).setType(Material.AIR,false);
        }
        var stairs=world.getBlockAt(x,Y,5);
        var state=(org.bukkit.block.data.type.Stairs)Bukkit.createBlockData(Material.OAK_STAIRS);
        state.setHalf(type);
        state.setFacing(org.bukkit.block.BlockFace.NORTH);
        stairs.setBlockData(state,false);
        player.setPos(x+0.5,Y+1,4.5);
        var position=new net.minecraft.core.BlockPos(x,Y,5);
        var side=net.minecraft.core.Direction.UP;
        var hand=net.minecraft.world.InteractionHand.MAIN_HAND;
        var hit=new net.minecraft.world.phys.BlockHitResult(new net.minecraft.world.phys.Vec3(x+0.5,Y+0.75,5.5),side,position,false);
        var stack=new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WATER_BUCKET);
        player.setItemInHand(hand,stack);
        check(((net.minecraft.world.item.BucketItem)stack.getItem()).emptyContents(player,player.level(),position,hit,side,position,stack,hand),
            "Native bucket placement failed");
        check(((org.bukkit.block.data.type.Stairs)stairs.getBlockData()).isWaterlogged(),"Native bucket did not waterlog stairs");
        // Independently fill a sealed basin outside the spill's footprint.
        int untouchedZ=9;
        for (var face:List.of(org.bukkit.block.BlockFace.NORTH,org.bukkit.block.BlockFace.SOUTH,
            org.bukkit.block.BlockFace.EAST,org.bukkit.block.BlockFace.WEST,org.bukkit.block.BlockFace.DOWN))
            world.getBlockAt(x,Y,untouchedZ).getRelative(face).setType(Material.STONE,false);
        var untouched=new net.minecraft.core.BlockPos(x,Y,untouchedZ);
        var untouchedHit=new net.minecraft.world.phys.BlockHitResult(
            new net.minecraft.world.phys.Vec3(x+0.5,Y+0.75,untouchedZ+0.5),side,untouched,false);
        check(((net.minecraft.world.item.BucketItem)stack.getItem()).emptyContents(player,player.level(),
            untouched,untouchedHit,side,untouched,stack,hand),"Independent vanilla bucket fill failed.");
        var untouchedState=world.getBlockAt(x,Y,untouchedZ).getBlockData().getAsString();
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            journal.flush();
            check(world.getBlockAt(x+1,Y,5).getType()==Material.WATER,"Waterlogged stairs never fed the channel.");
            var operation=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,x,Y,5,"bucket-empty",null),0,2);
            check(operation.size()==1 && operation.getFirst().incidentId()!=null,"Native bucket not attributed: "+operation);
            String[] preview={"audit","water","operation:"+operation.getFirst().operation(),"world:"+world.getName()};
            // This neighboring source has no journal provenance. Never let it be drained.
            var outside=world.getBlockAt(x+3,Y,5);
            outside.setType(Material.WATER,false);
            var beforeRefusal=world.getBlockAt(x+1,Y,5).getBlockData().getAsString();
            execute(preview);
            check(messages.stream().noneMatch(line->line.contains("Water rollback preview:")),messages.toString());
            execute("audit","confirm","world:"+world.getName());
            check(outside.getType()==Material.WATER && world.getBlockAt(x+1,Y,5).getBlockData().getAsString().equals(beforeRefusal),
                "Refused mixed water boundary changed the channel.");
            outside.setType(Material.STONE,false);
            execute(preview);
            check(messages.stream().anyMatch(line->line.contains("Water rollback preview:")),messages.toString());
            execute("audit","confirm","world:"+world.getName());
            check(messages.stream().anyMatch(line->line.startsWith("Drained")),messages.toString());
            Bukkit.getScheduler().runTaskLater(this,()->step(()->{
                check(stairs.getBlockData().equals(state)
                    && world.getBlockAt(x+1,Y,5).getType().isAir() && world.getBlockAt(x+2,Y,5).getType().isAir()
                    && world.getBlockAt(x,Y-1,5).getType()==Material.STONE,"Incorrect block shape or flow after rollback.");
                check(world.getBlockAt(x,Y,untouchedZ).getBlockData().getAsString().equals(untouchedState),
                    "Independent source was changed by rollback.");
                var rolledBack=java.util.stream.IntStream.range(0,3)
                    .mapToObj(dx->world.getBlockAt(x+dx,Y,5).getBlockData().getAsString()).toList();
                check(((net.minecraft.world.item.BucketItem)stack.getItem()).emptyContents(player,player.level(),
                    position,hit,side,position,stack,hand),"Native control fill failed.");
                Bukkit.getScheduler().runTaskLater(this,()->step(()->{
                    check(world.getBlockAt(x+1,Y,5).getType()==Material.WATER,"Control failed to flow.");
                    var nmsState=player.level().getBlockState(position);
                    var picked=((net.minecraft.world.level.block.BucketPickup)nmsState.getBlock())
                        .pickupBlock(player,player.level(),position,nmsState);
                    check(picked.is(net.minecraft.world.item.Items.WATER_BUCKET),"Native control pickup failed.");
                    Bukkit.getScheduler().runTaskLater(this,()->step(()->{
                        var vanilla=java.util.stream.IntStream.range(0,3)
                            .mapToObj(dx->world.getBlockAt(x+dx,Y,5).getBlockData().getAsString()).toList();
                        check(rolledBack.equals(vanilla),"Rollback disagreed with vanilla stairs draining: "+vanilla);
                        getLogger().info("STEM_WATERLOGGED_STAIRS_MATCH_VANILLA_AND_REFUSE_MIXED_"+type);
                        done.run();
                    }),60);
                }),60);
            }),40);
        }),70);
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_WATERLOGGED_STAIRS_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

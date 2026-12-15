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

public final class ClickDepositLoopback extends JavaPlugin {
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
                    (l,e) -> { if(((Class)values[0]).isInstance(e)) ((EventHandler)values[1]).handle(e); },this,(boolean)values[3]);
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
        level.addNewPlayer(nms);
        nms.setNoGravity(true);
        nms.setPos(3.5,Y+1,3.5);
        nms.setHealth(20f);
        player.setGameMode(GameMode.SURVIVAL);
        nms.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());
        try {
            check(player.isOnline() && Bukkit.getPlayer(player.getUniqueId())==player,"Synthetic player not online.");
            var block=world.getBlockAt(3,Y,3); block.setType(Boolean.getBoolean("journal.barrel") ? Material.BARREL : Material.CHEST,false);
            var chest=(org.bukkit.block.Container)block.getState();
            var ore=stack(Material.IRON_INGOT,15,"Named click ore");
            var sentinel=stack(Material.GOLD_INGOT,8,"Unrelated");
            play(nms,player,chest,ore,sentinel,0,()->play(nms,player,chest,ore,sentinel,1,
                ()->play(nms,player,chest,ore,sentinel,2,()->play(nms,player,chest,ore,sentinel,3,
                    ()->play(nms,player,chest,ore,sentinel,4,()->play(nms,player,chest,ore,sentinel,5,()->{
                    server.getPlayerList().getPlayersByUUID().remove(profile.id());
                    connection.channel.close();
                    getLogger().info("STEM_NATIVE_CLICK_ALL_PASS "+block.getType());
                    Bukkit.shutdown();
                }))))));
        } catch(Throwable error) {
            server.getPlayerList().getPlayersByUUID().remove(profile.id());
            connection.channel.close();
            throw error;
        }
    }

    private void play(net.minecraft.server.level.ServerPlayer nms,org.bukkit.entity.Player player,
                      org.bukkit.block.Container chest,org.bukkit.inventory.ItemStack ore,org.bukkit.inventory.ItemStack sentinel,
                      int scenario,Runnable done) {
        player.getInventory().setStorageContents(new org.bukkit.inventory.ItemStack[36]);
        player.getInventory().setItem(9,ore);
        player.getInventory().setItem(35,sentinel);
        chest.getInventory().clear();
        int atStart=switch(scenario) { case 0 -> 0; case 2 -> 61; default -> 3; };
        if (atStart>0) chest.getInventory().setItem(2,ore.asQuantity(atStart));
        chest.getInventory().setItem(26,sentinel);
        var beforePlayer=cloneStacks(player.getInventory().getStorageContents());
        var beforeChest=cloneStacks(chest.getInventory().getContents());
        var provider=nms.level().getBlockEntity(new net.minecraft.core.BlockPos(chest.getX(),chest.getY(),chest.getZ()));
        check(provider instanceof net.minecraft.world.MenuProvider,"Expected native chest tile.");
        check(nms.openMenu((net.minecraft.world.MenuProvider)provider).isPresent(),"Expected stock chest menu.");
        sendClick(nms,27,0,net.minecraft.world.inventory.ContainerInput.PICKUP);
        check(ore.equals(player.getItemOnCursor()) && player.getInventory().getItem(9)==null,"Native source acquisition failed.");
        int button=scenario==3 ? 1 : 0;
        int moved=scenario==2 ? 3 : scenario==3 ? 1 : 15;
        sendClick(nms,2,button,net.minecraft.world.inventory.ContainerInput.PICKUP);
        check(ore.asQuantity(atStart+moved).equals(chest.getInventory().getItem(2)),"Chest did not receive exact source family.");
        check((moved==15 && player.getItemOnCursor().getType().isAir()) ||
            (moved<15 && ore.asQuantity(15-moved).equals(player.getItemOnCursor())),"Cursor residual did not conserve the stock count.");
        if (scenario==4) sendClick(nms,0,2,net.minecraft.world.inventory.ContainerInput.CLONE);
        nms.connection.handleContainerClose(new net.minecraft.network.protocol.game.ServerboundContainerClosePacket(nms.containerMenu.containerId));
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            journal.flush();
            check(chest.getInventory().getViewers().isEmpty(),"Menu still open");
            String currentBlock=chest.getBlock().getBlockData().getAsString();
            var rows=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,"player-container-transfer",null),0,40);
            check(rows.size()==(scenario<=3?scenario+1:scenario==4?4:5),"Unexpected typed operation count in scenario "+scenario+": "+rows);
            if (scenario!=4) {
                var id=rows.getFirst().operation();
                var move=store.playerTransfer(world.getUID(),id);
                check(move!=null && move.source()==JournalPlayerTransfer.Side.DRAG_DEPOSIT && move.sourceSlot()==9,"Missing exact source witness.");
                execute("audit","inventory","operation:"+id,"world:"+world.getName());
                check(messages.stream().anyMatch(m->m.contains("Inventory preview:")),messages.toString());
                if (scenario==5) chest.getInventory().setItem(19,stack(Material.DIAMOND,1,"Intervening"));
                var currentChest=cloneStacks(chest.getInventory().getContents());
                var currentPlayer=cloneStacks(player.getInventory().getStorageContents());
                execute("audit","confirm","world:"+world.getName());
                if (scenario==5) {
                    check(messages.stream().noneMatch(m->m.startsWith("Restored one verified")) &&
                          Arrays.equals(currentPlayer,player.getInventory().getStorageContents()) &&
                          Arrays.equals(currentChest,chest.getInventory().getContents()),"Stale confirmation wrote items: "+messages);
                } else {
                    check(messages.stream().anyMatch(m->m.startsWith("Restored one verified")),messages.toString());
                    check(Arrays.equals(beforePlayer,player.getInventory().getStorageContents())
                        && Arrays.equals(beforeChest,chest.getInventory().getContents()),"Both endpoints did not restore exactly.");
                }
            }
            check(chest.getBlock().getBlockData().getAsString().equals(currentBlock),"Container block changed");
            getLogger().info("STEM_NATIVE_CLICK_CASE_"+scenario+"_PASS");
            done.run();
        }),chest instanceof org.bukkit.block.Barrel ? 10 : 4);
    }

    private static org.bukkit.inventory.ItemStack[] cloneStacks(org.bukkit.inventory.ItemStack[] source) {
        return java.util.Arrays.stream(source).map(s->s==null ? null : s.clone()).toArray(org.bukkit.inventory.ItemStack[]::new);
    }

    private static void sendClick(net.minecraft.server.level.ServerPlayer nms,int slot,int button,
                                  net.minecraft.world.inventory.ContainerInput kind) {
        nms.connection.handleContainerClick(new net.minecraft.network.protocol.game.ServerboundContainerClickPacket(
            nms.containerMenu.containerId,nms.containerMenu.getStateId(),(short)slot,(byte)button,kind,
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(),net.minecraft.network.HashedStack.EMPTY));
    }

    private static org.bukkit.inventory.ItemStack stack(Material type,int amount,String name) {
        var item=new org.bukkit.inventory.ItemStack(type,amount);
        item.editMeta(meta -> meta.displayName(net.kyori.adventure.text.Component.text(name)));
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_NATIVE_CLICK_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

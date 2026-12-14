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

public final class MultiSlotTransferLoopback extends JavaPlugin {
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
                    (l,e) -> ((EventHandler)values[1]).handle(e),this,(boolean)values[3]);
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
        try {
            check(player.isOnline() && Bukkit.getPlayer(player.getUniqueId())==player,"Synthetic player not online.");
            var block=world.getBlockAt(3,Y,3); block.setType(Material.CHEST,false);
            var chest=(org.bukkit.block.Chest)block.getState();
            var view=player.openInventory(chest.getBlockInventory());
            check(view!=null && chest.getBlockInventory().getViewers().contains(player),"No native chest viewer.");
            player.closeInventory();
            var ore=stack(Material.IRON_INGOT,5,"Named ore");
            var sentinel=stack(Material.GOLD_INGOT,8,"Unrelated");
            Listener watcher=new Listener(){};
            Bukkit.getPluginManager().registerEvent(org.bukkit.event.inventory.InventoryClickEvent.class,watcher,EventPriority.MONITOR,
                (l,event)-> {
                    var click=(org.bukkit.event.inventory.InventoryClickEvent)event;
                    getLogger().info("STEM_MULTISLOT_NATIVE_CLICK action="+click.getAction()+" click="+click.getClick());
                },this,false);
            shiftCase(nms,player,chest,ore,sentinel,false,1,()->shiftCase(nms,player,chest,ore,sentinel,true,2,
                ()->collectCase(nms,player,chest,ore,sentinel,false,3,()->collectCase(nms,player,chest,ore,sentinel,true,3,()->{
                    server.getPlayerList().getPlayersByUUID().remove(profile.id());
                    connection.channel.close();
                    Bukkit.shutdown();
                }))));
        } catch(Throwable error) {
            server.getPlayerList().getPlayersByUUID().remove(profile.id());
            connection.channel.close();
            throw error;
        }
    }

    private void initialize(org.bukkit.entity.Player player,org.bukkit.block.Chest chest,org.bukkit.inventory.ItemStack sentinel) {
        player.getInventory().setStorageContents(new org.bukkit.inventory.ItemStack[36]);
        player.getInventory().setItem(35,sentinel);
        chest.getBlockInventory().clear();
        chest.getBlockInventory().setItem(25,sentinel);
    }

    private void nativeOpen(net.minecraft.server.level.ServerPlayer nms,org.bukkit.block.Chest chest) {
        var provider=nms.level().getBlockEntity(new net.minecraft.core.BlockPos(chest.getX(),chest.getY(),chest.getZ()));
        check(provider instanceof net.minecraft.world.MenuProvider,"Chest tile did not provide a native menu.");
        check(nms.openMenu((net.minecraft.world.MenuProvider)provider).isPresent(),"Expected native chest view.");
    }

    private void nativeClose(net.minecraft.server.level.ServerPlayer nms) {
        nms.connection.handleContainerClose(new net.minecraft.network.protocol.game.ServerboundContainerClosePacket(nms.containerMenu.containerId));
    }

    private void shiftCase(net.minecraft.server.level.ServerPlayer nms,org.bukkit.entity.Player player,
                           org.bukkit.block.Chest chest,org.bukkit.inventory.ItemStack ore,org.bukkit.inventory.ItemStack sentinel,
                           boolean toChest,int expectedRows,Runnable done) {
        initialize(player,chest,sentinel);
        if (toChest) {
            player.getInventory().setItem(9,ore.asQuantity(15));
            chest.getBlockInventory().setItem(0,ore.asQuantity(62));
            chest.getBlockInventory().setItem(26,ore.asQuantity(63));
        } else {
            chest.getBlockInventory().setItem(23,ore.asQuantity(15));
            player.getInventory().setItem(0,ore.asQuantity(62));
            player.getInventory().setItem(1,ore.asQuantity(63));
        }
        var oldPlayer=cloneStacks(player.getInventory().getStorageContents());
        var oldChest=cloneStacks(chest.getBlockInventory().getContents());
        nativeOpen(nms,chest);
        sendClick(nms,toChest ? 27 : 23,0,net.minecraft.world.inventory.ContainerInput.QUICK_MOVE);
        var destination=toChest ? chest.getBlockInventory().getContents() : player.getInventory().getStorageContents();
        var amounts=java.util.Arrays.stream(destination).filter(java.util.Objects::nonNull).filter(ore::isSimilar)
            .map(org.bukkit.inventory.ItemStack::getAmount).sorted().toList();
        check(amounts.equals(java.util.List.of(12,64,64)),"Native shift did not fill two partial slots and split the remainder: "+amounts);
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            nativeClose(nms);
            rollbackLatest(player,chest,oldPlayer,oldChest,expectedRows,toChest ? JournalPlayerTransfer.Side.PLAYER : JournalPlayerTransfer.Side.CHEST);
            getLogger().info("STEM_SHIFT_MULTIDEST_NATIVE_OK recipient="+(toChest ? "chest" : "player"));
            done.run();
        }),4);
    }

    private void collectCase(net.minecraft.server.level.ServerPlayer nms,org.bukkit.entity.Player player,
                             org.bukkit.block.Chest chest,org.bukkit.inventory.ItemStack ore,org.bukkit.inventory.ItemStack sentinel,
                             boolean hasPlayerStock,int expectedRows,Runnable done) {
        initialize(player,chest,sentinel);
        if (hasPlayerStock) player.getInventory().setItem(9,ore.asQuantity(2));
        chest.getBlockInventory().setItem(23,ore.asQuantity(12));
        chest.getBlockInventory().setItem(4,ore.asQuantity(7));
        chest.getBlockInventory().setItem(9,ore.asQuantity(13));
        var oldPlayer=cloneStacks(player.getInventory().getStorageContents());
        var oldChest=cloneStacks(chest.getBlockInventory().getContents());
        nativeOpen(nms,chest);
        sendClick(nms,23,0,net.minecraft.world.inventory.ContainerInput.PICKUP);
        check(ore.asQuantity(12).equals(player.getItemOnCursor()),"Initial native cursor pickup failed.");
        sendClick(nms,23,0,net.minecraft.world.inventory.ContainerInput.PICKUP_ALL);
        check(ore.asQuantity(hasPlayerStock ? 34 : 32).equals(player.getItemOnCursor()),"Native collect did not add the expected stacks.");
        check(chest.getBlockInventory().getItem(4)==null && chest.getBlockInventory().getItem(9)==null,"Did not exercise native multi-source collect.");
        nativeClose(nms);
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            if (!hasPlayerStock) {
                rollbackLatest(player,chest,oldPlayer,oldChest,expectedRows,JournalPlayerTransfer.Side.COLLECT_CLOSE);
                getLogger().info("STEM_COLLECT_MULTISOURCE_NATIVE_OK 12+7+13 restored to original chest slots");
            } else {
                check(transfers().size()==expectedRows,"Collection that also consumed the player's stock became reversible.");
                getLogger().info("STEM_COLLECT_INCLUDED_PLAYER_STOCK_AUDIT_ONLY");
            }
            done.run();
        }),4);
    }

    private void rollbackLatest(org.bukkit.entity.Player player,org.bukkit.block.Chest chest,
                                org.bukkit.inventory.ItemStack[] beforePlayer,org.bukkit.inventory.ItemStack[] beforeChest,
                                int expectedRows,JournalPlayerTransfer.Side scope) {
        var rows=transfers();
        check(rows.size()==expectedRows,"Wrong typed operation count: "+rows);
        var id=rows.getFirst().operation();
        var move=store.playerTransfer(world.getUID(),id);
        check(move!=null && move.source()==scope,"Wrong typed operation kind.");
        execute("audit","inventory","operation:"+id,"world:"+world.getName());
        check(messages.stream().anyMatch(m->m.contains("Inventory preview:")),messages.toString());
        execute("audit","confirm","world:"+world.getName());
        check(messages.stream().anyMatch(m->m.startsWith("Restored one verified")),messages.toString());
        check(java.util.Arrays.equals(beforePlayer,player.getInventory().getStorageContents())
            && java.util.Arrays.equals(beforeChest,chest.getBlockInventory().getContents()),"Exact inventories were not restored.");
    }

    private java.util.List<JournalStore.Entry> transfers() {
        journal.flush();
        return store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,"player-container-transfer",null),0,8);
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_MULTISLOT_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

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

public final class PlayerTransferLoopback extends JavaPlugin {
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
        var info=net.minecraft.server.level.ClientInformation.createDefault();
        var profile=new com.mojang.authlib.GameProfile(UUID.randomUUID(),"LoopbackFixture");
        var nms=new net.minecraft.server.level.ServerPlayer(server,level,profile,info);
        var connection=new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        connection.channel=new io.netty.channel.embedded.EmbeddedChannel();
        nms.connection=new net.minecraft.server.network.ServerGamePacketListenerImpl(server,connection,nms,
            net.minecraft.server.network.CommonListenerCookie.createInitial(profile,false));
        server.getPlayerList().getPlayersByUUID().put(profile.id(),nms);
        var player=nms.getBukkitEntity();
        try {
            check(player.isOnline() && Bukkit.getPlayer(player.getUniqueId())==player,"Synthetic Paper player did not register as online.");
            var block=world.getBlockAt(3,Y,3); block.setType(Material.CHEST,false);
            var chest=(org.bukkit.block.Chest)block.getState();
            var view=player.openInventory(chest.getBlockInventory());
            check(view!=null && chest.getBlockInventory().getViewers().contains(player),"Could not open native container view.");
            int raw=27;
            int slot=view.convertSlot(raw);
            var named=new org.bukkit.inventory.ItemStack(Material.IRON_INGOT,5);
            named.editMeta(m -> m.displayName(net.kyori.adventure.text.Component.text("Named fixture")));
            player.getInventory().setItem(slot,named);
            var click=new org.bukkit.event.inventory.InventoryClickEvent(view,org.bukkit.event.inventory.InventoryType.SlotType.CONTAINER,
                raw,org.bukkit.event.inventory.ClickType.SHIFT_LEFT,org.bukkit.event.inventory.InventoryAction.MOVE_TO_OTHER_INVENTORY);
            Bukkit.getPluginManager().callEvent(click);
            // This is a synthetic accepted event with the same native inventory effects, not a network packet or vanilla click solver.
            player.getInventory().setItem(slot,null);
            chest.getBlockInventory().setItem(0,named);
            Bukkit.getScheduler().runTaskLater(this,()->step(()->{
                player.closeInventory();
                journal.flush();
                var rows=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,
                    "player-container-transfer",null),0,5);
                check(rows.size()==1,"Expected one typed capture, found "+rows);
                long op=rows.getFirst().operation();
                check(store.playerTransfer(world.getUID(),op)!=null,"Typed endpoint not committed.");
                execute("audit","inventory","operation:"+op,"world:"+world.getName());
                check(messages.stream().anyMatch(s -> s.contains("Inventory preview:")),messages.toString());
                execute("audit","confirm","world:"+world.getName());
                check(messages.stream().anyMatch(s -> s.startsWith("Restored one verified")),messages.toString());
                check(named.equals(player.getInventory().getItem(slot)) && chest.getBlockInventory().getItem(0)==null,"Conservation failed.");
                getLogger().info("STEM_PLAYER_CHEST_SYNTHETIC_CLICK_OK exactly five named ingots restored to player");
                player.getInventory().setItem(slot,null);
                chest.getBlockInventory().setItem(0,named);
                chestToPlayer(player,chest,named,slot,false,()->chestToPlayer(player,chest,named,slot,true,()->{
                    server.getPlayerList().getPlayersByUUID().remove(profile.id());
                    connection.channel.close();
                    Bukkit.shutdown();
                }));
            }),4);
        } catch(Throwable error) {
            server.getPlayerList().getPlayersByUUID().remove(profile.id());
            connection.channel.close();
            throw error;
        }
    }

    void chestToPlayer(org.bukkit.entity.Player player,org.bukkit.block.Chest chest,
                       org.bukkit.inventory.ItemStack item,int playerSlot,boolean stale,Runnable done) {
        var view=player.openInventory(chest.getBlockInventory());
        check(view!=null,"No chest view");
        var click=new org.bukkit.event.inventory.InventoryClickEvent(view,org.bukkit.event.inventory.InventoryType.SlotType.CONTAINER,
            0,org.bukkit.event.inventory.ClickType.SHIFT_LEFT,org.bukkit.event.inventory.InventoryAction.MOVE_TO_OTHER_INVENTORY);
        Bukkit.getPluginManager().callEvent(click);
        chest.getBlockInventory().setItem(0,null);
        player.getInventory().setItem(playerSlot,item);
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            player.closeInventory();
            journal.flush();
            var rows=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,
                "player-container-transfer",null),0,5);
            var latest=rows.getFirst();
            var snapshot=store.playerTransfer(world.getUID(),latest.operation());
            check(snapshot!=null && snapshot.source()==JournalPlayerTransfer.Side.CHEST,"Reverse capture missing.");
            execute("audit","inventory","operation:"+latest.operation(),"world:"+world.getName());
            check(messages.stream().anyMatch(s -> s.contains("Inventory preview:")),messages.toString());
            if (stale) {
                var altered=item.asQuantity(4);
                player.getInventory().setItem(playerSlot,altered);
                Bukkit.getPluginManager().callEvent(new io.papermc.paper.event.player.PlayerInventorySlotChangeEvent(
                    player,playerSlot,item,altered));
                player.getInventory().setItem(playerSlot,item);
            }
            execute("audit","confirm","world:"+world.getName());
            if (stale) {
                check(messages.stream().anyMatch(s -> s.contains("not current")),messages.toString());
                check(item.equals(player.getInventory().getItem(playerSlot)) && chest.getBlockInventory().getItem(0)==null,
                    "Stale confirmation altered inventory.");
                getLogger().info("STEM_PLAYER_CHEST_STALE_ABA_REFUSED");
            } else {
                check(messages.stream().anyMatch(s -> s.startsWith("Restored one verified")),messages.toString());
                check(player.getInventory().getItem(playerSlot)==null && item.equals(chest.getBlockInventory().getItem(0)),
                    "Reverse conservation failed.");
                getLogger().info("STEM_PLAYER_CHEST_REVERSE_OK exactly five named ingots returned to chest");
            }
            done.run();
        }),4);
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_PLAYER_CHEST_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

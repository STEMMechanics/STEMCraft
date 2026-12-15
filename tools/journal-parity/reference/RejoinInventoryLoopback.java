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

public final class RejoinInventoryLoopback extends JavaPlugin {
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

    private final org.bukkit.NamespacedKey marker=new org.bukkit.NamespacedKey("stemcraft","journal_inventory_handoff");
    private record Session(net.minecraft.server.level.ServerPlayer handle,net.minecraft.network.Connection connection,
                           org.bukkit.entity.Player player) {}

    private void datapath() {
        check(Bukkit.getOnlineMode(),"Fixture needs native online-mode enabled.");
        oneCase(0,()->oneCase(1,()->oneCase(2,()->oneCase(3,()->oneCase(4,()->Bukkit.shutdown())))));
    }

    private Session session(com.mojang.authlib.GameProfile profile) {
        var server=((org.bukkit.craftbukkit.CraftServer)Bukkit.getServer()).getServer();
        var level=((org.bukkit.craftbukkit.CraftWorld)world).getHandle();
        var nms=new net.minecraft.server.level.ServerPlayer(server,level,profile,net.minecraft.server.level.ClientInformation.createDefault());
        nms.setPos(3.5,Y+1,3.5);
        var connection=new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        connection.channel=new io.netty.channel.embedded.EmbeddedChannel();
        nms.connection=new net.minecraft.server.network.ServerGamePacketListenerImpl(server,connection,nms,
            net.minecraft.server.network.CommonListenerCookie.createInitial(profile,false));
        server.getPlayerList().getPlayersByUUID().put(profile.id(),nms);
        var player=nms.getBukkitEntity();
        nms.joining=false; nms.valid=true; nms.setHealth(20f);
        player.setGameMode(GameMode.SURVIVAL);
        nms.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());
        check(player.isOnline() && Bukkit.getPlayer(profile.id())==player,"Expected native active player registration.");
        return new Session(nms,connection,player);
    }

    private void unregister(Session session) {
        var server=((org.bukkit.craftbukkit.CraftServer)Bukkit.getServer()).getServer();
        server.getPlayerList().getPlayersByUUID().remove(session.player().getUniqueId());
        session.connection().channel.close();
    }

    // Lifecycle dispatch is simulated; Paper save/load, native inventory packets and the rollback handler are real.
    private void preLogin(com.mojang.authlib.GameProfile presented,boolean wrongUuid) {
        var server=((org.bukkit.craftbukkit.CraftServer)Bukkit.getServer()).getServer();
        var transport=new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        transport.channel=new io.netty.channel.embedded.EmbeddedChannel();
        var nativeListener=new net.minecraft.server.network.ServerLoginPacketListenerImpl(server,transport,false);
        nativeListener.authenticatedProfile=wrongUuid ? new com.mojang.authlib.GameProfile(UUID.randomUUID(),"OtherFixture") : presented;
        var paperConnection=new io.papermc.paper.connection.PaperPlayerLoginConnection(nativeListener);
        var loopback=java.net.InetAddress.getLoopbackAddress();
        Bukkit.getPluginManager().callEvent(new org.bukkit.event.player.AsyncPlayerPreLoginEvent(
            presented.name(),loopback,new java.net.InetSocketAddress(loopback,25565),presented.id(),false,
            Bukkit.createProfileExact(presented.id(),presented.name()),"localhost",paperConnection));
        transport.channel.close();
    }

    private void oneCase(int scenario,Runnable done) {
        var profile=new com.mojang.authlib.GameProfile(UUID.randomUUID(),"HandoffFixture"+scenario);
        var old=session(profile);
        var player=old.player();
        var block=world.getBlockAt(3,Y,3);
        block.setType(Material.CHEST,false);
        var chest=(org.bukkit.block.Chest)block.getState();
        chest.getBlockInventory().clear();
        var named=stack(Material.IRON_INGOT,5,"Native handoff ore");
        var sentinel=stack(Material.GOLD_INGOT,8,"Unrelated");
        chest.getBlockInventory().setItem(23,named);
        player.getInventory().setItem(35,sentinel);
        var provider=old.handle().level().getBlockEntity(new net.minecraft.core.BlockPos(3,Y,3));
        check(provider instanceof net.minecraft.world.MenuProvider,"Expected stock chest menu.");
        check(old.handle().openMenu((net.minecraft.world.MenuProvider)provider).isPresent(),"Stock chest did not open.");
        old.handle().connection.handleContainerClick(new net.minecraft.network.protocol.game.ServerboundContainerClickPacket(
            old.handle().containerMenu.containerId,old.handle().containerMenu.getStateId(),(short)23,(byte)0,
            net.minecraft.world.inventory.ContainerInput.QUICK_MOVE,
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(),net.minecraft.network.HashedStack.EMPTY));
        check(java.util.Arrays.stream(player.getInventory().getStorageContents()).anyMatch(named::equals)
            && chest.getBlockInventory().getItem(23)==null,"Native source transfer failed.");
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            old.handle().connection.handleContainerClose(new net.minecraft.network.protocol.game.ServerboundContainerClosePacket(old.handle().containerMenu.containerId));
            journal.flush();
            var rows=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,"player-container-transfer",null),0,12);
            check(rows.size()==scenario+1,"Native transfer witness missing: "+rows);
            var operation=rows.getFirst().operation();
            var move=store.playerTransfer(world.getUID(),operation);
            check(move!=null && move.player().equals(profile.id()),"Wrong account witness.");
            if(scenario==0) {
                execute("audit","inventory","operation:"+operation,"world:"+world.getName());
                check(messages.stream().anyMatch(m->m.contains("Inventory preview:")),"Failed old-session preview.");
            }
            Bukkit.getPluginManager().callEvent(new org.bukkit.event.player.PlayerQuitEvent(player,
                (net.kyori.adventure.text.Component)null,org.bukkit.event.player.PlayerQuitEvent.QuitReason.DISCONNECTED));
            var savedMarker=player.getPersistentDataContainer().get(marker,org.bukkit.persistence.PersistentDataType.STRING);
            check(savedMarker!=null,"Quit failed to register a fresh marker.");
            unregister(old);
            if (scenario==3) chest.getBlockInventory().setItem(0,sentinel.asQuantity(7));
            Bukkit.getScheduler().runTaskAsynchronously(this,()-> {
                preLogin(profile,scenario==4);
                if (scenario==2) preLogin(profile,false);
                Bukkit.getScheduler().runTask(this,()->step(()->{
                    var next=session(profile);
                    next.player().loadData();
                    var loadedMarker=next.player().getPersistentDataContainer().get(marker,org.bukkit.persistence.PersistentDataType.STRING);
                    check(savedMarker.equals(loadedMarker),"Native player read did not include the fresh marker.");
                    check(JournalPlayerTransfer.playerStorageMatches(move,next.player()),"Native player read did not restore exact stacks.");
                    if (scenario==1) next.player().getPersistentDataContainer().remove(marker);
                    Bukkit.getPluginManager().callEvent(new org.bukkit.event.player.PlayerJoinEvent(next.player(),(net.kyori.adventure.text.Component)null));
                    check(!next.player().getPersistentDataContainer().has(marker),"One-use marker remained attached after join.");
                    if (scenario==0) {
                        execute("audit","confirm","world:"+world.getName());
                        check(messages.stream().anyMatch(m->m.contains("changed")),messages.toString());
                        check(chest.getBlockInventory().getItem(23)==null,"Old session preview wrote the chest.");
                    }
                    execute("audit","inventory","operation:"+operation,"world:"+world.getName());
                    if (scenario==0) {
                        check(messages.stream().anyMatch(m->m.contains("Inventory preview:")),messages.toString());
                        execute("audit","confirm","world:"+world.getName());
                        check(messages.stream().anyMatch(m->m.startsWith("Restored one verified")),messages.toString());
                        check(named.equals(chest.getBlockInventory().getItem(23))
                            && java.util.Arrays.stream(next.player().getInventory().getStorageContents()).noneMatch(named::equals)
                            && sentinel.equals(next.player().getInventory().getItem(35)),"Rebound rollback did not conserve exact stacks.");
                        getLogger().info("STEM_REJOIN_NATIVE_PERSISTED_ONE_USE_OK");
                    } else {
                        check(messages.stream().anyMatch(m->m.contains("not current")),messages.toString());
                        check(chest.getBlockInventory().getItem(23)==null && JournalPlayerTransfer.playerStorageMatches(move,next.player()),
                            "Failed custody checks wrote an inventory.");
                        if (scenario==3) check(sentinel.asQuantity(7).equals(chest.getBlockInventory().getItem(0)),"Changed chest was overwritten.");
                        getLogger().info(switch(scenario) {
                            case 1 -> "STEM_REJOIN_MISSING_NONCE_SAME_INVENTORY_REFUSED";
                            case 2 -> "STEM_REJOIN_DUPLICATE_ADMISSION_REFUSED";
                            case 3 -> "STEM_REJOIN_CHANGED_CHEST_REFUSED";
                            default -> "STEM_REJOIN_WRONG_AUTHENTICATED_UUID_REFUSED";
                        });
                    }
                    unregister(next);
                    done.run();
                }));
            });
        }),4);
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_REJOIN_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

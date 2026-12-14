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

public final class HotbarSwapLoopback extends JavaPlugin {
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
            int slot=23,hotbar=7;
            var ore=stack(Material.IRON_INGOT,2,"Tagged iron");
            var charm=stack(Material.EMERALD,7,"Named charm");
            var sentinel=stack(Material.GOLD_INGOT,8,"Unrelated");
            player.getInventory().setItem(hotbar,charm);
            player.getInventory().setItem(35,sentinel);
            chest.getBlockInventory().setItem(slot,ore);
            Listener watcher=new Listener(){};
            Bukkit.getPluginManager().registerEvent(org.bukkit.event.inventory.InventoryClickEvent.class,watcher,EventPriority.MONITOR,
                (l,event)-> {
                    var click=(org.bukkit.event.inventory.InventoryClickEvent)event;
                    getLogger().info("STEM_NATIVE_NUMBER_KEY_EVENT action="+click.getAction()+" click="+click.getClick()+" key="+click.getHotbarButton());
                },this,false);
            var packet=new net.minecraft.network.protocol.game.ServerboundContainerClickPacket(nms.containerMenu.containerId,
                nms.containerMenu.getStateId(),(short)slot,(byte)hotbar,net.minecraft.world.inventory.ContainerInput.SWAP,
                new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(),net.minecraft.network.HashedStack.EMPTY);
            // Feed the packet object through the actual native server handler; neither inventory is manually swapped.
            getLogger().info("STEM_NATIVE_PLAYER_READY health="+nms.getHealth()+" immobile="+nms.isImmobile()+" spectator="+nms.isSpectator()+" levelLoaded="+nms.connection.hasClientLoaded()+" menu="+nms.containerMenu.containerId+" valid="+nms.containerMenu.stillValid(nms)+" slots="+nms.containerMenu.slots.size());
            nms.connection.handleContainerClick(packet);
            check(ore.equals(player.getInventory().getItem(hotbar)) && charm.equals(chest.getBlockInventory().getItem(slot)),
                "Native packet did not swap both stacks.");
            Bukkit.getScheduler().runTaskLater(this,()->step(()->{
                player.closeInventory();
                journal.flush();
                var rows=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,"player-container-transfer",null),0,8);
                check(rows.size()==1,"Expected one typed number key capture: "+rows);
                long op=rows.getFirst().operation();
                var move=store.playerTransfer(world.getUID(),op);
                check(move!=null && move.source()==JournalPlayerTransfer.Side.HOTBAR_SWAP && move.sourceSlot()==slot*9+hotbar,
                    "Wrong typed swap evidence.");
                execute("audit","inventory","operation:"+op,"world:"+world.getName());
                check(messages.stream().anyMatch(m->m.contains("Inventory preview:")),messages.toString());
                execute("audit","confirm","world:"+world.getName());
                check(messages.stream().anyMatch(m->m.startsWith("Restored one verified")),messages.toString());
                check(charm.equals(player.getInventory().getItem(hotbar)) && ore.equals(chest.getBlockInventory().getItem(slot))
                    && sentinel.equals(player.getInventory().getItem(35)),"Exact component-preserving swap rollback failed.");
                getLogger().info("STEM_HOTBAR_SWAP_NATIVE_PACKET_OK returned tagged iron x2 and named charm x7 to original slots; sentinel unchanged");
                var offhand=stack(Material.AMETHYST_SHARD,3,"Offhand fixture");
                player.getInventory().setItemInOffHand(offhand);
                player.openInventory(chest.getBlockInventory());
                nms.connection.handleContainerClick(new net.minecraft.network.protocol.game.ServerboundContainerClickPacket(
                    nms.containerMenu.containerId,nms.containerMenu.getStateId(),(short)slot,(byte)40,
                    net.minecraft.world.inventory.ContainerInput.SWAP,new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(),
                    net.minecraft.network.HashedStack.EMPTY));
                check(ore.equals(player.getInventory().getItemInOffHand()) && offhand.equals(chest.getBlockInventory().getItem(slot)),
                    "Offhand comparison did not exercise native inventory action.");
                Bukkit.getScheduler().runTaskLater(this,()->step(()->{
                    player.closeInventory();
                    journal.flush();
                    var all=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,"player-container-transfer",null),0,8);
                    check(all.size()==1,"Offhand swap spuriously became reversible: "+all);
                    getLogger().info("STEM_NATIVE_OFFHAND_AUDIT_ONLY");
                    server.getPlayerList().getPlayersByUUID().remove(profile.id());
                    connection.channel.close();
                    Bukkit.shutdown();
                }),4);
            }),4);
        } catch(Throwable error) {
            server.getPlayerList().getPlayersByUUID().remove(profile.id());
            connection.channel.close();
            throw error;
        }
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_HOTBAR_SWAP_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

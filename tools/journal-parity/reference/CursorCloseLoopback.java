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

public final class CursorCloseLoopback extends JavaPlugin {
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
            player.getInventory().setItem(35,sentinel);
            Listener watcher=new Listener(){};
            Bukkit.getPluginManager().registerEvent(org.bukkit.event.inventory.InventoryClickEvent.class,watcher,EventPriority.MONITOR,
                (l,event)-> {
                    var click=(org.bukkit.event.inventory.InventoryClickEvent)event;
                    getLogger().info("STEM_CURSOR_NATIVE_CLICK action="+click.getAction()+" click="+click.getClick());
                },this,false);
            Bukkit.getPluginManager().registerEvent(org.bukkit.event.inventory.InventoryCloseEvent.class,watcher,EventPriority.MONITOR,
                (l,event)->getLogger().info("STEM_CURSOR_NATIVE_CLOSE reason="+((org.bukkit.event.inventory.InventoryCloseEvent)event).getReason()),this,false);
            cursorCase(nms,player,chest,ore,sentinel,0,()->cursorCase(nms,player,chest,ore,sentinel,1,()->cursorCase(
                nms,player,chest,ore,sentinel,2,()->cursorCase(nms,player,chest,ore,sentinel,3,()->cursorCase(nms,player,chest,ore,sentinel,4,()->{
                    server.getPlayerList().getPlayersByUUID().remove(profile.id());
                    connection.channel.close();
                    getLogger().info("STEM_CURSOR_CLOSE_MERGES_ALL_PASS");
                    Bukkit.shutdown();
                })))));
        } catch(Throwable error) {
            server.getPlayerList().getPlayersByUUID().remove(profile.id());
            connection.channel.close();
            throw error;
        }
    }

    private void cursorCase(net.minecraft.server.level.ServerPlayer nms,org.bukkit.entity.Player player,
                            org.bukkit.block.Chest chest,org.bukkit.inventory.ItemStack ore,
                            org.bukkit.inventory.ItemStack sentinel,int scenario,Runnable done) {
        int slot=23;
        player.getInventory().setStorageContents(new org.bukkit.inventory.ItemStack[36]);
        player.getInventory().setItem(35,sentinel);
        if (scenario==1 || scenario==4) {
            player.getInventory().setHeldItemSlot(0);
            player.getInventory().setItem(0,ore.asQuantity(2));
        }
        chest.getBlockInventory().clear();
        chest.getBlockInventory().setItem(slot,ore);
        var provider=nms.level().getBlockEntity(new net.minecraft.core.BlockPos(chest.getX(),chest.getY(),chest.getZ()));
        check(provider instanceof net.minecraft.world.MenuProvider,"Chest tile did not provide a native menu.");
        check(nms.openMenu((net.minecraft.world.MenuProvider)provider).isPresent(),"Expected native chest view.");
        sendClick(nms,slot,0,net.minecraft.world.inventory.ContainerInput.PICKUP);
        check(ore.equals(player.getItemOnCursor()) && chest.getBlockInventory().getItem(slot)==null,"Native pickup did not transfer whole stack to cursor.");
        if (scenario==2) {
            sendClick(nms,0,2,net.minecraft.world.inventory.ContainerInput.CLONE);
            check(ore.equals(player.getItemOnCursor()),"Fixture's intervening click unexpectedly replaced the cursor.");
        }
        if (scenario==3) player.closeInventory();
        else nms.connection.handleContainerClose(new net.minecraft.network.protocol.game.ServerboundContainerClosePacket(nms.containerMenu.containerId));
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            check(player.getItemOnCursor()==null || player.getItemOnCursor().getType().isAir(),"Closing left a nonempty cursor.");
            check(chest.getBlockInventory().getItem(slot)==null,"Native close did not leave the original chest slot empty.");
            var rows=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,"player-container-transfer",null),0,8);
            check(rows.size()==(scenario==0?1:scenario==4?3:2),"Wrong exact typed cursor-close operation count: "+rows);
            if (scenario==0) {
                var move=store.playerTransfer(world.getUID(),rows.getFirst().operation());
                check(move!=null && move.source()==JournalPlayerTransfer.Side.CURSOR_CLOSE && move.sourceSlot()==slot,
                    "Wrong typed cursor evidence.");
                check(java.util.Arrays.stream(player.getInventory().getStorageContents()).anyMatch(ore::equals),"Exact cursor stack not in a main slot.");
                execute("audit","inventory","operation:"+rows.getFirst().operation(),"world:"+world.getName());
                check(messages.stream().anyMatch(m->m.contains("Inventory preview:")),messages.toString());
                execute("audit","confirm","world:"+world.getName());
                check(messages.stream().anyMatch(m->m.startsWith("Restored one verified")),messages.toString());
                check(ore.equals(chest.getBlockInventory().getItem(slot)) && sentinel.equals(player.getInventory().getItem(35))
                    && java.util.Arrays.stream(player.getInventory().getStorageContents()).noneMatch(ore::equals),"Whole cursor stack was not conserved.");
                getLogger().info("STEM_CURSOR_CLOSE_NATIVE_OK original five named ingots restored; sentinel unchanged");
            } else if (scenario==1) {
                check(ore.asQuantity(7).equals(player.getInventory().getItem(0)),"Native did not perform the comparison merge.");
                var move=store.playerTransfer(world.getUID(),rows.getFirst().operation());
                check(move!=null && move.source()==JournalPlayerTransfer.Side.CURSOR_CLOSE && move.sourceSlot()==slot,
                    "Wrong typed merge evidence.");
                execute("audit","inventory","operation:"+rows.getFirst().operation(),"world:"+world.getName());
                check(messages.stream().anyMatch(m->m.contains("Inventory preview:")),messages.toString());
                execute("audit","confirm","world:"+world.getName());
                check(messages.stream().anyMatch(m->m.startsWith("Restored one verified")),messages.toString());
                check(ore.equals(chest.getBlockInventory().getItem(slot))
                    && ore.asQuantity(2).equals(player.getInventory().getItem(0))
                    && sentinel.equals(player.getInventory().getItem(35)), "Exact original holdings not conserved.");
                getLogger().info("STEM_CURSOR_CLOSE_MERGE_RESTORED_TWO_AND_FIVE");
            } else if (scenario==2) {
                getLogger().info("STEM_CURSOR_CLOSE_INTERVENING_CLICK_AUDIT_ONLY");
            } else if (scenario==3) {
                getLogger().info("STEM_CURSOR_CLOSE_PLUGIN_CLOSE_AUDIT_ONLY");
            } else {
                execute("audit","inventory","operation:"+rows.getFirst().operation(),"world:"+world.getName());
                check(messages.stream().anyMatch(m->m.contains("Inventory preview:")),messages.toString());
                chest.getBlockInventory().setItem(26,sentinel);
                execute("audit","confirm","world:"+world.getName());
                check(messages.stream().noneMatch(m->m.startsWith("Restored one verified"))
                    && chest.getBlockInventory().getItem(slot)==null
                    && sentinel.equals(chest.getBlockInventory().getItem(26))
                    && ore.asQuantity(7).equals(player.getInventory().getItem(0)), "Stale confirmation mutated one endpoint.");
                getLogger().info("STEM_CURSOR_CLOSE_MERGE_STALE_CONFIRM_REFUSED");
            }
            done.run();
        }),4);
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_CURSOR_CLOSE_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

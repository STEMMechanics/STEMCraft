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

public final class SurvivalPickupAuditSmoke extends JavaPlugin {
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
        data=new org.sqlite.JDBC().connect("jdbc:sqlite:pickup-audit.sqlite",new Properties());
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
        try {
            check(player.isOnline() && Bukkit.getPlayer(player.getUniqueId())==player,"Embedded player not online.");
            player.getInventory().setItemInMainHand(new org.bukkit.inventory.ItemStack(Material.DIAMOND_PICKAXE));
            for(int x=2;x<16;x++) for(int z=2;z<8;z++) {
                world.getBlockAt(x,Y-1,z).setType(Material.STONE,false);
                world.getBlockAt(x,Y,z).setType(Material.AIR,false);
                world.getBlockAt(x,Y+1,z).setType(Material.AIR,false);
            }
            if (Boolean.getBoolean("journal.pickup.trail")) {
                nms.initInventoryMenu();
                observePickupEvents(player);
                attempt(nms,4,3,()->{
                    server.getPlayerList().getPlayersByUUID().remove(profile.id());
                    connection.channel.close();
                    Bukkit.shutdown();
                });
                return;
            }
            observePickupEvents(player);
            attempt(nms,4,0,()->attempt(nms,9,1,()->attempt(nms,13,2,()->{
                server.getPlayerList().getPlayersByUUID().remove(profile.id());
                connection.channel.close();
                getLogger().info("STEM_PICKUP_AUDIT_NATIVE_PASS");
                Bukkit.shutdown();
            })));
        } catch(Throwable error) {
            server.getPlayerList().getPlayersByUUID().remove(profile.id());
            connection.channel.close();
            throw error;
        }
    }

    private void attempt(net.minecraft.server.level.ServerPlayer nms,int x,int variant,Runnable done) {
        boolean lost=variant==1;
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
            var original=drops.getFirst();
            var player=nms.getBukkitEntity();
            player.getInventory().clear(1);
            if(lost) player.getInventory().setItem(1,new org.bukkit.inventory.ItemStack(Material.COBBLESTONE,4));
            observed.clear();
            expectedId=original.getUniqueId();
            postHandle=null; postCount=0; postCause=null;
            nativePlayer=nms;
            var before=Arrays.stream(player.getInventory().getStorageContents()).map(i -> i==null?null:i.clone()).toArray(org.bukkit.inventory.ItemStack[]::new);
            if (variant==2) {
                org.bukkit.Bukkit.getPluginManager().registerEvent(org.bukkit.event.entity.EntityPickupItemEvent.class,
                    new Listener(){},EventPriority.MONITOR,(l,event) -> {
                        if (event instanceof org.bukkit.event.entity.EntityPickupItemEvent e
                            && e.getItem().getUniqueId().equals(expectedId))
                            player.getInventory().setItem(7,new org.bukkit.inventory.ItemStack(Material.DIAMOND));
                    },this,false);
            }
            original.setPickupDelay(0);
            ((net.minecraft.world.entity.item.ItemEntity)((org.bukkit.craftbukkit.entity.CraftItem)original).getHandle()).playerTouch(nms);
            if (variant==3) {
                trace(nms,original,rows.getFirst().operation(),done);
                return;
            }
            var after=player.getInventory().getStorageContents();
            int changed=0;
            for(int i=0;i<before.length;i++) if(!Objects.equals(before[i],after[i])) changed++;
            check(changed==(variant==2?2:1) && after[1].getAmount()==(lost?5:1) && !original.isValid(),
                    "Unexpected insertion or live item, changed slots: "+changed);
            check(observed.stream().anyMatch(line -> line.startsWith("EntityPickupItemEvent") && line.contains("slot="+(lost?4:0))),observed.toString());
            getLogger().info("NATIVE_PICKUP "+(lost?"MERGED":"EMPTY_SLOT")+" "+observed+" after="+after[1].getAmount());
            check(postCause==org.bukkit.event.entity.EntityRemoveEvent.Cause.PICKUP && postCount==(lost?5:1),
                "Paper removal callback did not contain post-insertion slot proof: "+postCause+"/"+postCount);
            var actual=nms.getInventory().getItem(1);
            check(actual==postHandle,"Committed Paper inventory object changed before pickup returned.");
            int exactAmount=actual.getCount();
            if (!lost) {
                // A plugin may mutate the very same object without a visible Bukkit slot replacement.
                actual.setCount(0);
                actual.setCount(exactAmount);
                check(nms.getInventory().getItem(1)==postHandle && nms.getInventory().getItem(1).getCount()==exactAmount,
                    "Native inventory no longer accepts in-place unchanged-byte replacement");
                getLogger().info("STEM_PICKUP_POST_SAME_OBJECT_IN_PLACE_ABA_UNPROVABLE");
            }
            nms.inventoryMenu.broadcastChanges();
            int prior=slotChanges;
            var sameBytes=after[1].clone();
            player.getInventory().setItem(1,new org.bukkit.inventory.ItemStack(Material.DIAMOND));
            player.getInventory().setItem(1,sameBytes);
            check(nms.getInventory().getItem(1)!=postHandle,"Replacing the slot through Bukkit did not create a distinct handle.");
            nms.inventoryMenu.broadcastChanges();
            check(slotChanges==prior && sameBytes.equals(player.getInventory().getItem(1)),
                "API same-tick replacement was observed; investigate slot event guarantees.");
            getLogger().info("STEM_PICKUP_EQUAL_BYTES_REPLACEMENT_UNOBSERVED");
            execute("audit","reclaim","operation:"+rows.getFirst().operation(),"world:"+world.getName());
            check(messages.stream().anyMatch(line -> line.contains("no longer live")),messages.toString());
            check(world.getBlockAt(x,Y,4).getType().isAir()
                && sameBytes.equals(player.getInventory().getItem(1)),"Rejected pickup reclaim mutated the world or inventory.");
            execute("audit","entities","world:"+world.getName());
            var receipts=store.entities(world.getUID(),player.getName(),"minecraft:item",null,null,10).stream()
                .filter(row -> row.action().equals(JournalSurvivalPickupAudit.ACTION) && row.entity().equals(original.getUniqueId()))
                .toList();
            check(receipts.size()==(variant==2?0:1),"Unexpected pickup audit rows: "+receipts);
            if (variant!=2) {
                var receipt=receipts.getFirst();
                check(receipt.cause().contains("+1 minecraft:cobblestone into inventory slot 1")
                    && receipt.cause().contains("break @ "+x+",200,4")
                    && receipt.cause().contains(rows.getFirst().incidentId().toString())
                    && receipt.player().equals(player.getUniqueId()) && receipt.mode().equals("SURVIVAL"),receipt.toString());
                check(messages.stream().anyMatch(line->line.contains("picked up a tracked block drop")),messages.toString());
                getLogger().info("STEM_PICKUP_AUDIT_"+(variant==0?"EMPTY":"MERGED")+"_EXACT");
            } else getLogger().info("STEM_PICKUP_AUDIT_AMBIGUOUS_REFUSED");
            done.run();
        }),10);
    }

    private void nativeOpen(net.minecraft.server.level.ServerPlayer nms,org.bukkit.block.Chest chest) {
        var provider=nms.level().getBlockEntity(new net.minecraft.core.BlockPos(chest.getX(),chest.getY(),chest.getZ()));
        check(provider instanceof net.minecraft.world.MenuProvider,"Chest tile did not provide a native menu.");
        check(nms.openMenu((net.minecraft.world.MenuProvider)provider).isPresent(),"Expected native chest view.");
    }

    private void nativeClose(net.minecraft.server.level.ServerPlayer nms) {
        nms.connection.handleContainerClose(new net.minecraft.network.protocol.game.ServerboundContainerClosePacket(nms.containerMenu.containerId));
    }

    private static void sendClick(net.minecraft.server.level.ServerPlayer nms,int slot,int button,
                                  net.minecraft.world.inventory.ContainerInput kind) {
        nms.connection.handleContainerClick(new net.minecraft.network.protocol.game.ServerboundContainerClickPacket(
            nms.containerMenu.containerId,nms.containerMenu.getStateId(),(short)slot,(byte)button,kind,
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(),net.minecraft.network.HashedStack.EMPTY));
    }

    private void trace(net.minecraft.server.level.ServerPlayer nms,org.bukkit.entity.Item original,long op,Runnable done) {
        var player=nms.getBukkitEntity();
        var block=world.getBlockAt(6,Y,4);
        block.setType(Material.CHEST,false);
        var chest=(org.bukkit.block.Chest)block.getState();
        var inv=chest.getBlockInventory();
        inv.setItem(0,new org.bukkit.inventory.ItemStack(Material.COBBLESTONE,3));
        nms.setPos(5.5,Y,4.5);
        check(!original.isValid() && player.getInventory().getItem(1).getAmount()==1,"Native pickup missing");
        boolean intervened=Boolean.getBoolean("journal.pickup.intervene");
        if (intervened) {
            int was=slotChanges;
            nms.inventoryMenu.broadcastChanges();
            var copy=player.getInventory().getItem(1).clone();
            player.getInventory().setItem(1,new org.bukkit.inventory.ItemStack(Material.DIAMOND));
            nms.inventoryMenu.broadcastChanges();
            check(slotChanges>was,"The fixture player did not receive a native slot notification");
            player.getInventory().setItem(1,copy);
            nms.inventoryMenu.broadcastChanges();
        }
        nativeOpen(nms,chest);
        sendClick(nms,55,0,net.minecraft.world.inventory.ContainerInput.QUICK_MOVE);
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            check(inv.getItem(0).getAmount()==4 && player.getInventory().getItem(1)==null,"Missing merged deposit");
            sendClick(nms,0,0,net.minecraft.world.inventory.ContainerInput.QUICK_MOVE);
            Bukkit.getScheduler().runTaskLater(this,()->step(()->{
                nativeClose(nms);
                execute("audit","entities","world:"+world.getName());
                var links=store.entities(world.getUID(),player.getName(),"minecraft:item",null,null,10).stream()
                    .filter(row->row.entity().equals(original.getUniqueId()) && row.action().equals(JournalPickupTrail.ACTION)).toList();
                if (intervened) check(links.isEmpty(),"Observed replacement kept a pickup trace");
                else check(links.size()==2 && links.getFirst().cause().contains("after #")
                    && links.getLast().cause().contains("after pickup"),"Transfer evidence missing: "+links);
                var before=JournalPlayerTransfer.encode(player.getInventory().getContents());
                execute("audit","reclaim","world:"+world.getName(),"operation:"+op);
                check(messages.stream().anyMatch(m->m.contains("no longer live")) && inv.isEmpty()
                    && player.getInventory().getItem(8).getAmount()==4 && world.getBlockAt(4,Y,4).getType().isAir()
                    && before.equals(JournalPlayerTransfer.encode(player.getInventory().getContents())),"Unproved reclaim changed state");
                getLogger().info(intervened?"STEM_PICKUP_OBSERVED_REPLACEMENT_BREAKS_TRAIL":"STEM_PICKUP_MERGED_TWO_TRANSFERS_AUDIT_ONLY_PASS");
                done.run();
            }),4);
        }),4);
    }

    private final List<String> observed=new ArrayList<>();
    private UUID expectedId;
    private int slotChanges;
    private net.minecraft.server.level.ServerPlayer nativePlayer;
    private net.minecraft.world.item.ItemStack postHandle;
    private int postCount;
    private org.bukkit.event.entity.EntityRemoveEvent.Cause postCause;
    @SuppressWarnings({"unchecked","rawtypes","deprecation"})
    private void observePickupEvents(org.bukkit.entity.Player player) {
        Bukkit.getPluginManager().registerEvent(org.bukkit.event.entity.EntityRemoveEvent.class,
            new Listener(){},EventPriority.MONITOR,(l,event)->{
                if (!(event instanceof org.bukkit.event.entity.EntityRemoveEvent remove)
                    || !remove.getEntity().getUniqueId().equals(expectedId)) return;
                postCause=remove.getCause();
                postHandle=nativePlayer.getInventory().getItem(1);
                postCount=postHandle.getCount();
            },this,false);
        Bukkit.getPluginManager().registerEvent(io.papermc.paper.event.player.PlayerInventorySlotChangeEvent.class,
            new Listener(){},EventPriority.MONITOR,(l,e)->{
                var change=(io.papermc.paper.event.player.PlayerInventorySlotChangeEvent)e;
                if(change.getPlayer()==player) slotChanges++;
            },this,false);
        for (Class type: List.of(org.bukkit.event.entity.EntityPickupItemEvent.class,
            org.bukkit.event.player.PlayerPickupItemEvent.class,
            org.bukkit.event.player.PlayerAttemptPickupItemEvent.class)) {
            for (var priority: List.of(EventPriority.LOWEST,EventPriority.MONITOR)) {
                Bukkit.getPluginManager().registerEvent(type,new Listener(){},priority,(l,e)->{
                    var item=switch(e) {
                        case org.bukkit.event.entity.EntityPickupItemEvent p -> p.getItem();
                        case org.bukkit.event.player.PlayerPickupItemEvent p -> p.getItem();
                        case org.bukkit.event.player.PlayerAttemptPickupItemEvent p -> p.getItem();
                        default -> throw new IllegalStateException();
                    };
                    if(!item.getUniqueId().equals(expectedId)) return;
                    var slot=player.getInventory().getItem(1);
                    observed.add(type.getSimpleName()+"/"+priority+" slot="+(slot==null?0:slot.getAmount())
                        +" item="+item.getItemStack().getAmount()+" uuid="+item.getUniqueId()+" live="+item.isValid());
                },this,false);
            }
        }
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_PICKUP_POST_NATIVE_PROBE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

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

public final class StemcraftPlayerSettlementReference extends JavaPlugin {
    private World world;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private static final int Y=200;
    private static final UUID SUBJECT=UUID.fromString("824314a6-a35b-4d74-abf7-d300eb1c10fb");
    private static final boolean DOUBLE=Boolean.getBoolean("stem.verify.player.double");
    private static final boolean VERIFY=Boolean.getBoolean("stem.verify.player.settlement");
    private boolean armed;
    private boolean injected;
    private final List<String> messages=new ArrayList<>();
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,() -> step(this::seed),40); }

    @SuppressWarnings({"unchecked","rawtypes"})
    private void seed() throws Exception {
        world=Bukkit.getWorlds().getFirst();
        world.getChunkAt(0,0); world.setChunkForceLoaded(0,0,true); world.addPluginChunkTicket(0,0,this);
        data=new org.sqlite.JDBC().connect("jdbc:sqlite:player-restart-audit.sqlite",new Properties());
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
                    if (armed && !injected && count("player-container-rollback")>0) {
                        data.rollback(); injected=true; return false;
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
        datapath();
    }

    private void datapath() throws Exception {
        var server=((org.bukkit.craftbukkit.CraftServer)Bukkit.getServer()).getServer();
        var level=((org.bukkit.craftbukkit.CraftWorld)world).getHandle();
        var profile=new com.mojang.authlib.GameProfile(SUBJECT,"RestartFixture");
        var nms=new net.minecraft.server.level.ServerPlayer(server,level,profile,net.minecraft.server.level.ClientInformation.createDefault());
        if (VERIFY) {
            // Read the real file saved by CraftPlayer.saveData in the first Paper process, not an in-memory fixture.
            java.nio.file.Path file;
            try(var paths=java.nio.file.Files.walk(java.nio.file.Path.of("."),7)) {
                var matches=paths.filter(path->path.getFileName().toString().equals(SUBJECT+".dat")).toList();
                check(matches.size()==1,"Expected one persisted Paper player file, was "+matches);
                file=matches.getFirst();
            }
            var nbt=net.minecraft.nbt.NbtIo.readCompressed(file,net.minecraft.nbt.NbtAccounter.unlimitedHeap());
            nms.load(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING,
                server.registryAccess(),nbt));
        }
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
            var block=world.getBlockAt(3,Y,3);
            Runnable done=()->{
                server.getPlayerList().getPlayersByUUID().remove(profile.id());
                connection.channel.close();
                Bukkit.shutdown();
            };
            if (VERIFY) {
                verify(player,done);
                return;
            }
            if (DOUBLE) {
                block.setBlockData(Bukkit.createBlockData("minecraft:chest[facing=north,type=left,waterlogged=false]"),false);
                var other=world.getBlockAt(4,Y,3);
                other.setBlockData(Bukkit.createBlockData("minecraft:chest[facing=north,type=right,waterlogged=false]"),false);
                ((org.bukkit.block.Chest)other.getState()).getBlockInventory().setItem(8,stack(Material.GOLD_INGOT,6,"Companion"));
            } else block.setType(Material.CHEST,false);
            var chest=(org.bukkit.block.Chest)block.getState();
            chest.getBlockInventory().setItem(2,stack(Material.IRON_INGOT,15,"Source"));
            player.getInventory().setItem(0,stack(Material.IRON_INGOT,61,"Source"));
            player.getInventory().setItem(35,stack(Material.GOLD_INGOT,8,"Unrelated"));
            var pos=new net.minecraft.core.BlockPos(3,Y,3);
            var provider=nms.level().getBlockState(pos).getMenuProvider(nms.level(),pos);
            check(nms.openMenu(provider).isPresent(),"Expected native chest view.");
            int slot=2;
            if (DOUBLE) {
                var pair=JournalDoubleChest.from(player.getOpenInventory().getTopInventory());
                check(pair!=null,"Expected both physical chest halves");
                if (pair.first().getX()!=3) slot+=27;
            }
            sendClick(nms,slot,0,net.minecraft.world.inventory.ContainerInput.QUICK_MOVE);
            Bukkit.getScheduler().runTaskLater(this,()->step(()->{
                nms.connection.handleContainerClose(new net.minecraft.network.protocol.game.ServerboundContainerClosePacket(nms.containerMenu.containerId));
                journal.flush();
                var rows=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,3,Y,3,"player-container-transfer",null),0,8);
                check(rows.size()==1 && store.playerTransfer(world.getUID(),rows.getFirst().operation()).physicalChests().size()
                    ==(DOUBLE?2:1),"Need one native transfer for both applicable endpoints: "+rows);
                execute("audit","inventory","operation:"+rows.getFirst().operation(),"world:"+world.getName());
                check(messages.stream().anyMatch(m->m.contains("Inventory preview")),messages.toString());
                armed=true;
                execute("audit","confirm","world:"+world.getName());
                armed=false;
                check(injected && store.recovery(world.getUID())!=null,"Did not retain failed audit lock: "+messages);
                exact(player);
                getLogger().info("STEM_PLAYER_SETTLEMENT_SEEDED");
                done.run();
            }),5);
        } catch(Throwable error) {
            server.getPlayerList().getPlayersByUUID().remove(profile.id());
            connection.channel.close();
            throw error;
        }
    }

    private int count(String action) throws SQLException {
        try(var q=data.prepareStatement("SELECT count(*) FROM world_journal_operations WHERE action=?")) {
            q.setString(1,action);
            try(var rows=q.executeQuery()) { return rows.next()?rows.getInt(1):0; }
        }
    }

    private void exact(org.bukkit.entity.Player player) {
        var chest=(org.bukkit.block.Chest)world.getBlockAt(3,Y,3).getState();
        check(stack(Material.IRON_INGOT,15,"Source").equals(chest.getBlockInventory().getItem(2))
            && stack(Material.IRON_INGOT,61,"Source").equals(player.getInventory().getItem(0))
            && stack(Material.GOLD_INGOT,8,"Unrelated").equals(player.getInventory().getItem(35)),
            "Native saved inventory endpoints changed.");
        if (DOUBLE) {
            var companion=(org.bukkit.block.Chest)world.getBlockAt(4,Y,3).getState();
            check(stack(Material.GOLD_INGOT,6,"Companion").equals(companion.getBlockInventory().getItem(8)),
                "Companion inventory changed.");
        }
    }

    private void verify(org.bukkit.entity.Player player,Runnable done) throws Exception {
        exact(player);
        check(store.recovery(world.getUID())!=null && store.recovery(world.getUID()).cells().size()==(DOUBLE?2:1)
            && count("player-container-rollback")==0,"Expected a pending exact receipt.");
        execute("audit","recovery-preview","world:"+world.getName());
        check(messages.stream().anyMatch(s->s.contains("match the saved result")),messages.toString());
        var initial=token();
        player.getInventory().setItem(35,stack(Material.GOLD_INGOT,7,"Unrelated"));
        execute("audit","recovery-confirm","world:"+world.getName(),initial);
        check(store.recovery(world.getUID())!=null && player.getInventory().getItem(35).getAmount()==7,
            "A changed inventory was altered or unlocked.");
        player.getInventory().setItem(35,stack(Material.GOLD_INGOT,8,"Unrelated"));
        execute("audit","recovery-preview","world:"+world.getName());
        execute("audit","recovery-confirm","world:"+world.getName(),token());
        check(store.recovery(world.getUID())==null && count("player-container-rollback")==1
            && count("journal-player-reconciled")==1,"Expected atomic audit completion");
        exact(player);
        data.commit();
        getLogger().info("STEM_PLAYER_SETTLEMENT_RESTART_PASS "+(DOUBLE?"DOUBLE":"SINGLE"));
        done.run();
    }

    private String token() {
        var line=messages.stream().filter(s->s.contains("preview:")).reduce((a,b)->b).orElseThrow(
            ()->new IllegalStateException(messages.toString()));
        return line.substring(line.lastIndexOf("preview:"));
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_PLAYER_SETTLEMENT_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

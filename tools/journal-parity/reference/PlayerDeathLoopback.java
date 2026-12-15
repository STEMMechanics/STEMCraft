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

public final class PlayerDeathLoopback extends JavaPlugin {
    private static final UUID SUBJECT=UUID.fromString("70000000-06ea-48e1-a42a-19873865a088");
    private static final boolean VERIFY=Boolean.getBoolean("journal.death.verify");
    private static final boolean INTERRUPT=Boolean.getBoolean("journal.death.interrupt");
    private static final boolean SPARE=Boolean.getBoolean("journal.death.spare");
    private static final boolean SAVED=Boolean.getBoolean("journal.death.saved");
    private boolean injected;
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
        data=new org.sqlite.JDBC().connect("jdbc:sqlite:death-audit.sqlite",new Properties());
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
                    if (INTERRUPT && !injected && JournalStore.hasTable(data,"world_journal_recovery_death_receipt")) {
                        try (var q=data.createStatement(); var result=q.executeQuery(SAVED
                            ? "SELECT COUNT(*) FROM world_journal_operations WHERE action='player-death-return'"
                            : "SELECT COUNT(*) FROM world_journal_recovery_death_receipt")) {
                            if (result.next() && result.getInt(1)>0) injected=true;
                        }
                        if (injected) { data.rollback(); return false; }
                    }
                    data.commit(); return true;
                }
                catch (SQLException error) { data.rollback(); throw error; }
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
        var profile=new com.mojang.authlib.GameProfile(SUBJECT,"DeathFixture");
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
            check(player.isOnline() && Bukkit.getPlayer(player.getUniqueId())==player,"Embedded player not online.");
            if (VERIFY) {
                var inventory=JournalPlayerTransfer.encode(player.getInventory().getContents());
                var remaining=List.copyOf(world.getEntitiesByClass(org.bukkit.entity.Item.class));
                var evidence=java.nio.file.Files.readAllLines(java.nio.file.Path.of("death-evidence.txt"));
                check(inventory.equals(evidence.getFirst()) && remaining.size()==1
                    && remaining.getFirst().getUniqueId().toString().equals(evidence.getLast())
                    && remaining.getFirst().getItemStack().equals(new org.bukkit.inventory.ItemStack(Material.EMERALD,12)),
                    "Reloaded player or original decoy differs");
                checkHistory(evidence.get(1),JournalPlayerDeath.ACTION);
                var lock=store.recovery(world.getUID());
                check(lock!=null && SUBJECT.equals(lock.player()) && lock.drops()==4,"Missing durable death intent");
                execute("audit","recovery-preview","world:"+world.getName());
                if (SAVED) {
                    String token=recoveryToken();
                    check(lock.equals(store.recovery(world.getUID())),"Preview released a lock");
                    var changed=player.getInventory().getItem(8).asQuantity(11);
                    player.getInventory().setItem(8,changed);
                    execute("audit","recovery-confirm","world:"+world.getName(),token);
                    check(messages.stream().anyMatch(m->m.contains("exact saved inventory"))
                        && lock.equals(store.recovery(world.getUID())) && player.getInventory().getItem(8).equals(changed)
                        && remaining.getFirst().isValid(),"Stale recovery replayed a return or released a lock");
                    player.getInventory().setItem(8,changed.asQuantity(12));
                    execute("audit","recovery-preview","world:"+world.getName());
                    token=recoveryToken();
                    execute("audit","recovery-confirm","world:"+world.getName(),token);
                    check(messages.stream().anyMatch(m->m.contains("Both locks cleared")) && store.recovery(world.getUID())==null,
                        "Could not complete the audit "+messages);
                    execute("audit","recovery-confirm","world:"+world.getName(),token);
                    check(messages.stream().anyMatch(m->m.contains("stale")) && store.recovery(world.getUID())==null,
                        "Repeat confirmation accepted");
                    try (var q=data.createStatement(); var result=q.executeQuery(
                        "SELECT (SELECT COUNT(*) FROM world_journal_recovery_players),"
                        +"(SELECT COUNT(*) FROM world_journal_recovery_death_receipt),"
                        +"(SELECT COUNT(*) FROM world_journal_recovery_drops),"
                        +"(SELECT COUNT(*) FROM world_journal_operations WHERE action='player-death-return'),"
                        +"(SELECT COUNT(*) FROM world_journal_operations WHERE action='journal-death-reconciled')")) {
                        check(result.next() && result.getInt(1)==0 && result.getInt(2)==0 && result.getInt(3)==0
                            && result.getInt(4)==1 && result.getInt(5)==1,"Incorrect lock or audit counts");
                    }
                } else {
                    check(messages.stream().anyMatch(m->m.contains("Both locks stay"))
                        && lock.equals(store.recovery(world.getUID())),"Unproved death outcome was unlocked");
                }
                check(remaining.getFirst().isValid() && world.getEntitiesByClass(org.bukkit.entity.Item.class).size()==1
                    && remaining.getFirst().getItemStack().getAmount()==12
                    && inventory.equals(JournalPlayerTransfer.encode(player.getInventory().getContents())),
                    "Death return recovery changed a player or ground stack");
                getLogger().info(SAVED?"STEM_DEATH_RESTART_SAVED_AUDIT_ONLY":"STEM_DEATH_RESTART_NO_RECEIPT_LOCKED");
                server.getPlayerList().getPlayersByUUID().remove(profile.id());
                connection.channel.close();
                Bukkit.shutdown();
                return;
            }
            player.getInventory().setItemInMainHand(new org.bukkit.inventory.ItemStack(Material.DIAMOND_PICKAXE));
            for(int x=2;x<16;x++) for(int z=2;z<8;z++) {
                world.getBlockAt(x,Y-1,z).setType(Material.STONE,false);
                world.getBlockAt(x,Y,z).setType(Material.AIR,false);
                world.getBlockAt(x,Y+1,z).setType(Material.AIR,false);
            }
            var inv=player.getInventory();
            inv.setItem(8,new org.bukkit.inventory.ItemStack(Material.EMERALD,12));
            inv.setItem(40,new org.bukkit.inventory.ItemStack(Material.TORCH,7));
            nms.setPos(5.5,Y,4.5);
            boolean keep=Boolean.getBoolean("journal.death.keep");
            world.setGameRule(GameRules.KEEP_INVENTORY,keep);
            inv.setHelmet(new org.bukkit.inventory.ItemStack(Material.IRON_HELMET));
            var expected=JournalPlayerTransfer.encode(inv.getContents());
            player.setHealth(0);
            var drops=List.copyOf(world.getEntitiesByClass(org.bukkit.entity.Item.class));
            if (keep) {
                check(player.isDead() && drops.isEmpty(),"Keep inventory unexpectedly dropped items");
                Bukkit.getScheduler().runTaskLater(this,()->step(()->{
                    player.spigot().respawn();
                    execute("audit","entities","world:"+world.getName());
                    check(!player.isDead() && expected.equals(JournalPlayerTransfer.encode(inv.getContents()))
                        && store.entities(world.getUID(),player.getName(),"minecraft:player",null,null,10).stream()
                            .noneMatch(row->JournalPlayerDeath.ACTION.equals(row.action()))
                        && world.getEntitiesByClass(org.bukkit.entity.Item.class).isEmpty(),"Kept death was eligible for return");
                    checkHistory(expected,JournalPlayerDeath.OBSERVED);
                    getLogger().info("STEM_DEATH_KEEP_INVENTORY_UNTOUCHED");
                    server.getPlayerList().getPlayersByUUID().remove(profile.id());
                    connection.channel.close();
                    Bukkit.shutdown();
                }),10);
                return;
            }
            check(player.isDead() && inv.isEmpty() && drops.size()==4,"Expected four original drops.");
            var decoy=world.dropItem(new Location(world,12.5,Y,5.5),new org.bukkit.inventory.ItemStack(Material.EMERALD,12));
            Bukkit.getScheduler().runTaskLater(this,()->step(()->{
                player.spigot().respawn();
                check(!player.isDead() && inv.isEmpty() && Bukkit.getPlayer(profile.id())==player,"Respawn failed");
                execute("audit","entities","world:"+world.getName());
                checkHistory(expected,JournalPlayerDeath.ACTION);
                var row=store.entities(world.getUID(),player.getName(),"minecraft:player",null,null,10).getFirst();
                String[] preview={"audit","death-return","operation:"+row.operation(),"world:"+world.getName()};
                var expectedItems=JournalPlayerTransfer.decode(expected,inv.getContents().length);
                if (SPARE) {
                    var spare=new org.bukkit.inventory.ItemStack(Material.EMERALD,12);
                    inv.setItem(8,spare);
                    execute(preview);
                    check(messages.stream().anyMatch(m->m.contains("slot 8 is occupied"))
                        && inv.getItem(8).equals(spare) && drops.stream().allMatch(org.bukkit.entity.Item::isValid)
                        && store.recovery(world.getUID())==null,"Occupied original slot was overwritten");
                    inv.clear(8);
                    inv.setItem(6,spare);
                    expectedItems[6]=spare;
                }
                var resultInventory=JournalPlayerTransfer.encode(expectedItems);
                execute(preview);
                var token=token();
                inv.setItem(5,new org.bukkit.inventory.ItemStack(Material.DIAMOND));
                execute("audit","death-confirm","world:"+world.getName(),token);
                check(inv.getItem(5).getType()==Material.DIAMOND && drops.stream().allMatch(org.bukkit.entity.Item::isValid)
                    && store.recovery(world.getUID())==null,"Stale return changed a drop or the player");
                inv.clear(5);
                execute(preview);
                token=token();
                var emerald=drops.stream().filter(d->d.getItemStack().getType()==Material.EMERALD).findFirst().orElseThrow();
                if (Boolean.getBoolean("journal.death.collected")) {
                    collect(player,emerald,decoy,drops,token,()->{
                        server.getPlayerList().getPlayersByUUID().remove(profile.id());
                        connection.channel.close();
                        Bukkit.shutdown();
                    });
                    return;
                }
                boolean missing=Boolean.getBoolean("journal.death.missing");
                if (missing) emerald.remove();
                execute("audit","death-confirm","world:"+world.getName(),token);
                if (INTERRUPT) {
                    check(injected && store.recovery(world.getUID())!=null && decoy.isValid()
                        && resultInventory.equals(JournalPlayerTransfer.encode(player.getInventory().getContents()))
                        && drops.stream().noneMatch(org.bukkit.entity.Item::isValid),"Expected interrupted completed return");
                    java.nio.file.Files.write(java.nio.file.Path.of("death-evidence.txt"),List.of(resultInventory,expected,decoy.getUniqueId().toString()));
                    getLogger().info("STEM_DEATH_INTERRUPTED_HALTING");
                    Runtime.getRuntime().halt(91);
                }
                check(decoy.isValid() && decoy.getItemStack().getAmount()==12 && store.recovery(world.getUID())==null,
                    "Lookalike was removed or lock leaked.");
                if (missing) {
                    check(inv.isEmpty() && drops.stream().filter(d->d!=emerald).allMatch(org.bukkit.entity.Item::isValid),
                        "Missing original was replaced by identical loot.");
                    getLogger().info("STEM_DEATH_MISSING_ORIGINAL_REFUSED");
                } else {
                    check(resultInventory.equals(JournalPlayerTransfer.encode(player.getInventory().getContents()))
                        && drops.stream().noneMatch(org.bukkit.entity.Item::isValid),"Death inventory or entities disagree");
                    execute("audit","death-confirm","world:"+world.getName(),token);
                    check(resultInventory.equals(JournalPlayerTransfer.encode(player.getInventory().getContents()))
                        && messages.stream().anyMatch(m->m.contains("fresh death")),"Death proof replayed");
                    getLogger().info(SPARE?"STEM_DEATH_OCCUPIED_REFUSED_SPARE_KEPT":"STEM_DEATH_EXACT_STORAGE_HELMET_OFFHAND_PASS");
                }
                server.getPlayerList().getPlayersByUUID().remove(profile.id());
                connection.channel.close();
                Bukkit.shutdown();
            }),10);
        } catch(Throwable error) {
            server.getPlayerList().getPlayersByUUID().remove(profile.id());
            connection.channel.close();
            throw error;
        }
    }

    private void checkHistory(String expected,String action) {
        var row=store.entities(world.getUID(),"DeathFixture","minecraft:player",null,null,10).stream()
            .filter(r->action.equals(r.action())).findFirst().orElseThrow();
        var snapshot=store.entities(world.getUID(),null,null,null,row.operation(),1).getFirst().inventory();
        check(row.inventory()==null && snapshot!=null && expected.equals(snapshot.contents()),"Death slot history changed");
        execute("audit","entities","operation:"+row.operation(),"world:"+world.getName());
        check(messages.stream().anyMatch(line->line.contains("slot 8 12 minecraft:emerald")
            && line.contains("slot 40 7 minecraft:torch") && line.contains("minecraft:iron_helmet")
            && line.contains("minecraft:diamond_pickaxe")),"No exact operation history "+messages);
        getLogger().info("STEM_DEATH_SLOT_HISTORY_EXACT");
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

    private void collect(org.bukkit.entity.Player player,org.bukkit.entity.Item emerald,
                         org.bukkit.entity.Item decoy,List<org.bukkit.entity.Item> drops,String token,Runnable done) {
        var nms=((org.bukkit.craftbukkit.entity.CraftPlayer)player).getHandle();
        var block=world.getBlockAt(6,Y,4);
        block.setType(Material.CHEST,false);
        var chest=(org.bukkit.block.Chest)block.getState();
        var contents=chest.getBlockInventory();
        var inv=player.getInventory();
        nms.setPos(5.5,Y,4.5);
        nms.initInventoryMenu();
        inv.setItem(1,new org.bukkit.inventory.ItemStack(Material.EMERALD,5));
        contents.setItem(0,new org.bukkit.inventory.ItemStack(Material.EMERALD,2));
        emerald.setPickupDelay(0);
        ((net.minecraft.world.entity.item.ItemEntity)((org.bukkit.craftbukkit.entity.CraftItem)emerald).getHandle()).playerTouch(nms);
        check(!emerald.isValid() && inv.getItem(1).getAmount()==17,"Expected native death pickup");
        nativeOpen(nms,chest);
        sendClick(nms,55,0,net.minecraft.world.inventory.ContainerInput.QUICK_MOVE);
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            nativeClose(nms);
            check(inv.isEmpty() && contents.getItem(0).getAmount()==19,"Death deposit did not merge");
            execute("audit","death-confirm","world:"+world.getName(),token);
            check(messages.stream().anyMatch(line->line.contains("original death drops")) && inv.isEmpty()
                && contents.getItem(0).equals(new org.bukkit.inventory.ItemStack(Material.EMERALD,19))
                && decoy.isValid() && decoy.getItemStack().getAmount()==12 && store.recovery(world.getUID())==null
                && drops.stream().filter(d->d!=emerald).allMatch(org.bukkit.entity.Item::isValid),
                "Collected death return changed inventory, chest or ground items");
            execute("audit","entities","world:"+world.getName());
            var rows=store.entities(world.getUID(),player.getName(),"minecraft:item",null,null,10).stream()
                .filter(row->row.entity().equals(emerald.getUniqueId())).toList();
            check(rows.size()==2 && rows.getFirst().action().equals(JournalPickupTrail.ACTION)
                && rows.getLast().action().equals(JournalSurvivalPickupAudit.DEATH_ACTION)
                && rows.getLast().cause().contains("+12 minecraft:emerald into inventory slot 1")
                && rows.getLast().cause().contains("slot 8"),"Missing death trail "+rows);
            getLogger().info("STEM_DEATH_PICKUP_MERGE_DEPOSIT_REFUSED");
            done.run();
        }),4);
    }

    private String recoveryToken() {
        var command=messages.stream().filter(m->m.contains("recovery-confirm")).findFirst()
            .orElseThrow(()->new IllegalStateException("Recovery preview failed "+messages));
        return command.substring(command.lastIndexOf("preview:"));
    }

    private String token() {
        String command=messages.stream().filter(m->m.contains("death-confirm")).findFirst().orElseThrow();
        return command.substring(command.lastIndexOf("preview:"));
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_DEATH_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

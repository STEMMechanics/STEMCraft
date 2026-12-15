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

public final class StemcraftMobSettlementReference extends JavaPlugin {
    private World world;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private static final int Y=200;
    private static final String SCENARIO=System.getProperty("stem.mob.recovery.case","saved");
    private static final boolean VERIFY=Boolean.getBoolean("stem.mob.recovery.verify");
    private boolean armed;
    private boolean injected;
    private final java.nio.file.Path evidenceFile=java.nio.file.Path.of("restart-evidence.properties");
    private final List<String> messages=new ArrayList<>();
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,() -> step(this::seed),40); }

    @SuppressWarnings({"unchecked","rawtypes"})
    private void seed() throws Exception {
        world=Bukkit.getWorlds().getFirst();
        world.getChunkAt(0,0); world.setChunkForceLoaded(0,0,true); world.addPluginChunkTicket(0,0,this);
        data=new org.sqlite.JDBC().connect("jdbc:sqlite:restart-audit.sqlite",new Properties());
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
                    if (armed && !injected && (SCENARIO.equals("saved") && containsCompletion()
                        || SCENARIO.equals("unproved") && containsReceipt())) {
                        data.rollback(); injected=true;
                        return false;
                    }
                    data.commit();
                    return true;
                } catch(SQLException failure) {
                    data.rollback();
                    getLogger().log(java.util.logging.Level.SEVERE,"Test DB transaction failed",failure);
                    return false;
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
        if(VERIFY) verifyRestart(); else datapath();
    }

    private boolean containsCompletion() throws SQLException {
        try(var q=data.createStatement(); var rows=q.executeQuery(
            "SELECT count(*) FROM world_journal_operations WHERE action='entity-revive-complete'")) {
            return rows.next() && rows.getInt(1)>0;
        }
    }

    private boolean containsReceipt() throws SQLException {
        if (!JournalStore.hasTable(data,"world_journal_recovery_mob_receipt")) return false;
        try(var q=data.createStatement(); var rows=q.executeQuery("SELECT count(*) FROM world_journal_recovery_mob_receipt")) {
            return rows.next() && rows.getInt(1)>0;
        }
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
        for(int x=2;x<14;x++) for(int z=2;z<15;z++) {
            world.getBlockAt(x,Y-1,z).setType(Material.STONE,false);
            for(int y=Y;y<=Y+2;y++) world.getBlockAt(x,y,z).setType(Material.AIR,false);
        }
        var fixture=new Listener(){};
        // A fixed XP value still goes through Paper's native orb creation, without random orb splitting.
        Bukkit.getPluginManager().registerEvent(org.bukkit.event.entity.EntityDeathEvent.class,fixture,
            EventPriority.NORMAL,(l,event)->{
                if(event instanceof org.bukkit.event.entity.EntityDeathEvent death
                    && death.getEntity() instanceof org.bukkit.entity.Sheep) death.setDroppedExp(3);
            },this,false);
        var completed=(Runnable)()->{
            server.getPlayerList().getPlayersByUUID().remove(profile.id());
            connection.channel.close();
            Bukkit.shutdown();
        };
        attempt(player,completed);
    }

    private void attempt(org.bukkit.entity.Player player,Runnable done) {
        var at=new Location(world,5.5,Y,6.5);
        var original=world.spawn(at,org.bukkit.entity.Sheep.class,sheep -> {
            sheep.setAI(false); sheep.setHealth(4); sheep.setColor(DyeColor.RED);
            sheep.customName(net.kyori.adventure.text.Component.text("Rosie"));
        });
        original.damage(20,player);
        ((org.bukkit.craftbukkit.entity.CraftPlayer)player).getHandle().setPos(14.5,Y+30,14.5);
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            journal.flush();
            var row=store.entities(world.getUID(),player.getName(),null,null,null,10).stream()
                .filter(e->e.entity().equals(original.getUniqueId()) && e.action().equals("entity-death"))
                .findFirst().orElseThrow();
            var rewards=world.getNearbyEntities(at,3,3,3).stream().filter(e -> e instanceof org.bukkit.entity.Item
                || e instanceof org.bukkit.entity.ExperienceOrb orb && original.getUniqueId().equals(orb.getSourceEntityId())).toList();
            check(rewards.stream().anyMatch(org.bukkit.entity.Item.class::isInstance)
                && rewards.stream().anyMatch(org.bukkit.entity.ExperienceOrb.class::isInstance),"Missing real loot and XP");
            execute("audit","entity-revive","operation:"+row.operation(),"world:"+world.getName());
            String token=confirmToken();
            if(SCENARIO.equals("cancelled")) {
                Bukkit.getPluginManager().registerEvent(org.bukkit.event.entity.CreatureSpawnEvent.class,new Listener(){},
                    EventPriority.HIGHEST,(l,event)->{
                        if(event instanceof org.bukkit.event.entity.CreatureSpawnEvent spawn
                            && spawn.getSpawnReason()==org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.CUSTOM)
                            spawn.setCancelled(true);
                    },this,false);
            }
            armed=true;
            execute("audit","entity-revive-confirm","world:"+world.getName(),token);
            armed=false;
            check(SCENARIO.equals("cancelled") || injected,"Did not simulate the audit commit failure");
            var lock=store.recovery(world.getUID());
            check(lock!=null && store.mobRecovery(lock.id())!=null,"Missing typed recovery intent: "+messages);
            var mob=store.mobRecovery(lock.id());
            var saved=new Properties();
            saved.setProperty("id",lock.id().toString()); saved.setProperty("result",mob.replacement().toString());
            saved.setProperty("rewards",String.join(",",rewards.stream().map(e->e.getUniqueId().toString()).toList()));
            try(var out=java.nio.file.Files.newOutputStream(evidenceFile)) { saved.store(out,"Native UUIDs"); }
            assertNativeState(saved);
            execute("audit","recovery-preview","world:"+world.getName());
            if (SCENARIO.equals("unproved"))
                check(messages.stream().anyMatch(line->line.contains("no confirmed result")),messages.toString());
            else confirmToken(); // Confirm only after a different JVM loads the saved state.
            getLogger().info("STEM_MOB_SETTLEMENT_SEEDED_"+SCENARIO.toUpperCase());
            done.run();
        }),45);
    }

    private void verifyRestart() throws Exception {
        var saved=new Properties();
        try(var in=java.nio.file.Files.newInputStream(evidenceFile)) { saved.load(in); }
        var lock=store.recovery(world.getUID());
        check(lock!=null && lock.id().toString().equals(saved.getProperty("id")),"Same SQLite intent did not survive restart.");
        assertNativeState(saved);
        execute("audit","recovery-preview","world:"+world.getName());
        if (SCENARIO.equals("unproved")) {
            check(messages.stream().anyMatch(line->line.contains("no confirmed result"))
                && store.recovery(world.getUID())!=null,messages.toString());
            assertNativeState(saved);
            getLogger().info("STEM_MOB_SETTLEMENT_RESTART_PASS_UNPROVED_LOCKED");
            Bukkit.shutdown();
            return;
        }
        String token=confirmToken();
        check(messages.stream().anyMatch(s->s.contains("No world changes")),messages.toString());
        execute("audit","recovery-confirm","world:"+world.getName(),token);
        check(store.recovery(world.getUID())==null && messages.stream().anyMatch(s->s.contains("Lock cleared")),messages.toString());
        assertNativeState(saved);
        execute("audit","recovery-confirm","world:"+world.getName(),token);
        check(messages.stream().anyMatch(s->s.contains("stale")),messages.toString());
        var rows=store.entities(world.getUID(),null,null,null,null,20);
        String expected=SCENARIO.equals("cancelled")?"entity-revive-cancelled":"entity-revive-complete";
        check(rows.stream().filter(e->e.action().equals(expected)).count()==1
            && rows.stream().filter(e->e.action().equals("entity-revive-reconciled")).count()==1,
            "Missing or duplicate audit completion.");
        getLogger().info("STEM_MOB_SETTLEMENT_RESTART_PASS_"+SCENARIO.toUpperCase());
        Bukkit.shutdown();
    }

    private void assertNativeState(Properties saved) {
        var result=Bukkit.getEntity(UUID.fromString(saved.getProperty("result")));
        boolean cancelled=SCENARIO.equals("cancelled");
        check(cancelled ? result==null : result instanceof org.bukkit.entity.Sheep s && s.isValid() && s.getColor()==DyeColor.RED,
            "Native mob does not match the recorded result.");
        for (String id:saved.getProperty("rewards").split(",")) {
            var live=Bukkit.getEntity(UUID.fromString(id));
            check(cancelled ? live!=null && live.isValid() : live==null,"Original reward state differs for "+id);
        }
    }

    private String confirmToken() {
        var line=messages.stream().filter(s->s.contains("preview:")).reduce((a,b)->b).orElseThrow(
            ()->new IllegalStateException(messages.toString()));
        return line.substring(line.lastIndexOf("preview:"));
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_MOB_SETTLEMENT_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

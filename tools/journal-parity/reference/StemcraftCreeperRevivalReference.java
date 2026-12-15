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

public final class StemcraftCreeperRevivalReference extends JavaPlugin {
    private World world;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private static final int Y=200;
    private int reclaimedItemStacks;
    private final List<String> messages=new ArrayList<>();
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,() -> step(this::seed),40); }

    @SuppressWarnings({"unchecked","rawtypes"})
    private void seed() throws Exception {
        world=Bukkit.getWorlds().getFirst();
        world.getChunkAt(0,0); world.setChunkForceLoaded(0,0,true); world.addPluginChunkTicket(0,0,this);
        data=new org.sqlite.JDBC().connect("jdbc:sqlite:creeper-revival-audit.sqlite",new Properties());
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
        check(player.isOnline(),"Embedded player not online");
        for(int x=1;x<15;x++) for(int z=1;z<15;z++) {
            world.getBlockAt(x,Y-1,z).setType(Material.STONE,false);
            for(int y=Y;y<=Y+2;y++) world.getBlockAt(x,y,z).setType(Material.AIR,false);
        }
        world.setGameRule(org.bukkit.GameRule.DO_MOB_SPAWNING,false);
        var fixture=new Listener(){};
        // A fixed XP value still goes through Paper's native orb creation, without random orb splitting.
        Bukkit.getPluginManager().registerEvent(org.bukkit.event.entity.EntityDeathEvent.class,fixture,
            EventPriority.NORMAL,(l,event)->{
                if(event instanceof org.bukkit.event.entity.EntityDeathEvent death
                    && death.getEntity() instanceof org.bukkit.entity.Creeper) death.setDroppedExp(3);
            },this,false);
        var completed=(Runnable)()->{
            check(reclaimedItemStacks>0,"No vanilla gunpowder dropped in positive cases; rerun the fixture.");
            server.getPlayerList().getPlayersByUUID().remove(profile.id());
            connection.channel.close();
            Bukkit.shutdown();
        };
        world.setTime(18500);
        world.setDifficulty(Difficulty.NORMAL);
        attempt(player,4,0,()->attempt(player,10,1,()->attempt(player,4,2,()->attempt(player,10,3,completed))));
    }

    private void attempt(org.bukkit.entity.Player player,int x,int scenario,Runnable done) {
        var at=new Location(world,x+0.5,Y,scenario>=2?12.5:5.5);
        boolean charged=scenario==1;
        var name=net.kyori.adventure.text.Component.text(charged?"Static":"Idle",net.kyori.adventure.text.format.NamedTextColor.GOLD);
        var prior=world.getEntitiesByClass(org.bukkit.entity.Item.class).stream()
            .map(org.bukkit.entity.Entity::getUniqueId).collect(java.util.stream.Collectors.toSet());
        var original=world.spawn(at,org.bukkit.entity.Creeper.class,e->{
            e.setAI(false);
            e.setPowered(charged);
            e.setHealth(4);
            e.customName(name);
        });
        var before=JournalMobDeath.creeperState(original);
        check(before!=null && before.powered()==charged && before.fuse()==0,"Unexpected idle witness: "+before);
        if (scenario==2) original.setIgnited(true);
        original.damage(25,player);
        ((org.bukkit.craftbukkit.entity.CraftPlayer)player).getHandle().setPos(14.5,Y+30,14.5);
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            journal.flush();
            var row=store.entities(world.getUID(),player.getName(),null,null,null,20).stream()
                .filter(e->e.entity().equals(original.getUniqueId()) && e.action().equals("entity-death"))
                .findFirst().orElseThrow();
            var orbs=world.getEntitiesByClass(org.bukkit.entity.ExperienceOrb.class).stream()
                .filter(orb->original.getUniqueId().equals(orb.getSourceEntityId())).toList();
            var items=world.getEntitiesByClass(org.bukkit.entity.Item.class).stream().filter(item->!prior.contains(item.getUniqueId())
                && item.getItemStack().getType()==Material.GUNPOWDER).toList();
            check(original.isDead() && !orbs.isEmpty(),"Native death did not spawn attributable XP.");
            execute("audit","entity-revive","operation:"+row.operation(),"world:"+world.getName());
            if (scenario==2) {
                check(messages.stream().anyMatch(line->line.contains("Cannot prove"))
                    && orbs.stream().allMatch(org.bukkit.entity.Entity::isValid)
                    && items.stream().allMatch(org.bukkit.entity.Entity::isValid),"Ignited creeper was not refused safely");
                getLogger().info("STEM_CREEPER_REVIVAL_IGNITED_ORIGINAL_REFUSED");
                // Keep the next fixture independent, especially from XP or gunpowder merging into earlier rewards.
                orbs.forEach(org.bukkit.entity.Entity::remove);
                items.forEach(org.bukkit.entity.Entity::remove);
                done.run();
                return;
            }
            check(messages.stream().anyMatch(line -> line.contains("Mob restore preview:")),messages.toString());
            var token=messages.stream().filter(line -> line.contains("preview:")).reduce((a,b)->b).orElseThrow();
            token=token.substring(token.lastIndexOf("preview:"));
            if (scenario==3) {
                Bukkit.getPluginManager().registerEvent(org.bukkit.event.entity.CreatureSpawnEvent.class,new Listener(){},
                    EventPriority.HIGHEST,(l,event)->{
                        var spawn=(org.bukkit.event.entity.CreatureSpawnEvent)event;
                        if (spawn.getSpawnReason()==org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.CUSTOM
                            && spawn.getEntity() instanceof org.bukkit.entity.Creeper creeper) creeper.setIgnited(true);
                    },this,false);
            }
            execute("audit","entity-revive-confirm","world:"+world.getName(),token);
            var replacements=world.getNearbyEntities(at,2,2,2).stream().filter(e->e instanceof org.bukkit.entity.Creeper && !e.isDead()).toList();
            if(scenario==3) {
                check(replacements.isEmpty() && orbs.stream().allMatch(org.bukkit.entity.Entity::isValid)
                    && items.stream().allMatch(org.bukkit.entity.Entity::isValid)
                    && store.recovery(world.getUID())!=null && messages.stream().anyMatch(m->m.contains("creeper changed during spawn")),
                    "A primed creeper was revived or its rewards were changed.");
                getLogger().info("STEM_CREEPER_REVIVAL_IGNITED_REPLACEMENT_REFUSED");
            } else {
                check(replacements.size()==1 && !replacements.getFirst().getUniqueId().equals(original.getUniqueId())
                    && orbs.stream().noneMatch(org.bukkit.entity.Entity::isValid)
                    && items.stream().noneMatch(org.bukkit.entity.Entity::isValid),"Need one idle creeper and no original rewards: "+messages);
                var restored=(org.bukkit.entity.Creeper)replacements.getFirst();
                check(before.equals(JournalMobDeath.creeperState(restored)),"Charge, idle fuse/radius, name, AI or health changed");
                check(store.recovery(world.getUID())==null && store.entities(world.getUID(),null,null,null,null,20).stream()
                    .anyMatch(e -> e.action().equals("entity-revive-complete") && e.entity().equals(restored.getUniqueId())),
                    "Durable completion missing");
                reclaimedItemStacks+=items.size();
                getLogger().info("STEM_CREEPER_REVIVAL_NATIVE_PASS "+(charged?"CHARGED":"UNCHARGED")+" native gunpowder stacks="+items.size()+" orbs="+orbs.size());
            }
            done.run();
        }),50);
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_CREEPER_REVIVAL_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

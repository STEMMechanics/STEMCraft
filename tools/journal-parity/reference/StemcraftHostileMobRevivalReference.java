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

public final class StemcraftHostileMobRevivalReference extends JavaPlugin {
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
        data=new org.sqlite.JDBC().connect("jdbc:sqlite:hostile-revival-audit.sqlite",new Properties());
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
        for(int x=2;x<14;x++) for(int z=2;z<15;z++) {
            world.getBlockAt(x,Y-1,z).setType(Material.STONE,false);
            for(int y=Y;y<=Y+2;y++) world.getBlockAt(x,y,z).setType(Material.AIR,false);
        }
        world.setTime(18500);
        world.setDifficulty(Difficulty.NORMAL);
        world.setGameRule(org.bukkit.GameRule.DO_MOB_SPAWNING,false);
        var fixture=new Listener(){};
        // A fixed XP value still goes through Paper's native orb creation, without random orb splitting.
        Bukkit.getPluginManager().registerEvent(org.bukkit.event.entity.EntityDeathEvent.class,fixture,
            EventPriority.NORMAL,(l,event)->{
                if(event instanceof org.bukkit.event.entity.EntityDeathEvent death
                    && death.getEntity() instanceof org.bukkit.entity.Zombie) death.setDroppedExp(3);
            },this,false);
        var completed=(Runnable)()->{
            server.getPlayerList().getPlayersByUUID().remove(profile.id());
            connection.channel.close();
            Bukkit.shutdown();
        };
        attempt(player,4,0,()->attempt(player,10,1,()->attempt(player,4,2,completed)));
    }

    private void attempt(org.bukkit.entity.Player player,int x,int scenario,Runnable done) {
        var at=new Location(world,x+0.5,Y,scenario==2?12.5:5.5);
        var prior=world.getNearbyEntities(at,3,3,3).stream().map(org.bukkit.entity.Entity::getUniqueId)
            .collect(java.util.stream.Collectors.toSet());
        var original=world.spawn(at,org.bukkit.entity.Zombie.class,zombie -> {
            zombie.setAdult(); zombie.setAI(false); zombie.setHealth(4);
            zombie.customName(net.kyori.adventure.text.Component.text("Knight"));
            zombie.getAttribute(org.bukkit.attribute.Attribute.MOVEMENT_SPEED).setBaseValue(0.31);
            var gear=zombie.getEquipment();
            gear.clear();
            gear.setItemInMainHand(new org.bukkit.inventory.ItemStack(Material.IRON_SWORD));
            gear.setHelmet(new org.bukkit.inventory.ItemStack(Material.IRON_HELMET));
            gear.setItemInMainHandDropChance(2f); gear.setHelmetDropChance(2f);
        });
        original.damage(20,player);
        ((org.bukkit.craftbukkit.entity.CraftPlayer)player).getHandle().setPos(14.5,Y+30,14.5);
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            journal.flush();
            var row=store.entities(world.getUID(),player.getName(),null,null,null,10).stream()
                .filter(e->e.entity().equals(original.getUniqueId()) && e.action().equals("entity-death"))
                .findFirst().orElseThrow();
            var items=world.getNearbyEntities(at,3,3,3).stream().filter(e -> e instanceof org.bukkit.entity.Item && !prior.contains(e.getUniqueId())).toList();
            var orbs=world.getNearbyEntities(at,3,3,3).stream().filter(e -> e instanceof org.bukkit.entity.ExperienceOrb
                && original.getUniqueId().equals(((org.bukkit.entity.ExperienceOrb)e).getSourceEntityId())).toList();
            check(original.isDead() && !items.isEmpty() && !orbs.isEmpty(),"Native death did not generate loot and XP: drops="+items.size()+" orbs="+orbs.size());
            check(items.stream().map(e -> ((org.bukkit.entity.Item)e).getItemStack()).noneMatch(i->i.hasItemMeta()),
                "A private marker was left on the spawned loot.");
            execute("audit","entity-revive","operation:"+row.operation(),"world:"+world.getName());
            check(messages.stream().anyMatch(line -> line.contains("Mob restore preview:")),messages.toString());
            var token=messages.stream().filter(line -> line.contains("preview:")).reduce((a,b)->b).orElseThrow();
            token=token.substring(token.lastIndexOf("preview:"));
            check(items.stream().map(e -> ((org.bukkit.entity.Item)e).getItemStack().getType()).toList()
                .containsAll(List.of(Material.IRON_SWORD,Material.IRON_HELMET)),"Vanilla did not emit both equipped items.");
            if(scenario==1) items.stream().filter(e->((org.bukkit.entity.Item)e).getItemStack().getType()==Material.IRON_SWORD)
                .findFirst().orElseThrow().remove();
            if(scenario==2) {
                var listener=new Listener(){};
                Bukkit.getPluginManager().registerEvent(org.bukkit.event.entity.CreatureSpawnEvent.class,listener,
                    EventPriority.HIGHEST,(l,event)->{
                        if(event instanceof org.bukkit.event.entity.CreatureSpawnEvent spawn
                            && spawn.getSpawnReason()==org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.CUSTOM)
                            spawn.setCancelled(true);
                    },this,false);
            }
            execute("audit","entity-revive-confirm","world:"+world.getName(),token);
            var replacements=world.getNearbyEntities(at,2,2,2).stream().filter(e->e instanceof org.bukkit.entity.Zombie && !e.isDead() && !prior.contains(e.getUniqueId())).toList();
            if(scenario==2) {
                var recovery=store.recovery(world.getUID());
                check(replacements.isEmpty() && recovery!=null && store.mobRecovery(recovery.id())!=null,
                    "Cancelled spawn did not keep a durable recovery record.");
                check(orbs.stream().allMatch(org.bukkit.entity.Entity::isValid)
                    && items.stream().allMatch(org.bukkit.entity.Entity::isValid),"Cancelled spawn removed original loot");
                execute("audit","recovery","world:"+world.getName());
                check(messages.stream().anyMatch(line->line.contains("Mob restore interrupted")),messages.toString());
                getLogger().info("STEM_HOSTILE_MOB_REVIVAL_CANCELLED_SPAWN_LOCKED");
            } else if(scenario==1) {
                check(replacements.isEmpty() && messages.stream().anyMatch(line->line.contains("Nothing restored")),messages.toString());
                check(orbs.stream().allMatch(org.bukkit.entity.Entity::isValid),"Refusal removed original XP");
                check(items.stream().anyMatch(e -> e.isValid() && ((org.bukkit.entity.Item)e).getItemStack().getType()==Material.IRON_HELMET),
                    "Refusal removed original remaining gear");
                getLogger().info("STEM_HOSTILE_MOB_REVIVAL_MISSING_LOOT_REFUSED");
            } else {
                check(replacements.size()==1 && !replacements.getFirst().getUniqueId().equals(original.getUniqueId())
                    && items.stream().noneMatch(org.bukkit.entity.Entity::isValid) && orbs.stream().noneMatch(org.bukkit.entity.Entity::isValid),
                    "Need one live replacement and no original loot or XP: "+messages);
                var zombie=(org.bukkit.entity.Zombie)replacements.getFirst();
                check(zombie.getHealth()==4 && !zombie.hasAI() && zombie.isAdult()
                    && zombie.getAttribute(org.bukkit.attribute.Attribute.MOVEMENT_SPEED).getBaseValue()==0.31
                    && net.kyori.adventure.text.Component.text("Knight").equals(zombie.customName())
                    && zombie.getEquipment().getItemInMainHand().equals(new org.bukkit.inventory.ItemStack(Material.IRON_SWORD))
                    && zombie.getEquipment().getHelmet().equals(new org.bukkit.inventory.ItemStack(Material.IRON_HELMET)),
                    "Hostile snapshot health, attribute, name, AI or exact original gear changed");
                check(store.recovery(world.getUID())==null && store.entities(world.getUID(),null,null,null,null,12).stream()
                    .anyMatch(e -> e.action().equals("entity-revive-complete") && e.entity().equals(zombie.getUniqueId())),"Durable completion missing");
                getLogger().info("STEM_HOSTILE_MOB_REVIVAL_NATIVE_PASS drops="+items.size()+" orbs="+orbs.size());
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_HOSTILE_MOB_REVIVAL_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

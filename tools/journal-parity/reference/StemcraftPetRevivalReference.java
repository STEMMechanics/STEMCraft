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

public final class StemcraftPetRevivalReference extends JavaPlugin {
    private World world;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private static final int Y=200;
    private final UUID owner=UUID.randomUUID();
    private final List<String> messages=new ArrayList<>();
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,() -> step(this::seed),40); }

    @SuppressWarnings({"unchecked","rawtypes"})
    private void seed() throws Exception {
        world=Bukkit.getWorlds().getFirst();
        world.getChunkAt(0,0); world.setChunkForceLoaded(0,0,true); world.addPluginChunkTicket(0,0,this);
        data=new org.sqlite.JDBC().connect("jdbc:sqlite:pet-revival-audit.sqlite",new Properties());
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
                    && death.getEntity() instanceof org.bukkit.entity.Tameable) death.setDroppedExp(3);
            },this,false);
        var completed=(Runnable)()->{
            server.getPlayerList().getPlayersByUUID().remove(profile.id());
            connection.channel.close();
            Bukkit.shutdown();
        };
        attempt(player,4,0,()->attempt(player,10,1,()->attempt(player,4,2,()->attempt(player,10,3,()->attempt(player,4,4,completed)))));
    }

    private void attempt(org.bukkit.entity.Player player,int x,int scenario,Runnable done) {
        var at=new Location(world,x+0.5,Y,scenario>=2?12.5:5.5);
        boolean cat=scenario==1;
        var named=net.kyori.adventure.text.Component.text(cat?"Pumpkin":"Rosie",
            net.kyori.adventure.text.format.NamedTextColor.GOLD);
        org.bukkit.entity.Tameable original=cat ? world.spawn(at,org.bukkit.entity.Cat.class,e->{
            e.setOwner(Bukkit.getOfflinePlayer(owner)); e.setTamed(true); e.setAI(false);
            e.setSitting(true); e.setCatType(org.bukkit.entity.Cat.Type.CALICO); e.setCollarColor(DyeColor.CYAN);
            e.setHealth(4); e.customName(named);
        }) : world.spawn(at,org.bukkit.entity.Wolf.class,e->{
            e.setOwner(Bukkit.getOfflinePlayer(owner)); e.setTamed(true); e.setAI(false);
            e.setSitting(true); e.setVariant(org.bukkit.entity.Wolf.Variant.SNOWY); e.setCollarColor(DyeColor.PURPLE);
            e.setHealth(4); e.customName(named);
            if (scenario==3) e.getEquipment().setItem(org.bukkit.inventory.EquipmentSlot.BODY,
                new org.bukkit.inventory.ItemStack(Material.WOLF_ARMOR));
        });
        var petBefore=JournalMobDeath.petState(original);
        check(petBefore!=null && petBefore.owner().equals(owner) && !owner.equals(player.getUniqueId()),"Expected separately owned pet");
        if (scenario==3) original.damage(25,org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.MAGIC)
            .withCausingEntity(player).withDirectEntity(player).build());
        else original.damage(25,player);
        ((org.bukkit.craftbukkit.entity.CraftPlayer)player).getHandle().setPos(14.5,Y+30,14.5);
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            journal.flush();
            var row=store.entities(world.getUID(),player.getName(),null,null,null,20).stream()
                .filter(e->e.entity().equals(original.getUniqueId()) && e.action().equals("entity-death"))
                .findFirst().orElseThrow();
            var orbs=world.getEntities().stream().filter(e -> e instanceof org.bukkit.entity.ExperienceOrb
                && original.getUniqueId().equals(((org.bukkit.entity.ExperienceOrb)e).getSourceEntityId())).toList();
            check(original.isDead() && !orbs.isEmpty(),"Native death did not spawn attributable XP.");
            execute("audit","entity-revive","operation:"+row.operation(),"world:"+world.getName());
            if (scenario==3) {
                check(messages.stream().anyMatch(line->line.contains("Cannot prove")) && orbs.stream().allMatch(org.bukkit.entity.Entity::isValid),
                    "Armoured pet was not refused or its XP changed.");
                getLogger().info("STEM_PET_REVIVAL_ARMOUR_REFUSED");
                done.run(); return;
            }
            check(messages.stream().anyMatch(line -> line.contains("Mob restore preview:")),messages.toString());
            var token=messages.stream().filter(line -> line.contains("preview:")).reduce((a,b)->b).orElseThrow();
            token=token.substring(token.lastIndexOf("preview:"));
            if(scenario==2) orbs.getFirst().remove();
            if(scenario==4) {
                Bukkit.getPluginManager().registerEvent(org.bukkit.event.entity.CreatureSpawnEvent.class,new Listener(){},
                    EventPriority.HIGHEST,(l,event)-> {
                        var spawn=(org.bukkit.event.entity.CreatureSpawnEvent)event;
                        if (spawn.getSpawnReason()==org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.CUSTOM
                            && spawn.getEntity() instanceof org.bukkit.entity.Wolf wolf) wolf.setOwner(player);
                    },this,false);
            }
            execute("audit","entity-revive-confirm","world:"+world.getName(),token);
            var replacements=world.getNearbyEntities(at,2,2,2).stream().filter(e->e.getType()==original.getType() && !e.isDead()).toList();
            if(scenario==4) {
                check(replacements.isEmpty() && orbs.stream().allMatch(org.bukkit.entity.Entity::isValid)
                    && store.recovery(world.getUID())!=null && messages.stream().anyMatch(m->m.contains("pet changed during spawn")),
                    "A reassigned pet was revived or its XP was changed.");
                getLogger().info("STEM_PET_REVIVAL_REASSIGNED_OWNER_REFUSED");
            } else if(scenario==2) {
                check(replacements.isEmpty() && messages.stream().anyMatch(line->line.contains("Nothing restored")),messages.toString());
                getLogger().info("STEM_PET_REVIVAL_MISSING_ORB_REFUSED");
            } else {
                check(replacements.size()==1 && !replacements.getFirst().getUniqueId().equals(original.getUniqueId())
                    && orbs.stream().noneMatch(org.bukkit.entity.Entity::isValid),"Need one pet and no original XP: "+messages);
                var restored=(org.bukkit.entity.Tameable)replacements.getFirst();
                check(petBefore.equals(JournalMobDeath.petState(restored))
                    && restored.getOwnerUniqueId().equals(owner) && !restored.getOwnerUniqueId().equals(player.getUniqueId()),
                    "Original owner/variant, collar, name, sitting, AI, or health changed");
                check(store.recovery(world.getUID())==null && store.entities(world.getUID(),null,null,null,null,20).stream()
                    .anyMatch(e -> e.action().equals("entity-revive-complete") && e.entity().equals(restored.getUniqueId())),
                    "Durable completion missing");
                getLogger().info("STEM_PET_REVIVAL_NATIVE_PASS "+(cat?"CAT":"WOLF")+" separate owner and killer, exact collar/variant/name/AI/health/sitting; XP reclaimed");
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_PET_REVIVAL_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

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

public final class StemcraftFrogRevivalReference extends JavaPlugin {
    private static final boolean DONKEY=Boolean.getBoolean("journal.mob.donkey");
    private static final boolean MULE=Boolean.getBoolean("journal.mob.mule");
    private static final boolean HORSE=DONKEY || MULE || Boolean.getBoolean("journal.mob.horse");
    private static final boolean PANDA=Boolean.getBoolean("journal.mob.panda");
    private static final Class<? extends org.bukkit.entity.Animals> SPECIES=DONKEY
        ? org.bukkit.entity.Donkey.class : MULE ? org.bukkit.entity.Mule.class : HORSE
        ? org.bukkit.entity.Horse.class : PANDA
        ? org.bukkit.entity.Panda.class : org.bukkit.entity.Frog.class;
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
        data=new org.sqlite.JDBC().connect("jdbc:sqlite:frog-revival-audit.sqlite",new Properties());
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
        level.addNewPlayer(nms);
        nms.setNoGravity(true);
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
                    && SPECIES.isInstance(death.getEntity())) death.setDroppedExp(3);
            },this,false);
        var completed=(Runnable)()->{
            server.getPlayerList().getPlayersByUUID().remove(profile.id());
            connection.channel.close();
            Bukkit.shutdown();
        };
        attempt(player,4,0,()->attempt(player,10,1,()->attempt(player,4,2,()->attempt(player,10,3,completed))));
    }

    private void attempt(org.bukkit.entity.Player player,int x,int scenario,Runnable done) {
        var at=new Location(world,x+0.5,Y,scenario>=2?12.5:5.5);
        boolean cold=scenario==1;
        var named=net.kyori.adventure.text.Component.text(cold?"Frost":"Sun",
            net.kyori.adventure.text.format.NamedTextColor.GOLD);
        var original=world.spawn(at,SPECIES,animal->{
            animal.setAI(false);
            animal.setAge(0);
            animal.setAgeLock(true);
            if (animal instanceof org.bukkit.entity.Frog frog)
                frog.setVariant(cold ? org.bukkit.entity.Frog.Variant.COLD : org.bukkit.entity.Frog.Variant.WARM);
            if (animal instanceof org.bukkit.entity.Panda panda) {
                panda.setMainGene(cold ? org.bukkit.entity.Panda.Gene.NORMAL : org.bukkit.entity.Panda.Gene.BROWN);
                panda.setHiddenGene(org.bukkit.entity.Panda.Gene.BROWN);
            }
            if (animal instanceof org.bukkit.entity.AbstractHorse mount) {
                mount.setOwner(player);
                mount.setJumpStrength(cold ? 0.83 : 0.72);
            }
            if (animal instanceof org.bukkit.entity.Horse horse) {
                horse.setColor(cold ? org.bukkit.entity.Horse.Color.GRAY : org.bukkit.entity.Horse.Color.CHESTNUT);
                horse.setStyle(cold ? org.bukkit.entity.Horse.Style.BLACK_DOTS : org.bukkit.entity.Horse.Style.WHITE_DOTS);
            }
            animal.setHealth(4);
            animal.customName(named);
        });
        var before=JournalMobDeath.passiveState(original);
        if (HORSE) {
            check(before!=null && player.getUniqueId().equals(before.horse().owner()),"Missing owner or ordinary horse state");
            var inventory=((org.bukkit.entity.AbstractHorse)original).getInventory();
            inventory.setSaddle(new org.bukkit.inventory.ItemStack(Material.SADDLE));
            check(JournalMobDeath.passiveState(original)==null,"Saddled horse accepted");
            inventory.setSaddle(null);
            if (original instanceof org.bukkit.entity.ChestedHorse pack) {
                pack.setCarryingChest(true);
                check(JournalMobDeath.passiveState(original)==null,"Pack chest accepted");
                pack.setCarryingChest(false);
            }
        } else check(before!=null && (PANDA ? before.panda().hidden()==org.bukkit.entity.Panda.Gene.BROWN
            : before.frog().equals(((org.bukkit.entity.Frog)original).getVariant().getKey())),"Unexpected witness: "+before);
        original.damage(25,player);
        ((org.bukkit.craftbukkit.entity.CraftPlayer)player).getHandle().setPos(14.5,Y+30,14.5);
        Bukkit.getScheduler().runTaskLater(this,()->step(()->{
            journal.flush();
            var row=store.entities(world.getUID(),player.getName(),null,null,null,20).stream()
                .filter(e->e.entity().equals(original.getUniqueId()) && e.action().equals("entity-death"))
                .findFirst().orElseThrow();
            var orbs=world.getEntitiesByClass(org.bukkit.entity.ExperienceOrb.class).stream()
                .filter(orb->original.getUniqueId().equals(orb.getSourceEntityId())).toList();
            var items=world.getNearbyEntities(at,3,3,3).stream().filter(org.bukkit.entity.Item.class::isInstance).toList();
            if (PANDA) check(!items.isEmpty(),"Expected native panda loot");
            check(original.isDead() && !orbs.isEmpty(),"Native death did not spawn attributable XP.");
            execute("audit","entity-revive","operation:"+row.operation(),"world:"+world.getName());
            check(messages.stream().anyMatch(line -> line.contains("Mob restore preview:")),messages.toString());
            var token=messages.stream().filter(line -> line.contains("preview:")).reduce((a,b)->b).orElseThrow();
            token=token.substring(token.lastIndexOf("preview:"));
            if (scenario==2) orbs.getFirst().remove();
            if (scenario==3) {
                Bukkit.getPluginManager().registerEvent(org.bukkit.event.entity.CreatureSpawnEvent.class,new Listener(){},
                    EventPriority.HIGHEST,(l,event)->{
                        var spawn=(org.bukkit.event.entity.CreatureSpawnEvent)event;
                        if (spawn.getSpawnReason()==org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.CUSTOM
                            && spawn.getEntity() instanceof org.bukkit.entity.Frog frog) frog.setVariant(org.bukkit.entity.Frog.Variant.TEMPERATE);
                        if (spawn.getSpawnReason()==org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.CUSTOM
                            && spawn.getEntity() instanceof org.bukkit.entity.Panda panda)
                            panda.setHiddenGene(org.bukkit.entity.Panda.Gene.NORMAL);
                        if (spawn.getSpawnReason()==org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.CUSTOM
                            && spawn.getEntity() instanceof org.bukkit.entity.AbstractHorse horse) horse.setOwner(null);
                    },this,false);
            }
            execute("audit","entity-revive-confirm","world:"+world.getName(),token);
            var replacements=world.getNearbyEntities(at,2,2,2).stream().filter(e->SPECIES.isInstance(e) && !e.isDead()).toList();
            check(items.stream().allMatch(item->item.isValid()==(scenario>=2)),"Unexpected original loot state");
            if(scenario==3) {
                check(replacements.isEmpty() && orbs.stream().allMatch(org.bukkit.entity.Entity::isValid)
                    && store.recovery(world.getUID())!=null && messages.stream().anyMatch(m->m.contains("passive mob changed during spawn")),
                    "A changed animal was revived or its XP was changed.");
                getLogger().info(HORSE?"STEM_HORSE_CHANGED_OWNER_REFUSED":PANDA?"STEM_PANDA_CHANGED_GENE_REFUSED":"STEM_FROG_REVIVAL_CHANGED_VARIANT_REFUSED");
            } else if(scenario==2) {
                check(replacements.isEmpty() && messages.stream().anyMatch(line->line.contains("Nothing restored")),messages.toString());
                getLogger().info(HORSE?"STEM_HORSE_MISSING_ORB_REFUSED":PANDA?"STEM_PANDA_MISSING_ORB_REFUSED":"STEM_FROG_REVIVAL_MISSING_ORB_REFUSED");
            } else {
                check(replacements.size()==1 && !replacements.getFirst().getUniqueId().equals(original.getUniqueId())
                    && orbs.stream().noneMatch(org.bukkit.entity.Entity::isValid),"Need one animal and no original XP: "+messages);
                var restored=SPECIES.cast(replacements.getFirst());
                check(before.equals(JournalMobDeath.passiveState(restored)),"Age, lock, variant, name, AI or health changed");
                check(store.recovery(world.getUID())==null && store.entities(world.getUID(),null,null,null,null,20).stream()
                    .anyMatch(e -> e.action().equals("entity-revive-complete") && e.entity().equals(restored.getUniqueId())),
                    "Durable completion missing");
                getLogger().info(HORSE?"STEM_HORSE_REVIVAL_NATIVE_PASS "+SPECIES.getSimpleName()+" "+before.horse():PANDA?"STEM_PANDA_REVIVAL_NATIVE_PASS "+before.panda():"STEM_FROG_REVIVAL_NATIVE_PASS "+(cold?"COLD":"WARM")+" exact age/lock/variant/name/AI/health; XP reclaimed");
            }
            done.run();
        }),100);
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
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_FROG_REVIVAL_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

package dev.stemcraft.parity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.plugin.java.JavaPlugin;

public final class CoreProtectMobRevivalReference extends JavaPlugin implements Listener {
    private static final boolean COLLECT=Boolean.getBoolean("journal.mob.collected");
    private World world;
    private Sheep sheep;
    private EntitySnapshot alive;
    private final List<UUID> observedDrops=new ArrayList<>();
    private int loot, xp;
    private UUID player;
    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this,this);
        Bukkit.getScheduler().runTaskLater(this,()->check(this::start),40);
    }
    private void start() {
        world=Bukkit.getWorlds().getFirst(); world.addPluginChunkTicket(0,0,this);
        for(int x=3;x<=8;x++) for(int z=3;z<=8;z++) world.getBlockAt(x,199,z).setType(Material.STONE,false);
        var server=((org.bukkit.craftbukkit.CraftServer)Bukkit.getServer()).getServer();
        var level=((org.bukkit.craftbukkit.CraftWorld)world).getHandle();
        var profile=new com.mojang.authlib.GameProfile(UUID.randomUUID(),"DeathFixture");
        var nms=new net.minecraft.server.level.ServerPlayer(server,level,profile,net.minecraft.server.level.ClientInformation.createDefault());
        var con=new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        con.channel=new io.netty.channel.embedded.EmbeddedChannel();
        nms.connection=new net.minecraft.server.network.ServerGamePacketListenerImpl(server,con,nms,
            net.minecraft.server.network.CommonListenerCookie.createInitial(profile,false));
        server.getPlayerList().getPlayersByUUID().put(profile.id(),nms);
        player=profile.id(); nms.joining=false; nms.valid=true; nms.setHealth(20f);
        var attacker=nms.getBukkitEntity(); attacker.setGameMode(GameMode.SURVIVAL);
        nms.setPos(3.5,200,3.5);
        nms.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());
        if (COLLECT) { level.addNewPlayer(nms); nms.setNoGravity(true); }
        var at=new Location(world,6.5,200,6.5);
        sheep=world.spawn(at,Sheep.class,c->{c.customName(net.kyori.adventure.text.Component.text("Clover")); c.setAI(false); c.setHealth(4); c.setColor(DyeColor.RED);});
        sheep.damage(20,attacker);
        nms.setPos(14.5,230,14.5);
        Bukkit.getScheduler().runTaskLater(this,()->check(()->{
            var items=world.getNearbyEntities(at,4,3,4).stream().filter(e->e instanceof Item).map(Entity::getUniqueId).toList();
            var orbs=world.getNearbyEntities(at,4,3,4).stream().filter(e->e instanceof ExperienceOrb).map(e->(ExperienceOrb)e).toList();
            require(alive!=null && sheep.isDead(),"Need native loot and XP");
            if (COLLECT) {
                var first=(Item)Bukkit.getEntity(items.getFirst());
                var stack=first.getItemStack().clone();
                attacker.getInventory().setItem(2,stack.asQuantity(4));
                first.setPickupDelay(0);
                ((net.minecraft.world.entity.item.ItemEntity)((org.bukkit.craftbukkit.entity.CraftItem)first).getHandle()).playerTouch(nms);
                ((net.minecraft.world.entity.ExperienceOrb)((org.bukkit.craftbukkit.entity.CraftExperienceOrb)orbs.getFirst()).getHandle()).playerTouch(nms);
                require(!first.isValid() && !orbs.getFirst().isValid() && attacker.getTotalExperience()==3
                    && stack.asQuantity(4+stack.getAmount()).equals(attacker.getInventory().getItem(2)),"Native pickup failed");
                getLogger().info("CP_COLLECT_BEFORE "+attacker.getInventory().getItem(2)+" XP="+attacker.getTotalExperience());
            }
            require(Bukkit.dispatchCommand(Bukkit.getConsoleSender(),
                "co rollback u:DeathFixture t:5m r:#"+world.getName()+" a:kill"),"CoreProtect command not dispatched");
            Bukkit.getScheduler().runTaskLater(this,()->check(()->{
                var restored=world.getNearbyEntities(at,4,3,4).stream().filter(e->e instanceof Sheep && !e.isDead())
                    .map(e->(Sheep)e).toList();
                require(restored.size()==1,"CoreProtect did not restore exactly one sheep");
                var result=restored.getFirst();
                getLogger().info("CP_MOB_REVIVAL_NATIVE_REFERENCE name="+result.customName()+" hp="+result.getHealth()
                    +" colour="+result.getColor()+" AI="+result.hasAI()
                    +" startingDrops="+items.size()+" startingOrbs="+orbs.size()+" originalDropsRemaining="+items.stream().filter(i->Bukkit.getEntity(i)!=null).count()
                    +" originalOrbsRemaining="+orbs.stream().filter(Entity::isValid).count());
                if (COLLECT) getLogger().info("CP_COLLECT_AFTER "+attacker.getInventory().getItem(2)+" XP="+attacker.getTotalExperience());
                server.getPlayerList().getPlayersByUUID().remove(player); con.channel.close();
                Bukkit.shutdown();
            }),100);
        }),155);
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void before(EntityDamageEvent e) {
        if(e.getEntity()!=sheep) return;
        getLogger().info("DAMAGE health="+sheep.getHealth()+" final="+e.getFinalDamage());
        alive=sheep.createSnapshot();
    }
    @EventHandler(priority=EventPriority.NORMAL,ignoreCancelled=true)
    public void death(EntityDeathEvent e) {
        if(e.getEntity()!=sheep) return;
        if (COLLECT) e.setDroppedExp(3);
        loot=e.getDrops().size(); xp=e.getDroppedExp();
        getLogger().info("DEATH loot="+loot+" xp="+xp);
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void drop(EntityDropItemEvent e) {
        if(e.getEntity()!=sheep) return;
        observedDrops.add(e.getItemDrop().getUniqueId());
        getLogger().info("DROP "+e.getItemDrop().getUniqueId()+" "+e.getItemDrop().getItemStack());
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void add(com.destroystokyo.paper.event.entity.EntityAddToWorldEvent e) {
        if(e.getEntity() instanceof ExperienceOrb x && sheep!=null)
            getLogger().info("ORB "+x.getUniqueId()+" xp="+x.getExperience()+" source="+x.getSourceEntityId()+" trigger="+x.getTriggerEntityId());
    }
    private static void require(boolean condition,String label){if(!condition)throw new IllegalStateException(label);}
    private void check(Runnable r){ try{r.run();}catch(Throwable e){getLogger().log(java.util.logging.Level.SEVERE,"CP_MOB_REVIVAL_NATIVE_FAILED",e);Bukkit.shutdown();}}
}

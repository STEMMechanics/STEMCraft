package test.parity;

import java.util.Arrays;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class CoreProtectPlayerDeathReference extends JavaPlugin {
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,()->checked(this::runCase),40); }

    private void runCase() {
        var world=Bukkit.getWorlds().getFirst();
        world.getChunkAt(0,0);
        world.addPluginChunkTicket(0,0,this);
        var server=((org.bukkit.craftbukkit.CraftServer)Bukkit.getServer()).getServer();
        var level=((org.bukkit.craftbukkit.CraftWorld)world).getHandle();
        var profile=new com.mojang.authlib.GameProfile(UUID.randomUUID(),"DeathFixture");
        var nms=new net.minecraft.server.level.ServerPlayer(server,level,profile,net.minecraft.server.level.ClientInformation.createDefault());
        nms.setPos(3.5,201,3.5);
        var connection=new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        connection.channel=new io.netty.channel.embedded.EmbeddedChannel();
        nms.connection=new net.minecraft.server.network.ServerGamePacketListenerImpl(server,connection,nms,
            net.minecraft.server.network.CommonListenerCookie.createInitial(profile,false));
        server.getPlayerList().getPlayersByUUID().put(profile.id(),nms);
        nms.joining=false; nms.valid=true; nms.setHealth(20f);
        var player=nms.getBukkitEntity();
        player.setGameMode(GameMode.SURVIVAL);
        nms.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());
        world.setGameRule(org.bukkit.GameRules.KEEP_INVENTORY,false);
        for(int x=2;x<16;x++) for(int z=2;z<8;z++) world.getBlockAt(x,199,z).setType(Material.STONE,false);
        nms.setPos(5.5,200,4.5);
        var inv=player.getInventory();
        inv.setItem(0,new ItemStack(Material.DIAMOND_PICKAXE));
        inv.setItem(8,new ItemStack(Material.EMERALD,12));
        inv.setItem(40,new ItemStack(Material.TORCH,7));
        inv.setHelmet(new ItemStack(Material.IRON_HELMET));
        var before=ItemStack.serializeItemsAsBytes(inv.getContents());
        player.setHealth(0);
        var drops=java.util.List.copyOf(world.getEntitiesByClass(org.bukkit.entity.Item.class));
        check(player.isDead() && inv.isEmpty() && drops.size()==4,"Expected four originals.");
        var decoy=world.dropItem(new org.bukkit.Location(world,12.5,200,5.5),new ItemStack(Material.EMERALD,12));
        Bukkit.getScheduler().runTaskLater(this,()->checked(()->{
            player.spigot().respawn();
            check(!player.isDead() && player.getInventory().isEmpty(),"Respawn failed.");
            var command="co rollback u:DeathFixture t:5m r:#"+world.getName()+" a:inventory";
            check(Bukkit.dispatchCommand(Bukkit.getConsoleSender(),command),"CoreProtect command did not dispatch.");
            Bukkit.getScheduler().runTaskLater(this,()->checked(()->{
                var result=player.getInventory().getContents();
                getLogger().info("CORE_DEATH_AFTER exact="+Arrays.equals(before,ItemStack.serializeItemsAsBytes(result))
                    +" inventory="+Arrays.toString(result)+" originalDrops="+drops.stream().filter(org.bukkit.entity.Item::isValid).count()
                    +" decoy="+decoy.isValid()+" ground="+world.getEntitiesByClass(org.bukkit.entity.Item.class)
                    .stream().map(org.bukkit.entity.Item::getItemStack).toList());
                server.getPlayerList().getPlayersByUUID().remove(profile.id());
                connection.channel.close();
                Bukkit.shutdown();
            }),120);
        }),160);
    }
    private void checked(Runnable work) {try{work.run();}catch(Throwable e){getLogger().log(java.util.logging.Level.SEVERE,"CORE_DEATH_FAILED",e); Bukkit.shutdown();}}
    private static void check(boolean good,String message) {if(!good) throw new IllegalStateException(message);}
}

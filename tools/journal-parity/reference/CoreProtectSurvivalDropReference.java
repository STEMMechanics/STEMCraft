package dev.stemcraft.parity;
import java.util.List;
import java.util.UUID;
import org.bukkit.*;
import org.bukkit.entity.Item;
import org.bukkit.plugin.java.JavaPlugin;
import net.coreprotect.CoreProtect;

public final class CoreProtectSurvivalDropReference extends JavaPlugin {
    private static final int Y=200;
    private World world;
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,()->check(this::start),40); }
    private void start() {
        world=Bukkit.getWorlds().getFirst();
        world.getChunkAt(0,0).addPluginChunkTicket(this);
        var server=((org.bukkit.craftbukkit.CraftServer)Bukkit.getServer()).getServer();
        var level=((org.bukkit.craftbukkit.CraftWorld)world).getHandle();
        var profile=new com.mojang.authlib.GameProfile(UUID.randomUUID(),"BreakFixture");
        var player=new net.minecraft.server.level.ServerPlayer(server,level,profile,net.minecraft.server.level.ClientInformation.createDefault());
        var connection=new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        connection.channel=new io.netty.channel.embedded.EmbeddedChannel();
        player.connection=new net.minecraft.server.network.ServerGamePacketListenerImpl(server,connection,player,
            net.minecraft.server.network.CommonListenerCookie.createInitial(profile,false));
        server.getPlayerList().getPlayersByUUID().put(profile.id(),player);
        player.joining=false;
        player.valid=true;
        player.setHealth(20f);
        var craft=player.getBukkitEntity();
        craft.setGameMode(GameMode.SURVIVAL);
        player.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());
        craft.getInventory().setItemInMainHand(new org.bukkit.inventory.ItemStack(Material.DIAMOND_PICKAXE));
        for(int x=2;x<9;x++) for(int z=2;z<8;z++) {
            world.getBlockAt(x,Y-1,z).setType(Material.STONE,false);
            world.getBlockAt(x,Y,z).setType(Material.AIR,false);
        }
        world.getBlockAt(4,Y,4).setType(Material.STONE,false);
        player.setPos(2.5,Y,4.5);
        require(player.gameMode.destroyBlock(new net.minecraft.core.BlockPos(4,Y,4)),"Native break failed");
        player.setPos(.5,Y,.5);
        Bukkit.getScheduler().runTaskLater(this,()->check(()->{
            require(count()==1,"Need exactly one original cobblestone");
            var api=CoreProtect.getInstance().getAPI();
            var location=new Location(world,4,Y,4);
            Bukkit.getScheduler().runTaskAsynchronously(this,()->{
                try {
                    var entries=api.performLookup(300,List.of("BreakFixture"),null,null,null,List.of(0,1),3,location);
                    require(entries!=null && !entries.isEmpty(),"CoreProtect did not record native break");
                    var applied=api.performRollback(300,List.of("BreakFixture"),null,null,null,List.of(0,1),3,location);
                    require(applied!=null && !applied.isEmpty(),"CoreProtect did not return rollback rows");
                    Bukkit.getScheduler().runTaskLater(this,()->check(()->{
                        require(world.getBlockAt(4,Y,4).getType()==Material.STONE,"Reference did not restore stone");
                        getLogger().info("CP_SURVIVAL_BREAK_NATIVE_REFERENCE restored=STONE originalCobblestoneRemaining="+count());
                        server.getPlayerList().getPlayersByUUID().remove(profile.id());
                        connection.channel.close();
                        Bukkit.shutdown();
                    }),50);
                } catch(Throwable error) { Bukkit.getScheduler().runTask(this,()->check(()->{throw new IllegalStateException(error);})); }
            });
        }),140);
    }
    private int count() {
        return world.getNearbyEntities(new org.bukkit.util.BoundingBox(2,Y-1,2,7,Y+3,7)).stream().filter(Item.class::isInstance)
            .map(Item.class::cast).filter(i -> i.getItemStack().getType()==Material.COBBLESTONE)
            .mapToInt(i -> i.getItemStack().getAmount()).sum();
    }
    private static void require(boolean condition,String message) { if (!condition) throw new IllegalStateException(message); }
    private void check(Runnable step) {
        try { step.run(); } catch(Throwable error) {
            getLogger().log(java.util.logging.Level.SEVERE,"CP_SURVIVAL_BREAK_REFERENCE_FAILED",error);
            Bukkit.shutdown();
        }
    }
}

package test.parity;

import java.util.Arrays;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.block.Chest;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class MultiSlotCoreProtectReference extends JavaPlugin {
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,()->checked(this::runCase),40); }

    private void runCase() {
        var world=Bukkit.getWorlds().getFirst();
        world.getChunkAt(0,0);
        world.addPluginChunkTicket(0,0,this);
        var server=((org.bukkit.craftbukkit.CraftServer)Bukkit.getServer()).getServer();
        var level=((org.bukkit.craftbukkit.CraftWorld)world).getHandle();
        var profile=new com.mojang.authlib.GameProfile(UUID.randomUUID(),"RefShiftFixture");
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
        var block=world.getBlockAt(3,200,3);
        block.setType(Material.CHEST,false);
        var chest=(Chest)block.getState();
        var ore=new ItemStack(Material.IRON_INGOT,15);
        ore.editMeta(meta->meta.displayName(net.kyori.adventure.text.Component.text("Named ore")));
        chest.getBlockInventory().setItem(23,ore);
        player.getInventory().setItem(0,ore.asQuantity(62));
        player.getInventory().setItem(1,ore.asQuantity(63));
        var provider=(net.minecraft.world.MenuProvider)level.getBlockEntity(new net.minecraft.core.BlockPos(3,200,3));
        check(nms.openMenu(provider).isPresent(),"Native chest did not open.");
        nms.connection.handleContainerClick(new net.minecraft.network.protocol.game.ServerboundContainerClickPacket(
            nms.containerMenu.containerId,nms.containerMenu.getStateId(),(short)23,(byte)0,net.minecraft.world.inventory.ContainerInput.QUICK_MOVE,
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(),net.minecraft.network.HashedStack.EMPTY));
        check(count(player.getInventory().getStorageContents(),ore)==140 && count(chest.getBlockInventory().getContents(),ore)==0,
            "Reference did not run the multi-slot native shift.");
        nms.connection.handleContainerClose(new net.minecraft.network.protocol.game.ServerboundContainerClosePacket(nms.containerMenu.containerId));
        getLogger().info("CORE_MULTISLOT_BEFORE_ROLLBACK player=140 chest=0");
        Bukkit.getScheduler().runTaskLater(this,()->checked(()->{
            var command="co rollback u:RefShiftFixture t:1h r:#"+world.getName()+" a:container";
            check(Bukkit.dispatchCommand(Bukkit.getConsoleSender(),command),"CoreProtect command failed to dispatch.");
            Bukkit.getScheduler().runTaskLater(this,()->checked(()->{
                int p=count(player.getInventory().getStorageContents(),ore),c=count(chest.getBlockInventory().getContents(),ore);
                getLogger().info("CORE_MULTISLOT_AFTER_ROLLBACK player="+p+" chest="+c+" total="+(p+c));
                server.getPlayerList().getPlayersByUUID().remove(profile.id());
                connection.channel.close();
                Bukkit.shutdown();
            }),100);
        }),160);
    }
    private static int count(ItemStack[] slots,ItemStack item) {
        return Arrays.stream(slots).filter(java.util.Objects::nonNull).filter(item::isSimilar).mapToInt(ItemStack::getAmount).sum();
    }
    private void checked(Runnable work) {try{work.run();}catch(Throwable e){getLogger().log(java.util.logging.Level.SEVERE,"CORE_MULTISLOT_FAILED",e); Bukkit.shutdown();}}
    private static void check(boolean good,String message) {if(!good) throw new IllegalStateException(message);}
}

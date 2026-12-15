package dev.stemcraft.service.world.journal;

import org.bukkit.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.bukkit.entity.Item;
import java.util.*;

/** The same contiguous Creative build for both plugins. No synthetic journal rows. */
final class CreativeBuildScene {
    static final int Y=200;
    static final boolean PLACE=Boolean.getBoolean("stem.parity.place");
    static final boolean FAWE=Boolean.getBoolean("stem.parity.fawe");
    static final boolean EDITOR=FAWE || Boolean.getBoolean("stem.parity.worldedit");
    static final String NAME="BuildFixture";
    private final World world;
    private final List<String> palette=new ArrayList<>();
    private Runnable close;

    static final String RESTART=System.getProperty("stem.parity.restart","");
    CreativeBuildScene(World world) {
        if (EDITOR && PLACE) throw new IllegalArgumentException("Select one fixture mode.");
        this.world=world;
        world.getChunkAt(0,0);
        world.setChunkForceLoaded(0,0,true);
        for (var family:List.of("wool","concrete","terracotta","stained_glass"))
            for (var dye:DyeColor.values()) palette.add("minecraft:"+dye.name().toLowerCase(Locale.ROOT)+"_"+family);
        for (var wood:List.of("oak","spruce","cherry","birch","dark_oak","mangrove","jungle","acacia"))
            for (var axis:List.of("x","y","z")) palette.add("minecraft:"+wood+"_log[axis="+axis+"]");
        for (var block:List.of("gold_block","diamond_block","quartz_block","polished_andesite",
                "iron_block","emerald_block","prismarine_bricks","sea_lantern")) palette.add("minecraft:"+block);
        if (!RESTART.isEmpty() && !RESTART.equals("seed")) return; // Never rebuild saved terrain.
        for(int x=1;x<=14;x++) for(int z=2;z<=11;z++) {
            world.getBlockAt(x,Y-1,z).setType(Material.STONE,false);
            world.getBlockAt(x,Y,z).setType(Material.AIR,false);
            world.getBlockAt(x,Y+1,z).setType(Material.AIR,false);
        }
        world.getBlockAt(1,Y,3).setType(Material.BRICKS,false);
        for(int i=0;i<palette.size();i++) block(i).setBlockData(Bukkit.createBlockData(palette.get(i)),false);
        verify(true);
    }
    org.bukkit.block.Block block(int i) {return world.getBlockAt(2+i%12,Y,3+i/12);}
    void verify(boolean built) {
        for (int i=0;i<palette.size();i++) {
            String live=block(i).getBlockData().getAsString();
            if (!live.equals(built?palette.get(i):"minecraft:air"))
                throw new IllegalStateException("Mismatch at "+i+" "+palette.get(i)+" actual "+live+" built="+built);
        }
        if(world.getBlockAt(1,Y,3).getType()!=Material.BRICKS || world.getNearbyEntities(
            new org.bukkit.util.BoundingBox(1,Y-1,2,15,Y+3,12)).stream().anyMatch(Item.class::isInstance))
            throw new IllegalStateException("Neighbour or drops changed");
    }
    org.bukkit.entity.Player actor() {
        var server=((org.bukkit.craftbukkit.CraftServer)Bukkit.getServer()).getServer();
        var level=((org.bukkit.craftbukkit.CraftWorld)world).getHandle();
        var profile=new com.mojang.authlib.GameProfile(UUID.randomUUID(),NAME);
        var player=new net.minecraft.server.level.ServerPlayer(server,level,profile,net.minecraft.server.level.ClientInformation.createDefault());
        var connection=new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        connection.channel=new io.netty.channel.embedded.EmbeddedChannel();
        player.connection=new net.minecraft.server.network.ServerGamePacketListenerImpl(server,connection,player,
            net.minecraft.server.network.CommonListenerCookie.createInitial(profile,false));
        server.getPlayerList().getPlayersByUUID().put(profile.id(),player);
        close=()->{server.getPlayerList().getPlayersByUUID().remove(profile.id()); connection.channel.close();};
        player.joining=false;
        player.valid=true;
        player.setHealth(20f);
        player.getBukkitEntity().setGameMode(GameMode.CREATIVE);
        player.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());
        player.setPos(1,Y+8,2);
        return player.getBukkitEntity();
    }
    void change() {
        if (PLACE) place();
        else destroy();
    }
    private void place() {
        for (int i=0;i<palette.size();i++) block(i).setType(Material.AIR,false);
        verify(false);
        var player=((org.bukkit.craftbukkit.entity.CraftPlayer)actor()).getHandle();
        for(int i=0;i<palette.size();i++) {
            var b=block(i);
            var data=palette.get(i);
            var face=data.endsWith("[axis=x]") ? Direction.EAST : data.endsWith("[axis=z]") ? Direction.SOUTH : Direction.UP;
            var target=new BlockPos(b.getX(),Y,b.getZ());
            var support=target.relative(face.getOpposite());
            var hit=new BlockHitResult(Vec3.atCenterOf(support).add(face.getStepX()*.5,face.getStepY()*.5,face.getStepZ()*.5),
                face,support,false);
            player.setPos(b.getX()+0.5,Y+2,b.getZ()+0.5);
            player.getBukkitEntity().getInventory().setItemInMainHand(new org.bukkit.inventory.ItemStack(Bukkit.createBlockData(data).getMaterial()));
            player.gameMode.useItemOn(player,player.level(),player.getMainHandItem(),InteractionHand.MAIN_HAND,hit);
        }
        player.setPos(1,Y+8,2);
        verify(true);
    }
    private void destroy() {
        var player=((org.bukkit.craftbukkit.entity.CraftPlayer)actor()).getHandle();
        for(int i=0;i<palette.size();i++) {
            var b=block(i);
            player.setPos(b.getX()+0.5,Y+2,b.getZ()+0.5);
            if(!player.gameMode.destroyBlock(new net.minecraft.core.BlockPos(b.getX(),Y,b.getZ())))
                throw new IllegalStateException("Native break failed "+i);
        }
        player.setPos(1,Y+8,2);
        verify(false);
    }
    void finish() { if(close!=null) close.run(); Bukkit.shutdown(); }
}

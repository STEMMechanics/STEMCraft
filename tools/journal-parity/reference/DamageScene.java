package dev.stemcraft.service.world.journal;

import java.util.*;
import org.bukkit.*;
import org.bukkit.entity.Item;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;

/** Shared native Survival and blast fixtures. Compare blocks, player slots and unique loose stacks. */
final class DamageScene {
    static final boolean MIXED=Boolean.getBoolean("stem.parity.materials");
    static final boolean BLAST=Boolean.getBoolean("stem.parity.blast");
    static final boolean DEPOSIT=Boolean.getBoolean("stem.parity.deposit");
    static final boolean PICKUP=DEPOSIT || Boolean.getBoolean("stem.parity.collect");
    static final int Y=200;
    static final String NAME="DamageFixture";
    private final List<String> palette=MIXED ? List.of("bamboo_mosaic","waxed_cut_copper","tuff_bricks","red_glazed_terracotta[facing=west]",
        "polished_tuff","chiseled_tuff","chiseled_stone_bricks","chiseled_quartz_block","smooth_basalt",
        "oak_slab[type=top,waterlogged=false]","stone_slab[type=bottom,waterlogged=false]",
        "basalt[axis=x]","netherrack","raw_iron_block","chiseled_sandstone","calcite") : List.of("stone","birch_log[axis=x]","blue_concrete","magenta_wool",
        "stripped_spruce_log[axis=z]","gold_block","diamond_block","iron_block","bricks",
        "prismarine_bricks","quartz_block","oak_planks","emerald_block",
        "yellow_terracotta","polished_granite","deepslate[axis=y]");
    private final World world;
    private final List<org.bukkit.block.Block> blocks=new ArrayList<>();
    private List<String> before,damaged;
    private Map<UUID,String> drops;
    private byte[] inventory;
    private org.bukkit.inventory.Inventory chest;
    private byte[] stored;
    UUID pickedUp;
    private net.minecraft.server.level.ServerPlayer player;
    private Runnable cleanup;
    DamageScene(World world) { this(world,false); }
    DamageScene(World world,boolean reload) {
        this.world=world;
        world.getChunkAt(0,0);
        world.setChunkForceLoaded(0,0,true);
        if (reload) {
            for (int i=0;i<16;i++) blocks.add(world.getBlockAt(6+i%4,Y,6+i/4));
            before=palette.stream().map(data->Bukkit.createBlockData("minecraft:"+data).getAsString()).toList();
            damaged=Collections.nCopies(16,"minecraft:air");
            return;
        }
        for (int x=0;x<16;x++) for(int z=0;z<16;z++) {
            world.getBlockAt(x,Y-1,z).setType(Material.OBSIDIAN,false);
            for(int y=Y;y<=Y+4;y++) world.getBlockAt(x,y,z).setType(Material.AIR,false);
        }
        for(int i=0;i<16;i++) {
            var block=world.getBlockAt(6+i%4,Y,6+i/4);
            block.setBlockData(Bukkit.createBlockData("minecraft:"+(BLAST && !MIXED ? "orange_wool" : palette.get(i))),false);
            blocks.add(block);
        }
        world.getBlockAt(3,Y,7).setType(Material.OBSIDIAN,false);
        before=states();
    }
    Location centre() { return new Location(world,8,Y,8); }
    void damage() {
        if (BLAST) {
            var at=centre().add(0,1,0);
            var source=world.spawn(at,TNTPrimed.class,t->{t.setFuseTicks(200); t.setGravity(false);});
            try { check(world.createExplosion(at,4f,false,true,source),"Explosion cancelled"); }
            finally { source.remove(); }
        } else {
            var server=((org.bukkit.craftbukkit.CraftServer)Bukkit.getServer()).getServer();
            var level=((org.bukkit.craftbukkit.CraftWorld)world).getHandle();
            var profile=new com.mojang.authlib.GameProfile(UUID.randomUUID(),NAME);
            player=new net.minecraft.server.level.ServerPlayer(server,level,profile,net.minecraft.server.level.ClientInformation.createDefault());
            var connection=new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
            connection.channel=new io.netty.channel.embedded.EmbeddedChannel();
            player.connection=new net.minecraft.server.network.ServerGamePacketListenerImpl(server,connection,player,
                net.minecraft.server.network.CommonListenerCookie.createInitial(profile,false));
            server.getPlayerList().getPlayersByUUID().put(profile.id(),player);
            cleanup=()->{server.getPlayerList().getPlayersByUUID().remove(profile.id()); connection.channel.close();};
            player.joining=false;
            player.valid=true;
            player.setHealth(20f);
            player.getBukkitEntity().setGameMode(GameMode.SURVIVAL);
            player.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());
            player.getBukkitEntity().getInventory().setItemInMainHand(new ItemStack(Material.DIAMOND_PICKAXE));
            player.getBukkitEntity().getInventory().setItem(8,new ItemStack(Material.COBBLESTONE,7));
            for(var b:blocks) {
                player.setPos(b.getX()+.5,Y+1,b.getZ()+.5);
                check(player.gameMode.destroyBlock(new net.minecraft.core.BlockPos(b.getX(),Y,b.getZ())),"Native break failed");
            }
            player.setPos(1,Y,1);
        }
        damaged=states();
        check(BLAST && MIXED ? destroyed()>0 : destroyed()==blocks.size(),"Incomplete damage "+damaged);
    }
    int destroyed() { return Collections.frequency(damaged,"minecraft:air"); }
    org.bukkit.block.Block damagedBlock() {
        return blocks.get(damaged.indexOf("minecraft:air"));
    }
    private List<String> states() { return blocks.stream().map(b->b.getBlockData().getAsString()).toList(); }
    List<Item> loose() {
        return world.getNearbyEntities(new BoundingBox(-16,Y-12,-16,32,Y+12,32)).stream()
            .filter(Item.class::isInstance).map(Item.class::cast).toList();
    }
    Map<UUID,String> items() {
        var result=new HashMap<UUID,String>();
        for(var item:loose()) result.put(item.getUniqueId(),Base64.getEncoder().encodeToString(item.getItemStack().serializeAsBytes()));
        return result;
    }
    private byte[] slots() {
        return player==null ? null : ItemStack.serializeItemsAsBytes(player.getBukkitEntity().getInventory().getContents());
    }
    void snapshot() {
        if(PICKUP) {
            var original=loose().stream().filter(i->i.getItemStack().getType()==Material.COBBLESTONE).findFirst().orElseThrow();
            pickedUp=original.getUniqueId();
            original.setPickupDelay(0);
            ((net.minecraft.world.entity.item.ItemEntity)((org.bukkit.craftbukkit.entity.CraftItem)original).getHandle()).playerTouch(player);
            check(!original.isValid() && player.getBukkitEntity().getInventory().getItem(8).getAmount()==8,"Expected merged pickup");
        }
        inventory=slots();
        drops=items();
        check(BLAST ? MIXED || !drops.isEmpty() : drops.size()==(PICKUP?15:16),"Unexpected drops "+drops.size());
        verify(false,false);
    }
    void deposit() {
        var b=world.getBlockAt(2,Y,2);
        b.setType(Material.CHEST,false);
        chest=((org.bukkit.block.Chest)b.getState()).getBlockInventory();
        chest.setItem(0,new ItemStack(Material.COBBLESTONE,3));
        player.setPos(1.5,Y,2.5);
        var provider=player.level().getBlockEntity(new net.minecraft.core.BlockPos(2,Y,2));
        check(player.openMenu((net.minecraft.world.MenuProvider)provider).isPresent(),"Native chest view did not open");
        player.connection.handleContainerClick(new net.minecraft.network.protocol.game.ServerboundContainerClickPacket(
            player.containerMenu.containerId,player.containerMenu.getStateId(),(short)62,(byte)0,
            net.minecraft.world.inventory.ContainerInput.QUICK_MOVE,
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>(),net.minecraft.network.HashedStack.EMPTY));
    }
    void closeChest() {
        player.connection.handleContainerClose(new net.minecraft.network.protocol.game.ServerboundContainerClosePacket(
            player.containerMenu.containerId));
        check(player.getBukkitEntity().getInventory().getItem(8)==null && chest.getItem(0).getAmount()==11,
            "Expected a native merged deposit");
        stored=ItemStack.serializeItemsAsBytes(chest.getContents());
        inventory=slots();
    }
    void verify(boolean restored,boolean reclaimed) {
        if (stored!=null) check(Arrays.equals(stored,ItemStack.serializeItemsAsBytes(chest.getContents())),"Chest changed");
        check(states().equals(restored ? before : damaged),"Unexpected blocks "+states());
        check(world.getBlockAt(3,Y,7).getType()==Material.OBSIDIAN,"Neighbour changed");
        check(Arrays.equals(inventory,slots()),"Inventory changed");
        check(reclaimed ? items().isEmpty() : drops.equals(items()),"Unexpected loose stacks "+items().size());
    }
    void finish() { if (cleanup!=null) cleanup.run(); Bukkit.shutdown(); }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
}

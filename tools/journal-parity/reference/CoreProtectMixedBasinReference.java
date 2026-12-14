package dev.stemcraft.parity;

import net.coreprotect.CoreProtect;
import net.coreprotect.CoreProtectAPI;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import java.util.List;
import java.util.UUID;
import java.lang.reflect.Proxy;

public final class CoreProtectMixedBasinReference extends JavaPlugin {
    private World world;
    private CoreProtectAPI audit;
    private static final int Y=200,Z=5;
    private static final boolean LOWER=Boolean.getBoolean("stem.parity.lower");
    private static final boolean CASCADE=Boolean.getBoolean("stem.parity.cascade");
    private static final boolean STEP=CASCADE || LOWER || Boolean.getBoolean("stem.parity.step");
    private static final int END=CASCADE ? 10 : 8;
    private static final int DEPTH=CASCADE ? 2 : STEP ? 1 : 0;
    private static final boolean MIXED=Boolean.getBoolean("stem.parity.mixed");

    private static final Material WASHED=Material.valueOf(System.getProperty("stem.parity.washed","TORCH"));
    @Override public void onEnable() {
        Bukkit.getScheduler().runTaskLater(this,() -> step(this::seed),40);
    }
    private void seed() {
        world=Bukkit.getWorlds().getFirst();
        audit=CoreProtect.getInstance().getAPI();
        world.getChunkAt(0,0);
        world.setChunkForceLoaded(0,0,true);
        world.addPluginChunkTicket(0,0,this);
        world.setGameRule(GameRules.BLOCK_DROPS,true);
        for (int x=3;x<=9;x++) for (int z=4;z<=6;z++) {
            world.getBlockAt(x,Y-1,z).setType(Material.STONE,false);
            world.getBlockAt(x,Y,z).setType(x==3 || x==9 || z!=Z ? Material.STONE : Material.AIR,false);
        }
        if (STEP) {
            for (int x=3;x<=END+1;x++) for (int y=Y-DEPTH-1;y<=Y+1;y++) for (int dz=-1;dz<=1;dz++)
                world.getBlockAt(x,y,Z+dz).setType(dz==0 && ((y==Y && x>=4 && x<=6)
                    || (y==Y-1 && x>=6 && x<=8) || (CASCADE && y==Y-2 && x>=8 && x<=10)) ? Material.AIR : Material.STONE,false);
        }
        source(LOWER?"OtherTester":"FloodTester",4);
        source(LOWER?"FloodTester":"OtherTester",END);
        Bukkit.getScheduler().runTaskLater(this,() -> step(this::query),180);
    }
    private void source(String name,int x) {
        var id=UUID.randomUUID();
        var player=(Player)Proxy.newProxyInstance(Player.class.getClassLoader(),new Class<?>[]{Player.class},
            (proxy,method,args) -> switch(method.getName()) {
                case "getName", "getDisplayName" -> name;
                case "getUniqueId" -> id;
                case "getWorld" -> world;
                case "getLocation" -> new Location(world,x,Y,Z);
                case "getGameMode" -> GameMode.SURVIVAL;
                case "isOnline" -> true;
                default -> null;
            });
        var source=block(x);
        var event=new PlayerBucketEmptyEvent(player,source,source.getRelative(BlockFace.DOWN),BlockFace.UP,
            Material.WATER_BUCKET,new ItemStack(Material.BUCKET),EquipmentSlot.HAND);
        Bukkit.getPluginManager().callEvent(event);
        require(!event.isCancelled(),"Bucket stimulus cancelled.");
        source.setType(Material.WATER,true);
    }
    private void query() {
        require(block(4).getType()==Material.WATER && block(6).getType()==Material.WATER,"Paper did not flood the torch.");
        int originalDropTotal=droppedTorches();
        getLogger().info("MIXED_NATIVE_BEFORE "+waterLevels());
        var centre=new Location(world,6,Y,Z);
        Bukkit.getScheduler().runTaskAsynchronously(this,() -> {
            try {
                var lookup=audit.performLookup(300,List.of("FloodTester"),null,null,null,List.of(0,1),6,centre);
                getLogger().info("FLOOD_ACTOR_ROWS "+(lookup==null ? "null" : lookup.size()));
                if (lookup!=null) for (var row:lookup) getLogger().info("FLOOD_LOG "+String.join("|",row));
                require(lookup!=null && !lookup.isEmpty(),"CoreProtect did not return any linked player rows.");
                var applied=audit.performRollback(300,List.of("FloodTester"),null,null,null,List.of(0,1),6,centre);
                getLogger().info("FLOOD_COREPROTECT_APPLY count="+(applied==null ? "null" : applied.size()));
                Bukkit.getScheduler().runTaskLater(this,() -> step(() -> {
                    getLogger().info("FLOOD_AFTER mixed="+MIXED+" source="+block(4).getType()+" torch="+block(6).getType()+" far="+block(END).getType());
                    getLogger().info("MIXED_NATIVE_CP_AFTER "+waterLevels());
                    getLogger().info("CP_FLOOD_DROP_COUNTS before="+originalDropTotal+" after="+droppedTorches());
                    getLogger().info("CP_FLOOD_PARITY_BASELINE_OK");
                    Bukkit.shutdown();
                }),60);
            } catch(Throwable error) {
                Bukkit.getScheduler().runTask(this,() -> step(() -> {throw new IllegalStateException(error);}));
            }
        });
    }
    private String waterLevels() {
        if (CASCADE) return List.of(block(4),block(5),block(6),world.getBlockAt(6,Y-1,Z),block(7),block(8),
            world.getBlockAt(8,Y-2,Z),block(9),block(10)).stream().map(b->b.getBlockData().getAsString()).toList().toString();
        if (STEP) return List.of(block(4),block(5),block(6),world.getBlockAt(6,Y-1,Z),block(7),block(8))
            .stream().map(b->b.getBlockData().getAsString()).toList().toString();
        return java.util.stream.IntStream.rangeClosed(4,8).mapToObj(x -> block(x).getBlockData().getAsString()).toList().toString();
    }
    private int droppedTorches() {
        return world.getNearbyEntities(new org.bukkit.util.BoundingBox(2,Y-1,3,11,Y+4,8)).stream()
            .filter(org.bukkit.entity.Item.class::isInstance).map(org.bukkit.entity.Item.class::cast)
            .filter(item -> item.getItemStack().getType()==WASHED).mapToInt(item -> item.getItemStack().getAmount()).sum();
    }
    private Block block(int x) { return world.getBlockAt(x,CASCADE && x>8 ? Y-2 : STEP && x>6 ? Y-1 : Y,Z); }
    private void step(Runnable step) {
        try { step.run(); } catch(Throwable error) {
            getLogger().log(java.util.logging.Level.SEVERE,"CP_PARITY_BASELINE_FAILED",error);
            Bukkit.shutdown();
        }
    }
    private static void require(boolean ok,String message) { if (!ok) throw new IllegalStateException(message); }
}

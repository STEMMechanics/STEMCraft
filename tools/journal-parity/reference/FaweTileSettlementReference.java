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
import dev.stemcraft.integration.worldedit.WorldEditTileSnapshot;
import org.bukkit.event.*;
import java.lang.reflect.*;
import java.sql.*;
import java.time.Instant;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Banner;
import org.bukkit.block.banner.Pattern;
import org.bukkit.block.banner.PatternType;
import org.bukkit.plugin.java.JavaPlugin;
import net.kyori.adventure.text.Component;
import java.util.*;
import java.util.concurrent.*;
public final class FaweTileSettlementReference extends JavaPlugin {
    private volatile Throwable writeError;
    private volatile boolean editorFinished;
    private WorldJournal journal;
    private JournalStore store;
    private Connection data;
    private Instant since;
    private byte[] original;
    private byte[] neighbor;
    private final List<String> messages=new ArrayList<>();
    private World world;
    private int y;
    private int attempts;
    private static final boolean VERIFY=Boolean.getBoolean("stem.verify.tile.settlement");
    private boolean armed;
    private boolean injected;
    private final java.nio.file.Path evidenceFile=java.nio.file.Path.of("tile-evidence.properties");
    @Override public void onEnable() { Bukkit.getScheduler().runTaskLater(this,()->check(this::seed),40); }
    private void seed() throws Exception {
        world=Bukkit.getWorlds().getFirst();
        y=world.getMinHeight()+12;
        world.getChunkAt(2,2).addPluginChunkTicket(this);
        data=new org.sqlite.JDBC().connect("jdbc:sqlite:tile-restart-audit.sqlite",new Properties());
        data.setAutoCommit(false);
        var config=proxy(ConfigFile.class,(m,a) -> switch(m.getName()) {
            case "get" -> List.of(world.getName());
            case "getBoolean" -> a[1]; case "getInt" -> a[1]; default -> null;
        });
        var worlds=proxy(WorldService.class,(m,a) -> proxy(m.getReturnType(),(name,values) -> false));
        var api=proxy(STEMCraftAPI.class,(m,a) -> switch(m.getName()) {
            case "config" -> proxy(ConfigService.class,(method,values) -> config);
            case "worlds" -> worlds;
            case "database" -> proxy(DatabaseService.class,(method,values) -> {
                try {
                    ((DatabaseTransaction)values[0]).execute(data);
                    if (armed && !injected && count("journal-rollback")>0) {
                        data.rollback(); injected=true; return false;
                    }
                    data.commit(); return true;
                } catch(SQLException failure) {
                    data.rollback(); getLogger().log(java.util.logging.Level.SEVERE,"Fixture transaction failed",failure); return false;
                }
            });
            case "tasks" -> proxy(TaskService.class,(method,values) -> {
                if (method.getName().equals("runLater")) Bukkit.getScheduler().runTaskLater(this,(Runnable)values[1],(long)values[0]); return null;
            });
            case "events" -> proxy(EventService.class,(method,values) -> {
                Listener listener=new Listener(){};
                Bukkit.getPluginManager().registerEvent((Class)values[0],listener,(EventPriority)values[2],
                    (l,e) -> ((EventHandler)values[1]).handle(e),this,(boolean)values[3]);
                return listener;
            });
            case "messages" -> proxy(MessageService.class,(method,values) -> {
                getLogger().info("Journal "+method.getName()+": "+Arrays.toString(values)); return null;
            });
            default -> null;
        });
        journal=new WorldJournal(api); journal.start(); store=new JournalStore(api);
        if (VERIFY) { verifyRestart(); return; }
        banner(35,DyeColor.BLUE,false);
        banner(36,DyeColor.GREEN,true);
        banner(38,DyeColor.ORANGE,true);
        neighbor=tile(36);
        since=Instant.now();
        original=WorldEditTileSnapshot.typedTileState((Banner)world.getBlockAt(35,y,35).getState()).orElseThrow();
        var editWorld=BukkitAdapter.adapt(world);
        var shape=editWorld.getFullBlock(BlockVector3.at(38,y,35));
        getLogger().info("SMOKE_TAG "+shape.getNbtData());
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            try (var edit=WorldEdit.getInstance().newEditSessionBuilder().world(editWorld).fastMode(true).build()) {
                edit.setBlock(BlockVector3.at(35,y,35),shape);
                edit.flushSession();
            } catch (Throwable error) { writeError=error; }
            editorFinished=true;
        });
        later();
    }
    private void banner(int x,DyeColor color,boolean extra) {
        world.getBlockAt(x,y-1,35).setType(Material.STONE,false);
        var block=world.getBlockAt(x,y,35);
        if (Boolean.getBoolean("stem.fawe.wall-banner")) {
            world.getBlockAt(x,y,36).setType(Material.STONE,false);
            block.setBlockData(Bukkit.createBlockData("minecraft:white_wall_banner[facing=north]"),false);
        } else block.setType(Material.WHITE_BANNER,false);
        var banner=(Banner)block.getState();
        banner.addPattern(new Pattern(color,PatternType.STRIPE_CENTER));
        if (extra) banner.addPattern(new Pattern(DyeColor.BLACK,PatternType.CREEPER));
        if (!banner.update(true,false)) throw new AssertionError("seed banner");
    }
    private void later() { Bukkit.getScheduler().runTaskLater(this,()->check(this::finish),20); }
    private void finish() throws Exception {
        if (writeError!=null) throw new AssertionError("FAWE write failed",writeError);
        if (!editorFinished && attempts++<15) { later(); return; }
        journal.flush();
        var history=store.find(new JournalStore.Filter(world.getUID(),since.toEpochMilli(),null,null,null,35,y,35),0,10);
        if (history.isEmpty() && attempts++<15) { later(); return; }
        check(Arrays.equals(neighbor,WorldEditTileSnapshot.typedTileState(
            world.getBlockAt(36,y,35).getState()).orElseThrow()),"FAWE modified neighbouring banner");
        check(store.find(new JournalStore.Filter(world.getUID(),since.toEpochMilli(),null,null,null,36,y,35),0,10)
            .isEmpty(),"Unchanged neighbouring banner was journaled");
        check(history.size()==1, "Unexpected FAWE history: "+history);
        var row=history.getFirst();
        check(row.action().equals("fawe") && row.change().reversible()
            && Arrays.equals(row.change().beforeItems(),original) && row.change().afterItems()!=null,
            "Missing typed journal snapshots: "+row);
        var block=world.getBlockAt(35,y,35);
        byte[] pasted=WorldEditTileSnapshot.typedTileState((Banner)block.getState()).orElseThrow();
        check(Arrays.equals(row.change().afterItems(),pasted), "Persisted after-state does not match actual banner");
        getLogger().info("STEM_FAWE_BANNER_JOURNAL_OPERATION "+row.operation());
        execute("audit","rollback","since:"+since,"operation:"+row.operation(),"world:"+world.getName());
        check(messages.stream().anyMatch(s -> s.contains("Journal preview: 1 block positions to restore; 0 skipped.")),messages.toString());
        check(Arrays.equals(pasted,WorldEditTileSnapshot.typedTileState((Banner)block.getState()).orElseThrow()),"Preview mutated the banner");
        if (messages.stream().anyMatch(s -> s.contains("External edits are pending or recently observed")) && attempts++<15) { later(); return; }
        armed=true;
        execute("audit","confirm","world:"+world.getName());
        armed=false;
        var recovery=store.recovery(world.getUID());
        check(injected && recovery!=null && Arrays.equals(original,tile(35)) && Arrays.equals(neighbor,tile(36)),messages.toString());
        var evidence=new Properties();
        evidence.setProperty("intent",recovery.id().toString());
        evidence.setProperty("target",Base64.getEncoder().encodeToString(original));
        evidence.setProperty("neighbour",Base64.getEncoder().encodeToString(neighbor));
        try(var out=java.nio.file.Files.newOutputStream(evidenceFile)) { evidence.store(out,"Exact tile evidence"); }
        getLogger().info("STEM_TILE_SETTLEMENT_SEEDED");
        if (Boolean.getBoolean("stem.test.abrupt.process.exit")) Runtime.getRuntime().halt(91);
        Bukkit.shutdown();
    }

    private byte[] tile(int x) {
        return WorldEditTileSnapshot.typedTileState(world.getBlockAt(x,y,35).getState()).orElseThrow();
    }
    private void verifyRestart() throws Exception {
        var before=new Properties();
        try(var in=java.nio.file.Files.newInputStream(evidenceFile)) { before.load(in); }
        var recovery=store.recovery(world.getUID());
        check(recovery!=null && recovery.id().toString().equals(before.getProperty("intent")),"Missing original SQLite lock.");
        var original=Base64.getDecoder().decode(before.getProperty("target"));
        var neighbour=Base64.getDecoder().decode(before.getProperty("neighbour"));
        check(Arrays.equals(original,tile(35)) && Arrays.equals(neighbour,tile(36)),"Paper did not reload the saved tiles.");
        execute("audit","recovery-preview","world:"+world.getName());
        String stale=token();
        var sample=(Banner)world.getBlockAt(35,y,35).getState();
        var originalPatterns=List.copyOf(sample.getPatterns());
        sample.addPattern(new Pattern(DyeColor.RED,PatternType.STRIPE_CENTER));
        check(sample.update(false,false),"Could not simulate tile edit after preview.");
        var changed=tile(35);
        execute("audit","recovery-confirm","world:"+world.getName(),stale);
        check(store.recovery(world.getUID())!=null && Arrays.equals(changed,tile(35)),"Stale confirmation changed the tile or lock.");
        sample=(Banner)world.getBlockAt(35,y,35).getState();
        sample.setPatterns(originalPatterns);
        check(sample.update(false,false),"Could not restore fixture's recorded result.");
        execute("audit","recovery-preview","world:"+world.getName());
        execute("audit","recovery-confirm","world:"+world.getName(),token());
        check(store.recovery(world.getUID())==null && count("journal-rollback")==1 && count("journal-tile-reconciled")==1,
            "Could not reconcile the existing outcome exactly once: "+messages);
        check(Arrays.equals(original,tile(35)) && Arrays.equals(neighbour,tile(36)),"Reconciliation modified tile data.");
        data.commit();
        getLogger().info("STEM_TILE_SETTLEMENT_RESTART_PASS");
        Bukkit.shutdown();
    }
    private String token() {
        var line=messages.stream().filter(s->s.contains("preview:")).reduce((a,b)->b).orElseThrow(
            ()->new IllegalStateException(messages.toString()));
        return line.substring(line.lastIndexOf("preview:"));
    }
    private int count(String action) throws SQLException {
        try(var q=data.prepareStatement("SELECT count(*) FROM world_journal_operations WHERE action=?")) {
            q.setString(1,action);
            try(var rows=q.executeQuery()) { return rows.next()?rows.getInt(1):0; }
        }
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
    private void check(Checked act) {
        try { act.run(); } catch(Throwable e) { getLogger().log(java.util.logging.Level.SEVERE,"STEM_TILE_SETTLEMENT_NATIVE_FAILED",e); Bukkit.shutdown(); }
    }
    private static void check(boolean ok,String detail) { if(!ok) throw new IllegalStateException(detail); }
    interface Answer { Object call(Method m,Object[] a) throws Throwable; }
    interface Checked { void run() throws Exception; }
    private static <T> T proxy(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a) -> answer.call(m,a)));
    }
}

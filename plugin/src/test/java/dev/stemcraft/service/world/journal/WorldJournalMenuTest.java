package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.command.CommandContext;
import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.database.DatabaseTransaction;
import dev.stemcraft.api.service.config.ConfigService;
import dev.stemcraft.api.service.database.DatabaseService;
import dev.stemcraft.api.service.event.EventService;
import dev.stemcraft.api.service.task.TaskService;
import dev.stemcraft.api.service.world.WorldService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;
import org.bukkit.util.BoundingBox;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorldJournalMenuTest {
    @ParameterizedTest
    @ValueSource(booleans={false,true})
    void radiusKeepsOriginalCenterAndConfirmLinksCannotApplyReplacementPreview(boolean restart) throws Exception {
        try (var db=DriverManager.getConnection("jdbc:sqlite::memory:"); var bukkit=mockStatic(Bukkit.class)) {
            var world=mock(World.class);
            UUID id=UUID.randomUUID();
            when(world.getUID()).thenReturn(id);
            when(world.getName()).thenReturn("survival");
            when(world.getMinHeight()).thenReturn(-64);
            when(world.getMaxHeight()).thenReturn(320);
            when(world.isChunkLoaded(anyInt(),anyInt())).thenReturn(true);
            when(world.getNearbyEntities(any(BoundingBox.class))).thenReturn(List.of());
            var terrain=new HashMap<List<Integer>,Material>();
            for (int x:List.of(1,2,3,20)) terrain.put(List.of(x,64,0),Material.STONE);
            when(world.getBlockAt(anyInt(),anyInt(),anyInt())).thenAnswer(call -> block(terrain,
                List.of(call.getArgument(0),call.getArgument(1),call.getArgument(2))));
            bukkit.when(Bukkit::getWorlds).thenReturn(List.of(world));
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            bukkit.when(Bukkit::getPluginManager).thenReturn(mock(PluginManager.class));
            bukkit.when(() -> Bukkit.getWorld("survival")).thenReturn(world);

            var api=mock(STEMCraftAPI.class);
            var configs=mock(ConfigService.class);
            var config=mock(ConfigFile.class);
            when(api.config()).thenReturn(configs);
            when(configs.load("config.yml")).thenReturn(config);
            when(config.getBoolean("world-journal.enabled",true)).thenReturn(true);
            when(config.getBoolean("world-journal.rollback-enabled",true)).thenReturn(true);
            when(config.get("world-journal.worlds")).thenReturn(List.of("survival"));
            var database=mock(DatabaseService.class);
            when(api.database()).thenReturn(database);
            when(database.transaction(any())).thenAnswer(call -> {
                call.<DatabaseTransaction>getArgument(0).execute(db);
                return true;
            });
            when(api.events()).thenReturn(mock(EventService.class));
            when(api.tasks()).thenReturn(mock(TaskService.class));
            when(api.worlds()).thenReturn(mock(WorldService.class,RETURNS_DEEP_STUBS));
            var journal=new WorldJournal(api);
            journal.start();
            var store=new JournalStore(api);
            long stamp=Instant.now().minusSeconds(restart ? 86400 : 0).toEpochMilli();
            store.appendBatch(List.of(op(id,stamp,1),op(id,stamp,2,3),op(id,stamp,20)));

            if (restart) {
                journal.stop();
                journal=new WorldJournal(api);
                journal.start();
            }

            Player player=mock(Player.class);
            when(player.getWorld()).thenReturn(world);
            when(player.getUniqueId()).thenReturn(UUID.randomUUID());
            when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
            var components=new ArrayList<Component>();
            doAnswer(call -> { components.add(call.getArgument(0)); return null; }).when(player).sendMessage(any(Component.class));
            var lookup=command(player,"audit","lookup");
            journal.execute(lookup);
            assertTrue(components.stream().flatMap(WorldJournalMenuTest::clicks)
                .anyMatch(url -> url.equals("/world audit lookup world:survival operation:1")));
            assertTrue(components.stream().flatMap(WorldJournalMenuTest::clicks)
                .anyMatch(url -> url.startsWith("/world audit rollback since:") && url.endsWith("operation:1")));

            String since="since:"+Instant.ofEpochMilli(stamp);
            when(player.getLocation()).thenReturn(new Location(world,0,64,0));
            String first=preview(journal,player,components,since);
            when(player.getLocation()).thenReturn(new Location(world,20,64,0));
            String second=preview(journal,player,components,since);
            assertNotEquals(first,second);

            var stale=command(player,confirmArgs(first));
            journal.execute(stale);
            verify(stale).error("That confirm link is stale. Use the latest preview.");
            assertEquals(Material.STONE,terrain.get(List.of(20,64,0)));

            when(player.getLocation()).thenReturn(new Location(world,0,64,0));
            journal.execute(command(player,confirmArgs(second)));
            assertEquals(Material.AIR,terrain.get(List.of(20,64,0)));
            assertEquals(Material.STONE,terrain.get(List.of(1,64,0)));

            String third=preview(journal,player,components,since);
            when(player.getLocation()).thenReturn(new Location(world,20,64,0));
            journal.execute(command(player,confirmArgs(third)));
            assertEquals(Material.AIR,terrain.get(List.of(1,64,0)));
            assertEquals(Material.STONE,terrain.get(List.of(2,64,0)));
            assertEquals(Material.STONE,terrain.get(List.of(3,64,0)));
        }
    }

    private static String preview(WorldJournal journal,Player player,List<Component> components,String since) {
        components.clear();
        journal.execute(command(player,"audit","rollback",since,"radius:2"));
        return components.stream().flatMap(WorldJournalMenuTest::clicks)
            .filter(link -> link.startsWith("/world audit confirm ")).findFirst().orElseThrow();
    }

    private static String[] confirmArgs(String link) { return link.substring("/world ".length()).split(" "); }

    private static Stream<String> clicks(Component c) {
        var own=c.clickEvent();
        return Stream.concat(own!=null && own.payload() instanceof ClickEvent.Payload.Text text ? Stream.of(text.value()) : Stream.empty(),c.children().stream().flatMap(WorldJournalMenuTest::clicks));
    }

    private static CommandContext command(Player player,String... args) {
        var ctx=mock(CommandContext.class);
        when(ctx.isPlayer()).thenReturn(true);
        when(ctx.getSender()).thenReturn(player);
        when(ctx.getSenderName()).thenReturn("Tester");
        when(ctx.hasPermission(anyString())).thenReturn(true);
        when(ctx.numArgs()).thenReturn(args.length);
        when(ctx.getArg(anyInt(),anyString())).thenAnswer(call -> {
            int index=call.getArgument(0);
            return index<args.length ? args[index] : call.getArgument(1);
        });
        return ctx;
    }

    private static JournalStore.PendingOperation op(UUID world,long stamp,Integer... xs) {
        return new JournalStore.PendingOperation(world,stamp,"Tester",UUID.randomUUID(),"SURVIVAL","place",
            Arrays.stream(xs).map(x -> new JournalStore.Change(x,64,0,"minecraft:air","minecraft:stone",null,null,true)).toList());
    }

    private static Block block(Map<List<Integer>,Material> terrain,List<Integer> key) {
        Block b=mock(Block.class);
        BlockState state=mock(BlockState.class);
        BlockData data=mock(BlockData.class);
        when(b.getState()).thenReturn(state);
        when(state.getBlockData()).thenReturn(data);
        when(b.getType()).thenAnswer(call -> terrain.getOrDefault(key,Material.AIR));
        when(data.getAsString()).thenAnswer(call -> b.getType().getKey().toString());
        doAnswer(call -> { terrain.put(key,call.getArgument(0)); return null; }).when(b).setType(any(Material.class),eq(false));
        return b;
    }
}

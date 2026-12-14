package dev.stemcraft.service.world.trim;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.command.CommandContext;
import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.service.config.ConfigService;
import dev.stemcraft.api.service.world.WorldService;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.atomic.AtomicBoolean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorldTrimCommandTest {
    @TempDir Path temporary;

    @Test void trimMenuDefaultsToStandingWorldAndShowsRecordingAndVisitLinks() throws Exception {
        var f = fixture(false);
        var ctx = invocation();
        var player = mock(Player.class);
        var world = mock(World.class);
        when(ctx.isPlayer()).thenReturn(true);
        when(ctx.isConsole()).thenReturn(false);
        when(ctx.getSender()).thenReturn(player);
        when(player.getWorld()).thenReturn(world);
        when(world.getName()).thenReturn("survival");
        when(f.tracker().status("survival")).thenReturn("on (default)");
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            bukkit.when(Bukkit::getWorlds).thenReturn(List.of());
            f.command().execute(ctx);
        }
        var lines = org.mockito.ArgumentCaptor.forClass(net.kyori.adventure.text.Component.class);
        verify(player, times(7)).sendMessage(lines.capture());
        var rows = lines.getAllValues();
        assertEquals(net.kyori.adventure.text.event.ClickEvent.runCommand("/world trim disable world:survival"),
            rows.get(1).children().getFirst().clickEvent());
        assertEquals(net.kyori.adventure.text.event.ClickEvent.runCommand("/world trim list seen world:survival"),
            rows.get(3).children().getFirst().clickEvent());
        verify(f.worlds(), never()).unloadWorld(anyString(), anyBoolean());
    }

    @Test void recordingSwitchesRequirePermissionAndAnExplicitConsoleWorld() throws Exception {
        var f = fixture(false);
        var denied = invocation("disable","world:survival");
        when(denied.hasPermission("stemcraft.command.world.trim")).thenReturn(false);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            f.command().execute(denied);
            f.command().execute(invocation("enable","world:unknown"));
            f.command().execute(invocation("enable"));
            f.command().execute(invocation("world:survival","world:survival","disable"));
            verifyNoInteractions(f.tracker());

            f.command().execute(invocation("disable","world:survival"));
            f.command().execute(invocation("world:survival","enable"));
            verify(f.tracker()).setWorldOverride("survival", false);
            verify(f.tracker()).setWorldOverride("survival", true);
            verify(f.tracker(), never()).forgetTrimmed(any(), anyCollection());
            assertArrayEquals(f.original(), Files.readAllBytes(f.region()));
        }
    }

    @Test void keepAndUnkeepAllowStandingAndExplicitCoordinatesButNotCrossWorldGuessing() throws Exception {
        var f = fixture(false);
        var player = mock(Player.class);
        var world = mock(World.class);
        var ctx = invocation("keep");
        when(ctx.getSender()).thenReturn(player);
        when(ctx.isPlayer()).thenReturn(true);
        when(ctx.isConsole()).thenReturn(false);
        when(player.getWorld()).thenReturn(world);
        when(world.getName()).thenReturn("survival");
        when(world.getUID()).thenReturn(f.uuid());
        when(player.getLocation()).thenReturn(new Location(world,-0.5,70,32));
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            bukkit.when(() -> Bukkit.getWorld("survival")).thenReturn(world);
            f.command().execute(ctx);
            verify(f.tracker()).protect(f.uuid(),-1,2,true);
            f.command().execute(invocation("unkeep","12","world:survival","-8"));
            verify(f.tracker()).protect(f.uuid(),12,-8,false);
            var other = invocation("keep","world:survival");
            var hub = mock(World.class);
            when(other.getSender()).thenReturn(player);
            when(other.isPlayer()).thenReturn(true);
            when(other.isConsole()).thenReturn(false);
            when(player.getWorld()).thenReturn(hub);
            when(hub.getName()).thenReturn("hub");
            f.command().execute(other);
            verify(other).error(contains("Give chunk X Z"));
            verify(f.tracker(),times(2)).protect(any(),anyInt(),anyInt(),anyBoolean());
        }
    }

    @Test void oldConfirmationButtonCannotRemoveOrConfirmReplacementPreview() throws Exception {
        var f = fixture(true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            bukkit.when(Bukkit::getWorlds).thenReturn(List.of());
            f.command().execute(command());
            var stale = invocation("confirm","preview:" + UUID.randomUUID(),"world:survival");
            f.command().execute(stale);
            verify(stale).warn(contains("earlier preview"));
            assertArrayEquals(f.original(),Files.readAllBytes(f.region()));

            f.command().execute(command("confirm"));
            assertEquals(0,ByteBuffer.wrap(Files.readAllBytes(f.region())).getInt(4));
        }
    }

    @Test void oldWorldFirstSyntaxNoLongerExecutesTrim() throws Exception {
        var f = fixture(true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            var old = invocation("survival","modified","12mo");
            f.command().execute(old);
            verify(old).error(contains("Specify a world"));
            verifyNoInteractions(f.tracker());
        }
    }

    @Test void emptyPreviewIsOneLineAndDoesNotChangeWorldFiles() throws Exception {
        var f = fixture(false);
        when(f.tracker().entries(f.uuid())).thenReturn(List.of(new ChunkEditTracker.Entry(1, 0, 0, true)));
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            bukkit.when(Bukkit::getWorlds).thenReturn(List.of());
            var ctx = command();
            f.command().execute(ctx);
            verify(ctx).info("Trim preview for survival: 0 chunks to trim; 1 recent or marked Keep.");
            verify(ctx, times(1)).info(anyString());
            assertArrayEquals(f.original(), Files.readAllBytes(f.region()));
        }
    }

    @Test void configuredPreviewAndConfirmationPreserveUnknownChunksAndBackUpExactlyWhatWasTrimmed() throws Exception {
        var fixture = fixture(true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            bukkit.when(Bukkit::getWorlds).thenReturn(List.of());
            fixture.command().execute(command("confirm"));
            assertArrayEquals(fixture.original(),Files.readAllBytes(fixture.region()));
            verify(fixture.tracker(),never()).forgetTrimmed(any(),anyCollection());

            fixture.command().execute(command());
            assertArrayEquals(fixture.original(),Files.readAllBytes(fixture.region()));
            when(fixture.tracker().entries(fixture.uuid())).thenReturn(List.of(
                new ChunkEditTracker.Entry(1,0,Instant.parse("2027-02-01T00:00:00Z").toEpochMilli(),false)));
            fixture.command().execute(command("confirm")); // Refuse a stale/revised decision.
            assertArrayEquals(fixture.original(),Files.readAllBytes(fixture.region()));

            when(fixture.tracker().entries(fixture.uuid())).thenReturn(fixture.eligible());
            fixture.command().execute(command());
            fixture.command().execute(command("confirm"));
            var rewritten = ByteBuffer.wrap(Files.readAllBytes(fixture.region()));
            assertNotEquals(0,rewritten.getInt(0)); // unknown: always retain
            assertEquals(0,rewritten.getInt(4));
            verify(fixture.tracker()).forgetTrimmed(fixture.uuid(),List.of(new ChunkEditTracker.Chunk(1,0)));
            try (var backups = Files.list(temporary.resolve("plugin/chunk-trim/backups"))) {
                Path backup = backups.findFirst().orElseThrow();
                assertArrayEquals(fixture.original(),Files.readAllBytes(backup.resolve("region/r.0.0.mca")));
            }
        }
    }

    @Test void explicitModeWarnsBeforeTrimmingUnknownAndRequiresFreshPreviewAfterAVisit() throws Exception {
        var f = fixture(true);
        when(f.tracker().entries(f.uuid())).thenReturn(List.of(new ChunkEditTracker.Entry(1,0,0,true)));
        // Without the square buffer, the first slot is outside the manually protected second slot.
        var config = f.commandSettings();
        when(config.getInt("world-trim.buffer-chunks",ChunkTrimPolicy.DEFAULT_BUFFER_CHUNKS)).thenReturn(0);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            bukkit.when(Bukkit::getWorlds).thenReturn(List.of());

            var first = invocation("preview","seen","world:survival","forever");
            f.command().execute(first);
            verify(first).warn(contains("1 are in this batch"));
            assertArrayEquals(f.original(),Files.readAllBytes(f.region()));

            when(f.tracker().entries(f.uuid())).thenReturn(List.of(new ChunkEditTracker.Entry(1,0,0,true),
                new ChunkEditTracker.Entry(0,0,0,1L,false)));
            f.command().execute(command("confirm"));
            assertArrayEquals(f.original(),Files.readAllBytes(f.region()));

            var modified = invocation("world:survival","preview","modified","forever");
            f.command().execute(modified);
            f.command().execute(command("confirm"));
            var result = ByteBuffer.wrap(Files.readAllBytes(f.region()));
            assertEquals(0,result.getInt(0));
            assertNotEquals(0,result.getInt(4));
        }
    }

    @Test void defaultOffAndLoadedWorldNeverMutateFiles() throws Exception {
        var fixture = fixture(false);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            bukkit.when(Bukkit::getWorlds).thenReturn(List.of());
            fixture.command().execute(command());
            fixture.command().execute(command("confirm"));
            assertFalse(Files.exists(temporary.resolve("plugin/chunk-trim/backups")));

            var live = live(fixture);
            stubBukkit(bukkit,fixture,live);
            var preview = command();
            fixture.command().execute(preview);
            verify(preview).info("Preview only: deletion is disabled in world-trim.enabled.");
            fixture.command().execute(command("confirm"));
            verifyNoInteractions(live.player());
            verify(fixture.worlds(),never()).unloadWorld(anyString(),anyBoolean());
            verify(fixture.tracker(),never()).forgetTrimmed(any(),anyCollection());
            assertArrayEquals(fixture.original(),Files.readAllBytes(fixture.region()));
        }
    }

    @Test void livePreviewDoesNotEvictOrWriteAndConfirmationSavesUnloadsTrimsAndReloads() throws Exception {
        var f = fixture(true);
        var live = live(f);
        try (var bukkit = mockStatic(Bukkit.class);
             var channel = FileChannel.open(f.region().getParent().getParent().resolve("session.lock"),StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            stubBukkit(bukkit,f,live);
            var preview = command();
            f.command().execute(preview);
            verify(preview).warn(contains("moves anyone"));
            verifyNoInteractions(live.player());
            verify(f.worlds(),never()).unloadWorld(anyString(),anyBoolean());
            assertArrayEquals(f.original(),Files.readAllBytes(f.region()));

            when(live.player().teleport(live.spawn())).thenAnswer(call -> {
                when(live.player().getWorld()).thenReturn(live.primary());
                when(live.target().getPlayers()).thenReturn(List.of());
                return true;
            });
            when(f.worlds().unloadWorld("survival",true)).thenAnswer(call -> {
                assertArrayEquals(f.original(),Files.readAllBytes(f.region()));
                // Saving may alter unrelated data and write new timestamps; the selected slots are unchanged.
                byte[] saved = f.original().clone();
                ByteBuffer.wrap(saved).putInt(4096+4,42);
                Files.write(f.region(),saved);
                lock.release();
                live.loaded().set(false);
                return true;
            });
            when(f.worlds().loadWorld("survival")).thenAnswer(call -> {
                // The approved chunk has been removed, the other chunk is untouched, and the lock is released.
                var result = ByteBuffer.wrap(Files.readAllBytes(f.region()));
                assertNotEquals(0,result.getInt(0));
                assertEquals(0,result.getInt(4));
                try (var unlocked = channel.tryLock()) { assertNotNull(unlocked); }
                return live.target();
            });

            var confirm = command("confirm");
            f.command().execute(confirm);
            var ordered = inOrder(live.player(),f.worlds(),f.tracker());
            ordered.verify(live.player()).teleport(live.spawn());
            ordered.verify(f.worlds()).unloadWorld("survival",true);
            ordered.verify(f.tracker()).forgetTrimmed(f.uuid(),List.of(new ChunkEditTracker.Chunk(1,0)));
            ordered.verify(f.worlds()).loadWorld("survival");
            verify(confirm).info("survival is loaded again.");
            try (var backups = Files.list(temporary.resolve("plugin/chunk-trim/backups"))) {
                byte[] backup = Files.readAllBytes(backups.findFirst().orElseThrow().resolve("region/r.0.0.mca"));
                assertEquals(42,ByteBuffer.wrap(backup).getInt(4096+4));
            }
        }
    }

    @Test void rejectedTeleportDoesNotUnloadOrTouchRegionFiles() throws Exception {
        var f = fixture(true);
        var live = live(f);
        try (var bukkit = mockStatic(Bukkit.class)) {
            stubBukkit(bukkit,f,live);
            f.command().execute(command());
            var confirm = command("confirm");
            f.command().execute(confirm);
            verify(confirm).error(contains("Could not move Alex"));
            verify(f.worlds(),never()).unloadWorld(anyString(),anyBoolean());
            assertArrayEquals(f.original(),Files.readAllBytes(f.region()));
        }
    }

    @Test void refusesPrimaryWorldBeforeMovingPlayers() throws Exception {
        var f = fixture(true);
        var live = live(f);
        try (var bukkit = mockStatic(Bukkit.class)) {
            stubBukkit(bukkit,f,live);
            bukkit.when(Bukkit::getWorlds).thenReturn(List.of(live.target(),live.primary()));
            f.command().execute(command());
            var confirm = command("confirm");
            f.command().execute(confirm);
            verify(confirm).error(contains("cannot unload its primary world"));
            verifyNoInteractions(live.player());
            verify(f.worlds(),never()).unloadWorld(anyString(),anyBoolean());
        }
    }

    @Test void refusedUnloadOrWorldTicksNeverReachDiskReplacement() throws Exception {
        var f = fixture(true);
        var live = live(f);
        when(live.target().getPlayers()).thenReturn(List.of());
        try (var bukkit = mockStatic(Bukkit.class)) {
            stubBukkit(bukkit,f,live);
            bukkit.when(Bukkit::isTickingWorlds).thenReturn(true);
            f.command().execute(command());
            var ticking = command("confirm");
            f.command().execute(ticking);
            verify(ticking).error(contains("ticking worlds"));
            verify(f.worlds(),never()).unloadWorld(anyString(),anyBoolean());
            bukkit.when(Bukkit::isTickingWorlds).thenReturn(false);
            f.command().execute(command());
            var refused = command("confirm");
            f.command().execute(refused);
            verify(refused).error(contains("refused to save and unload"));
            verify(f.worlds()).unloadWorld("survival",true);
            verify(f.worlds(),never()).loadWorld(anyString());
            assertArrayEquals(f.original(),Files.readAllBytes(f.region()));
        }
    }

    @Test void changedCandidateDuringSaveRefusesTrimAndReloads() throws Exception {
        var f = fixture(true);
        var live = live(f);
        when(live.target().getPlayers()).thenReturn(List.of());
        try (var bukkit = mockStatic(Bukkit.class)) {
            stubBukkit(bukkit,f,live);
            when(f.worlds().unloadWorld("survival",true)).thenAnswer(call -> {
                live.loaded().set(false);
                when(f.tracker().entries(f.uuid())).thenReturn(List.of(
                    new ChunkEditTracker.Entry(1,0,Instant.parse("2027-02-01T00:00:00Z").toEpochMilli(),false)));
                return true;
            });
            when(f.worlds().loadWorld("survival")).thenReturn(live.target());
            f.command().execute(command());
            var confirm = command("confirm");
            f.command().execute(confirm);
            verify(confirm).warn(contains("candidate list changed"));
            verify(f.worlds()).loadWorld("survival");
            verify(f.tracker(),never()).forgetTrimmed(any(),anyCollection());
            assertArrayEquals(f.original(),Files.readAllBytes(f.region()));
        }
    }

    @Test void failedReplacementDoesNotAutomaticallyReloadWorld() throws Exception {
        var f = fixture(true);
        var live = live(f);
        when(live.target().getPlayers()).thenReturn(List.of());
        try (var bukkit = mockStatic(Bukkit.class)) {
            stubBukkit(bukkit,f,live);
            when(f.worlds().unloadWorld("survival",true)).thenAnswer(call -> {
                live.loaded().set(false);
                return true;
            });
            doThrow(new IllegalStateException("test storage error")).when(f.tracker()).forgetTrimmed(any(),anyCollection());
            f.command().execute(command());
            var confirm = command("confirm");
            f.command().execute(confirm);
            verify(confirm).warn(contains("was left unloaded"));
            verify(confirm).error(contains("Backup directory:"));
            verify(f.worlds(),never()).loadWorld(anyString());
            assertArrayEquals(f.original(),Files.readAllBytes(f.region()));
        }
    }

    private record Live(World target,World primary,Player player,Location spawn,AtomicBoolean loaded) {}

    private Live live(Fixture f) {
        var primary = mock(World.class);
        var target = mock(World.class);
        var player = mock(Player.class);
        var spawn = new Location(primary,1,64,1);
        when(primary.getWorldPath()).thenReturn(temporary.resolve("world"));
        when(primary.getSpawnLocation()).thenReturn(spawn);
        when(target.getUID()).thenReturn(f.uuid());
        when(target.getWorldPath()).thenReturn(f.region().getParent().getParent());
        when(target.getPlayers()).thenReturn(List.of(player));
        when(player.getWorld()).thenReturn(target);
        when(player.getName()).thenReturn("Alex");
        when(f.worlds().getDefaultWorld()).thenReturn(primary);
        return new Live(target,primary,player,spawn,new AtomicBoolean(true));
    }

    private static void stubBukkit(MockedStatic<Bukkit> bukkit, Fixture f, Live live) {
        bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
        bukkit.when(Bukkit::getWorlds).thenAnswer(call -> live.loaded().get()
            ? List.of(live.primary(),live.target()) : List.of(live.primary()));
        bukkit.when(() -> Bukkit.getWorld("survival")).thenAnswer(call -> live.loaded().get() ? live.target() : null);
        bukkit.when(() -> Bukkit.getWorld(f.uuid())).thenAnswer(call -> live.loaded().get() ? live.target() : null);
    }

    private record Fixture(WorldTrimCommand command,WorldService worlds,ChunkEditTracker tracker,ConfigFile commandSettings,UUID uuid,Path region,byte[] original,
                           List<ChunkEditTracker.Entry> eligible) {}

    private Fixture fixture(boolean enabled) throws Exception {
        final int sector = 4096;
        Path world = Files.createDirectory(temporary.resolve("survival"));
        Files.createFile(world.resolve("level.dat"));
        Files.createFile(world.resolve("session.lock"));
        UUID uuid = UUID.randomUUID();
        Files.write(world.resolve("uid.dat"),ByteBuffer.allocate(16)
            .putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits()).array());
        byte[] bytes = ByteBuffer.allocate(4*sector)
            .putInt(0,(2<<8)|1).putInt(4,(3<<8)|1)
            .putInt(2*sector,2).put(2*sector+4,(byte)3)
            .putInt(3*sector,2).put(3*sector+4,(byte)3).array();
        Path region = Files.createDirectory(world.resolve("region")).resolve("r.0.0.mca");
        Files.write(region,bytes);

        var api = mock(STEMCraftAPI.class,RETURNS_DEEP_STUBS);
        var configService = mock(ConfigService.class);
        var config = mock(ConfigFile.class);
        when(api.config()).thenReturn(configService);
        when(configService.load("config.yml")).thenReturn(config);
        when(config.getBoolean("world-trim.enabled",false)).thenReturn(enabled);
        when(config.getInt("world-trim.age-months",12)).thenReturn(12);
        when(config.getInt("world-trim.buffer-chunks",3)).thenReturn(3);
        when(config.getInt("world-trim.max-chunks",64)).thenReturn(64);
        var worlds = mock(WorldService.class);
        when(worlds.listWorlds()).thenReturn(List.of("survival"));
        when(worlds.getWorldFolder("survival")).thenReturn(world);
        var tracker = mock(ChunkEditTracker.class);
        when(tracker.tracks("survival")).thenReturn(true);
        var eligible = List.of(new ChunkEditTracker.Entry(1,0,Instant.parse("2025-01-01T00:00:00Z").toEpochMilli(),false));
        when(tracker.entries(uuid)).thenReturn(eligible);
        var command = new WorldTrimCommand(api,worlds,tracker,temporary,temporary.resolve("plugin"),
            Logger.getAnonymousLogger(),Clock.fixed(Instant.parse("2027-03-01T01:00:00Z"),ZoneOffset.UTC));
        return new Fixture(command,worlds,tracker,config,uuid,region,bytes,eligible);
    }

    private static CommandContext invocation(String... args) {
        var ctx = mock(CommandContext.class);
        when(ctx.isConsole()).thenReturn(true);
        when(ctx.hasPermission("stemcraft.command.world.trim")).thenReturn(true);
        when(ctx.numArgs()).thenReturn(args.length + 1);
        when(ctx.getArg(0,"")).thenReturn("trim");
        for (int i = 0; i < args.length; i++) when(ctx.getArg(i + 1,"")).thenReturn(args[i]);
        return ctx;
    }

    private static CommandContext command(String... args) {
        var all = new java.util.ArrayList<String>();
        all.add("world:survival");
        if (args.length == 0) all.add("preview");
        else all.addAll(List.of(args));
        return invocation(all.toArray(String[]::new));
    }
}

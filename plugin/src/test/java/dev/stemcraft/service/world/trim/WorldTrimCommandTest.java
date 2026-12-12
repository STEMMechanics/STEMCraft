package dev.stemcraft.service.world.trim;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.command.CommandContext;
import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.service.config.ConfigService;
import dev.stemcraft.api.service.world.WorldService;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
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

    @Test void defaultOffAndLoadedWorldNeverMutateFiles() throws Exception {
        var fixture = fixture(false);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            bukkit.when(Bukkit::getWorlds).thenReturn(List.of());
            fixture.command().execute(command());
            fixture.command().execute(command("confirm"));
            assertFalse(Files.exists(temporary.resolve("plugin/chunk-trim/backups")));

            var world = mock(World.class);
            bukkit.when(() -> Bukkit.getWorld("survival")).thenReturn(world);
            fixture.command().execute(command());
            fixture.command().execute(command("confirm"));
            verify(fixture.tracker(),never()).forgetTrimmed(any(),anyCollection());
            assertArrayEquals(fixture.original(),Files.readAllBytes(fixture.region()));
        }
    }

    private record Fixture(WorldTrimCommand command,ChunkEditTracker tracker,UUID uuid,Path region,byte[] original,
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

        var api = mock(STEMCraftAPI.class);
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
        return new Fixture(command,tracker,uuid,region,bytes,eligible);
    }

    private static CommandContext command(String... suffix) {
        var ctx = mock(CommandContext.class);
        when(ctx.isConsole()).thenReturn(true);
        when(ctx.hasPermission("stemcraft.command.world.trim")).thenReturn(true);
        when(ctx.numArgs()).thenReturn(2+suffix.length);
        when(ctx.getArg(1,"")).thenReturn("survival");
        when(ctx.getArg(2,"")).thenReturn(suffix.length==0 ? "" : suffix[0]);
        return ctx;
    }
}

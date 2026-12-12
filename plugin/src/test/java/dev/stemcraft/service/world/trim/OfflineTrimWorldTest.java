package dev.stemcraft.service.world.trim;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class OfflineTrimWorldTest {
    @TempDir Path container;

    @Test void readsTheDimensionsPaperUuidAndRefusesToTrimStorageAlreadyInUse() throws Exception {
        var root = world();
        var dimension = root.resolve("dimensions/minecraft/overworld");
        Files.createDirectories(dimension.resolve("region"));
        UUID uuid = UUID.fromString("fb032ada-d9ba-4cb9-aa01-cbf653ae2b28");
        metadata(dimension,uuid);
        var target = OfflineTrimWorld.resolve(container,root);
        assertEquals(dimension,target.dimension());
        assertEquals(uuid,target.uuid());
        try (var channel = FileChannel.open(target.sessionLock(),StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            assertTrue(lock.isValid());
            assertThrows(IOException.class,() -> OfflineTrimWorld.withLock(target,() -> fail("Cannot run while storage is in use.")));
        }
        assertEquals("unloaded",OfflineTrimWorld.withLock(target,() -> "unloaded"));
        metadata(dimension,UUID.randomUUID());
        assertThrows(IOException.class,() -> OfflineTrimWorld.withLock(target,() -> fail("Cannot run after identity changes.")));
    }

    @Test void refusesMissingIdentityAndDoesNotBorrowTheParentDimensionsUuid() throws Exception {
        var root = world();
        var nether = root.resolve("dimensions/minecraft/the_nether");
        Files.createDirectories(nether.resolve("region"));
        metadata(root,UUID.randomUUID());
        assertThrows(IOException.class,() -> OfflineTrimWorld.resolve(container,nether));
    }

    @Test void refusesLayoutsThatCouldIdentifyTwoTerrainStores() throws Exception {
        var root=world();
        Files.createDirectories(root.resolve("region"));
        Files.createDirectories(root.resolve("dimensions/minecraft/overworld/region"));
        assertThrows(IOException.class,() -> OfflineTrimWorld.resolve(container,root));
    }

    private Path world() throws IOException {
        var world=Files.createDirectory(container.resolve("survival"));
        Files.createFile(world.resolve("session.lock"));
        Files.createFile(world.resolve("level.dat"));
        return world;
    }

    private static void metadata(Path dimension,UUID uuid) throws IOException {
        var dir = Files.createDirectories(dimension.resolve("data/paper"));
        try (var file = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(dir.resolve("metadata.dat"))))) {
            file.writeByte(10);
            file.writeUTF("");
            file.writeByte(3);
            file.writeUTF("DataVersion");
            file.writeInt(5095);
            file.writeByte(10);
            file.writeUTF("data");
            file.writeByte(11);
            file.writeUTF("uuid");
            file.writeInt(4);
            file.writeLong(uuid.getMostSignificantBits());
            file.writeLong(uuid.getLeastSignificantBits());
            file.writeByte(0);
            file.writeByte(0);
        }
    }
}

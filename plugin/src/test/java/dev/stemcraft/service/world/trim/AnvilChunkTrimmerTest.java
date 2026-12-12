package dev.stemcraft.service.world.trim;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AnvilChunkTrimmerTest {
    private static final int SECTOR = 4096;
    private static final int HEADER = 2 * SECTOR;

    @TempDir Path temp;

    @Test
    void compactsAllThreeStoresAndPreservesNearbyChunksAndExactBackups() throws IOException {
        Path world = Files.createDirectory(temp.resolve("world"));
        var removed = new AnvilChunkTrimmer.Chunk(-1, -33);
        var retained = new AnvilChunkTrimmer.Chunk(-2, -33);
        int keepSlot = 31 * 32 + 30;
        int removeSlot = keepSlot + 1;
        byte[] original = region(keepSlot, removeSlot, false);
        for (String store : Set.of("region", "entities", "poi"))
            Files.write(Files.createDirectory(world.resolve(store)).resolve("r.-1.-2.mca"), original);
        var plan = AnvilChunkTrimmer.preview(world, Set.of(removed, new AnvilChunkTrimmer.Chunk(900, 902)));
        assertEquals(Set.of(removed), plan.selectedChunks());
        assertEquals(3, plan.files());
        Path backup = temp.resolve("backup");
        var result = AnvilChunkTrimmer.apply(plan, backup);
        assertEquals(1, result.chunks());
        assertEquals(3, result.files());
        assertEquals(backup, result.backupDirectory());
        for (String store : Set.of("region", "entities", "poi")) {
            Path relative = Path.of(store, "r.-1.-2.mca");
            byte[] trimmed = Files.readAllBytes(world.resolve(relative));
            assertEquals(3 * SECTOR, trimmed.length);
            assertEquals(0, word(trimmed, removeSlot * 4));
            assertEquals(0, word(trimmed, SECTOR + removeSlot * 4));
            assertEquals((2 << 8) | 1, word(trimmed, keepSlot * 4));
            assertEquals(12345678, word(trimmed, SECTOR + keepSlot * 4));
            assertArrayEquals(Arrays.copyOfRange(original, 3 * SECTOR, 4 * SECTOR),
                Arrays.copyOfRange(trimmed, 2 * SECTOR, 3 * SECTOR));
            assertArrayEquals(original, Files.readAllBytes(backup.resolve(relative)));
            assertTrue(Files.readString(backup.resolve("RESTORE.txt")).contains(relative.toString()));
        }
        assertEquals(0, AnvilChunkTrimmer.preview(world, Set.of(removed)).chunks());
        assertEquals(Set.of(retained), AnvilChunkTrimmer.preview(world, Set.of(retained)).selectedChunks());
    }

    @Test
    void changedPayloadWithoutHeaderChangeInvalidatesPlan() throws IOException {
        Path world = Files.createDirectory(temp.resolve("world"));
        Path region = Files.createDirectory(world.resolve("region")).resolve("r.0.0.mca");
        byte[] original = region(0, 1, false);
        Files.write(region, original);
        var plan = AnvilChunkTrimmer.preview(world, Set.of(new AnvilChunkTrimmer.Chunk(1, 0)));
        original[3 * SECTOR + 5] ^= 1;
        Files.write(region, original);
        Path backup = temp.resolve("backup");
        assertThrows(IOException.class, () -> AnvilChunkTrimmer.apply(plan, backup));
        assertFalse(Files.exists(backup));
        assertArrayEquals(original, Files.readAllBytes(region));
    }

    @Test
    void invalidUnrelatedSectorAndExternalSelectedChunksFailBeforeWriting() throws IOException {
        Path world = Files.createDirectory(temp.resolve("world"));
        Path blocks = Files.createDirectory(world.resolve("region")).resolve("r.0.0.mca");
        Path entities = Files.createDirectory(world.resolve("entities")).resolve("r.0.0.mca");
        byte[] original = region(0, 1, false);
        Files.write(blocks, original);
        byte[] corrupt = original.clone();
        ByteBuffer.wrap(corrupt).putInt(0, word(corrupt, 4));
        Files.write(entities, corrupt);
        Set<AnvilChunkTrimmer.Chunk> candidate = Set.of(new AnvilChunkTrimmer.Chunk(1, 0));
        assertThrows(IOException.class, () -> AnvilChunkTrimmer.preview(world, candidate));
        assertArrayEquals(original, Files.readAllBytes(blocks));
        Files.write(entities, region(0, 1, true));
        assertThrows(IOException.class, () -> AnvilChunkTrimmer.preview(world, candidate));
        assertArrayEquals(original, Files.readAllBytes(blocks));
    }

    @Test
    void preservesAnUnselectedExternalStubAndSidecar() throws IOException {
        Path world = Files.createDirectory(temp.resolve("world"));
        Path directory = Files.createDirectory(world.resolve("region"));
        Path data = directory.resolve("r.0.0.mca");
        Path sidecar = directory.resolve("c.0.0.mcc");
        byte[] original = region(1, 0, true);
        Files.write(data, original);
        byte[] external = {3, 1, 4};
        Files.write(sidecar, external);
        var plan = AnvilChunkTrimmer.preview(world, Set.of(new AnvilChunkTrimmer.Chunk(1, 0)));
        AnvilChunkTrimmer.apply(plan, temp.resolve("backup"));
        byte[] trimmed = Files.readAllBytes(data);
        assertEquals(0x83, Byte.toUnsignedInt(trimmed[HEADER + 4]));
        assertArrayEquals(external, Files.readAllBytes(sidecar));
    }

    @Test
    void rejectsSymbolicLinksAndAnExistingBackupDirectory() throws IOException {
        Path world = Files.createDirectory(temp.resolve("world"));
        Path linked = Files.createDirectory(temp.resolve("linked"));
        Path source = linked.resolve("r.0.0.mca");
        byte[] original = region(0, 1, false);
        Files.write(source, original);
        Path directory = world.resolve("region");
        try {
            Files.createSymbolicLink(directory, linked);
        } catch (UnsupportedOperationException unsupported) {
            return;
        }
        Set<AnvilChunkTrimmer.Chunk> candidate = Set.of(new AnvilChunkTrimmer.Chunk(1, 0));
        assertThrows(IOException.class, () -> AnvilChunkTrimmer.preview(world, candidate));
        Files.delete(directory);
        Files.write(Files.createDirectory(directory).resolve("r.0.0.mca"), original);
        var plan = AnvilChunkTrimmer.preview(world, candidate);
        assertThrows(IOException.class, () -> AnvilChunkTrimmer.apply(plan, linked));
        assertArrayEquals(original, Files.readAllBytes(source));
        assertArrayEquals(original, Files.readAllBytes(directory.resolve("r.0.0.mca")));
    }

    private static byte[] region(int keepSlot, int removeSlot, boolean external) {
        ByteBuffer bytes = ByteBuffer.allocate(4 * SECTOR);
        // The retained slot starts at sector 3 so compaction must move a real record.
        bytes.putInt(keepSlot * 4, (3 << 8) | 1);
        bytes.putInt(SECTOR + keepSlot * 4, 12345678);
        bytes.putInt(removeSlot * 4, (2 << 8) | 1);
        bytes.putInt(SECTOR + removeSlot * 4, 23456789);
        bytes.putInt(3 * SECTOR, 4).put(3 * SECTOR + 4, (byte) 3).put(3 * SECTOR + 5, (byte) 9);
        bytes.putInt(2 * SECTOR, external ? 1 : 4).put(2 * SECTOR + 4, (byte) (external ? 0x83 : 3));
        return bytes.array();
    }

    private static int word(byte[] bytes, int index) {
        return ByteBuffer.wrap(bytes).getInt(index);
    }
}

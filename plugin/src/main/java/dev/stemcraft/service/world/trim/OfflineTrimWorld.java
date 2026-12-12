package dev.stemcraft.service.world.trim;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

/** Resolves an offline Paper dimension by its own persisted UUID, never by a name alone. */
final class OfflineTrimWorld {
    private static final int METADATA_LIMIT = 65_536;
    private static final LinkOption NO_LINKS = LinkOption.NOFOLLOW_LINKS;

    record Target(Path dimension, Path sessionLock, UUID uuid) {}

    private OfflineTrimWorld() {}

    static Target resolve(Path worldContainer, Path resolvedWorld) throws IOException {
        Path container = worldContainer.toAbsolutePath().normalize();
        Path world = resolvedWorld.toAbsolutePath().normalize();
        if (world.equals(container) || !world.startsWith(container))
            throw new IOException("World folder is outside the server world container.");
        noSymlinks(world);
        if (!Files.isDirectory(world, NO_LINKS)) throw new IOException("World folder does not exist.");
        Path integrated = world.resolve("dimensions/minecraft/overworld");
        boolean directRegions = Files.exists(world.resolve("region"), NO_LINKS);
        boolean integratedRegions = Files.exists(integrated.resolve("region"), NO_LINKS);
        if (directRegions && integratedRegions) throw new IOException("World has both old and new region layouts; resolve the storage layout first.");
        Path dimension = !directRegions && integratedRegions ? integrated : world;
        noSymlinks(dimension.resolve("region"));
        if (!Files.isDirectory(dimension.resolve("region"), NO_LINKS)) throw new IOException("No supported Anvil region directory was found.");

        Path root = dimension;
        while (!root.equals(container) && !Files.isRegularFile(root.resolve("level.dat"), NO_LINKS)) {
            root = root.getParent();
        }
        if (root.equals(container)) throw new IOException("Could not verify the Paper world storage root.");
        Path lockFile = root.resolve("session.lock");
        if (!Files.isRegularFile(lockFile, NO_LINKS))
            throw new IOException("World does not have a verifiable Paper session lock.");
        return new Target(dimension,lockFile,worldUuid(dimension));
    }

    static void noSymlinks(Path path) throws IOException {
        for (Path current = path.toAbsolutePath().normalize(); current != null; current = current.getParent()) {
            if (Files.isSymbolicLink(current)) throw new IOException("World trim does not follow symbolic links.");
        }
    }

    @FunctionalInterface
    interface Locked<T> {
        T run() throws IOException;
    }

    static <T> T withLock(Target target, Locked<T> operation) throws IOException {
        try (var channel = FileChannel.open(target.sessionLock(), StandardOpenOption.WRITE, NO_LINKS)) {
            try (var lock = channel.tryLock()) {
                if (lock == null) throw new IOException("Paper still has this world storage open. Unload it and any dimensions sharing it.");
                if (!target.uuid().equals(worldUuid(target.dimension())))
                    throw new IOException("The world's identity changed. Run a fresh preview.");
                return operation.run();
            } catch (OverlappingFileLockException exception) {
                throw new IOException("Paper still has this world storage open. Unload it and any dimensions sharing it.",exception);
            }
        }
    }

    private static UUID worldUuid(Path dimension) throws IOException {
        Path paper = dimension.resolve("data/paper/metadata.dat");
        noSymlinks(paper);
        if (Files.exists(paper,NO_LINKS)) {
            if (!Files.isRegularFile(paper,NO_LINKS) || Files.size(paper) > METADATA_LIMIT)
                throw new IOException("Unsupported Paper world metadata file.");
            try (var file = Files.newInputStream(paper,NO_LINKS);
                 var gzip = new GZIPInputStream(file)) {
                byte[] encoded = gzip.readNBytes(METADATA_LIMIT+1);
                if (encoded.length > METADATA_LIMIT) throw new IOException("Paper metadata is too large.");
                try (var input = new DataInputStream(new ByteArrayInputStream(encoded))) {
                    if (input.readUnsignedByte() != 10) throw new IOException("Unsupported Paper metadata tag.");
                    input.readUTF();
                    UUID uuid = readCompound(input,false);
                    if (uuid != null) return uuid;
                }
            }
            throw new IOException("Could not verify the dimension UUID in Paper metadata.");
        }
        Path legacy = dimension.resolve("uid.dat");
        if (Files.isRegularFile(legacy,NO_LINKS) && Files.size(legacy) == 16) {
            try (var file = new DataInputStream(Files.newInputStream(legacy,NO_LINKS))) {
                return new UUID(file.readLong(),file.readLong());
            }
        }
        throw new IOException("Could not verify this offline dimension's UUID. Load and save the world before trying again.");
    }

    private static UUID readCompound(DataInputStream input, boolean data) throws IOException {
        UUID found = null;
        while (true) {
            int tag = input.readUnsignedByte();
            if (tag == 0) return found;
            String name = input.readUTF();
            if (!data && tag == 3 && name.equals("DataVersion")) input.readInt();
            else if (!data && tag == 10 && name.equals("data") && found == null) found = readCompound(input,true);
            else if (data && tag == 11 && name.equals("uuid") && found == null) {
                if (input.readInt() != 4) throw new IOException("Invalid dimension UUID.");
                long msb = ((long)input.readInt() << 32) | Integer.toUnsignedLong(input.readInt());
                long lsb = ((long)input.readInt() << 32) | Integer.toUnsignedLong(input.readInt());
                found = new UUID(msb,lsb);
            } else throw new IOException("Unrecognized Paper metadata format.");
        }
    }
}

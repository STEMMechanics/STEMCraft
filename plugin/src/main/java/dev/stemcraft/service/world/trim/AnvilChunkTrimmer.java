package dev.stemcraft.service.world.trim;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Rebuilds Java Anvil region files without the selected cells. The caller must
 * keep the dimension unloaded and prevent any writer for the whole application.
 * A verified full copy of every replaced file is kept before making any changes.
 */
public final class AnvilChunkTrimmer {
    private static final int SECTOR = 4096;
    private static final int HEADER = 2 * SECTOR;
    private static final int SLOTS = 1024;
    private static final long MAX_REGION_SIZE = (0xFFFFFFL + 255) * SECTOR;
    private static final int MAX_FILES_PER_TRIM = 24;
    // At most 16 MiB of location-table reads for a single inventory.
    private static final int MAX_TERRAIN_REGIONS = 4096;
    private static final int MAX_REGION_COORDINATE = 58_594; // vanilla 30-million-block limit
    private static final Pattern REGION_FILENAME = Pattern.compile("r\\.(-?[0-9]{1,5})\\.(-?[0-9]{1,5})\\.mca");
    private static final long MAX_BYTES_PER_TRIM = 256L * 1024 * 1024;
    private static final List<String> STORES = List.of("region", "entities", "poi");
    private static final LinkOption NOFOLLOW = LinkOption.NOFOLLOW_LINKS;

    private AnvilChunkTrimmer() { }

    public record Chunk(int x, int z) {
        private Region region() {
            return new Region(Math.floorDiv(x, 32), Math.floorDiv(z, 32));
        }

        private int slot() {
            return Math.floorMod(x, 32) + 32 * Math.floorMod(z, 32);
        }
    }

    private record Region(int x, int z) {
        String filename() { return "r." + x + "." + z + ".mca"; }
    }

    record GeneratedRegion(int x, int z, BitSet slots) { }
    record GeneratedTerrain(List<GeneratedRegion> regions) { }

    /** The generated set is determined from terrain headers, not loaded chunks or entities. */
    static GeneratedTerrain inventory(Path dimension) throws IOException {
        return inventory(dimension, System.nanoTime() + java.time.Duration.ofSeconds(2).toNanos());
    }

    static void verifyInventoryDeadline(long deadline) throws IOException {
        if (System.nanoTime() - deadline >= 0)
            throw new IOException("Terrain inventory exceeded its two-second work budget. No trim was planned.");
    }

    static GeneratedTerrain inventory(Path dimension, long deadline) throws IOException {
        Path directory = safeDirectory(dimension).resolve("region");
        if (!existsAs(directory, true)) return new GeneratedTerrain(List.of());
        var regions = new ArrayList<GeneratedRegion>();
        try (var files = Files.newDirectoryStream(directory, "*.mca")) {
            for (Path file : files) {
                verifyInventoryDeadline(deadline);
                var parsed = REGION_FILENAME.matcher(file.getFileName().toString());
                if (!parsed.matches()) throw new IOException("Unrecognised region filename: " + file);
                int x = Integer.parseInt(parsed.group(1)), z = Integer.parseInt(parsed.group(2));
                if (!new Region(x, z).filename().equals(file.getFileName().toString())
                    || Math.abs(x) > MAX_REGION_COORDINATE || Math.abs(z) > MAX_REGION_COORDINATE) {
                    throw new IOException("Region outside supported coordinates: " + file);
                }
                if (regions.size() >= MAX_TERRAIN_REGIONS)
                    throw new IOException("Terrain inventory exceeds " + MAX_TERRAIN_REGIONS + " regions; no trim was planned.");
                if (!existsAs(file, false)) throw new NoSuchFileException(file.toString());
                var slots = new BitSet(SLOTS);
                try (var channel = FileChannel.open(file, StandardOpenOption.READ, NOFOLLOW)) {
                    long bytes = channel.size();
                    // Java can create an empty file before its first save.
                    if (bytes > 0) {
                        if (bytes < HEADER || bytes % SECTOR != 0 || bytes > MAX_REGION_SIZE)
                            throw malformed(file, "invalid size");
                        var locations = ByteBuffer.allocate(SECTOR);
                        readFully(channel, locations, 0, file);
                        locations.flip();
                        for (int slot = 0; slot < SLOTS; slot++) {
                            int location = locations.getInt();
                            if (location == 0) continue;
                            int sector = location >>> 8, count = location & 255;
                            if (sector < 2 || count == 0 || (long) (sector + count) * SECTOR > bytes)
                                throw malformed(file, "invalid slot " + slot);
                            slots.set(slot);
                        }
                    }
                }
                regions.add(new GeneratedRegion(x, z, slots));
            }
        }
        regions.sort(Comparator.comparingInt(GeneratedRegion::x).thenComparingInt(GeneratedRegion::z));
        verifyInventoryDeadline(deadline);
        return new GeneratedTerrain(List.copyOf(regions));
    }

    public record Result(int chunks, int files, Path backupDirectory) { }

    public static final class Plan {
        private final Path dimension;
        private final Set<Chunk> requested;
        private final Set<Chunk> selected;
        private final List<Target> targets;

        private Plan(Path dimension, Set<Chunk> requested, Set<Chunk> selected, List<Target> targets) {
            this.dimension = dimension;
            this.requested = Set.copyOf(requested);
            this.selected = Set.copyOf(selected);
            this.targets = List.copyOf(targets);
        }

        public Path dimension() { return dimension; }
        public int chunks() { return selected.size(); }
        public int files() { return targets.size(); }
        public Set<Chunk> selectedChunks() { return selected; }

        /** The live-world preview approves these coordinates and stores, not an old file image. */
        boolean sameSelection(Plan other) {
            if (other == null || !dimension.equals(other.dimension) || !requested.equals(other.requested)
                || !selected.equals(other.selected) || targets.size() != other.targets.size()) return false;
            for (int i = 0; i < targets.size(); i++) {
                var before = targets.get(i);
                var after = other.targets.get(i);
                if (!before.relative().equals(after.relative()) || !before.slots().equals(after.slots())) return false;
            }
            return true;
        }

        /** Also compares each target's full-file digest, not just its header or timestamps. */
        public boolean sameAs(Plan other) {
            return other != null && dimension.equals(other.dimension) && requested.equals(other.requested)
                && selected.equals(other.selected) && targets.equals(other.targets);
        }
    }

    private record FileState(long size, String sha256) { }
    private record Target(Path relative, Set<Integer> slots, FileState original) { }
    private record Entry(int sector, int sectors, int timestamp, boolean external) { }
    private record Staged(Target target, Path image, FileState replacement) { }

    /**
     * Read-only. Bound the number of input chunks at the command layer to keep
     * preview and confirmation runtime suitable for the server.
     */
    public static Plan preview(Path dimension, Set<Chunk> candidates) throws IOException {
        Path root = safeDirectory(dimension);
        Set<Chunk> requested = Set.copyOf(candidates);
        var byRegion = new TreeMap<Region, List<Chunk>>(Comparator.comparingInt(Region::x).thenComparingInt(Region::z));
        for (Chunk chunk : requested) byRegion.computeIfAbsent(chunk.region(), unused -> new ArrayList<>()).add(chunk);

        var seen = new HashSet<Chunk>();
        var targets = new ArrayList<Target>();
        long totalBytes = 0;
        for (String store : STORES) {
            Path directory = root.resolve(store);
            if (!existsAs(directory, true)) continue;
            for (var region : byRegion.entrySet()) {
                Path file = directory.resolve(region.getKey().filename());
                if (!existsAs(file, false)) continue;
                Set<Integer> slots = new HashSet<>();
                try (FileChannel source = FileChannel.open(file, StandardOpenOption.READ, NOFOLLOW)) {
                    Entry[] entries = readLayout(source, file);
                    for (Chunk chunk : region.getValue()) {
                        Entry entry = entries[chunk.slot()];
                        Path sidecar = directory.resolve("c." + chunk.x() + "." + chunk.z() + ".mcc");
                        if ((entry != null && entry.external()) || existsAs(sidecar, false))
                            throw new IOException("External chunk data needs manual review: " + sidecar);
                        if (entry == null) continue;
                        seen.add(chunk);
                        slots.add(chunk.slot());
                    }
                    if (!slots.isEmpty()) {
                        totalBytes += source.size();
                        if (targets.size() >= MAX_FILES_PER_TRIM || totalBytes > MAX_BYTES_PER_TRIM)
                            throw new IOException("Trim touches over 24 region files or 256 MiB. Limit the area and preview a smaller batch.");
                        targets.add(new Target(root.relativize(file), Set.copyOf(slots), fingerprint(source)));
                    }
                }
            }
        }
        return new Plan(root, requested, seen, targets);
    }

    /**
     * Applies exactly this plan. newBackupDirectory must not yet exist, and
     * must be outside the dimension. It contains complete original files and
     * a manifest. Keep it until the trimmed world has been checked.
     */
    public static Result apply(Plan plan, Path newBackupDirectory) throws IOException {
        return apply(plan,newBackupDirectory,() -> {});
    }

    /** Retire edit records after staging and verification, but before mutating world files. */
    static Result apply(Plan plan, Path newBackupDirectory, Runnable beforeReplace) throws IOException {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(beforeReplace,"beforeReplace");
        if (!plan.sameAs(preview(plan.dimension(), plan.requested)))
            throw new IOException("World data changed since preview; no files were changed.");
        if (plan.chunks() == 0) return new Result(0, 0, null);

        Path backup = newBackupDirectory.toAbsolutePath().normalize();
        if (backup.startsWith(plan.dimension()))
            throw new IOException("The trim backup directory must be outside the target dimension.");
        safeDirectory(backup.getParent());
        Files.createDirectory(backup);
        var staged = new ArrayList<Staged>();
        var replaced = new ArrayList<Staged>();
        try {
            StringBuilder manifest = new StringBuilder("Verify SHA-256, unload this dimension, then restore each listed file to its original relative path.\n")
                .append("Dimension: ").append(plan.dimension()).append('\n')
                .append("Selected chunks: ").append(plan.chunks()).append('\n')
                .append("SHA-256 and original relative path:\n");
            for (Target target : plan.targets) {
                Path original = plan.dimension().resolve(target.relative());
                Path copy = backup.resolve(target.relative());
                if (!existsAs(copy.getParent(), true)) Files.createDirectory(copy.getParent());
                verifiedCopy(original, copy, target.original());

                Path image = Files.createTempFile(original.getParent(), ".stemcraft-trim-", ".tmp");
                try {
                    compact(copy, image, target.slots());
                    copyMode(original, image);
                    staged.add(new Staged(target, image, fingerprint(image)));
                } catch (IOException | RuntimeException failure) {
                    removeTemporary(image);
                    throw failure;
                }
                manifest.append(target.original().sha256()).append("  ").append(target.relative()).append('\n');
            }
            Path instructions = backup.resolve("RESTORE.txt");
            Files.writeString(instructions, manifest, StandardOpenOption.CREATE_NEW);
            forceFile(instructions);
            for (String store : STORES) {
                Path directory = backup.resolve(store);
                if (existsAs(directory, true)) forceDirectory(directory);
            }
            forceDirectory(backup);
            forceDirectory(backup.getParent());

            // Recheck every source after staging, before the first atomic replacement.
            if (!plan.sameAs(preview(plan.dimension(), plan.requested)))
                throw new IOException("World data changed while preparing the backup; no files were changed.");
            beforeReplace.run();
            for (Staged stage : staged) {
                Path source = plan.dimension().resolve(stage.target().relative());
                if (!stage.target().original().equals(fingerprint(source)))
                    throw new IOException("World data changed during trim: " + source);
                Files.move(stage.image(), source, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                replaced.add(stage);
                forceDirectory(source.getParent());
            }
            return new Result(plan.chunks(), replaced.size(), backup);
        } catch (IOException | RuntimeException error) {
            boolean restored = restoreAll(plan.dimension(), backup, replaced, error);
            String outcome = replaced.isEmpty() ? "No world files were changed." :
                restored ? "Replaced world files were restored." : "Keep the world unloaded; automatic restoration was incomplete.";
            throw new IOException("Trim failed. " + outcome + " Backup directory: " + backup + ". " + error.getMessage(), error);
        } finally {
            for (Staged stage : staged) removeTemporary(stage.image());
        }
    }

    private static boolean restoreAll(Path dimension, Path backup, List<Staged> replaced, Throwable originalError) {
        boolean restored = true;
        for (int i = replaced.size() - 1; i >= 0; i--) {
            Staged stage = replaced.get(i);
            Path temporary = null;
            try {
                Path original = dimension.resolve(stage.target().relative());
                if (!stage.replacement().equals(fingerprint(original)))
                    throw new IOException("Cannot overwrite a file changed after trimming: " + original);
                temporary = Files.createTempFile(original.getParent(), ".stemcraft-trim-restore-", ".tmp");
                verifiedCopy(backup.resolve(stage.target().relative()), temporary, stage.target().original());
                Files.move(temporary, original, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                forceDirectory(original.getParent());
            } catch (IOException | RuntimeException rollbackError) {
                restored = false;
                originalError.addSuppressed(rollbackError);
            } finally {
                if (temporary != null) removeTemporary(temporary);
            }
        }
        return restored;
    }

    private static void compact(Path source, Path target, Set<Integer> removed) throws IOException {
        try (FileChannel input = FileChannel.open(source, StandardOpenOption.READ, NOFOLLOW);
             FileChannel output = FileChannel.open(target, StandardOpenOption.WRITE,
                 StandardOpenOption.TRUNCATE_EXISTING, NOFOLLOW)) {
            Entry[] entries = readLayout(input, source);
            ByteBuffer header = ByteBuffer.allocate(HEADER);
            int nextSector = 2;
            output.position(HEADER);
            for (int slot = 0; slot < SLOTS; slot++) {
                Entry entry = entries[slot];
                if (entry == null || removed.contains(slot)) continue;
                if (nextSector > 0xFFFFFF) throw new IOException("Compacted file exceeds Anvil's sector limit: " + source);
                header.putInt(slot * 4, (nextSector << 8) | entry.sectors());
                header.putInt(SECTOR + slot * 4, entry.timestamp());
                copySectors(input, output, entry);
                nextSector += entry.sectors();
            }
            output.position(0);
            while (header.hasRemaining()) output.write(header);
            output.force(true);
        }
        try (FileChannel result = FileChannel.open(target, StandardOpenOption.READ, NOFOLLOW)) {
            Entry[] rebuilt = readLayout(result, target);
            for (int slot : removed) if (rebuilt[slot] != null)
                throw new IOException("Could not remove selected cell from " + source);
        }
    }

    private static void copySectors(FileChannel input, FileChannel output, Entry entry) throws IOException {
        long position = (long) entry.sector() * SECTOR;
        long remaining = (long) entry.sectors() * SECTOR;
        while (remaining > 0) {
            long written = input.transferTo(position, remaining, output);
            if (written <= 0) throw new IOException("Could not transfer complete Anvil sectors.");
            position += written;
            remaining -= written;
        }
    }

    private static Entry[] readLayout(FileChannel channel, Path file) throws IOException {
        long size = channel.size();
        if (size < HEADER || size % SECTOR != 0 || size > MAX_REGION_SIZE)
            throw malformed(file, "invalid file size");
        ByteBuffer header = ByteBuffer.allocate(HEADER);
        readFully(channel, header, 0, file);
        BitSet used = new BitSet();
        used.set(0, 2);
        Entry[] entries = new Entry[SLOTS];
        ByteBuffer metadata = ByteBuffer.allocate(5);
        for (int slot = 0; slot < SLOTS; slot++) {
            int packed = header.getInt(slot * 4);
            if (packed == 0) continue;
            int start = packed >>> 8;
            int count = packed & 255;
            if (start < 2 || count == 0 || (long) (start + count) * SECTOR > size)
                throw malformed(file, "cell " + slot + " has an invalid sector range");
            int overlap = used.nextSetBit(start);
            if (overlap >= 0 && overlap < start + count)
                throw malformed(file, "cell " + slot + " overlaps another cell");
            used.set(start, start + count);
            metadata.clear();
            readFully(channel, metadata, (long) start * SECTOR, file);
            int length = metadata.getInt(0);
            int compression = Byte.toUnsignedInt(metadata.get(4));
            boolean external = (compression & 128) != 0;
            int codec = compression & 127;
            if (length < 1 || length > count * SECTOR - 4 || (external && length != 1) || codec < 1 || codec > 4)
                throw malformed(file, "cell " + slot + " has an unsupported compression marker or payload length");
            entries[slot] = new Entry(start, count, header.getInt(SECTOR + slot * 4), external);
        }
        return entries;
    }

    private static void readFully(FileChannel channel, ByteBuffer output, long offset, Path file) throws IOException {
        while (output.hasRemaining()) {
            int read = channel.read(output, offset);
            if (read <= 0) throw malformed(file, "unexpected end of file");
            offset += read;
        }
    }

    private static IOException malformed(Path file, String why) {
        return new IOException("Malformed or unsupported Anvil file " + file + ": " + why);
    }

    private static FileState fingerprint(Path file) throws IOException {
        safeDirectory(file.getParent());
        if (!existsAs(file, false)) throw new NoSuchFileException(file.toString());
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, NOFOLLOW)) {
            return fingerprint(channel);
        }
    }

    private static FileState fingerprint(FileChannel channel) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is not available", impossible);
        }
        ByteBuffer block = ByteBuffer.allocate(64 * 1024);
        channel.position(0);
        long size = 0;
        while (channel.read(block) > 0) {
            size += block.position();
            digest.update(block.flip());
            block.clear();
        }
        if (channel.size() != size) throw new IOException("File size changed while checking trim data.");
        return new FileState(size, HexFormat.of().formatHex(digest.digest()));
    }

    private static void verifiedCopy(Path source, Path destination, FileState expected) throws IOException {
        if (!existsAs(source, false)) throw new NoSuchFileException(source.toString());
        Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES, NOFOLLOW);
        if (!expected.equals(fingerprint(destination)))
            throw new IOException("Could not verify a copy of " + source + ".");
        forceFile(destination);
    }

    private static void copyMode(Path original, Path image) throws IOException {
        if (Files.getFileStore(original).supportsFileAttributeView("posix"))
            Files.setPosixFilePermissions(image, Files.getPosixFilePermissions(original, NOFOLLOW));
    }

    private static void forceFile(Path path) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE, NOFOLLOW)) {
            channel.force(true);
        }
    }

    private static void forceDirectory(Path directory) throws IOException {
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ, NOFOLLOW)) {
            channel.force(true);
        }
    }

    private static void removeTemporary(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // A failed cleanup must not hide an existing backup or the original exception.
        }
    }

    private static Path safeDirectory(Path input) throws IOException {
        Path directory = input.toAbsolutePath().normalize();
        Path section = directory.getRoot();
        for (Path component : directory) {
            section = section.resolve(component);
            if (!existsAs(section, true)) throw new NoSuchFileException(section.toString());
        }
        return directory;
    }

    private static boolean existsAs(Path path, boolean directory) throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW);
        } catch (NoSuchFileException absent) {
            return false;
        }
        if (!(directory ? attributes.isDirectory() : attributes.isRegularFile()))
            throw new IOException("Unsafe trim path (a symbolic link or unexpected file type): " + path);
        return true;
    }
}

package dev.stemcraft.service.world.trim;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.command.CommandContext;
import dev.stemcraft.api.service.world.WorldService;
import dev.stemcraft.api.util.chatmenu.ChatMenuStyle;
import dev.stemcraft.api.util.chatmenu.ChatMenuUtil;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/** Administrative command for reviewing and explicitly approving one offline trim. */
public final class WorldTrimCommand {
    private static final String PERMISSION = "stemcraft.command.world.trim";
    private static final Duration PREVIEW_LIFETIME = Duration.ofMinutes(5);
    private static final int MAX_PENDING = 32;
    private static final int MAX_COORDINATE = 1_875_000;
    private final STEMCraftAPI api;
    private final WorldService worlds;
    private final ChunkEditTracker tracker;
    private final Path worldContainer;
    private final Path dataFolder;
    private final Logger logger;
    private final Clock clock;
    private final HashMap<Author, Preview> pending = new HashMap<>();

    private record Settings(boolean enabled,int ageMonths,int bufferChunks,int maxChunks) {
        ChunkTrimPolicy policy() { return new ChunkTrimPolicy(ageMonths,bufferChunks,maxChunks); }
    }
    private record Author(String sender,String world) {}
    private record Draft(OfflineTrimWorld.Target target,Settings settings,ChunkTrimPolicy.Selection candidates,
                         AnvilChunkTrimmer.Plan files) {}
    private record Preview(Instant expires,Draft draft) {}

    public WorldTrimCommand(STEMCraftAPI api,WorldService worlds,ChunkEditTracker tracker,Path worldContainer,
                            Path dataFolder,Logger logger) {
        this(api,worlds,tracker,worldContainer,dataFolder,logger,Clock.systemUTC());
    }

    WorldTrimCommand(STEMCraftAPI api,WorldService worlds,ChunkEditTracker tracker,Path worldContainer,
                     Path dataFolder,Logger logger,Clock clock) {
        this.api=api;
        this.worlds=worlds;
        this.tracker=tracker;
        this.worldContainer=worldContainer;
        this.dataFolder=dataFolder;
        this.logger=logger;
        this.clock=clock;
    }

    public void execute(CommandContext ctx) {
        if (!Bukkit.isPrimaryThread() || (!ctx.isPlayer() && !ctx.isConsole()) || !ctx.hasPermission(PERMISSION)) {
            ctx.error("Only an authorised administrator or the server console can trim worlds.");
            return;
        }

        String world = ctx.getArg(1,"");
        String action = ctx.getArg(2,"").toLowerCase(java.util.Locale.ROOT);
        if (!world.matches("[A-Za-z0-9_-]{1,64}") || !worlds.listWorlds().contains(world)) {
            ctx.error("Choose a known world by name. Usage: /world trim <world> [confirm|keep|unkeep]");
            return;
        }
        try {
            switch (action) {
                case "", "preview" -> {
                    if (ctx.numArgs() != (action.isEmpty() ? 2 : 3)) throw usage();
                    preview(ctx,world);
                }
                case "confirm" -> {
                    if (ctx.numArgs() != 3) throw usage();
                    confirm(ctx,world);
                }
                case "keep", "unkeep" -> {
                    if (ctx.numArgs() != 5) throw usage();
                    protect(ctx,world,coordinate(ctx.getArg(3)),coordinate(ctx.getArg(4)),action.equals("keep"));
                }
                default -> throw usage();
            }
        } catch (IllegalArgumentException exception) {
            ctx.error(exception.getMessage());
        } catch (IOException | IllegalStateException exception) {
            logger.log(Level.WARNING,"World trim stopped for " + world,exception);
            ctx.error("World trim stopped: " + exception.getMessage());
        }
    }

    private IllegalArgumentException usage() {
        return new IllegalArgumentException("Use /world trim <world> [confirm] or /world trim <world> <keep|unkeep> <chunk-x> <chunk-z>.");
    }

    private static int coordinate(String text) {
        try {
            int value = Integer.parseInt(text);
            if (value >= -MAX_COORDINATE && value <= MAX_COORDINATE) return value;
        } catch (NumberFormatException ignored) {}
        throw new IllegalArgumentException("Enter valid whole chunk coordinates (not block coordinates).");
    }

    private void protect(CommandContext ctx,String world,int x,int z,boolean keep) throws IOException {
        var loaded = Bukkit.getWorld(world);
        if (loaded != null) tracker.protect(loaded.getUID(),x,z,keep);
        else {
            var target = offline(world);
            OfflineTrimWorld.withLock(target,() -> {
                tracker.protect(target.uuid(),x,z,keep);
                return null;
            });
        }
        pending.keySet().removeIf(key -> key.world().equals(world));
        ctx.success(keep ? "Chunk (" + x + ", " + z + ") marked Keep permanently."
            : "Manual Keep removed from chunk (" + x + ", " + z + "). Its edit timestamp still applies.");
    }

    private OfflineTrimWorld.Target offline(String world) throws IOException {
        if (worlds.isWorldLoaded(world) || Bukkit.getWorld(world) != null)
            throw new IOException("Unload " + world + " before previewing or confirming a trim.");
        var target = OfflineTrimWorld.resolve(worldContainer,worlds.getWorldFolder(world));
        if (Bukkit.getWorld(target.uuid()) != null || Bukkit.getWorlds().stream().anyMatch(loaded ->
            loaded.getWorldPath().toAbsolutePath().normalize().equals(target.dimension())))
            throw new IOException("The same dimension is still loaded under another name.");
        return target;
    }

    private void requireTracking(String world) {
        if (!tracker.tracks(world)) throw new IllegalStateException("Edit tracking is not enabled for " + world + ".");
    }

    private Settings settings() {
        var config = api.config().load("config.yml");
        if (config == null) throw new IllegalStateException("Could not read world trim settings.");
        return new Settings(config.getBoolean("world-trim.enabled",false),
            config.getInt("world-trim.age-months",ChunkTrimPolicy.DEFAULT_AGE_MONTHS),
            config.getInt("world-trim.buffer-chunks",ChunkTrimPolicy.DEFAULT_BUFFER_CHUNKS),
            config.getInt("world-trim.max-chunks",ChunkTrimPolicy.DEFAULT_MAX_CHUNKS));
    }

    private Draft draft(OfflineTrimWorld.Target target,Settings settings,Instant now) throws IOException {
        var marks = tracker.entries(target.uuid()).stream().map(row ->
            new ChunkTrimPolicy.Mark(new ChunkTrimPolicy.Key(row.chunkX(),row.chunkZ()),row.lastEditMillis(),row.keep())).toList();
        var selection = settings.policy().select(marks,now);
        var coordinates = selection.chunks().stream().map(key -> new AnvilChunkTrimmer.Chunk(key.x(),key.z()))
            .collect(Collectors.toSet());
        return new Draft(target,settings,selection,AnvilChunkTrimmer.preview(target.dimension(),coordinates));
    }

    private void preview(CommandContext ctx,String world) throws IOException {
        Author author = author(ctx,world);
        pending.remove(author);
        requireTracking(world);
        var target = offline(world);
        var settings = settings();
        Instant now = clock.instant();
        Draft draft = OfflineTrimWorld.withLock(target,() -> draft(target,settings,now));
        showPreview(ctx,author,draft,now);
    }

    private void confirm(CommandContext ctx,String world) throws IOException {
        Author author = author(ctx,world);
        Instant now = clock.instant();
        var previous = pending.remove(author);
        if (previous == null || !now.isBefore(previous.expires())) {
            ctx.warn("No current preview. Run /world trim " + world + " and review it first.");
            return;
        }
        requireTracking(world);
        var settings = settings();
        if (!settings.enabled()) {
            ctx.warn("Deletion is disabled in world-trim.enabled. Edit tracking can still run.");
            return;
        }
        var target = offline(world);
        OfflineTrimWorld.withLock(target,() -> {
            Draft current = draft(target,settings,now);
            if (!previous.draft().target().equals(current.target()) || !previous.draft().settings().equals(settings)
                || !previous.draft().candidates().equals(current.candidates())
                || !previous.draft().files().sameAs(current.files())) {
                ctx.warn("The world or candidate list changed. Review this new preview before confirming.");
                showPreview(ctx,author,current,now);
                return null;
            }
            Path backups = directory("chunk-trim/backups");
            Path backup = backups.resolve(world + "-" + UUID.randomUUID());
            var retired = current.files().selectedChunks().stream()
                .map(chunk -> new ChunkEditTracker.Chunk(chunk.x(),chunk.z())).toList();
            // If the server stops after a region replacement, retired rows stay unknown rather
            // than misleading a future preview into immediately trimming regenerated terrain.
            var result = AnvilChunkTrimmer.apply(current.files(),backup,
                () -> tracker.forgetTrimmed(target.uuid(),retired));
            ctx.success("Trimmed " + result.chunks() + " chunks in " + world + ". Verified backup: " + result.backupDirectory());
            logger.info("World trim by " + author.sender() + " removed " + result.chunks() + " chunks from " + world
                + "; backup: " + result.backupDirectory());
            pending.keySet().removeIf(key -> key.world().equals(world));
            return null;
        });
    }

    private void showPreview(CommandContext ctx,Author author,Draft draft,Instant now) throws IOException {
        var settings = draft.settings();
        var selection = draft.candidates();
        var files = draft.files();
        ctx.info("Trim preview for " + author.world() + ": " + files.chunks() + " on-disk chunks across " + files.files()
            + " region files. " + selection.eligible() + " eligible records, " + selection.protectedMarks()
            + " recent or manually protected, " + selection.withinBuffer() + " older records inside the buffer.");
        ctx.info("Rules: at least " + settings.ageMonths() + " months since the last edit, outside "
            + settings.bufferChunks() + " complete chunk rings around protected chunks. Unknown chunks are excluded.");
        ctx.info("Bulk WorldEdit and edits made while tracking was off are not covered. Protect those builds manually.");
        if (files.chunks() == 0) return;
        Path report = directory("chunk-trim/previews").resolve(author.world()+ "-" + UUID.randomUUID() + ".txt");
        List<AnvilChunkTrimmer.Chunk> ordered = files.selectedChunks().stream()
            .sorted(Comparator.comparingInt(AnvilChunkTrimmer.Chunk::x).thenComparingInt(AnvilChunkTrimmer.Chunk::z)).toList();
        String coordinates = ordered.stream().map(chunk -> chunk.x() + "\t" + chunk.z()).collect(Collectors.joining("\n"));
        Files.writeString(report,"World: " + author.world() + "\nPreviewed: "+ now + "\nchunk_x\tchunk_z\n" + coordinates + "\n",
            StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
        ctx.info("Full candidate coordinates: " + report);
        ctx.warn("Deletion removes terrain, builds, containers, entities and points of interest in these chunks. They regenerate when explored again.");
        if (!settings.enabled()) {
            ctx.info("Preview only: deletion is disabled in world-trim.enabled.");
            return;
        }
        pending.values().removeIf(item -> !now.isBefore(item.expires()));
        if (pending.size() >= MAX_PENDING) {
            ctx.warn("Too many active previews. Try again once one expires.");
            return;
        }
        pending.put(author,new Preview(now.plus(PREVIEW_LIFETIME),draft));
        ctx.info("A backup is verified before deletion. Confirm within five minutes with /world trim " + author.world() + " confirm.");
        if (ctx.isPlayer()) ((Audience)ctx.getSender()).sendMessage(ChatMenuUtil.actionButton("[Confirm trim]",ChatMenuStyle.ACTION_DELETE,
            ClickEvent.runCommand("/world trim " + author.world() + " confirm"),"Delete only the chunks in this preview"));
    }

    private Path directory(String relative) throws IOException {
        Path path = dataFolder.resolve(relative).toAbsolutePath().normalize();
        OfflineTrimWorld.noSymlinks(path);
        Files.createDirectories(path);
        OfflineTrimWorld.noSymlinks(path);
        return path;
    }

    private Author author(CommandContext ctx,String world) {
        return new Author(ctx.isConsole() ? "CONSOLE" : ctx.asPlayer().getUniqueId().toString(),world);
    }
}

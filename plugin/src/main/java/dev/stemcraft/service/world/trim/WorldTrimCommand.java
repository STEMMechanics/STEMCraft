package dev.stemcraft.service.world.trim;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.command.CommandContext;
import dev.stemcraft.api.service.world.WorldService;
import dev.stemcraft.api.util.chatmenu.ChatMenuStyle;
import dev.stemcraft.api.util.chatmenu.ChatMenuUtil;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;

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
import java.util.Set;
import java.util.Locale;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/** Administrative command for reviewing and explicitly approving one offline trim. */
public final class WorldTrimCommand {
    private static final String PERMISSION = "stemcraft.command.world.trim";
    private static final Duration PREVIEW_LIFETIME = Duration.ofMinutes(5);
    private static final int MAX_PENDING = 32;
    private final STEMCraftAPI api;
    private final WorldService worlds;
    private final ChunkEditTracker tracker;
    private final Path worldContainer;
    private final Path dataFolder;
    private final Logger logger;
    private final Clock clock;
    private final HashMap<Author, Preview> pending = new HashMap<>();
    private boolean confirming;

    private record Settings(boolean enabled,int ageMonths,int bufferChunks,int maxChunks) {
        ChunkTrimPolicy policy() { return new ChunkTrimPolicy(ageMonths,bufferChunks,maxChunks); }
    }
    private record Author(String sender,String world) {}
    private record Candidates(Set<AnvilChunkTrimmer.Chunk> coordinates, int eligible, int protectedCount,
                              int withinBuffer, int generated, int unknown, int unknownInBatch) {}
    private record Draft(OfflineTrimWorld.Target target, Settings settings, GeneratedChunkTrimPolicy.Options options,
                         Candidates candidates, AnvilChunkTrimmer.Plan files, boolean loaded) {}
    private record Preview(UUID id, Instant expires,Draft draft) {}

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
            ctx.error("Only an authorised administrator or the server console can manage world trim.");
            return;
        }
        String world = null;
        try {
            var args = WorldTrimArguments.parse(ctx);
            world = args.resolveWorld(ctx);
            if (!worlds.listWorlds().contains(world)) throw new IllegalArgumentException("Choose a known world by name.");
            List<String> operands = args.operands();
            switch (args.action()) {
                case "" -> {
                    if (!operands.isEmpty()) throw usage();
                    showInfo(ctx,world);
                }
                case "list" -> showRecords(ctx,world,operands);
                case "preview" -> {
                    ensureNotConfirming();
                    pending.remove(author(ctx,world));
                    if (operands.isEmpty()) {
                        preview(ctx,world,null);
                        return;
                    }
                    if (operands.size() > 2) throw usage();
                    var options = new GeneratedChunkTrimPolicy.Options(mode(operands.getFirst()),
                        retention(operands.size() == 2 ? operands.get(1) : "",settings()));
                    preview(ctx,world,options);
                }
                case "confirm" -> {
                    ensureNotConfirming();
                    String approvedId = args.confirmation();
                    confirming = true;
                    try {
                        confirm(ctx,world,approvedId);
                    } finally {
                        confirming = false;
                    }
                }
                case "keep", "unkeep" -> {
                    ensureNotConfirming();
                    var chunk = args.protectedChunk(ctx,world);
                    protect(ctx,world,chunk.x(),chunk.z(),args.action().equals("keep"));
                }
                case "enable", "disable" -> {
                    ensureNotConfirming();
                    if (!operands.isEmpty()) throw usage();
                    tracker.setWorldOverride(world,args.action().equals("enable"));
                    invalidate(world);
                    ctx.info(world + " edit tracking: " + tracker.status(world) + ". Existing records kept.");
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

    private void ensureNotConfirming() {
        if (confirming) throw new IllegalStateException("A world trim is already being confirmed. Wait for it to finish.");
    }

    private void invalidate(String world) {
        pending.keySet().removeIf(key -> key.world().equals(world));
    }

    private static GeneratedChunkTrimPolicy.Mode mode(String arg) {
        return switch (arg.toLowerCase(Locale.ROOT)) {
            case "modified" -> GeneratedChunkTrimPolicy.Mode.MODIFIED;
            case "seen" -> GeneratedChunkTrimPolicy.Mode.SEEN;
            default -> throw new IllegalArgumentException("Choose modified or seen.");
        };
    }

    private static GeneratedChunkTrimPolicy.Retention retention(String arg, Settings settings) {
        return arg.isBlank()
            ? new GeneratedChunkTrimPolicy.Retention(settings.ageMonths(), GeneratedChunkTrimPolicy.Retention.Unit.MONTHS)
            : GeneratedChunkTrimPolicy.Retention.parse(arg);
    }

    private List<ChunkEditTracker.Entry> records(String name) throws IOException {
        World live = Bukkit.getWorld(name);
        if (live != null) return tracker.entries(liveTarget(name, live).uuid());
        var target = offline(name);
        // Only the tracker database is read; no world file is opened.
        return tracker.entries(target.uuid());
    }

    private void showInfo(CommandContext ctx, String world) throws IOException {
        var keepFor = retention("",settings());
        var entries = records(world);
        long modified = entries.stream().filter(row -> row.lastEditMillis() > 0).count();
        long seen = entries.stream().filter(row -> row.lastSeenMillis() > 0).count();
        boolean active = tracker.tracks(world);
        String audience = " world:" + world;
        String prefix = "/world trim ";
        String toggle = active ? "disable" : "enable";
        var sender = ctx.getSender();
        if (!(sender instanceof Player)) {
            ctx.info(world + ": " + modified + " chunks modified; " + seen + " seen (includes modified).");
            ctx.info("Recording: " + tracker.status(world) + ". Change with " + prefix + toggle + audience + ".");
            ctx.info("Preview with " + prefix + "preview <modified|seen> [duration]" + audience
                + " (default " + keepFor.arg() + ").");
            return;
        }
        ChatMenuUtil.render(sender, "World Trim: " + world, "world trim" + audience,
            1, 5, (start, count, isPlayer) -> List.of(
                trimLink("Recording: " + tracker.status(world), active ? "[Disable]" : "[Enable]",
                    prefix + toggle + audience, "Change recording for this world only"),
                trimLink("Chunks Modified: " + modified, "[List]", prefix + "list modified" + audience, "List recorded edits"),
                trimLink("Chunks Seen: " + seen, "[List]", prefix + "list seen" + audience, "List visits and edits"),
                ChatMenuUtil.text("Keep for: " + keepFor.arg() + " by default", ChatMenuStyle.KEY)
                    .hoverEvent(net.kyori.adventure.text.event.HoverEvent.showText(Component.text(
                        "Give a duration in the preview command, such as 90d or forever."))),
                active ? trimLink("Trim preview:", "[Keep modified]", prefix + "preview modified" + audience, "Preview only")
                    .append(Component.space()).append(ChatMenuUtil.actionButton("[Keep seen]", ChatMenuStyle.ACTION_VIEW,
                        ClickEvent.runCommand(prefix + "preview seen" + audience), "Preview only"))
                    : ChatMenuUtil.text("Recording is off; previews unavailable.", ChatMenuStyle.MUTED)
            ), "WORLD_NONE");
    }

    private static Component trimLink(String title, String label, String command, String hover) {
        return ChatMenuUtil.text(title + " ", ChatMenuStyle.KEY).append(ChatMenuUtil.actionButton(
            label, ChatMenuStyle.ACTION_VIEW, ClickEvent.runCommand(command), hover));
    }

    private static long timestamp(ChunkEditTracker.Entry row, GeneratedChunkTrimPolicy.Mode mode) {
        return mode == GeneratedChunkTrimPolicy.Mode.MODIFIED ? row.lastEditMillis() : row.lastSeenMillis();
    }

    private void showRecords(CommandContext ctx, String world, List<String> operands) throws IOException {
        if (operands.isEmpty() || operands.size() > 2) throw usage();
        var mode = mode(operands.getFirst());
        int page = 1;
        if (operands.size() == 2) {
            try {
                page = Integer.parseInt(operands.get(1));
                if (page < 1) throw new NumberFormatException();
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("Use a positive whole page number.");
            }
        }
        var matches = records(world).stream().filter(row -> timestamp(row,mode) > 0)
            .sorted(Comparator.comparingLong((ChunkEditTracker.Entry row) -> timestamp(row,mode)).reversed()
                .thenComparingInt(ChunkEditTracker.Entry::chunkX).thenComparingInt(ChunkEditTracker.Entry::chunkZ)).toList();
        if (matches.isEmpty()) {
            ctx.info("No chunks have been recorded as " + mode.label() + " in " + world + ".");
            return;
        }
        String prefix = "world trim list " + mode.label() + " world:" + world;
        ChatMenuUtil.render(ctx.getSender(), world + ": chunks " + mode.label(), prefix,
            page, matches.size(), (start,count,isPlayer) ->
                matches.subList(start, Math.min(start + count, matches.size())).stream().map(row ->
                    ChatMenuUtil.text("(" + row.chunkX() + ", " + row.chunkZ() + ") "
                        + Instant.ofEpochMilli(timestamp(row,mode)) + (row.keep() ? " [Keep]" : ""),
                        ChatMenuStyle.KEY)).toList(), "WORLD_NONE");
    }

    private static IllegalArgumentException usage() {
        return new IllegalArgumentException("Use /world trim [world:<name>], or add preview <modified|seen> [duration], "
            + "list <modified|seen> [page], confirm, keep [x z], unkeep [x z], enable or disable.");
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
            throw new IOException(world + " is still loaded; no chunks were trimmed.");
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

    private Candidates candidates(OfflineTrimWorld.Target target, Settings settings,
                                  GeneratedChunkTrimPolicy.Options options, Instant now) throws IOException {
        var records = tracker.entries(target.uuid());
        if (options == null) {
            var marks = records.stream().map(row ->
                new ChunkTrimPolicy.Mark(new ChunkTrimPolicy.Key(row.chunkX(),row.chunkZ()),row.lastEditMillis(),row.keep())).toList();
            var legacy = settings.policy().select(marks,now);
            var coordinates = legacy.chunks().stream().map(key -> new AnvilChunkTrimmer.Chunk(key.x(),key.z()))
                .collect(Collectors.toUnmodifiableSet());
            return new Candidates(coordinates,legacy.eligible(),legacy.protectedMarks(),legacy.withinBuffer(),0,0,0);
        }

        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        var marks = new HashMap<AnvilChunkTrimmer.Chunk, ChunkEditTracker.Entry>();
        for (var record : records) marks.put(new AnvilChunkTrimmer.Chunk(record.chunkX(),record.chunkZ()),record);
        var selection = new GeneratedChunkTrimPolicy(options,settings.bufferChunks(),settings.maxChunks())
            .select(marks,AnvilChunkTrimmer.inventory(target.dimension(),deadline),now,deadline);
        return new Candidates(selection.chunks(),selection.eligible(),selection.protectedChunks(),selection.withinBuffer(),
            selection.generated(),selection.unrecorded(),selection.inBatchUnrecorded());
    }

    private Draft draft(OfflineTrimWorld.Target target,Settings settings,GeneratedChunkTrimPolicy.Options options,
                        Instant now,boolean loaded) throws IOException {
        var selection = candidates(target,settings,options,now);
        return new Draft(target,settings,options,selection,AnvilChunkTrimmer.preview(target.dimension(),selection.coordinates()),loaded);
    }

    private void preview(CommandContext ctx,String world,GeneratedChunkTrimPolicy.Options options) throws IOException {
        Author author = author(ctx,world);
        pending.remove(author);
        requireTracking(world);
        var settings = settings();
        Instant now = clock.instant();
        World loaded = Bukkit.getWorld(world);
        if (loaded != null) {
            // Only read the currently saved data. Paper owns its lock until confirmation saves and unloads it.
            var target = liveTarget(world,loaded);
            showPreview(ctx,author,draft(target,settings,options,now,true),now);
        } else {
            var target = offline(world);
            showPreview(ctx,author,OfflineTrimWorld.withLock(target,() -> draft(target,settings,options,now,false)),now);
        }
    }

    private OfflineTrimWorld.Target liveTarget(String world,World loaded) throws IOException {
        var target = OfflineTrimWorld.resolve(worldContainer,worlds.getWorldFolder(world));
        if (!loaded.getUID().equals(target.uuid())
            || !loaded.getWorldPath().toAbsolutePath().normalize().equals(target.dimension()))
            throw new IOException("The loaded world's identity or folder does not match its saved dimension.");
        return target;
    }

    private World fallback(World loaded,OfflineTrimWorld.Target target) throws IOException {
        List<World> active = Bukkit.getWorlds();
        if (active.isEmpty() || loaded.equals(active.getFirst()))
            throw new IOException("Paper cannot unload its primary world while the server is running.");
        World fallback = worlds.getDefaultWorld();
        if (loaded.equals(fallback))
            throw new IOException("Cannot trim the default world while it is loaded.");
        if (active.stream().filter(other -> !loaded.equals(other)).anyMatch(other ->
            other.getWorldPath().toAbsolutePath().normalize().startsWith(target.sessionLock().getParent())))
            throw new IOException("Another loaded dimension shares this world's storage. Unload it before trimming.");
        if (!active.contains(fallback))
            throw new IOException("The default world is not loaded. No players were moved.");
        return fallback;
    }

    private void confirm(CommandContext ctx,String world,String approvedId) throws IOException {
        Author author = author(ctx,world);
        Instant now = clock.instant();
        var previous = pending.get(author);
        if (approvedId != null && (previous == null || !previous.id().toString().equals(approvedId))) {
            ctx.warn("This button belongs to an earlier preview. It did not confirm the current preview.");
            return;
        }
        pending.remove(author);
        if (previous == null || !now.isBefore(previous.expires())) {
            ctx.warn("No current preview. Open /world trim world:" + world + " and review a preview first.");
            return;
        }
        requireTracking(world);
        var settings = settings();
        if (!settings.enabled()) {
            ctx.warn("Deletion is disabled in world-trim.enabled. Edit tracking can still run.");
            return;
        }
        Draft approved = previous.draft();
        World loaded = Bukkit.getWorld(world);
        if (approved.loaded() != (loaded != null) || !approved.settings().equals(settings)) {
            ctx.warn("The world's load state or trim settings changed. Review a fresh preview.");
            return;
        }

        if (loaded != null) {
            var target = liveTarget(world,loaded);
            if (!approved.target().equals(target) || !approved.candidates().equals(candidates(target,settings,approved.options(),now))) {
                ctx.warn("The world or candidate list changed. Review a fresh preview. No players were moved.");
                return;
            }
            if (Bukkit.isTickingWorlds())
                throw new IOException("Paper is ticking worlds. Confirm again from chat or the server console after a fresh preview.");
            World fallback = fallback(loaded,target);
            for (var player : List.copyOf(loaded.getPlayers())) {
                if (!loaded.equals(player.getWorld())) continue;
                if (!player.teleport(fallback.getSpawnLocation()) || !fallback.equals(player.getWorld()))
                    throw new IOException("Could not move " + player.getName() + " to the default world. No chunks were trimmed.");
                api.messages().info(player,"WORLD_EVICTED","world",world);
            }
            if (!loaded.getPlayers().isEmpty())
                throw new IOException("Players are still in " + world + ". No chunks were trimmed.");
            // WorldService asks Paper to save as part of a successful unload.
            if (!worlds.unloadWorld(world,true))
                throw new IOException("Paper refused to save and unload " + world + ". No chunks were trimmed.");
        }

        // Do not reload if a replacement failure might have left the region files partially changed.
        boolean[] applying = {false};
        try {
            var target = offline(world);
            OfflineTrimWorld.withLock(target,() -> {
                var currentSettings = settings();
                requireTracking(world);
                Draft current = draft(target,currentSettings,approved.options(),clock.instant(),false);
                boolean sameFiles = approved.loaded() ? approved.files().sameSelection(current.files())
                    : approved.files().sameAs(current.files());
                if (!approved.target().equals(current.target()) || !approved.settings().equals(currentSettings)
                    || !approved.candidates().equals(current.candidates()) || !sameFiles) {
                    ctx.warn("The world or candidate list changed. Open /world trim world:" + world + " for a fresh preview.");
                    return null;
                }
                Path backup = directory("chunk-trim/backups").resolve(world + "-" + UUID.randomUUID());
                var retired = current.files().selectedChunks().stream()
                    .map(chunk -> new ChunkEditTracker.Chunk(chunk.x(),chunk.z())).toList();
                // Remove old records only after complete backups are staged, immediately before replacement.
                applying[0] = true;
                var result = AnvilChunkTrimmer.apply(current.files(),backup,
                    () -> tracker.forgetTrimmed(target.uuid(),retired));
                applying[0] = false;
                ctx.success("Trimmed " + result.chunks() + " chunks in " + world + ". Verified backup: " + result.backupDirectory());
                logger.info("World trim by " + author.sender() + " removed " + result.chunks() + " chunks from " + world
                    + "; backup: " + result.backupDirectory());
                pending.keySet().removeIf(key -> key.world().equals(world));
                return null;
            });
        } finally {
            if (loaded != null) {
                if (applying[0]) {
                    ctx.warn(world + " was left unloaded. Review the trim error and backup before loading it.");
                } else if (worlds.loadWorld(world) == null) {
                    ctx.warn(world + " could not be reloaded. Check the server log before loading it manually.");
                } else {
                    ctx.info(world + " is loaded again.");
                }
            }
        }
    }

    private void showPreview(CommandContext ctx,Author author,Draft draft,Instant now) throws IOException {
        var settings = draft.settings();
        var selection = draft.candidates();
        var files = draft.files();
        if (draft.options() == null) {
            ctx.info("Trim preview for " + author.world() + ": " + files.chunks()
                + " chunks to trim; " + selection.protectedCount() + " recent or marked Keep"
                + (selection.withinBuffer() == 0 ? "." : "; " + selection.withinBuffer() + " within the protection buffer."));
            if (files.chunks() == 0) return;
            ctx.info("Legacy preview: only recorded edits at least " + settings.ageMonths() + " months old and outside the "
                + settings.bufferChunks() + "-chunk buffer qualify. Unrecorded chunks are excluded.");
        } else {
            var options = draft.options();
            ctx.info(author.world() + ": keep " + options.mode().label() + " for " + options.retention().arg()
                + "; " + files.chunks() + " to trim in this batch (" + selection.eligible() + " eligible of "
                + selection.generated() + " generated).");
            ctx.info(selection.protectedCount() + " kept; " + selection.withinBuffer() + " protected by the "
                + settings.bufferChunks() + "-chunk buffer.");
            if (selection.unknown() > 0)
                ctx.warn(selection.unknown() + " chunks have no tracking record; " + selection.unknownInBatch()
                    + " are in this batch. Unrecorded terrain may contain builds from before tracking began.");
            if (files.chunks() == 0) return;
        }
        Path report = directory("chunk-trim/previews").resolve(author.world()+ "-" + UUID.randomUUID() + ".txt");
        List<AnvilChunkTrimmer.Chunk> ordered = files.selectedChunks().stream()
            .sorted(Comparator.comparingInt(AnvilChunkTrimmer.Chunk::x).thenComparingInt(AnvilChunkTrimmer.Chunk::z)).toList();
        String coordinates = ordered.stream().map(chunk -> chunk.x() + "\t" + chunk.z()).collect(Collectors.joining("\n"));
        Files.writeString(report,"World: " + author.world() + "\nPreviewed: "+ now
            + "\nRetention: " + (draft.options() == null ? "legacy " + settings.ageMonths() + "mo"
                : draft.options().mode().label() + " " + draft.options().retention().arg())
            + "\nUnrecorded in batch: " + selection.unknownInBatch() + "\nchunk_x\tchunk_z\n" + coordinates + "\n",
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
        var approval = new Preview(UUID.randomUUID(), now.plus(PREVIEW_LIFETIME), draft);
        pending.put(author,approval);
        if (draft.loaded())
            ctx.warn("Confirming moves anyone in this world to the default world's spawn and saves and unloads it before trimming.");
        ctx.info("A backup is verified before deletion. Confirm within five minutes with /world trim confirm world:" + author.world() + ".");
        if (ctx.isPlayer()) ((Audience)ctx.getSender()).sendMessage(ChatMenuUtil.actionButton("[Confirm trim]",ChatMenuStyle.ACTION_DELETE,
            ClickEvent.runCommand("/world trim confirm world:" + author.world() + " preview:" + approval.id()),
            draft.loaded() ? "Move players, save and unload, then delete the previewed chunks" : "Delete only the chunks in this preview"));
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

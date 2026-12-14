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
    private static final int MAX_COORDINATE = 1_875_000;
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
        boolean tracking = "tracking".equalsIgnoreCase(ctx.getArg(0, ""));
        if (!Bukkit.isPrimaryThread() || (!ctx.isPlayer() && !ctx.isConsole()) || !ctx.hasPermission(PERMISSION)) {
            ctx.error("Only an authorised administrator or the server console can " + (tracking ? "manage chunk tracking." : "trim worlds."));
            return;
        }

        if (tracking) {
            executeTracking(ctx);
            return;
        }
        String world = ctx.getArg(1,"");
        if ("info".equalsIgnoreCase(world) || "list".equalsIgnoreCase(world)) {
            try {
                if ("info".equalsIgnoreCase(world)) showInfo(ctx);
                else showRecords(ctx);
            } catch (IllegalArgumentException | IllegalStateException | IOException error) {
                ctx.error(error.getMessage());
            }
            return;
        }
        String action = ctx.getArg(2,"").toLowerCase(Locale.ROOT);
        if (!world.matches("[A-Za-z0-9_-]{1,64}") || !worlds.listWorlds().contains(world)) {
            ctx.error("Choose a known world by name. Use /world trim info [world] to review trim options.");
            return;
        }
        if (confirming) {
            ctx.warn("A world trim is already being confirmed. Wait for it to finish.");
            return;
        }
        try {
            switch (action) {
                case "", "preview" -> {
                    if (ctx.numArgs() != (action.isEmpty() ? 2 : 3)) throw usage();
                    preview(ctx,world,null);
                }
                case "modified", "seen" -> {
                    if (ctx.numArgs() > 4) throw usage();
                    var mode = mode(action);
                    preview(ctx,world,new GeneratedChunkTrimPolicy.Options(mode,retention(ctx.getArg(3,""),settings())));
                }
                case "confirm" -> {
                    if (ctx.numArgs() != 3) throw usage();
                    confirming = true;
                    try {
                        confirm(ctx,world);
                    } finally {
                        confirming = false;
                    }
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

    private void executeTracking(CommandContext ctx) {
        String action = ctx.getArg(1, "status").toLowerCase(java.util.Locale.ROOT);
        if ("list".equals(action) && ctx.numArgs() <= 3) {
            showTrackingList(ctx);
            return;
        }
        if (!List.of("status", "enable", "disable", "default").contains(action) || ctx.numArgs() > 3) {
            ctx.error("Use /world tracking <status|enable|disable|default> [world] or /world tracking list.");
            return;
        }
        String world = ctx.getArg(2, "");
        if (world.isEmpty() && ctx.getSender() instanceof Player player) world = player.getWorld().getName();
        if (!world.matches("[A-Za-z0-9_-]{1,64}") || !worlds.listWorlds().contains(world)) {
            ctx.error("Choose a known world: /world tracking " + action + " <world>.");
            return;
        }
        if ("status".equals(action)) {
            ctx.info(world + " edit tracking: " + tracker.status(world) + ".");
            return;
        }
        if (confirming) {
            ctx.warn("A trim is being confirmed. Wait before changing tracking.");
            return;
        }
        try {
            switch (action) {
                case "enable" -> tracker.setWorldOverride(world, true);
                case "disable" -> tracker.setWorldOverride(world, false);
                case "default" -> tracker.setWorldOverride(world, null);
                default -> throw new IllegalStateException("Unknown tracking action.");
            }
            String changedWorld = world;
            pending.keySet().removeIf(key -> key.world().equals(changedWorld));
            ctx.info(world + " edit tracking: " + tracker.status(world) + ". Existing records kept.");
        } catch (IllegalStateException error) {
            ctx.error(error.getMessage());
        }
    }

    private void showTrackingList(CommandContext ctx) {
        var names = worlds.listWorlds().stream().sorted().toList();
        ChatMenuUtil.render(ctx.getSender(), "World edit tracking", "world tracking list",
            ctx.getArgAsInt(2, 1), names.size(), (start, count, isPlayer) -> {
                var lines = new java.util.ArrayList<Component>();
                for (String name : names.subList(start, Math.min(start + count, names.size()))) {
                    boolean on = tracker.tracks(name);
                    var line = ChatMenuUtil.text(name + ": ", ChatMenuStyle.KEY)
                        .append(ChatMenuUtil.text(tracker.status(name), on ? ChatMenuStyle.ACTION_ADD : ChatMenuStyle.MUTED));
                    if (isPlayer && name.matches("[A-Za-z0-9_-]{1,64}")) {
                        String command = "/world tracking ";
                        line = line.append(Component.space()).append(ChatMenuUtil.actionButton(
                            on ? "[Disable]" : "[Enable]", on ? ChatMenuStyle.ACTION_WARNING : ChatMenuStyle.ACTION_ADD,
                            ClickEvent.runCommand(command + (on ? "disable " : "enable ") + name),
                            "Change edit tracking for this world only"))
                            .append(Component.space()).append(ChatMenuUtil.actionButton("[Default]", ChatMenuStyle.ACTION_VIEW,
                                ClickEvent.runCommand(command + "default " + name), "Restore the configured world rule"));
                    }
                    lines.add(line);
                }
                return lines;
            }, "WORLD_NONE");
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

    private String menuWorld(CommandContext ctx, int index) {
        String name = ctx.getArg(index, "");
        if (name.isBlank() && ctx.getSender() instanceof Player player) name = player.getWorld().getName();
        if (!name.matches("[A-Za-z0-9_-]{1,64}") || !worlds.listWorlds().contains(name))
            throw new IllegalArgumentException("Choose a known world by name.");
        return name;
    }

    private List<ChunkEditTracker.Entry> records(String name) throws IOException {
        World live = Bukkit.getWorld(name);
        if (live != null) return tracker.entries(liveTarget(name, live).uuid());
        var target = offline(name);
        // Only the tracker database is read; no world file is opened.
        return tracker.entries(target.uuid());
    }

    private void showInfo(CommandContext ctx) throws IOException {
        if (ctx.numArgs() > 4) throw usage();
        String world = menuWorld(ctx, 2);
        var settings = settings();
        var keepFor = retention(ctx.getArg(3, ""), settings);
        var entries = records(world);
        long modified = entries.stream().filter(row -> row.lastEditMillis() > 0).count();
        long seen = entries.stream().filter(row -> row.lastSeenMillis() > 0).count();
        boolean active = tracker.tracks(world);
        String prefix = "/world trim ";
        var sender = ctx.getSender();
        if (!(sender instanceof Player)) {
            ctx.info(world + ": " + modified + " chunks modified; " + seen + " seen (includes modified).");
            ctx.info("Keep for: " + keepFor.arg() + "; edit tracking: " + (active ? "on" : "off") + ".");
            ctx.info("Preview with " + prefix + world + " <modified|seen> " + keepFor.arg());
            return;
        }
        ChatMenuUtil.render(sender, "World Trim: " + world, "world trim info " + world + " " + keepFor.arg(),
            1, 4, (start, count, isPlayer) -> List.of(
                trimLink("Chunks Modified: " + modified, "[List]", prefix + "list modified " + world, "List recorded edits"),
                trimLink("Chunks Seen: " + seen, "[List]", prefix + "list seen " + world, "List visits and edits"),
                ChatMenuUtil.text("Keep for: " + keepFor.arg() + " ", ChatMenuStyle.KEY).append(ChatMenuUtil.actionButton(
                    "[Change]", ChatMenuStyle.ACTION_EDIT, ClickEvent.suggestCommand(prefix + "info " + world + " "),
                    "Type a duration such as 12mo, 90d or forever")),
                active ? trimLink("Trim preview:", "[Keep modified]", prefix + world + " modified " + keepFor.arg(), "Preview only")
                    .append(Component.space()).append(ChatMenuUtil.actionButton("[Keep seen]", ChatMenuStyle.ACTION_VIEW,
                        ClickEvent.runCommand(prefix + world + " seen " + keepFor.arg()), "Preview only"))
                    : ChatMenuUtil.text("Tracking is off; previews unavailable.", ChatMenuStyle.MUTED)
            ), "WORLD_NONE");
    }

    private static Component trimLink(String title, String label, String command, String hover) {
        return ChatMenuUtil.text(title + " ", ChatMenuStyle.KEY).append(ChatMenuUtil.actionButton(
            label, ChatMenuStyle.ACTION_VIEW, ClickEvent.runCommand(command), hover));
    }

    private static long timestamp(ChunkEditTracker.Entry row, GeneratedChunkTrimPolicy.Mode mode) {
        return mode == GeneratedChunkTrimPolicy.Mode.MODIFIED ? row.lastEditMillis() : row.lastSeenMillis();
    }

    private void showRecords(CommandContext ctx) throws IOException {
        if (ctx.numArgs() < 3 || ctx.numArgs() > 5) throw usage();
        var mode = mode(ctx.getArg(2, ""));
        String world = menuWorld(ctx, 3);
        var matches = records(world).stream().filter(row -> timestamp(row,mode) > 0)
            .sorted(Comparator.comparingLong((ChunkEditTracker.Entry row) -> timestamp(row,mode)).reversed()
                .thenComparingInt(ChunkEditTracker.Entry::chunkX).thenComparingInt(ChunkEditTracker.Entry::chunkZ)).toList();
        if (matches.isEmpty()) {
            ctx.info("No chunks have been recorded as " + mode.label() + " in " + world + ".");
            return;
        }
        String prefix = "world trim list " + mode.label() + " " + world;
        ChatMenuUtil.render(ctx.getSender(), world + ": chunks " + mode.label(), prefix,
            ctx.getArgAsInt(4,1), matches.size(), (start,count,isPlayer) ->
                matches.subList(start, Math.min(start + count, matches.size())).stream().map(row ->
                    ChatMenuUtil.text("(" + row.chunkX() + ", " + row.chunkZ() + ") "
                        + Instant.ofEpochMilli(timestamp(row,mode)) + (row.keep() ? " [Keep]" : ""),
                        ChatMenuStyle.KEY)).toList(), "WORLD_NONE");
    }

    private IllegalArgumentException usage() {
        return new IllegalArgumentException("Use /world trim info [world] [duration], list <modified|seen> [world] [page], "
            + "or <world> <modified|seen> [duration]. Use <world> confirm after reviewing a preview.");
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

    private void confirm(CommandContext ctx,String world) throws IOException {
        Author author = author(ctx,world);
        Instant now = clock.instant();
        var previous = pending.remove(author);
        if (previous == null || !now.isBefore(previous.expires())) {
            ctx.warn("No current preview. Open /world trim info " + world + " and review a preview first.");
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
                    ctx.warn("The world or candidate list changed. Run /world trim " + world + " for a fresh preview.");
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
        pending.put(author,new Preview(now.plus(PREVIEW_LIFETIME),draft));
        if (draft.loaded())
            ctx.warn("Confirming moves anyone in this world to the default world's spawn and saves and unloads it before trimming.");
        ctx.info("A backup is verified before deletion. Confirm within five minutes with /world trim " + author.world() + " confirm.");
        if (ctx.isPlayer()) ((Audience)ctx.getSender()).sendMessage(ChatMenuUtil.actionButton("[Confirm trim]",ChatMenuStyle.ACTION_DELETE,
            ClickEvent.runCommand("/world trim " + author.world() + " confirm"),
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

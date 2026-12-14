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
    private record Draft(OfflineTrimWorld.Target target,Settings settings,ChunkTrimPolicy.Selection candidates,
                         AnvilChunkTrimmer.Plan files,boolean loaded) {}
    private record Preview(UUID id,Instant expires,Draft draft) {}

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
        String world="";
        try {
            var request=WorldTrimArguments.parse(ctx);
            world=request.resolveWorld(ctx);
            if (!worlds.listWorlds().contains(world)) throw new IllegalArgumentException("Unknown world: "+world+".");
            if (confirming) {
                ctx.warn("A world trim is being confirmed. Wait before changing it.");
                return;
            }
            switch (request.action()) {
                case "" -> {
                    if (!request.operands().isEmpty()) throw usage();
                    showMenu(ctx,world);
                }
                case "enable", "disable" -> {
                    if (!request.operands().isEmpty()) throw usage();
                    tracker.setWorldOverride(world,request.action().equals("enable"));
                    clearPreviews(world);
                    showMenu(ctx,world);
                }
                case "preview" -> {
                    if (!request.operands().isEmpty()) throw usage();
                    preview(ctx,world);
                }
                case "confirm" -> {
                    String token=request.confirmation();
                    confirming=true;
                    try { confirm(ctx,world,token); }
                    finally { confirming=false; }
                }
                case "keep", "unkeep" -> {
                    var chunk=request.protectedChunk(ctx,world);
                    protect(ctx,world,chunk.x(),chunk.z(),request.action().equals("keep"));
                }
                default -> throw usage();
            }
        } catch (IllegalArgumentException exception) {
            ctx.error(exception.getMessage());
        } catch (IOException | IllegalStateException exception) {
            logger.log(Level.WARNING,"World trim stopped for "+world,exception);
            ctx.error("World trim stopped: "+exception.getMessage());
        }
    }

    private void showMenu(CommandContext ctx,String world) {
        String status=tracker.status(world);
        if (!(ctx.getSender() instanceof Player player)) {
            ctx.info("Trim "+world+" | Tracking: "+status+".");
            ctx.info("Use /world trim preview world:"+world+" to review candidates.");
            return;
        }
        boolean on=tracker.tracks(world);
        String selected=" world:"+world;
        player.sendMessage(ChatMenuUtil.text("Trim: "+world,ChatMenuStyle.TITLE));
        player.sendMessage(ChatMenuUtil.text("Tracking: "+status+" ",ChatMenuStyle.VALUE)
            .append(ChatMenuUtil.actionButton(on ? "[Disable]" : "[Enable]",
                on ? ChatMenuStyle.ACTION_WARNING : ChatMenuStyle.ACTION_ADD,
                ClickEvent.runCommand("/world trim "+(on ? "disable" : "enable")+selected),"Change chunk tracking"))
            .append(Component.space()).append(ChatMenuUtil.actionButton("[Preview]",ChatMenuStyle.ACTION_VIEW,
                ClickEvent.runCommand("/world trim preview"+selected),"Review eligible recorded chunks")));
    }

    private void clearPreviews(String world) { pending.keySet().removeIf(key -> key.world().equals(world)); }

    private IllegalArgumentException usage() {
        return new IllegalArgumentException("Use /world trim [preview|confirm|enable|disable|keep|unkeep] [world:<name>].");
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
        clearPreviews(world);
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

    private ChunkTrimPolicy.Selection candidates(OfflineTrimWorld.Target target,Settings settings,Instant now) {
        var marks = tracker.entries(target.uuid()).stream().map(row ->
            new ChunkTrimPolicy.Mark(new ChunkTrimPolicy.Key(row.chunkX(),row.chunkZ()),row.lastEditMillis(),row.keep())).toList();
        return settings.policy().select(marks,now);
    }

    private Draft draft(OfflineTrimWorld.Target target,Settings settings,Instant now,boolean loaded) throws IOException {
        var selection = candidates(target,settings,now);
        var coordinates = selection.chunks().stream().map(key -> new AnvilChunkTrimmer.Chunk(key.x(),key.z()))
            .collect(Collectors.toSet());
        return new Draft(target,settings,selection,AnvilChunkTrimmer.preview(target.dimension(),coordinates),loaded);
    }

    private void preview(CommandContext ctx,String world) throws IOException {
        Author author = author(ctx,world);
        pending.remove(author);
        requireTracking(world);
        var settings = settings();
        Instant now = clock.instant();
        World loaded = Bukkit.getWorld(world);
        if (loaded != null) {
            // Only read the currently saved data. Paper owns its lock until confirmation saves and unloads it.
            var target = liveTarget(world,loaded);
            showPreview(ctx,author,draft(target,settings,now,true),now);
        } else {
            var target = offline(world);
            showPreview(ctx,author,OfflineTrimWorld.withLock(target,() -> draft(target,settings,now,false)),now);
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

    private void confirm(CommandContext ctx,String world,String token) throws IOException {
        Author author = author(ctx,world);
        Instant now = clock.instant();
        var previous = pending.get(author);
        if (token!=null && (previous==null || !previous.id().toString().equals(token))) {
            ctx.warn("That confirm link is stale. Use the latest preview.");
            return;
        }
        pending.remove(author);
        if (previous == null || !now.isBefore(previous.expires())) {
            ctx.warn("No current preview. Run /world trim preview world:" + world + ".");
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
            if (!approved.target().equals(target) || !approved.candidates().equals(candidates(target,settings,now))) {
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
                Draft current = draft(target,currentSettings,clock.instant(),false);
                boolean sameFiles = approved.loaded() ? approved.files().sameSelection(current.files())
                    : approved.files().sameAs(current.files());
                if (!approved.target().equals(current.target()) || !approved.settings().equals(currentSettings)
                    || !approved.candidates().equals(current.candidates()) || !sameFiles) {
                    ctx.warn("The world or candidate list changed. Run /world trim preview world:" + world + ".");
                    return null;
                }
                Path backup = directory("chunk-trim/backups").resolve(world + "-" + UUID.randomUUID());
                var retired = current.files().selectedChunks().stream()
                    .map(chunk -> new ChunkEditTracker.Chunk(chunk.x(),chunk.z())).toList();
                // Crash recovery must not make regenerated chunks immediately eligible again.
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
        ctx.info("Trim preview for " + author.world() + ": " + files.chunks()
            + " chunks to trim; " + selection.protectedMarks() + " recent or marked Keep"
            + (selection.withinBuffer() == 0 ? "." : "; " + selection.withinBuffer() + " within the protection buffer."));
        if (files.chunks() == 0) return;
        ctx.info("Only recorded edits at least " + settings.ageMonths() + " months old and outside the "
            + settings.bufferChunks() + "-chunk buffer qualify. Unrecorded chunks are excluded.");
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
        UUID id=UUID.randomUUID();
        pending.put(author,new Preview(id,now.plus(PREVIEW_LIFETIME),draft));
        if (draft.loaded())
            ctx.warn("Confirming moves anyone in this world to the default world's spawn and saves and unloads it before trimming.");
        ctx.info("A backup is verified before deletion. Confirm within five minutes with /world trim confirm world:" + author.world() + ".");
        if (ctx.isPlayer()) ((Audience)ctx.getSender()).sendMessage(ChatMenuUtil.actionButton("[Confirm trim]",ChatMenuStyle.ACTION_DELETE,
            ClickEvent.runCommand("/world trim confirm world:" + author.world() + " preview:" + id),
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

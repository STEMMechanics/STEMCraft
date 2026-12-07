package dev.stemcraft.integration.worldedit;

import com.sk89q.worldedit.EditSession.Stage;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.entity.BaseEntity;
import com.sk89q.worldedit.entity.Entity;
import com.sk89q.worldedit.event.extent.EditSessionEvent;
import com.sk89q.worldedit.extent.AbstractDelegateExtent;
import com.sk89q.worldedit.extent.Extent;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.util.Location;
import com.sk89q.worldedit.util.eventbus.Subscribe;
import com.sk89q.worldedit.util.formatting.text.TextComponent;
import com.sk89q.worldedit.world.biome.BiomeType;
import com.sk89q.worldedit.world.block.BlockStateHolder;
import dev.stemcraft.feature.RegionsFeature;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Clips WorldEdit writes without replacing an installed WorldGuard or FAWE region policy. */
public final class WorldEditModeProtection implements AutoCloseable, Listener {
    private final RegionsFeature regions;
    private final Plugin plugin;
    private final Plugin fawe;
    private final AtomicBoolean warned = new AtomicBoolean();
    private volatile boolean sessionHook;
    private volatile boolean commandFallback;

    public WorldEditModeProtection(RegionsFeature regions) {
        this.regions = regions;
        plugin = JavaPlugin.getProvidingPlugin(getClass());
        fawe = Bukkit.getPluginManager().getPlugin("FastAsyncWorldEdit");
    }

    public void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        try {
            WorldEdit.getInstance().getEventBus().register(this);
            sessionHook = true;
            if (fawe != null) EditSessionEvent.class.getMethod("setCancelled", boolean.class);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            commandFallback = true;
            warnOnce("WorldEdit protection is using the command fallback: " + exception);
        }
    }

    @Override
    public void close() {
        HandlerList.unregisterAll(this);
        if (sessionHook) WorldEdit.getInstance().getEventBus().unregister(this);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        if (!commandFallback || !regions.captureEditBoundary(event.getPlayer()).active()) return;
        String label = event.getMessage().substring(1).split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        org.bukkit.command.Command command = Bukkit.getCommandMap().getCommand(label);
        if (label.startsWith("/") || label.startsWith("worldedit:") || label.startsWith("fastasyncworldedit:")
            || (command instanceof PluginIdentifiableCommand identified
                && (identified.getPlugin().getName().equals("WorldEdit") || identified.getPlugin() == fawe))) {
            event.setCancelled(true);
            event.getPlayer().sendPlainMessage("WorldEdit is unavailable here because the game-mode boundary cannot be checked.");
        }
    }

    @Subscribe
    public void onEditSession(EditSessionEvent event) {
        boolean fast = fawe != null && fawe.isEnabled();
        if ((event.getStage() != Stage.BEFORE_CHANGE
            && (fast || event.getStage() != Stage.BEFORE_HISTORY)) || event.getWorld() == null
            || !(event.getActor() instanceof com.sk89q.worldedit.entity.Player actor)) {
            return;
        }

        String targetWorld = event.getWorld().getName();
        RegionsFeature.EditBoundary boundary;
        try {
            boundary = capture(actor.getUniqueId(), targetWorld);
        } catch (RuntimeException | ExecutionException | TimeoutException exception) {
            deny(event, "The server could not check the game-mode boundary.");
            return;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            deny(event, "The game-mode boundary check was interrupted.");
            return;
        }
        if (boundary == null || !boundary.active()) {
            return;
        }

        if (fast) {
            if (boundary.supportsAsync()) {
                try {
                    if (FaweModeProtection.install(fawe.getClass().getClassLoader(), event.getExtent(),
                        p -> boundary.allows(p.x(), p.y(), p.z()), () -> actor.print(
                        TextComponent.of("Skipped changes not permitted by the game-mode boundary.")))) {
                        return;
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
                    warnOnce("FAWE protection hook is unavailable: " + exception);
                }
            }
            // FAWE can bypass normal WorldEdit extents for queued/parallel writes. Do not
            // pretend that an ordinary extent covers this case.
            deny(event, "This FAWE edit cannot be safely clipped at a STEMCraft game-mode boundary.");
            return;
        }

        org.bukkit.World world = Bukkit.isPrimaryThread() ? Bukkit.getWorld(targetWorld) : null;
        event.setExtent(new ClippedExtent(event.getExtent(), pos -> Bukkit.isPrimaryThread() && world != null
            && boundary.allows(new org.bukkit.Location(world, pos.x(), pos.y(), pos.z())), () -> actor.print(
            TextComponent.of("Skipped changes across the game-mode boundary."))));
    }

    private RegionsFeature.EditBoundary capture(UUID playerId, String targetWorld)
        throws ExecutionException, InterruptedException, TimeoutException {
        Callable<RegionsFeature.EditBoundary> read = () -> {
            Player player = Bukkit.getPlayer(playerId);
            org.bukkit.World world = Bukkit.getWorld(targetWorld);
            if (player == null || world == null) {
                throw new IllegalStateException("Edit player or world is unavailable");
            }
            if (!world.equals(player.getWorld())) {
                if (regions.hasEditBoundary(world) || regions.hasEditBoundary(player.getWorld())) {
                    throw new IllegalStateException("Cross-world edit with a game-mode boundary");
                }
                return null;
            }
            return regions.captureEditBoundary(player);
        };
        if (Bukkit.isPrimaryThread()) {
            try {
                return read.call();
            } catch (Exception exception) {
                throw new ExecutionException(exception);
            }
        }
        Future<RegionsFeature.EditBoundary> task = Bukkit.getScheduler().callSyncMethod(plugin, read);
        try {
            return task.get(2, TimeUnit.SECONDS);
        } finally {
            if (!task.isDone()) task.cancel(false);
        }
    }

    private void deny(EditSessionEvent event, String message) {
        event.getActor().print(TextComponent.of(message));
        if (fawe != null && fawe.isEnabled()) {
            try {
                // FAWE's session builder honours cancellation before choosing the queue path.
                event.getClass().getMethod("setCancelled", boolean.class).invoke(event, true);
                return;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
                commandFallback = true;
                warnOnce("FAWE does not expose edit cancellation. Check your FAWE version: " + exception);
            }
        }
        event.setExtent(new ClippedExtent(event.getExtent(), pos -> false, () -> { }));
    }

    private void warnOnce(String warning) {
        if (warned.compareAndSet(false, true)) plugin.getLogger().warning(warning);
    }

    static final class ClippedExtent extends AbstractDelegateExtent {
        private final Predicate<BlockVector3> allowed;
        private final Runnable notice;
        private final AtomicBoolean notified = new AtomicBoolean();

        ClippedExtent(Extent extent, Predicate<BlockVector3> allowed, Runnable notice) {
            super(extent);
            this.allowed = allowed;
            this.notice = notice;
        }

        private boolean permits(BlockVector3 position) {
            if (allowed.test(position)) return true;
            if (notified.compareAndSet(false, true)) notice.run();
            return false;
        }

        @Override
        public <T extends BlockStateHolder<T>> boolean setBlock(BlockVector3 pos, T block)
            throws WorldEditException {
            return permits(pos) && super.setBlock(pos, block);
        }

        @Override
        public boolean setBiome(BlockVector3 pos, BiomeType biome) {
            // Minecraft changes biomes in 4 x 4 x 4 cells, not one block.
            int x = pos.x() & ~3;
            int y = pos.y() & ~3;
            int z = pos.z() & ~3;
            for (int dx = 0; dx < 4; dx++) {
                for (int dy = 0; dy < 4; dy++) {
                    for (int dz = 0; dz < 4; dz++) {
                        if (!permits(BlockVector3.at(x + dx, y + dy, z + dz))) return false;
                    }
                }
            }
            return super.setBiome(pos, biome);
        }

        @Override
        public Entity createEntity(Location location, BaseEntity entity) {
            return permits(location.toVector().toBlockPoint()) ? super.createEntity(location, entity) : null;
        }
    }
}

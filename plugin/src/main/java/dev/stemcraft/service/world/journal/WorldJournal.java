package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import io.papermc.paper.event.block.BlockBreakBlockEvent;
import dev.stemcraft.api.command.CommandContext;
import dev.stemcraft.api.util.chatmenu.ChatMenuStyle;
import dev.stemcraft.api.util.chatmenu.ChatMenuUtil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import dev.stemcraft.integration.worldedit.WorldEditJournalBridge;
import dev.stemcraft.integration.worldedit.WorldEditTileSnapshot;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.TileState;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Event;
import org.bukkit.block.data.type.Door;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ItemDespawnEvent;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.regex.Pattern;

/** Observes successful Paper events; does not infer an actor for environmental damage. */
public final class WorldJournal {
    private static final String EXTERNAL_TASK = "world-journal-external";
    private static final String MAINTENANCE = "world-journal-maintenance";
    private static final int QUERY_LIMIT = 15;
    private static final int ROLLBACK_PREVIEW_LIMIT = 500;
    private static final int MAX_CELLS_PER_TICK = 4000;
    private final STEMCraftAPI api;
    private final JournalStore store;
    private final JournalEntityAudit entityAudit;
    private final JournalPlayerDeath playerDeaths=new JournalPlayerDeath();
    private record DeathReturn(JournalPlayerDeath.Proof proof,UUID token) {}
    private final Map<ApprovalKey,DeathReturn> deathReturns=new HashMap<>();
    private final JournalMobDeath mobDeath=new JournalMobDeath();
    private final Map<ApprovalKey,MobRevival> mobRevivalApprovals=new HashMap<>();
    private record MobRevival(JournalEntityAudit.Entry row,JournalMobDeath.Ready proof,UUID token) {}
    private final JournalMobRemoval mobRemoval=new JournalMobRemoval();
    private final Map<ApprovalKey,MobRemovalApproval> mobRemovalApprovals=new HashMap<>();
    private record MobRemovalApproval(JournalEntityAudit.Entry spawn,JournalMobRemoval.Witness witness,UUID token) {}
    private final JournalFallingBlocks fallingBlocks;
    private final JournalWaterOrigins waterOrigins=new JournalWaterOrigins();
    private final JournalWaterDrops waterDrops=new JournalWaterDrops();
    private final JournalSurvivalPickupAudit survivalPickups=new JournalSurvivalPickupAudit();
    private final JournalSurvivalBreak survivalBreaks=new JournalSurvivalBreak();
    private final JournalIncidentOrigins incidentOrigins=new JournalIncidentOrigins();
    private final ExternalJournalQueue externalQueue=new ExternalJournalQueue();
    private WorldEditJournalBridge externalBridge;
    private final Set<UUID> externalGaps=new HashSet<>();
    private boolean externalHookFailed;
    private boolean bridgeTracksFawe;
    private boolean externalEdits;
    private final Map<UUID,Long> recentFawe=new HashMap<>();

    private List<Pattern> worlds = List.of();
    private int retentionMonths;
    private boolean ready;
    private boolean rollbackEnabled;
    // Durable block edits use operation IDs. Ephemeral drop, player and incident
    // proofs still expire on startup, regardless of shutdown status.
    private final Map<UUID,JournalStore.Boundary> historyFloors=new HashMap<>();
    private final Map<String,JournalStore.Boundary> recordingGaps=new HashMap<>();
    private JournalStore.Boundary startup;
    private final Map<String,Boolean> worldOverrides=new HashMap<>();
    private final Map<UUID,String> observedWorldNames=new HashMap<>();
    private static final String MANAGE_PERMISSION="stemcraft.command.world.audit.manage";
    private record PurgeApproval(UUID id,JournalStore.PurgePlan plan,boolean disable,long expires) {}
    private final Map<ApprovalKey,PurgeApproval> purgeApprovals=new HashMap<>();
    private record ApprovalKey(String subject,UUID world) {}
    private record ReviewedRollback(JournalRollbackPlanner.Plan plan,List<JournalSurvivalBreak.Proof> drops) {}
    private record ApprovedRollback(UUID id,JournalStore.Filter filter,long after,boolean strict,boolean keepDrops,long expires,
                                    ReviewedRollback reviewed) {}
    private final Map<ApprovalKey,ApprovedRollback> approvals = new HashMap<>();
    private final JournalHopperWitness hopperWitness=new JournalHopperWitness();
    private final JournalInventoryTransfers playerTransfers;
    private record ApprovedInventory(UUID id,long expires,JournalInventoryTransfers.Verified checked) {}
    private final Map<ApprovalKey,ApprovedInventory> inventoryApprovals=new HashMap<>();
    private record ApprovedWater(UUID id,UUID cause,long expires,JournalWaterRollback.Candidate candidate) {}
    private final Map<ApprovalKey,ApprovedWater> waterApprovals=new HashMap<>();
    private record ApprovedBasin(UUID id,long expires,JournalWaterBasin.Candidate candidate) {}
    private final Map<ApprovalKey,ApprovedBasin> basinApprovals=new HashMap<>();
    private record ApprovedReclaim(UUID id,long expires,JournalSurvivalBreak.Candidate candidate) {}
    private final Map<ApprovalKey,ApprovedReclaim> reclaimApprovals=new HashMap<>();
    private record ApprovedRecovery(UUID id,long expires,JournalPlainRecovery.Candidate candidate,
                                    JournalMobSettlement.Receipt mob,JournalDropSettlement.Candidate drop,JournalPlayerSettlement.Candidate player,JournalTileSettlement.Candidate tile,JournalEnvironmentSettlement.Candidate environment,
                                    JournalDeathSettlement.Receipt death) {}
    private final Map<ApprovalKey,ApprovedRecovery> recoveryApprovals=new HashMap<>();
    private record ApprovedPiston(UUID id,long operation,long expires,JournalPistonRollback.Candidate candidate) {}
    private final Map<ApprovalKey,ApprovedPiston> pistonApprovals=new HashMap<>();
    private record ApprovedIncident(UUID id,JournalIncidentOrigins.Kind kind,UUID cause,long expires,JournalRollbackPlanner.Plan plan) {}
    private final Map<ApprovalKey,ApprovedIncident> incidentApprovals=new HashMap<>();
    private static final int WATER_HISTORY_LIMIT=4096;

    private boolean failed;
    private boolean queued;
    private int queuedCells;
    private final Map<Cell,Integer> observed = new HashMap<>();
    private final List<Observation> pending = new ArrayList<>();
    private record Cell(UUID world,int x,int y,int z) {}
    private record Snapshot(Cell cell,String data,byte[] items,boolean tile,boolean ordinaryChest) {}
    private static final int MAX_PENDING_PISTONS = 256;
    private static final int MAX_SETTLE_TICKS = 8;
    private final List<PendingPiston> pistonStrokes = new ArrayList<>();
    private final Set<UUID> pistonGaps = new HashSet<>();
    private static final class PendingPiston {
        final JournalPistonMove.Stroke stroke;
        final List<Snapshot> before;
        final long time;
        final boolean extending;
        boolean overlapped;
        PendingPiston(JournalPistonMove.Stroke stroke,List<Snapshot> before,long time,boolean extending) {
            this.stroke=stroke; this.before=before; this.time=time; this.extending=extending;
        }
    }
    private record Observation(String actor,UUID actorId,String mode,String action,long time,List<Snapshot> snapshots,
                               UUID incidentId) {}
    public WorldJournal(STEMCraftAPI api) {
        this.api=api;
        store=new JournalStore(api);
        entityAudit=new JournalEntityAudit(api,store);
        playerTransfers=new JournalInventoryTransfers(api,store,survivalPickups.trail,entityAudit);
        fallingBlocks=new JournalFallingBlocks(world -> ready && !failed && matches(world),operation -> {
            flush();
            World world=Bukkit.getWorld(operation.world());
            if (ready && !failed && world!=null && matches(world) && operation.time()>=captureSince(world)) {
                try { store.appendBatch(List.of(operation)); }
                catch (RuntimeException error) { failure("Could not persist a falling-block observation.",error); }
            }
        },(world,detail) -> api.messages().warn("Falling block in world "+world+" is audit-only: "+detail+"."),
            (delay,task) -> api.tasks().runLater(delay,task));
    }

    public void start() {
        var config = api.config().load("config.yml");
        if (config == null || !config.getBoolean("world-journal.enabled",true)) {
            store.interruptHistory();
            return;
        }
        retentionMonths = Math.clamp(config.getInt("world-journal.retention-months",4),1,120);
        Object configured = config.get("world-journal.worlds");
        Object raw = configured==null ? List.of("survival","survival_*") : configured;
        externalEdits=config.getBoolean("world-journal.external-edits",true);
        if (!(raw instanceof List<?> names) || names.isEmpty() || names.size()>64
            || names.stream().anyMatch(n -> !(n instanceof String name) || !name.matches("[A-Za-z0-9_*-]{1,64}"))) {
            store.interruptHistory();
            api.messages().error("Journal disabled: configure world-journal.worlds with exact names or * globs.");
            return;
        }
        worlds = names.stream().map(n -> String.join(".*",Arrays.stream(n.toString().split("\\*", -1))
            .map(Pattern::quote).toList())).map(Pattern::compile).toList();
        try {
            store.start();
            historyFloors.clear();
            recordingGaps.clear();
            historyFloors.putAll(store.beginHistory());
            worldOverrides.clear();
            worldOverrides.putAll(store.worldOverrides());
            startup=new JournalStore.Boundary(store.lastOperation(),System.currentTimeMillis());
            rollbackEnabled = config.getBoolean("world-journal.rollback-enabled",true);
            ready = true;
        } catch (IllegalStateException e) {
            api.messages().error("Journal could not start.",e);
            return;
        }
        var events = api.events();
        events.register(BlockPlaceEvent.class,e -> {
            if (!e.canBuild()) return;
            var before=e.getBlockReplacedState();
            if (!(e instanceof BlockMultiPlaceEvent) && ready && !failed && matches(before.getWorld())
                && e.getBlockPlaced().getType()==Material.VINE && before.getType().isAir()) {
                var cause=incidentOrigins.start(JournalIncidentOrigins.Kind.VINES,incidentCell(e.getBlockPlaced()),
                    waterActor(e.getPlayer()),System.currentTimeMillis());
                if (cause!=null) {
                    observeAttributed(cause.actor(),"vine-root",List.of(before),cause.id());
                    return;
                }
            }
            observe(e.getPlayer(),"place",e instanceof BlockMultiPlaceEvent multi
                ? multi.getReplacedBlockStates() : List.of(before));
        }, EventPriority.MONITOR,true);
        events.register(BlockBreakEvent.class,e -> {
            var block=e.getBlock();
            UUID proof=ready && !failed && matches(block.getWorld()) && e.getPlayer().getGameMode()==GameMode.SURVIVAL
                ? survivalBreaks.begin(e,Bukkit.getCurrentTick()) : null;
            if (proof==null) observe(e.getPlayer(),"break",JournalBlockPair.snapshot(block));
            else {
                waterOrigins.forget(waterCell(block));
                observeAttributed(waterActor(e.getPlayer()),JournalSurvivalBreak.ACTION,List.of(block.getState()),proof);
            }
        },EventPriority.MONITOR,true);
        events.register(BlockDropItemEvent.class,e -> {
            if (ready && !failed && matches(e.getBlock().getWorld())) survivalBreaks.drops(e,Bukkit.getCurrentTick());
        },EventPriority.MONITOR,false);
        events.register(PlayerInteractEvent.class,e -> {
            var block=e.getClickedBlock();
            if (e.getAction()!=Action.RIGHT_CLICK_BLOCK || block==null || e.getHand()!=EquipmentSlot.HAND
                || e.useInteractedBlock()==Event.Result.DENY) return;
            var data=block.getBlockData();
            if (data instanceof Door || data instanceof TrapDoor)
                observe(e.getPlayer(),"door-interact",JournalBlockPair.snapshot(block));
        },EventPriority.MONITOR,true);
        events.register(BlockRedstoneEvent.class,e -> {
            var block=e.getBlock();
            var data=block.getBlockData();
            if (e.getOldCurrent()!=e.getNewCurrent() && (data instanceof Door || data instanceof TrapDoor))
                observe(null,"door-redstone",JournalBlockPair.snapshot(block));
        },EventPriority.MONITOR,false);
        events.register(BlockBurnEvent.class,this::fireBurn,EventPriority.MONITOR,true);
        events.register(BlockIgniteEvent.class,this::fireIgnite,EventPriority.MONITOR,true);
        events.register(ChunkUnloadEvent.class,e -> {
            incidentOrigins.unload(e.getWorld().getUID(),e.getChunk().getX(),e.getChunk().getZ());
        },EventPriority.MONITOR,true);
        events.register(BlockFromToEvent.class,this::waterFlow,EventPriority.MONITOR,true);
        events.register(BlockBreakBlockEvent.class,e -> {
            if (e.getSource()!=null && e.getSource().getType()==Material.WATER
                && JournalWaterRollback.washable(e.getBlock().getBlockData().getAsString()))
                waterDrops.breaking(e,waterCell(e.getBlock()),waterCell(e.getSource()),Bukkit.getCurrentTick());
        },EventPriority.HIGHEST,false);
        events.register(ItemSpawnEvent.class,e -> {
            survivalPickups.track(playerDeaths.spawning(e,Bukkit.getCurrentTick()));
            waterDrops.spawning(e,Bukkit.getCurrentTick());
            survivalPickups.track(mobDeath.itemSpawn(e,Bukkit.getCurrentTick()));
        },EventPriority.LOWEST,false);
        events.register(ItemMergeEvent.class,e -> {
            invalidateItemEvidence(e.getEntity().getUniqueId());
            invalidateItemEvidence(e.getTarget().getUniqueId());
        },EventPriority.MONITOR,true);
        events.register(ItemDespawnEvent.class,e -> invalidateItemEvidence(e.getEntity().getUniqueId()),EventPriority.MONITOR,true);
        events.register(EntityPickupItemEvent.class,e -> {
            if (!Bukkit.isPrimaryThread()) return;
            var item=e.getItem().getUniqueId();
            int tick=Bukkit.getCurrentTick();
            var origin=survivalPickups.take(item,survivalBreaks.pickupProof(item,tick),tick);
            survivalPickups.invalidate(item);
            if (!e.isCancelled()) invalidateItemEvidence(item);
            if (ready && !failed && matches(e.getItem().getWorld())) survivalPickups.witness(e,origin,tick);
        },EventPriority.MONITOR,false);
        events.register(org.bukkit.event.entity.EntityRemoveEvent.class,e ->
            entityAudit.enqueue(survivalPickups.completed(e,Bukkit.getCurrentTick(),System.currentTimeMillis())),
            EventPriority.MONITOR,false);
        events.register(InventoryPickupItemEvent.class,e -> invalidateItemEvidence(e.getItem().getUniqueId()),EventPriority.MONITOR,true);
        events.register(FluidLevelChangeEvent.class,e -> {
            var target=e.getBlock();
            long now=System.currentTimeMillis();
            var origin=waterOrigins.at(waterCell(target),now);
            var next=e.getNewData().getMaterial();
            if (next!=Material.WATER && !next.isAir()) {
                waterOrigins.forget(waterCell(target));
                origin=null;
            }
            if (origin!=null && !singleWaterSource(target,origin,now)) origin=null;
            observeWater(origin,"fluid-level",target);
        },EventPriority.MONITOR,true);
        events.register(SpongeAbsorbEvent.class,e -> observe(null,"sponge",e.getBlocks().stream()
            .map(s -> s.getBlock().getState()).toList()),EventPriority.MONITOR,true);
        events.register(BlockPistonExtendEvent.class,e ->
            piston(true,e.getBlock(),e.getBlocks()),EventPriority.MONITOR,true);
        events.register(BlockPistonRetractEvent.class,e ->
            piston(false,e.getBlock(),e.getBlocks()),EventPriority.MONITOR,true);
        events.register(BlockFormEvent.class,e -> block("form",e.getBlock()),EventPriority.MONITOR,true);
        events.register(BlockSpreadEvent.class,this::naturalSpread,EventPriority.MONITOR,true);
        events.register(BlockFadeEvent.class,e -> {
            var cause=JournalIncidentRollback.fire(e.getBlock().getBlockData().getAsString())
                ? incidentOrigins.at(JournalIncidentOrigins.Kind.FIRE,incidentCell(e.getBlock()),System.currentTimeMillis()) : null;
            observeIncident(cause,"fire-fade","fade",e.getBlock());
        },EventPriority.MONITOR,true);
        events.register(BlockGrowEvent.class,e -> {
            var cause=e.getBlock().getType()==Material.VINE && e.getNewState().getType()==Material.VINE
                ? incidentOrigins.at(JournalIncidentOrigins.Kind.VINES,incidentCell(e.getBlock()),System.currentTimeMillis()) : null;
            observeIncident(cause,"vine-grow","grow",e.getBlock());
        },EventPriority.MONITOR,true);
        events.register(LeavesDecayEvent.class,e -> block("decay",e.getBlock()),EventPriority.MONITOR,true);
        events.register(EntityChangeBlockEvent.class,e -> {
            var block=e.getBlock();
            var cell=new Cell(block.getWorld().getUID(),block.getX(),block.getY(),block.getZ());
            if (!observed.containsKey(cell) && !fallingOverlapsPiston(cell) && fallingBlocks.capture(e)) {
                incidentOrigins.invalidate(incidentCell(block),null);
                waterOrigins.forget(waterCell(block));
                return;
            }
            observe(e.getEntity() instanceof Player p ? p : null,"entity-change",List.of(block.getState()));
        },EventPriority.MONITOR,true);
        events.register(org.bukkit.event.entity.CreatureSpawnEvent.class,e -> {
            if (ready && !failed && matches(e.getEntity().getWorld())) { entityAudit.spawn(e); mobRemoval.observe(e); }
        },EventPriority.MONITOR,true);
        events.register(org.bukkit.event.entity.EntityDeathEvent.class,e -> {
            if (ready && !failed && rollbackEnabled && matches(e.getEntity().getWorld()))
                mobDeath.markDeathLoot(e,Bukkit.getCurrentTick());
        },EventPriority.HIGHEST,true);
        events.register(org.bukkit.event.entity.EntityDeathEvent.class,e -> {
            mobDeath.finishDeath(e);
            mobRemoval.forget(e.getEntity().getUniqueId());
            if (ready && !failed && matches(e.getEntity().getWorld())) {
                entityAudit.death(e);
            }
        },EventPriority.MONITOR,false);
        events.register(BlockExplodeEvent.class,e -> observe(null,e.getYield()==0.0f ? JournalEmptyChest.NO_DROPS_EXPLOSION : "explosion",e.blockList().stream().map(Block::getState).toList()),EventPriority.MONITOR,true);
        events.register(EntityExplodeEvent.class,e -> observe(null,e.getYield()==0.0f ? JournalEmptyChest.NO_DROPS_EXPLOSION : "explosion",e.blockList().stream().map(Block::getState).toList()),EventPriority.MONITOR,true);
        events.register(StructureGrowEvent.class,e -> observe(e.getPlayer(),"structure-growth",e.getBlocks().stream()
            .map(s -> s.getBlock().getState()).toList()),EventPriority.MONITOR,true);
        events.register(PlayerBucketFillEvent.class,e -> observe(e.getPlayer(),"bucket-fill",List.of(e.getBlock().getState())),EventPriority.MONITOR,true);
        events.register(PlayerBucketEmptyEvent.class,e -> {
            Block target=e.getBlock();
            boolean fresh=target.getType().isAir() || JournalWaterRollback.dryFixture(target.getBlockData().getAsString());
            var actor=waterActor(e.getPlayer());
            var targetCell=waterCell(target);
            waterOrigins.forget(targetCell);
            long now=System.currentTimeMillis();
            var origin=ready && !failed && matches(target.getWorld()) && fresh && e.getBucket()==Material.WATER_BUCKET
                ? waterOrigins.bucket(targetCell,actor,now) : null;
            if (origin!=null) singleWaterSource(target,origin,now);
            observeAttributed(actor,"bucket-empty",List.of(target.getState()),origin==null ? null : origin.chain());
        },EventPriority.MONITOR,true);
        events.register(InventoryClickEvent.class,e -> {
            var player=e.getWhoClicked() instanceof Player p ? p : null;
            if (e.isCancelled()) {
                if (player!=null) playerTransfers.playerChanged(player.getUniqueId());
                return;
            }
            var collection=playerTransfers.beforeCollection(e);
            var placement=player==null ? null : playerTransfers.beforePlacement(player,e);
            var states=inventory(e.getView().getTopInventory());
            observe(player,"container-click",states);
            if (player!=null) {
                World world=player.getWorld();
                boolean isolated=!states.isEmpty() && states.size()<=2
                    && states.stream().allMatch(state -> Integer.valueOf(1).equals(observed.get(snapshotCell(state))));
                playerTransfers.click(e,isolated,
                    () -> ready && !failed && matches(world),this::flush,collection,placement);
                // A staged transfer has already consumed its source trace. Unsupported clicks
                // must break the trail even if the endpoint later returns to the same bytes.
                survivalPickups.trail.quit(player.getUniqueId());
            }
            for (var state:states) survivalPickups.trail.touched(new JournalRollbackPlanner.Cell(
                state.getWorld().getUID(),state.getX(),state.getY(),state.getZ()));
        },EventPriority.MONITOR,false);
        events.register(InventoryCloseEvent.class,playerTransfers::close,EventPriority.MONITOR,true);
        events.register(InventoryOpenEvent.class,e -> playerTransfers.playerChanged(e.getPlayer().getUniqueId()),EventPriority.MONITOR,true);
        events.register(InventoryDragEvent.class,e -> {
            var player=e.getWhoClicked() instanceof Player p ? p : null;
            var proof=playerTransfers.beforeDrag(e);
            if (player!=null) {
                survivalPickups.trail.quit(player.getUniqueId());
                playerTransfers.playerChanged(player.getUniqueId());
            }
            if (!e.isCancelled()) observe(player,"container-drag",inventory(e.getView().getTopInventory()));
            if (player!=null) playerTransfers.retainDrag(player,proof);
        },EventPriority.MONITOR,false);
        events.register(io.papermc.paper.event.player.PlayerInventorySlotChangeEvent.class,
            e -> playerTransfers.slotChanged(e.getPlayer()),EventPriority.MONITOR,true);
        events.register(org.bukkit.event.player.PlayerQuitEvent.class,e -> {
            flush();
            survivalPickups.trail.quit(e.getPlayer().getUniqueId());
            playerDeaths.forget(e.getPlayer().getUniqueId());
            deathReturns.values().removeIf(returning->returning.proof().player()==e.getPlayer());
            playerTransfers.quit(e.getPlayer(),ready && !failed && matches(e.getPlayer().getWorld())
                && e.getReason()==org.bukkit.event.player.PlayerQuitEvent.QuitReason.DISCONNECTED);
        },EventPriority.MONITOR,true);
        events.register(org.bukkit.event.player.AsyncPlayerPreLoginEvent.class,
            playerTransfers::preLogin,EventPriority.MONITOR,true);
        events.register(org.bukkit.event.player.PlayerJoinEvent.class,e -> {
            flush();
            playerTransfers.join(e.getPlayer(),ready && !failed && matches(e.getPlayer().getWorld()));
        },EventPriority.MONITOR,true);
        events.register(org.bukkit.event.player.PlayerDropItemEvent.class,e -> playerTransfers.playerChanged(e.getPlayer().getUniqueId()),EventPriority.MONITOR,true);
        events.register(org.bukkit.event.player.PlayerTeleportEvent.class,e -> playerTransfers.playerChanged(e.getPlayer().getUniqueId()),EventPriority.MONITOR,true);
        events.register(org.bukkit.event.player.PlayerGameModeChangeEvent.class,e -> playerTransfers.playerChanged(e.getPlayer().getUniqueId()),EventPriority.MONITOR,true);
        events.register(org.bukkit.event.entity.PlayerDeathEvent.class,e -> {
            if (ready && !failed && rollbackEnabled && matches(e.getEntity().getWorld()))
                playerDeaths.mark(e,Bukkit.getCurrentTick());
        },EventPriority.HIGHEST,true);
        events.register(org.bukkit.event.entity.PlayerDeathEvent.class,e -> {
            survivalPickups.trail.quit(e.getEntity().getUniqueId());
            playerTransfers.playerChanged(e.getEntity().getUniqueId());
            if (ready && !failed && matches(e.getEntity().getWorld()))
                entityAudit.enqueue(playerDeaths.finish(e,Bukkit.getCurrentTick()));
            else playerDeaths.forget(e.getEntity().getUniqueId());
        },EventPriority.MONITOR,false);
        events.register(EntityPickupItemEvent.class,e -> {
            if (e.getEntity() instanceof Player player) playerTransfers.playerChanged(player.getUniqueId());
        },EventPriority.MONITOR,true);
        events.register(HopperInventorySearchEvent.class,e -> {
            if (e.getContainerType()==HopperInventorySearchEvent.ContainerType.SOURCE
                && ready && !failed && matches(e.getBlock().getWorld())) hopperWitness.search(
                    e,e.getInventory()==null || e.getInventory().isEmpty()?List.of():inventory(e.getInventory()),Bukkit.getCurrentTick());
        },EventPriority.MONITOR,true);
        events.register(InventoryMoveItemEvent.class,e -> {
            var source=inventory(e.getSource());
            var destination=inventory(e.getDestination());
            var early=hopperWitness.take(source,destination,e.getInitiator(),Bukkit.getCurrentTick());
            if (e.isCancelled()) return;
            var states=new ArrayList<>(early==null?source:List.of(early));
            states.addAll(destination);
            observe(null,"container-transfer",states);
        },EventPriority.MONITOR,false);
        events.register(InventoryPickupItemEvent.class,e ->
            observe(null,"container-pickup",inventory(e.getInventory())),EventPriority.MONITOR,true);
        events.register(com.destroystokyo.paper.event.entity.EntityAddToWorldEvent.class,e -> {
            mobRemoval.added(e.getEntity()); mobDeath.added(e.getEntity(),Bukkit.getCurrentTick());
        },EventPriority.MONITOR,true);
        events.register(com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent.class,e -> {
            if (e.getEntity() instanceof org.bukkit.entity.Item) {
                playerDeaths.invalidate(e.getEntity().getUniqueId());
                survivalPickups.forgetDrop(e.getEntity().getUniqueId());
            }
            mobRemoval.forget(e.getEntity().getUniqueId()); mobDeath.invalidate(e.getEntity().getUniqueId());
        },EventPriority.MONITOR,true);
        events.register(com.destroystokyo.paper.event.entity.ExperienceOrbMergeEvent.class,e -> {
            mobDeath.invalidate(e.getMergeSource().getUniqueId()); mobDeath.invalidate(e.getMergeTarget().getUniqueId());
        },EventPriority.MONITOR,true);
        events.register(com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent.class,
            e -> mobDeath.invalidate(e.getExperienceOrb().getUniqueId()),EventPriority.MONITOR,true);
        events.register(org.bukkit.event.entity.EntityDamageEvent.class,e -> {
            mobRemoval.forget(e.getEntity().getUniqueId());
            if (ready && !failed && rollbackEnabled && matches(e.getEntity().getWorld())) mobDeath.damage(e,Bukkit.getCurrentTick());
        },EventPriority.MONITOR,true);
        events.register(org.bukkit.event.player.PlayerInteractEntityEvent.class,e -> mobRemoval.forget(e.getRightClicked().getUniqueId()),EventPriority.MONITOR,true);
        events.register(org.bukkit.event.entity.EntityTeleportEvent.class,e -> mobRemoval.forget(e.getEntity().getUniqueId()),EventPriority.MONITOR,true);
        api.tasks().repeating(MAINTENANCE,1200,20L*60*60,this::prune);
        if (externalEdits) {
            updateExternal();
            api.tasks().repeating(EXTERNAL_TASK,1,1,this::updateExternal);
        }
    }

    public void stop() {
        if (externalBridge!=null) {
            externalBridge.close();
            externalBridge=null;
        }
        if (ready) {
            flush();
            entityAudit.flush();
            var continued=new HashMap<UUID,JournalStore.Boundary>();
            if (!failed && !externalHookFailed) for (World world:Bukkit.getWorlds()) {
                var id=world.getUID();
                if (matches(world) && !pistonApplyBlocked(world) && !externalGaps.contains(id)
                    && !externalQueue.hasPending(id) && !externalQueue.hasFaweWrites(id))
                    continued.put(id,historyFloor(world));
            }
            try { store.endHistory(continued); }
            catch (IllegalStateException e) { failure("Could not save journal recording continuity.",e); }
        }
        entityAudit.clear();
        mobRemoval.clear();
        playerDeaths.clear();
        deathReturns.clear();
        mobDeath.clear();
        mobRevivalApprovals.clear();
        mobRemovalApprovals.clear();
        ready=false;
        api.tasks().cancel(EXTERNAL_TASK);
        approvals.clear();
        purgeApprovals.clear();
        inventoryApprovals.clear();
        playerTransfers.clear();
        recordingGaps.clear();
        historyFloors.clear();
        observedWorldNames.clear();
        worldOverrides.clear();
        waterApprovals.clear();
        basinApprovals.clear();
        reclaimApprovals.clear();
        survivalBreaks.clear();
        survivalPickups.clear();
        recoveryApprovals.clear();
        pistonApprovals.clear();
        waterOrigins.clear();
        waterDrops.clear();
        incidentApprovals.clear();
        incidentOrigins.clear();
        api.tasks().cancel(MAINTENANCE);
    }
    public void flush() { flush(null); }

    private void flush(UUID alreadyFenced) {
        queued=false;
        var outside=externalQueue.drain();
        var gaps=externalQueue.drainGaps();
        for (var gap:gaps.entrySet()) if (externalGaps.add(gap.getKey()))
            api.messages().warn("Journal external edit coverage is incomplete in world " + gap.getKey() + ": " + gap.getValue());
        if (pending.isEmpty() && outside.isEmpty()) return;
        try {
            List<JournalStore.PendingOperation> operations = new ArrayList<>();
            // Count both sources before accepting either side of a same-tick editor/Bukkit collision.
            for (var batch:outside) for (var block:batch.cells())
                observed.merge(new Cell(batch.world(),block.x(),block.y(),block.z()),1,Integer::sum);
            var shadow = new HashMap<Cell,Snapshot>();
            for (var event: pending.reversed()) {
                // A missing drop witness still leaves the ordinary block observation, never a right to reclaim.
                boolean witnessed=JournalSurvivalBreak.ACTION.equals(event.action())
                    && survivalBreaks.observed(event.incidentId(),Bukkit.getCurrentTick());
                boolean onlyBlock=JournalSurvivalBreak.ACTION.equals(event.action()) && !witnessed;
                String action=onlyBlock ? "break" : event.action();
                var changes = new ArrayList<JournalStore.Change>();
                for (var before: event.snapshots()) {
                    Cell cell = before.cell();
                    var after=shadow.get(cell);
                    if (after==null) {
                        World world = Bukkit.getWorld(cell.world());
                        if (world==null || !world.isChunkLoaded(cell.x()>>4,cell.z()>>4))
                            throw new IllegalStateException("A journaled chunk unloaded before its new state could be read.");
                        after=snapshot(world.getBlockAt(cell.x(),cell.y(),cell.z()).getState());
                    }
                    shadow.put(cell,before);
                    boolean washout=JournalWaterRollback.wasWashed(event.action());
                    World observedWorld=washout ? Bukkit.getWorld(cell.world()) : null;
                    var dropCell=new JournalWaterOrigins.Cell(cell.world(),cell.x(),cell.y(),cell.z());
                    var proof=washout && observedWorld!=null && JournalWaterRollback.level(after.data())>=0
                        && (JournalWaterRollback.WASHOUT_DROP.equals(event.action())
                            ? waterDrops.proof(event.incidentId(),dropCell,Bukkit.getCurrentTick())!=null
                            : Boolean.FALSE.equals(observedWorld.getGameRuleValue(GameRules.BLOCK_DROPS)));
                    if (washout && !proof) waterOrigins.forget(new JournalWaterOrigins.Cell(cell.world(),cell.x(),cell.y(),cell.z()));
                    if (before.data().equals(after.data()) && Arrays.equals(before.items(),after.items())) continue;
                    boolean unambiguous = observed.get(cell)==1;
                    boolean reversible = unambiguous && ((!before.tile() && !after.tile()
                        && (JournalPlacementRollback.observedBlockAction(action)
                            || JournalIncidentRollback.incidentAction(event.action()) || proof
                            || witnessed && JournalWaterRollback.air(after.data())))
                        || (event.action().equals("container-transfer") && before.items()!=null
                            && after.items()!=null && before.data().equals(after.data()))
                        || (event.action().equals(JournalEmptyChest.NO_DROPS_EXPLOSION) && before.ordinaryChest() && before.items()!=null
                            && after.items()==null && JournalEmptyChest.removed(before.data(),after.data())));
                    changes.add(new JournalStore.Change(cell.x(),cell.y(),cell.z(),before.data(),after.data(),
                        before.items(),after.items(),reversible));
                }
                if (!changes.isEmpty()) operations.add(new JournalStore.PendingOperation(event.snapshots().getFirst().cell().world(),
                    event.time(),event.actor(),event.actorId(),event.mode(),action,changes,onlyBlock ? null : event.incidentId()));
            }
            var ordered=new ArrayList<>(operations.reversed());
            for (var batch:outside) {
                var target=Bukkit.getWorld(batch.world());
                String name=target==null ? observedWorldNames.get(batch.world()) : target.getName();
                if (name!=null && (!tracks(name) || batch.time()<recordingGaps.getOrDefault(name,startup).time()))
                    continue;
                for (var block:batch.cells()) {
                    waterOrigins.forget(new JournalWaterOrigins.Cell(batch.world(),block.x(),block.y(),block.z()));
                    var position=new JournalRollbackPlanner.Cell(batch.world(),block.x(),block.y(),block.z());
                    incidentOrigins.invalidate(position,null);
                    playerTransfers.blockTouched(position);
                    fallingBlocks.invalidate(position);
                }
                if (batch.source().equals("fawe")) recentFawe.put(batch.world(),System.nanoTime());
                var changes=new ArrayList<JournalStore.Change>();
                // Verify one batch under a single non-blocking permit. Worker fields alone do not prove a write applied.
                boolean fenced=batch.world().equals(alreadyFenced);
                try (var permit=fenced ? null : externalQueue.tryRollback(batch.world())) {
                    for (var cell:batch.cells()) {
                        boolean uncontested=(fenced || permit!=null)
                            && observed.get(new Cell(batch.world(),cell.x(),cell.y(),cell.z()))==1;
                        if (cell.reversible() && cell.beforeMetadata()==null && cell.afterMetadata()==null) {
                            boolean safe=uncontested && JournalPlacementRollback.buildingOrAir(cell.before())
                                && JournalPlacementRollback.buildingOrAir(cell.after()) && target!=null
                                && target.isChunkLoaded(cell.x()>>4,cell.z()>>4)
                                && cell.after().equals(target.getBlockAt(cell.x(),cell.y(),cell.z()).getBlockData().getAsString());
                            changes.add(new JournalStore.Change(cell.x(),cell.y(),cell.z(),
                                cell.before(),cell.after(),null,null,safe));
                        } else if ("fawe".equals(batch.source()) && cell.reversible()) {
                            var verified=!uncontested ? java.util.Optional.<String>empty()
                                : WorldEditTileSnapshot.verifyFaweTile(batch.world(),cell);
                            if (verified.isEmpty()) {
                                if (externalGaps.add(batch.world()))
                                    api.messages().warn("FAWE tile state could not be verified. World audit rollback paused.");
                                continue;
                            }
                            if (!Arrays.equals(cell.beforeMetadata(),cell.afterMetadata()))
                                changes.add(new JournalStore.Change(cell.x(),cell.y(),cell.z(),verified.get(),verified.get(),
                                    cell.beforeMetadata(),cell.afterMetadata(),true));
                        } else changes.add(new JournalStore.Change(cell.x(),cell.y(),cell.z(),
                            cell.before(),cell.after(),cell.beforeMetadata(),cell.afterMetadata(),cell.reversible()));
                    }
                }
                if (changes.isEmpty()) continue;
                var actor=batch.actor();
                ordered.add(new JournalStore.PendingOperation(batch.world(),batch.time(),
                    actor==null ? null : actor.name(),actor==null ? null : actor.id(),
                    actor==null ? null : actor.gameMode(),batch.source(),
                    changes));
            }
            ordered.sort(Comparator.comparingLong(JournalStore.PendingOperation::time));
            store.appendBatch(ordered);
        } catch (RuntimeException e) {
            failure("Journal capture failed. History has a gap; do not use it as complete evidence.",e);
        } finally {
            pending.clear(); observed.clear(); queuedCells=0;
        }
    }
    private void updateExternal() {
        var plugins=Bukkit.getPluginManager();
        var fawe=plugins.getPlugin("FastAsyncWorldEdit");
        boolean fast=fawe!=null && fawe.isEnabled();
        boolean installed=fast || plugins.isPluginEnabled("WorldEdit");
        if (installed && externalBridge==null && !externalHookFailed) {
            try {
                var bridge=new WorldEditJournalBridge(fast ? fawe.getClass().getClassLoader() : null,externalQueue,id -> {
                    Player player=Bukkit.getPlayer(id);
                    return player==null ? null : player.getGameMode().name();
                });
                bridge.start();
                externalBridge=bridge;
                bridgeTracksFawe=fast;
            } catch (RuntimeException | LinkageError error) {
                externalHookFailed=true;
                api.messages().error("Journal external edit observer could not start.",error);
            }
        }
        refreshExternalTargets();
        if (!queued) flush();
    }
    private void prune() {
        if (failed) return;
        try { store.prune(Instant.now().atOffset(ZoneOffset.UTC).minusMonths(retentionMonths).toInstant().toEpochMilli()); }
        catch (IllegalStateException e) { failure("Journal retention operation failed.",e); }
    }
    private void failure(String detail,RuntimeException e) {
        failed=true;
        api.messages().error(detail,e);
    }
    private void refreshExternalTargets() {
        if (externalBridge==null) return;
        var targets=new HashMap<String,UUID>();
        for (World world:Bukkit.getWorlds()) if (matches(world)) {
            targets.put(world.getName(),world.getUID());
            observedWorldNames.put(world.getUID(),world.getName());
        }
        externalBridge.updateTargets(targets);
    }

    private boolean tracks(String name) {
        var override=worldOverrides.get(name);
        return override!=null ? override : worlds.stream().anyMatch(p -> p.matcher(name).matches());
    }

    private boolean matches(World world) { return tracks(world.getName()); }

    private long captureSince(World world) { return recordingGaps.getOrDefault(world.getName(),startup).time(); }

    private JournalStore.Boundary historyFloor(World world) {
        return recordingGaps.getOrDefault(world.getName(),historyFloors.getOrDefault(world.getUID(),startup));
    }

    private void invalidateWorld(World world) {
        var id=world.getUID();
        approvals.keySet().removeIf(key -> key.world().equals(id));
        waterApprovals.keySet().removeIf(key -> key.world().equals(id));
        basinApprovals.keySet().removeIf(key -> key.world().equals(id));
        reclaimApprovals.keySet().removeIf(key -> key.world().equals(id));
        survivalBreaks.clearWorld(id);
        survivalPickups.clearWorld(id);
        recoveryApprovals.keySet().removeIf(key -> key.world().equals(id));
        pistonApprovals.keySet().removeIf(key -> key.world().equals(id));
        incidentApprovals.keySet().removeIf(key -> key.world().equals(id));
        purgeApprovals.keySet().removeIf(key -> key.world().equals(id));
        inventoryApprovals.keySet().removeIf(key -> key.world().equals(id));
        playerTransfers.clear(world);
        entityAudit.forgetWorld(id);
        mobRemoval.forgetWorld(id);
        playerDeaths.clearWorld(id);
        deathReturns.keySet().removeIf(key->key.world().equals(id));
        mobDeath.forgetWorld(id);
        mobRevivalApprovals.clear();
        mobRemovalApprovals.clear();
        waterOrigins.forgetWorld(id);
        waterDrops.clearWorld(id);
        incidentOrigins.forgetWorld(id);
        fallingBlocks.forgetWorld(id);
        pistonStrokes.removeIf(piston -> piston.stroke.world().equals(id));
    }

    private void switchCapture(String world,World loaded,boolean enabled) {
        if (tracks(world)!=enabled) {
            recordingGaps.put(world,new JournalStore.Boundary(store.lastOperation(),System.currentTimeMillis()+1));
            if (loaded!=null) invalidateWorld(loaded);
        }
        worldOverrides.put(world,enabled);
        refreshExternalTargets();
    }
    private void block(String action,Block block) { observe(null,action,List.of(block.getState())); }
    private void piston(boolean extending,Block piston,List<Block> moved) {
        if (!ready || failed || !matches(piston.getWorld())) return;
        UUID world=piston.getWorld().getUID();
        if (pistonStrokes.size()>=MAX_PENDING_PISTONS) {
            pistonGap(world,"too many unsettled piston strokes");
            return;
        }
        try {
            var stroke=JournalPistonMove.capture(piston,extending,moved,List.of());
            var cells=stroke.before().stream().map(WorldJournal::snapshot).toList();
            var next=new PendingPiston(stroke,cells,System.currentTimeMillis(),extending);
            Set<Cell> positions=new HashSet<>();
            cells.forEach(entry -> {
                positions.add(entry.cell());
                var c=entry.cell();
                var position=new JournalRollbackPlanner.Cell(c.world(),c.x(),c.y(),c.z());
                fallingBlocks.invalidate(position);
                incidentOrigins.invalidate(position,null);
                playerTransfers.blockTouched(position);
            });
            for (var earlier:pistonStrokes) {
                if (earlier.before.stream().anyMatch(entry -> positions.contains(entry.cell()))) {
                    earlier.overlapped=true;
                    next.overlapped=true;
                }
            }
            if (cells.stream().anyMatch(entry -> observed.containsKey(entry.cell()))) next.overlapped=true;
            pistonStrokes.add(next);
            api.tasks().runLater(3,() -> settlePiston(next,3));
        } catch (RuntimeException error) {
            pistonGap(world,"could not snapshot the stroke");
        }
    }
    private void settlePiston(PendingPiston pending,int ticks) {
        if (!pistonStrokes.contains(pending)) return;
        if (!ready || failed) { pistonStrokes.remove(pending); return; }
        UUID id=pending.stroke.world();
        try {
            World world=Bukkit.getWorld(id);
            var phase=world==null ? JournalPistonMove.Phase.UNLOADED : pending.stroke.phase(world);
            if (!pending.overlapped && phase==JournalPistonMove.Phase.MOVING && ticks<MAX_SETTLE_TICKS) {
                api.tasks().runLater(1,() -> settlePiston(pending,ticks+1));
                return;
            }
            pistonStrokes.remove(pending);
            if (pending.overlapped || phase!=JournalPistonMove.Phase.SETTLED) {
                pistonGap(id,"overlapping or unsettled piston movement");
                return;
            }
            boolean verified=pending.stroke.destinationsMatch(world);
            List<JournalStore.Change> changes=new ArrayList<>();
            List<JournalStore.Change> footprint=new ArrayList<>();
            boolean tileInFootprint=false;
            for (Snapshot before:pending.before) {
                // Include moving placeholders as evidence for a verified pull, never as a replacement block.
                boolean moving=before.data().startsWith("minecraft:moving_piston[");
                var cell=before.cell();
                var after=snapshot(world.getBlockAt(cell.x(),cell.y(),cell.z()).getState());
                var change=new JournalStore.Change(cell.x(),cell.y(),cell.z(),before.data(),after.data(),
                    before.items(),after.items(),false);
                tileInFootprint|=(before.tile() && !moving) || after.tile();
                footprint.add(change);
                if (!moving && (!before.data().equals(after.data()) || !Arrays.equals(before.items(),after.items()))) changes.add(change);
            }
            if (verified && !tileInFootprint
                && JournalPistonRollback.canCapture(id,footprint,pending.stroke.destinations().size(),pending.extending))
                changes=footprint.stream().map(c -> new JournalStore.Change(c.x(),c.y(),c.z(),c.before(),c.after(),
                    null,null,true)).toList();
            if (!verified) pistonGap(id,"a moved block's destination no longer matched");
            String action=(pending.extending ? "piston-extend" : "piston-retract")+(verified ? "" : "-unverified");
            if (!changes.isEmpty()) store.appendBatch(List.of(new JournalStore.PendingOperation(id,pending.time,null,null,null,action,changes)));
        } catch (RuntimeException error) {
            pistonStrokes.remove(pending);
            pistonGap(id,"could not persist the settled stroke");
        }
    }
    private void pistonGap(UUID world,String detail) {
        if (pistonGaps.add(world)) api.messages().warn("Piston audit coverage incomplete in world " + world + ": " + detail + ".");
    }
    private boolean fallingOverlapsPiston(Cell cell) {
        return pistonStrokes.stream().anyMatch(piston -> piston.before.stream().anyMatch(s -> s.cell().equals(cell)));
    }
    private boolean pistonApplyBlocked(World world) {
        UUID id=world.getUID();
        return fallingBlocks.blocksApply(id) || pistonGaps.contains(id) || pistonStrokes.stream().anyMatch(entry -> entry.stroke.world().equals(id));
    }
    private static JournalWaterOrigins.Actor waterActor(Player actor) {
        return new JournalWaterOrigins.Actor(actor.getUniqueId(),actor.getName(),actor.getGameMode().name());
    }
    private void invalidateItemEvidence(UUID id) {
        waterDrops.invalidate(id);
        survivalBreaks.invalidate(id);
        survivalPickups.invalidate(id);
        playerDeaths.invalidate(id);
        mobDeath.invalidate(id);
    }

    private static JournalWaterOrigins.Cell waterCell(Block block) {
        return new JournalWaterOrigins.Cell(block.getWorld().getUID(),block.getX(),block.getY(),block.getZ());
    }
    private void waterFlow(BlockFromToEvent event) {
        var source=event.getBlock();
        var target=event.getToBlock();
        if (!ready || failed || !matches(target.getWorld())) return;
        JournalWaterOrigins.Origin attributed=null;
        long now=System.currentTimeMillis();
        boolean fluid=source.getType()==Material.WATER || JournalWaterRollback.wetFixture(source.getBlockData().getAsString());
        boolean washesBlock=fluid && JournalWaterRollback.washable(target.getBlockData().getAsString());
        if (fluid && (target.getType().isAir() || washesBlock)) {
            attributed=waterOrigins.flowOrigin(waterCell(source),waterCell(target),now);
        } else {
            waterOrigins.boundary(waterCell(source),waterCell(target),now);
        }
        if (attributed!=null && !singleWaterSource(target,attributed,now)) attributed=null;
        String action="flow";
        if (washesBlock && attributed!=null && attributed.chain()!=null) {
            if (Boolean.FALSE.equals(target.getWorld().getGameRuleValue(GameRules.BLOCK_DROPS))) {
                action=JournalWaterRollback.WASHOUT;
            } else {
                action=JournalWaterRollback.WASHOUT_DROP;
                waterDrops.expect(attributed.chain(),waterCell(target),waterCell(source),target.getBlockData().getAsString(),Bukkit.getCurrentTick());
            }
        }
        observeWater(attributed,action,target);
    }
    private static final int[][] WATER_FACES={{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};
    private boolean singleWaterSource(Block target,JournalWaterOrigins.Origin origin,long now) {
        var world=target.getWorld();
        var wet=new ArrayList<JournalWaterOrigins.Cell>(6);
        boolean loaded=true;
        for (var axis:WATER_FACES) {
            int x=target.getX()+axis[0],y=target.getY()+axis[1],z=target.getZ()+axis[2];
            if (y<world.getMinHeight() || y>=world.getMaxHeight()) continue;
            if (!world.isChunkLoaded(x>>4,z>>4)) { loaded=false; continue; }
            var neighbor=world.getBlockAt(x,y,z);
            if (JournalWaterRollback.carriesWater(neighbor)) wet.add(waterCell(neighbor));
        }
        return waterOrigins.provesWetNeighborhood(waterCell(target),origin,wet,loaded,now);
    }

    private static JournalRollbackPlanner.Cell incidentCell(Block block) {
        return new JournalRollbackPlanner.Cell(block.getWorld().getUID(),block.getX(),block.getY(),block.getZ());
    }

    private void fireIgnite(BlockIgniteEvent event) {
        var block=event.getBlock();
        if (!ready || failed || !matches(block.getWorld())) return;
        long now=System.currentTimeMillis();
        var source=event.getIgnitingBlock();
        if (event.getCause()==BlockIgniteEvent.IgniteCause.SPREAD && source!=null
            && incidentOrigins.at(JournalIncidentOrigins.Kind.FIRE,incidentCell(source),now)!=null) {
            // Paper then fires BlockSpreadEvent for this exact placement; don't snapshot it twice.
            return;
        }
        var player=event.getPlayer();
        var cause=player!=null && block.getType().isAir()
            && event.getCause()==BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL
            ? incidentOrigins.start(JournalIncidentOrigins.Kind.FIRE,incidentCell(block),waterActor(player),now) : null;
        observeAttributed(player==null ? null : waterActor(player),cause==null ? "ignite" : "fire-root",
            List.of(block.getState()),cause==null ? null : cause.id());
    }

    private void fireBurn(BlockBurnEvent event) {
        var block=event.getBlock();
        if (!ready || failed || !matches(block.getWorld())) return;
        var source=event.getIgnitingBlock();
        var cause=source!=null && JournalIncidentRollback.fire(source.getBlockData().getAsString())
            ? incidentOrigins.spread(JournalIncidentOrigins.Kind.FIRE,incidentCell(source),incidentCell(block),
                System.currentTimeMillis()) : null;
        observeIncident(cause,"fire-burn","burn",block);
    }

    private void naturalSpread(BlockSpreadEvent event) {
        var block=event.getBlock();
        if (!ready || failed || !matches(block.getWorld())) return;
        var source=event.getSource();
        var old=source.getBlockData().getAsString();
        var next=event.getNewState().getBlockData().getAsString();
        var kind=JournalIncidentRollback.vine(old) && JournalIncidentRollback.vine(next) ? JournalIncidentOrigins.Kind.VINES
            : JournalIncidentRollback.fire(old) && JournalIncidentRollback.fire(next) ? JournalIncidentOrigins.Kind.FIRE : null;
        var cause=kind==null ? null
            : incidentOrigins.spread(kind,incidentCell(source),incidentCell(block),System.currentTimeMillis());
        // Native burning can replace the consumed block with fire via BlockSpreadEvent in
        // the very same call. Keep the original fuel snapshot, not two overlapping edits.
        if (kind==JournalIncidentOrigins.Kind.FIRE && cause!=null && observed.containsKey(
            new Cell(block.getWorld().getUID(),block.getX(),block.getY(),block.getZ()))
            && pending.stream().anyMatch(o -> o.action().equals("fire-burn") && cause.id().equals(o.incidentId())
                && o.snapshots().stream().anyMatch(before -> before.cell().equals(
                    new Cell(block.getWorld().getUID(),block.getX(),block.getY(),block.getZ()))))) return;
        observeIncident(cause,kind==JournalIncidentOrigins.Kind.VINES ? "vine-spread" : "fire-spread","spread",block);
    }

    private void observeIncident(JournalIncidentOrigins.Cause cause,String linked,String ordinary,Block block) {
        observeAttributed(cause==null ? null : cause.actor(),cause==null ? ordinary : linked,List.of(block.getState()),
            cause==null ? null : cause.id());
    }

    private void observeWater(JournalWaterOrigins.Origin origin,String action,Block target) {
        observeAttributed(origin==null ? null : origin.actor(),action,List.of(target.getState()),
            origin==null ? null : origin.chain());
    }
    private void observe(Player actor,String action,List<BlockState> states) {
        observeAttributed(actor==null ? null : waterActor(actor),action,states,null);
    }
    private void observeAttributed(JournalWaterOrigins.Actor actor,String action,List<BlockState> states,UUID incidentId) {
        if (!ready || failed || states.isEmpty() || !matches(states.getFirst().getWorld())) return;
        if (queuedCells+states.size()>MAX_CELLS_PER_TICK) {
            failure("Journal observation limit exceeded. Capture is paused until restart.",new IllegalStateException("Journal tick too large."));
            return;
        }
        try {
            var distinct=new LinkedHashMap<Cell,Snapshot>();
            for (BlockState state: states) {
                if (!state.getWorld().equals(states.getFirst().getWorld())) throw new IllegalStateException("Cross-world observation.");
                var entry=snapshot(state);
                if ((incidentId==null || JournalIncidentRollback.incidentAction(action)) && !"flow".equals(action) && !"fluid-level".equals(action))
                    waterOrigins.forget(new JournalWaterOrigins.Cell(entry.cell().world(),entry.cell().x(),entry.cell().y(),entry.cell().z()));
                var position=new JournalRollbackPlanner.Cell(entry.cell().world(),entry.cell().x(),entry.cell().y(),entry.cell().z());
                incidentOrigins.invalidate(position,incidentId);
                if ("container-click".equals(action)) playerTransfers.inventoryClicked(position);
                else playerTransfers.blockTouched(position);
                fallingBlocks.invalidate(position);
                distinct.putIfAbsent(entry.cell(),entry);
            }
            for (var stroke:pistonStrokes) if (stroke.before.stream().anyMatch(entry -> distinct.containsKey(entry.cell())))
                stroke.overlapped=true;
            var batch=List.copyOf(distinct.values());
            queuedCells+=batch.size();
            batch.forEach(s -> observed.merge(s.cell(),1,Integer::sum));
            pending.add(new Observation(actor==null ? null : actor.name(),actor==null ? null : actor.id(),
                actor==null ? null : actor.gameMode(),action,System.currentTimeMillis(),batch,incidentId));
            if (!queued) { queued=true; api.tasks().runLater(1,this::flush); }
        } catch (RuntimeException e) { failure("Journal could not capture a starting state.",e); }
    }
    private static Cell snapshotCell(BlockState state) {
        return new Cell(state.getWorld().getUID(),state.getX(),state.getY(),state.getZ());
    }
    private static Snapshot snapshot(BlockState state) {
        byte[] items= state instanceof Container c ? ItemStack.serializeItemsAsBytes(c.getSnapshotInventory().getContents()) : null;
        return new Snapshot(new Cell(state.getWorld().getUID(),state.getX(),state.getY(),state.getZ()),
            state.getBlockData().getAsString(),items,state instanceof TileState,JournalEmptyChest.ordinary(state));
    }
    private static List<BlockState> inventory(Inventory inventory) {
        if (inventory.getHolder() instanceof DoubleChest doubleChest) {
            var halves=new ArrayList<BlockState>(2);
            if (doubleChest.getLeftSide() instanceof Container left) halves.add(left.getBlock().getState());
            if (doubleChest.getRightSide() instanceof Container right) halves.add(right.getBlock().getState());
            return halves;
        }
        return inventory.getHolder() instanceof Container block ? List.of(block.getBlock().getState()) : List.of();
    }
    public void execute(CommandContext ctx) {
        if (!Bukkit.isPrimaryThread() || (!ctx.isPlayer() && !ctx.isConsole())
            || !ctx.hasPermission("stemcraft.command.world.audit")) { ctx.error("You cannot use the world journal."); return; }
        if (!ready) { ctx.error("The world journal is not enabled."); return; }
        flush();
        try {
            boolean record="record".equalsIgnoreCase(ctx.getArg(0,""));
            String action=ctx.getArg(1,record ? "" : "lookup").toLowerCase(Locale.ROOT);
            var options=new LinkedHashMap<String,String>();
            String checkpoint=null;
            boolean purgeOnDisable=false, purgeAll=false;
            Integer recoveryPage=null;
            for (int i=2;i<ctx.numArgs();i++) {
                String arg=ctx.getArg(i,"");
                if (!record && action.equals("disable") && arg.equals("-d") && !purgeOnDisable) {
                    purgeOnDisable=true; continue;
                }
                if (!record && action.equals("purge") && arg.equalsIgnoreCase("all") && !purgeAll) {
                    purgeAll=true; continue;
                }
                if (!record && action.equals("recovery") && recoveryPage==null && arg.matches("[1-9][0-9]{0,2}")) {
                    recoveryPage=Integer.parseInt(arg); continue;
                }
                int split=arg.indexOf(':');
                if (record && checkpoint==null && arg.matches("[A-Za-z0-9_-]{1,32}")) { checkpoint=arg; continue; }
                if (split<=0 || split==arg.length()-1 || options.putIfAbsent(arg.substring(0,split),arg.substring(split+1))!=null)
                    throw new IllegalArgumentException("Use named filters like world:survival, player:Alex, gamemode:survival, since:7d.");
            }
            var player=ctx.getSender() instanceof Player p ? p : null;
            var worldName=options.remove("world");
            World world=worldName!=null ? Bukkit.getWorld(worldName) : player==null ? null : player.getWorld();
            if (!record && List.of("status","enable","disable","purge","purge-confirm").contains(action)) {
                administer(ctx,player,world,worldName,action,options,purgeOnDisable,purgeAll);
                return;
            }
            if (world==null) throw new IllegalArgumentException("Specify a loaded world using world:<name>.");
            if (!record && (action.equals("death-return") || action.equals("death-confirm"))) {
                returnDeath(ctx,player,world,action,options);
                return;
            }
            if (!record && (action.equals("entity-revive") || action.equals("entity-revive-confirm"))) {
                reviveMob(ctx,player,world,action,options);
                return;
            }
            if (!record && (action.equals("entity-remove") || action.equals("entity-confirm"))) {
                removeMob(ctx,player,world,action,options);
                return;
            }
            if (!record && action.equals("entities")) {
                showEntities(ctx,player,world,options);
                return;
            }
            if (!record && action.equals("recovery")) {
                if (!options.isEmpty())
                    throw new IllegalArgumentException("Use /world audit recovery [world:<name>] [page].");
                showRecovery(ctx,player,world,recoveryPage==null ? 1 : recoveryPage);
                return;
            }
            if (!record && action.equals("recovery-preview")) {
                if (!options.isEmpty()) throw new IllegalArgumentException("Use /world audit recovery-preview [world:<name>].");
                previewRecovery(ctx,player,world);
                return;
            }
            if (!record && action.equals("recovery-confirm")) {
                String token=options.remove("preview");
                if (!options.isEmpty() || token==null) throw new IllegalArgumentException("Review a recovery preview first.");
                try (var permit=externalQueue.tryRollback(world.getUID())) {
                    if (permit==null) throw new IllegalArgumentException("FAWE is still writing in this world. Wait and try again.");
                    flush();
                    confirmRecovery(ctx,player,world,token);
                }
                return;
            }
            if (!record && action.equals("confirm")) {
                String preview=options.remove("preview");
                if (!options.isEmpty()) throw new IllegalArgumentException("Use /world audit confirm [world:<name>].");
                var key=approvalKey(player,world);
                if (preview!=null && !preview.equals(approvalId(key)))
                    throw new IllegalArgumentException("That confirm link is stale. Use the latest preview.");
                try (var permit=externalQueue.tryRollback(world.getUID())) {
                    if (permit==null) throw new IllegalArgumentException("FAWE is still writing in this world. Wait and try again.");
                    // The FAWE hook queues its completed observation before releasing its permit.
                    flush(world.getUID());
                    if (inventoryApprovals.containsKey(key)) confirmInventory(ctx,world,player);
                    else if (pistonApprovals.containsKey(key)) confirmPiston(ctx,world,player);
                    else if (incidentApprovals.containsKey(key)) confirmIncident(ctx,world,player);
                    else if (waterApprovals.containsKey(key)) confirmWater(ctx,world,player);
                    else if (basinApprovals.containsKey(key)) confirmBasin(ctx,world,player);
                    else if (reclaimApprovals.containsKey(key)) confirmReclaim(ctx,world,player);
                    else confirm(ctx,world,player);
                }
                return;
            }
            if (!record && action.equals("undo")) {
                String raw=options.remove("operation");
                if (!options.isEmpty() || raw==null || !raw.matches("[1-9][0-9]{0,17}"))
                    throw new IllegalArgumentException("Use /world audit undo operation:<number> [world:<name>].");
                long operation=Long.parseLong(raw);
                var filter=new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,
                    null,operation);
                var rows=store.find(filter,0,JournalPlainRecovery.MAX_BUILD_CHANGES+1);
                if (rows.isEmpty() || rows.size()>JournalPlainRecovery.MAX_BUILD_CHANGES
                    || rows.stream().anyMatch(row -> !JournalPlacementRollback.undoable(row)))
                    throw new IllegalArgumentException("Use a completed plain-block rollback.");
                String applied=rows.getFirst().action();
                preview(ctx,world,player,new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,
                    applied,operation),0,true,JournalPlacementRollback.BLOCK_ONLY_ACTION.equals(applied));
                return;
            }
            if (!record && action.equals("inventory")) {
                String raw=options.remove("operation");
                if (!options.isEmpty() || raw==null || !raw.matches("[1-9][0-9]{0,17}"))
                    throw new IllegalArgumentException("Use /world audit inventory operation:<number> [world:<name>].");
                previewInventory(ctx,world,player,Long.parseLong(raw));
                return;
            }
            if (!record && action.equals("piston")) {
                String raw=options.remove("operation");
                if (!options.isEmpty() || raw==null || !raw.matches("[1-9][0-9]{0,17}"))
                    throw new IllegalArgumentException("Use /world audit piston operation:<number> [world:<name>].");
                previewPiston(ctx,world,player,Long.parseLong(raw));
                return;
            }
            if (!record && action.equals("basin")) {
                String raw=options.remove("operation");
                if (!options.isEmpty() || raw==null || !raw.matches("[1-9][0-9]{0,17}"))
                    throw new IllegalArgumentException("Use /world audit basin operation:<number> [world:<name>].");
                previewBasin(ctx,world,player,Long.parseLong(raw));
                return;
            }
            if (!record && action.equals("reclaim")) {
                String raw=options.remove("operation");
                if (!options.isEmpty() || raw==null || !raw.matches("[1-9][0-9]{0,17}"))
                    throw new IllegalArgumentException("Use /world audit reclaim operation:<number> [world:<name>].");
                previewReclaim(ctx,world,player,Long.parseLong(raw));
                return;
            }
            if (!record && action.equals("water")) {
                String raw=options.remove("operation");
                if (!options.isEmpty() || raw==null || !raw.matches("[1-9][0-9]{0,17}"))
                    throw new IllegalArgumentException("Use /world audit water operation:<number> [world:<name>].");
                previewWater(ctx,world,player,Long.parseLong(raw));
                return;
            }
            if (!record && (action.equals("fire") || action.equals("vines"))) {
                String raw=options.remove("operation");
                if (!options.isEmpty() || raw==null || !raw.matches("[1-9][0-9]{0,17}"))
                    throw new IllegalArgumentException("Use /world audit "+action+" operation:<number> [world:<name>].");
                previewIncident(ctx,world,player,Long.parseLong(raw),action.equals("fire")
                    ? JournalIncidentOrigins.Kind.FIRE : JournalIncidentOrigins.Kind.VINES);
                return;
            }
            if (!record && action.equals("falling")) {
                String raw=options.remove("operation");
                if (!options.isEmpty() || raw==null || !raw.matches("[1-9][0-9]{0,17}"))
                    throw new IllegalArgumentException("Use /world audit falling operation:<number> [world:<name>].");
                long operation=Long.parseLong(raw);
                var filter=new JournalStore.Filter(world.getUID(),captureSince(world),null,null,null,null,null,null,
                    JournalFallingBlocks.ACTION,operation);
                var rows=store.find(filter,0,3);
                if (rows.size()!=2)
                    throw new IllegalArgumentException("That operation is not a complete falling-block move in this capture session.");
                preview(ctx,world,player,filter,0,true,false);
                return;
            }
            if (record) {
                if (!options.isEmpty()) throw new IllegalArgumentException("Checkpoints only take a name and world:<name>.");
                switch (action) {
                    case "checkpoint" -> {
                        if (!ctx.hasPermission("stemcraft.command.world.audit.rollback"))
                            throw new IllegalArgumentException("You cannot create journal checkpoints.");
                        if (failed || !matches(world)) throw new IllegalArgumentException("Journal capture is not healthy for this world.");
                        if (checkpoint==null) throw new IllegalArgumentException("Use /world record checkpoint <name> [world:<name>].");
                        String name=checkpoint;
                        if (store.checkpoints(world.getUID()).stream().anyMatch(k -> k.name().equals(name)))
                            throw new IllegalArgumentException("That checkpoint already exists.");
                        store.checkpoint(world.getUID(),checkpoint,System.currentTimeMillis());
                        ctx.info("Created journal checkpoint " + checkpoint + " in " + world.getName() + ".");
                    }
                    case "checkpoints" -> {
                        if (checkpoint != null) throw new IllegalArgumentException("Use /world record checkpoints [world:<name>].");
                        var entries=store.checkpoints(world.getUID());
                        ctx.info(entries.isEmpty() ? "No journal checkpoints in " + world.getName() + "."
                            : "Checkpoints: " + entries.stream().map(k -> k.name()+" ("+Instant.ofEpochMilli(k.time())+")").limit(15).toList());
                    }
                    case "release" -> {
                        if (!ctx.hasPermission("stemcraft.command.world.audit.rollback"))
                            throw new IllegalArgumentException("You cannot release journal checkpoints.");
                        if (checkpoint==null) throw new IllegalArgumentException("Use /world record release <name> [world:<name>].");
                        boolean released=store.release(world.getUID(),checkpoint);
                                if (released) approvals.keySet().removeIf(key -> key.world().equals(world.getUID()));
                        ctx.info(released ? "Released " + checkpoint + "; normal retention now applies." : "Checkpoint not found.");
                    }
                    case "rewind" -> {
                        if (checkpoint==null) throw new IllegalArgumentException("Use /world record rewind <name> [world:<name>].");
                        String name=checkpoint;
                        var found=store.checkpoints(world.getUID()).stream().filter(k -> k.name().equals(name)).findFirst()
                            .orElseThrow(() -> new IllegalArgumentException("Checkpoint not found."));
                        var boundary=historyFloor(world);
                        if (found.operation()<boundary.operation() || found.time()<boundary.time())
                            throw new IllegalArgumentException("That checkpoint predates a break in recording.");
                        preview(ctx,world,player,new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null),
                            found.operation(),true,false);
                    }
                    default -> throw new IllegalArgumentException("Use /world record checkpoint|checkpoints|release.");
                }
                return;
            }
            if (!List.of("inspect","lookup","rollback").contains(action))
                throw new IllegalArgumentException("Use /world audit inspect, lookup or rollback.");
            String actor=options.remove("player");
            String mode=options.remove("gamemode");
            if (mode!=null) mode=GameMode.valueOf(mode.toUpperCase(Locale.ROOT)).name();
            String since=options.remove("since"), until=options.remove("until");
            String source=options.remove("action");
            String operationId=options.remove("operation");
            Long operation=operationId==null ? null : Long.valueOf(operationId);
            if (operation!=null && operation<=0) throw new IllegalArgumentException("Choose a positive operation number from the audit log.");
            String drops=action.equals("rollback") ? options.remove("drops") : null;
            if (drops!=null && !"keep".equals(drops))
                throw new IllegalArgumentException("Use drops:keep for explicit block-only repair, or omit drops.");
            String radiusArg=options.remove("radius");
            JournalStore.Radius radius=null;
            if (radiusArg!=null) {
                if (!action.equals("rollback")) throw new IllegalArgumentException("radius: is only for rollback previews.");
                if (player==null || !world.equals(player.getWorld()))
                    throw new IllegalArgumentException("Stand in the target world to use radius:.");
                if (!radiusArg.matches("[0-9]{1,3}"))
                    throw new IllegalArgumentException("Use a whole-number radius from 1 to 128 blocks.");
                var origin=player.getLocation();
                radius=new JournalStore.Radius(origin.getBlockX(),origin.getBlockY(),origin.getBlockZ(),
                    Integer.parseInt(radiusArg));
            }
            Long from= since==null ? null : time(since), to=until==null ? null : time(until);
            if (from!=null && to!=null && from>to) throw new IllegalArgumentException("The since time must precede the until time.");
            if (!options.isEmpty()) throw new IllegalArgumentException("Unknown filter: " + options.keySet().iterator().next());
            if (action.equals("rollback")) {
                if (JournalPlacementRollback.applied(source))
                    throw new IllegalArgumentException("Use /world audit undo operation:<number> for a completed rollback.");
                if (from==null) throw new IllegalArgumentException("A rollback preview requires an explicit since: timeframe.");
                preview(ctx,world,player,new JournalStore.Filter(world.getUID(),from,to,actor,mode,null,null,null,source,operation).withRadius(radius),
                    0,false,drops!=null);
                return;
            }
            Block block=null;
            if (action.equals("inspect")) {
                if (player==null || !world.equals(player.getWorld())) throw new IllegalArgumentException("Inspect a block in the world you are in.");
                block=player.getTargetBlockExact(8);
                if (block==null) throw new IllegalArgumentException("Look at a block within 8 blocks and run /world audit inspect.");
            }
            var rows=store.find(new JournalStore.Filter(world.getUID(),from,to,actor,mode,
                block==null ? null : block.getX(),block==null ? null : block.getY(),block==null ? null : block.getZ(),
                source,operation),0,QUERY_LIMIT+1);
            if (pistonGaps.contains(world.getUID())) ctx.warn("Piston audit coverage is incomplete in this world.");
            showAudit(ctx,world,player,rows,operation);
        } catch (JournalRollbackExecutor.InterruptedRollback error) {
            ctx.error(error.getMessage());
            api.messages().error(error.getMessage(),error);
        } catch (IllegalArgumentException | IllegalStateException error) {
            ctx.error(error.getMessage());
        }
    }

    private void administer(CommandContext ctx,Player player,World world,String worldName,String action,
                            Map<String,String> options,boolean purgeOnDisable,boolean purgeAll) {
        String name=world==null ? worldName : world.getName();
        if (name==null || !name.matches("[A-Za-z0-9_-]{1,64}")
            || world==null && !api.worlds().listWorlds().contains(name))
            throw new IllegalArgumentException("Choose a known world with world:<name>.");
        if (action.equals("status")) {
            if (!options.isEmpty()) throw new IllegalArgumentException("Status only takes world:<name>.");
            showCaptureStatus(ctx,player,name);
            return;
        }
        if (!ctx.hasPermission(MANAGE_PERMISSION)) throw new IllegalArgumentException("You cannot manage audit recording or history.");
        if (failed) throw new IllegalArgumentException("Audit storage is paused. Resolve the error before making changes.");
        if (action.equals("purge-confirm")) {
            String token=options.remove("preview");
            if (world==null || !options.isEmpty() || token==null)
                throw new IllegalArgumentException("Review a purge preview before confirming it.");
            confirmPurge(ctx,player,world,token);
            return;
        }
        if (action.equals("purge") || purgeOnDisable) {
            String cutoff=options.remove("before");
            if (world==null || !options.isEmpty() || action.equals("purge") && (purgeAll==(cutoff!=null))
                || purgeOnDisable && cutoff!=null)
                throw new IllegalArgumentException("Use purge all or purge before:<time> in a loaded world.");
            Long before=cutoff==null ? null : time(cutoff);
            if (before!=null && before>=System.currentTimeMillis())
                throw new IllegalArgumentException("The cutoff must be in the past.");
            previewPurge(ctx,player,world,before,purgeOnDisable);
            return;
        }
        if (!options.isEmpty()) throw new IllegalArgumentException("Use enable or disable [world:<name>].");
        boolean enabled=action.equals("enable");
        store.setWorldOverride(name,enabled);
        switchCapture(name,world,enabled);
        if (world!=null) purgeApprovals.keySet().removeIf(key -> key.world().equals(world.getUID()));
        showCaptureStatus(ctx,player,name);
    }

    private void previewPurge(CommandContext ctx,Player player,World world,Long before,boolean disable) {
        var key=approvalKey(player,world);
        purgeApprovals.remove(key);
        var plan=store.previewPurge(world.getUID(),before);
        if (plan.operations()==0 && plan.checkpoints()==0 && !disable) {
            ctx.info("No matching audit history to delete in "+world.getName()+".");
            return;
        }
        long now=System.currentTimeMillis();
        purgeApprovals.values().removeIf(approval -> approval.expires()<now);
        if (purgeApprovals.size()>=32) throw new IllegalStateException("Too many open purge previews.");
        var id=UUID.randomUUID();
        purgeApprovals.put(key,new PurgeApproval(id,plan,disable,now+300_000L));
        ctx.warn("Purge preview for "+world.getName()+": "+plan.operations()+" operations, "+plan.rows()
            +" change records and "+plan.checkpoints()+" affected checkpoints. This cannot be undone.");
        if (disable) ctx.info("Confirm also turns off audit logging for this world.");
        String command="/world audit purge-confirm world:"+world.getName()+" preview:"+id;
        if (player!=null && linkable(world)) player.sendMessage(auditLink("[Delete history]",ChatMenuStyle.ACTION_DELETE,
            command,"Permanently delete only the previewed audit history"));
        else ctx.info("Confirm within five minutes: "+command);
    }

    private void confirmPurge(CommandContext ctx,Player player,World world,String token) {
        var key=approvalKey(player,world);
        var saved=purgeApprovals.get(key);
        if (saved==null || !saved.id().toString().equals(token) || saved.expires()<System.currentTimeMillis())
            throw new IllegalArgumentException("That purge preview is missing, stale, or expired.");
        purgeApprovals.remove(key);
        store.purge(world.getUID(),saved.plan(),saved.disable() ? world.getName() : null);
        if (saved.disable()) switchCapture(world.getName(),world,false);
        if (saved.plan().before()==null && !saved.disable()) {
            recordingGaps.put(world.getName(),new JournalStore.Boundary(store.lastOperation(),System.currentTimeMillis()+1));
        }
        invalidateWorld(world);
        ctx.info("Deleted "+saved.plan().operations()+" audit operations in "+world.getName()
            +(saved.disable() ? ". Auditing is off." : "."));
    }

    private void showEntities(CommandContext ctx,Player player,World world,Map<String,String> options) {
        String raw=options.remove("operation"),since=options.remove("since"),type=options.remove("type"),actor=options.remove("player");
        if (!options.isEmpty() || raw!=null && !raw.matches("[1-9][0-9]{0,17}")
            || type!=null && !type.matches("(?:minecraft:)?[a-z0-9_]{1,64}")
            || actor!=null && !actor.matches("[A-Za-z0-9_]{1,32}"))
            throw new IllegalArgumentException("Use /world audit entities [world:<name>] [type:cow] [player:<name>] [since:1h] [operation:<id>].");
        if (type!=null && !type.contains(":")) type="minecraft:"+type;
        entityAudit.flush();
        var entries=store.entities(world.getUID(),actor,type,since==null?null:time(since),raw==null?null:Long.valueOf(raw),QUERY_LIMIT+1);
        if (entries.isEmpty()) { ctx.info("No matching recorded entity events."); return; }
        var shown=entries.subList(0,Math.min(entries.size(),player==null ? QUERY_LIMIT : 8));
        if (player==null) {
            for (var entry:shown) ctx.info(entitySummary(entry)+" "+entry.cause()+" "+entry.entity());
        } else {
            ChatMenuUtil.render(player,"Entity audit","world audit entities",1,shown.size(),(start,count,isPlayer) ->
                shown.subList(start,start+count).stream().map(entry -> {
                    var line=ChatMenuUtil.text(entitySummary(entry),ChatMenuStyle.VALUE).hoverEvent(HoverEvent.showText(
                        Component.text(Instant.ofEpochMilli(entry.time())+" "+entry.cause()+" "+entry.entity())));
                    if (!linkable(world)) return line;
                    if (raw==null) line=line.append(Component.space()).append(auditLink("[View]",ChatMenuStyle.ACTION_VIEW,
                        "/world audit entities world:"+world.getName()+" operation:"+entry.operation(),"Read the recorded entity event"));
                    if (ctx.hasPermission(MANAGE_PERMISSION) && ctx.hasPermission("stemcraft.command.world.audit.rollback")
                        && rollbackEnabled && mobDeath.match(world,entry,Bukkit.getCurrentTick())!=null)
                        line=line.append(Component.space()).append(auditLink("[Restore]",ChatMenuStyle.ACTION_WARNING,
                            "/world audit entity-revive world:"+world.getName()+" operation:"+entry.operation(),"Preview restoring this mob"));
                    if (JournalPlayerDeath.ACTION.equals(entry.action()) && rollbackEnabled
                        && ctx.hasPermission(MANAGE_PERMISSION) && ctx.hasPermission("stemcraft.command.world.audit.rollback")) {
                        try {
                            playerDeaths.preview(world,entry,Bukkit.getCurrentTick());
                            line=line.append(Component.space()).append(auditLink("[Return]",ChatMenuStyle.ACTION_WARNING,
                                "/world audit death-return world:"+world.getName()+" operation:"+entry.operation(),
                                "Preview returning original drops to the player"));
                        } catch (IllegalArgumentException unavailable) {
                            // Retain the audit row when custody or the original session has ended.
                        }
                    }
                    return line;
                }).toList(),"No matching recorded entity events.");
        }
        if (raw!=null && shown.getFirst().inventory()!=null && ctx.hasPermission(MANAGE_PERMISSION))
            ctx.info("Inventory at death: "+JournalPlayerDeath.describe(shown.getFirst().inventory()));
        if (entries.size()>shown.size()) ctx.info("Showing latest "+shown.size()+". Narrow the filters.");
    }

    private void returnDeath(CommandContext ctx,Player player,World world,String action,Map<String,String> options) {
        requireRecoveryPermission(ctx,world);
        if (!Bukkit.isPrimaryThread() || Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording()
            || store.recovery(world.getUID())!=null)
            throw new IllegalArgumentException("A death return needs an idle world and no unfinished rollback.");
        entityAudit.flush();
        var key=approvalKey(player,world);
        if (action.equals("death-return")) {
            deathReturns.remove(key);
            var ref=options.remove("operation");
            if (!options.isEmpty() || ref==null || !ref.matches("[1-9][0-9]{0,17}"))
                throw new IllegalArgumentException("Use /world audit death-return operation:<id> [world:<name>].");
            var rows=store.entities(world.getUID(),null,"minecraft:player",captureSince(world),Long.valueOf(ref),1);
            if (rows.isEmpty()) throw new IllegalArgumentException("No recorded player death for this operation.");
            var proof=playerDeaths.preview(world,rows.getFirst(),Bukkit.getCurrentTick());
            var snapshot=rows.getFirst().inventory();
            if (snapshot==null || !snapshot.contents().equals(proof.inventory())
                || snapshot.slots()!=proof.player().getInventory().getContents().length)
                throw new IllegalArgumentException("Death inventory history is incomplete.");
            if (deathReturns.size()>=64) deathReturns.clear();
            var token=UUID.randomUUID();
            deathReturns.put(key,new DeathReturn(proof,token));
            ctx.info("Return "+proof.drops().size()+" original ground stacks to "+proof.player().getName()+" in their original slots. XP stays unchanged.");
            String command="/world audit death-confirm world:"+world.getName()+" preview:"+token;
            if (player!=null && linkable(world)) player.sendMessage(auditLink("[Return drops]",ChatMenuStyle.ACTION_WARNING,
                command,"Move all verified drops back into the original slots"));
            else ctx.info("Review, then "+command);
            return;
        }
        var saved=deathReturns.remove(key);
        if (saved==null || !saved.token().toString().equals(options.remove("preview")) || !options.isEmpty())
            throw new IllegalArgumentException("Review a fresh death return preview first.");
        try (var permit=externalQueue.tryRollback(world.getUID())) {
            if (permit==null) throw new IllegalArgumentException("External edits in progress.");
            requireRecoveryPermission(ctx,world);
            var row=saved.proof().row();
            if (!store.entities(world.getUID(),null,"minecraft:player",captureSince(world),row.operation(),1).equals(List.of(row)))
                throw new IllegalArgumentException("The death record changed. Nothing was returned.");
            playerDeaths.restore(api,store,world,saved.proof(),ctx.getSenderName(),
                player==null?null:player.getUniqueId(),player==null?null:player.getGameMode().name());
            ctx.info("Returned the original death drops to "+saved.proof().player().getName()+".");
        }
    }

    private void reviveMob(CommandContext ctx,Player player,World world,String action,Map<String,String> options) {
        requireRecoveryPermission(ctx,world);
        if (!Bukkit.isPrimaryThread() || Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording()
            || store.recovery(world.getUID())!=null)
            throw new IllegalArgumentException("Mob restore requires no active recording or unfinished rollback.");
        entityAudit.flush();
        var key=approvalKey(player,world);
        if (action.equals("entity-revive")) {
            mobRevivalApprovals.remove(key);
            String ref=options.remove("operation");
            if (!options.isEmpty() || ref==null || !ref.matches("[1-9][0-9]{0,17}"))
                throw new IllegalArgumentException("Use /world audit entity-revive operation:<id> [world:<name>].");
            var rows=store.entities(world.getUID(),null,null,captureSince(world),Long.parseLong(ref),1);
            if (rows.isEmpty()) throw new IllegalArgumentException("No death matches that operation.");
            var row=rows.getFirst();
            var witness=mobDeath.match(world,row,Bukkit.getCurrentTick());
            if (witness==null) throw new IllegalArgumentException("Cannot prove the mob, original uncollected loot, XP, and restore spot.");
            if (mobRevivalApprovals.size()>=128) mobRevivalApprovals.clear();
            var nonce=UUID.randomUUID();
            mobRevivalApprovals.put(key,new MobRevival(row,witness,nonce));
            ctx.info("Mob restore preview: "+row.kind()+". Reclaims its original drops and XP.");
            String command="/world audit entity-revive-confirm world:"+world.getName()+" preview:"+nonce;
            if (player!=null && linkable(world)) player.sendMessage(auditLink("[Restore mob]",ChatMenuStyle.ACTION_WARNING,command,"Restore this mob and reclaim its original loot"));
            else ctx.info("Review, then "+command);
            return;
        }
        var saved=mobRevivalApprovals.get(key);
        if (saved==null || !saved.token().toString().equals(options.remove("preview")) || !options.isEmpty())
            throw new IllegalArgumentException("Review the latest mob restore preview first.");
        mobRevivalApprovals.remove(key);
        try (var permit=externalQueue.tryRollback(world.getUID())) {
            if (permit==null) throw new IllegalArgumentException("FAWE is still writing in this world. Preview again later.");
            requireRecoveryPermission(ctx,world);
            var row=saved.row();
            var current=mobDeath.match(world,row,Bukkit.getCurrentTick());
            if (current==null || !saved.proof().equals(current))
                throw new IllegalArgumentException("The mob's original loot, XP or restore spot changed. Nothing restored.");
            mobDeath.restore(api,store,world,current,row.operation(),row.kind(),ctx.getSenderName(),
                player==null?null:player.getUniqueId(),player==null?null:player.getGameMode().name());
            ctx.info("Restored "+row.kind()+" and reclaimed its original loot and XP.");
        }
    }

    private void removeMob(CommandContext ctx,Player player,World world,String action,Map<String,String> options) {
        requireRecoveryPermission(ctx,world);
        if (Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording())
            throw new IllegalArgumentException("Mob removal requires no active legacy world recording.");
        if (store.recovery(world.getUID())!=null) throw new IllegalArgumentException("Review unfinished rollback before removing a mob.");
        entityAudit.flush();
        var key=approvalKey(player,world);
        if (action.equals("entity-remove")) {
            mobRemovalApprovals.remove(key);
            String operation=options.remove("operation");
            if (!options.isEmpty() || operation==null || !operation.matches("[1-9][0-9]{0,17}"))
                throw new IllegalArgumentException("Use /world audit entity-remove operation:<id> [world:<name>].");
            var rows=store.entities(world.getUID(),null,null,captureSince(world),Long.parseLong(operation),1);
            if (rows.size()!=1) throw new IllegalArgumentException("No spawn in this recording session matches that operation.");
            var row=rows.getFirst();
            var witness=mobRemoval.match(world,row);
            if (witness==null) throw new IllegalArgumentException("Only an unchanged, live adult cow or pig from a witnessed command or spawn egg in the last 30 seconds can be removed.");
            if (mobRemovalApprovals.size()>=128) mobRemovalApprovals.clear();
            UUID nonce=UUID.randomUUID();
            mobRemovalApprovals.put(key,new MobRemovalApproval(row,witness,nonce));
            ctx.info("Mob removal preview: "+row.kind()+" "+row.entity()+". No drops. The journal cannot respawn it.");
            String command="/world audit entity-confirm world:"+world.getName()+" preview:"+nonce;
            if (player!=null && linkable(world)) player.sendMessage(auditLink("[Remove exact mob]",ChatMenuStyle.ACTION_WARNING,command,"Remove only the listed entity without drops"));
            else ctx.info("Review, then "+command);
            return;
        }
        String token=options.remove("preview");
        var saved=mobRemovalApprovals.get(key);
        if (!options.isEmpty() || saved==null || !saved.token().toString().equals(token))
            throw new IllegalArgumentException("Review the latest mob removal preview first.");
        mobRemovalApprovals.remove(key);
        try (var permit=externalQueue.tryRollback(world.getUID())) {
            if (permit==null) throw new IllegalArgumentException("FAWE is still writing in this world. Preview again later.");
            flush();
            requireRecoveryPermission(ctx,world);
            if (store.recovery(world.getUID())!=null) throw new IllegalArgumentException("Review unfinished rollback before removing a mob.");
            var row=saved.spawn();
            if (!saved.witness().equals(mobRemoval.match(world,row)))
                throw new IllegalArgumentException("That mob changed, left the world or is no longer live. Nothing was removed.");
            var entity=Bukkit.getEntity(row.entity());
            if (entity==null) throw new IllegalArgumentException("That mob is no longer loaded.");
            var at=entity.getLocation();
            UUID actor=player==null?null:player.getUniqueId();
            var proof="spawn #"+row.operation()+", exact snapshot SHA-256 "+saved.witness().digest();
            var removal=new JournalMobSettlement.Receipt(UUID.randomUUID(),row.world(),row.entity(),row.entity(),
                JournalMobSettlement.State.REMOVED,System.currentTimeMillis(),at.getBlockX(),at.getBlockY(),at.getBlockZ(),
                row.kind(),row.operation(),ctx.getSenderName(),actor,player==null?null:player.getGameMode().name());
            if (!at.getChunk().isEntitiesLoaded()) throw new IllegalArgumentException("The exact mob chunk is not loaded.");
            var empty=new JournalRollbackPlanner.Plan(List.of(),List.of(),Map.of());
            var durable=new JournalRollbackIntents(api,world.getUID(),
                (c,ignored) -> JournalMobSettlement.recordResult(c,store,removal),List.of(),
                (c,ignored) -> JournalMobSettlement.prepareRemoval(c,store,removal,proof));
            durable.prepare(removal.intent(),empty);
            mobRemoval.forget(row.entity());
            entity.remove();
            if (entity.isValid() && !entity.isDead() || !JournalMobSettlement.verifiedRemoval(world,removal))
                throw new IllegalStateException("Mob removal was not verified. Review /world audit recovery.");
            world.save(true);
            if (!JournalMobSettlement.verifiedRemoval(world,removal))
                throw new IllegalStateException("Could not verify the saved mob removal. Review /world audit recovery.");
            JournalMobSettlement.attest(api,removal);
            durable.finish(removal.intent(),empty);
            ctx.info("Removed only "+row.kind()+" "+row.entity()+" without drops. Audit saved the removal.");
        }
    }

    private static String entitySummary(JournalEntityAudit.Entry entry) {
        return "#"+entry.operation()+" "+shortData(entry.kind())+" "
            +(switch(entry.action()) {
                case JournalPlayerDeath.OBSERVED -> "inventory at death (history only)";
                case JournalPlayerDeath.ACTION -> "dropped inventory on death";
                case "player-death-return" -> "returned death drops";
                case JournalPickupTrail.ACTION -> "later transfer from pickup slot (ownership unproved)";
                case JournalSurvivalPickupAudit.DEATH_ACTION -> "picked up a witnessed death drop";
                case JournalSurvivalPickupAudit.ACTION -> "picked up a tracked block drop";
                case "entity-spawn" -> "spawned"; case "entity-death" -> "died";
                case "entity-revive-complete" -> "restored";
                case "entity-revive-cancelled" -> "restore cancelled";
                case "entity-revive-reconciled" -> "restore recovered";
                case "entity-remove-intent" -> "removal intended"; case "entity-remove-complete" -> "removed";
                case "entity-remove-reconciled" -> "removal recovered";
                default -> entry.action();
            })+" @ "+entry.x()+","+entry.y()+","+entry.z()
            +(entry.actor()==null ? "" : " ("+entry.actor()+")");
    }

    private void requireRecoveryPermission(CommandContext ctx,World world) {
        if (!ctx.hasPermission(MANAGE_PERMISSION) || !ctx.hasPermission("stemcraft.command.world.audit.rollback")
            || !rollbackEnabled || failed || !matches(world) || pistonApplyBlocked(world))
            throw new IllegalArgumentException("Recovery needs audit management permission, enabled rollback and healthy capture.");
        requireExternalApply(world);
    }

    private void previewRecovery(CommandContext ctx,Player player,World world) {
        var key=approvalKey(player,world);
        recoveryApprovals.remove(key);
        requireRecoveryPermission(ctx,world);
        long now=System.currentTimeMillis();
        recoveryApprovals.values().removeIf(approval -> approval.expires()<now);
        if (recoveryApprovals.size()>=32) throw new IllegalStateException("Too many open recovery previews.");
        var id=UUID.randomUUID();
        var recovery=store.recovery(world.getUID());
        boolean mob=recovery!=null && store.mobRecovery(recovery.id())!=null;
        String label, hover;
        if (mob) {
            var receipt=JournalMobSettlement.preview(api,world);
            recoveryApprovals.put(key,new ApprovedRecovery(id,now+300_000,null,receipt,null,null,null,null,null));
            ctx.info(switch(receipt.state()) {
                case SAVED -> "Mob restore saved. Confirm to finish its audit record. No world changes.";
                case CANCELLED -> "Mob spawn cancelled. Confirm to record the cancellation. No world changes.";
                case REMOVED -> "Mob removal saved. Confirm to finish its audit record. No world changes.";
            });
            label="[Finish recovery]";
            hover="Finish the audit record and release the lock without changing the world";
        } else if (recovery!=null && recovery.player()!=null && recovery.drops()>0) {
            var proof=JournalDeathSettlement.preview(api,store,world);
            recoveryApprovals.put(key,new ApprovedRecovery(id,now+300_000,null,null,null,null,null,null,proof));
            ctx.info("The saved death return matches the player and original drop records. Finish the audit without moving items.");
            label="[Finish recovery]";
            hover="Complete the death return audit and release both locks";
        } else if (recovery!=null && recovery.player()!=null) {
            var proof=JournalPlayerSettlement.preview(api,store,world);
            recoveryApprovals.put(key,new ApprovedRecovery(id,now+300_000,null,null,null,proof,null,null,null));
            ctx.info("Player and container inventories match the saved result. Finish the audit without moving items.");
            label="[Finish recovery]";
            hover="Release the saved inventory recovery without changing items";
        } else if (recovery!=null && JournalEnvironmentSettlement.hasReceipt(api,world)) {
            var proof=JournalEnvironmentSettlement.preview(api,store,world);
            recoveryApprovals.put(key,new ApprovedRecovery(id,now+300_000,null,null,null,null,null,proof,null));
            ctx.info("The environment matches the saved result. Finish the audit without replaying it.");
            label="[Finish recovery]";
            hover="Record the saved environmental result and release the recovery lock";
        } else if (recovery!=null && recovery.drops()>0) {
            var proof=JournalDropSettlement.preview(api,store,world);
            recoveryApprovals.put(key,new ApprovedRecovery(id,now+300_000,null,null,proof,null,null,null,null));
            ctx.info("Block restore and item reclaim saved. Finish the audit without changing the world.");
            label="[Finish recovery]";
            hover="Record the saved world outcome and release the recovery lock";
        } else if (recovery!=null && JournalTileSettlement.hasReceipt(api,world)) {
            var proof=JournalTileSettlement.preview(api,store,world);
            recoveryApprovals.put(key,new ApprovedRecovery(id,now+300_000,null,null,null,null,proof,null,null));
            ctx.info(proof.inventory() ? "Both containers match the saved result. Finish the audit without moving items."
                : proof.door() ? "Both door positions match the saved result. Finish the audit without changing blocks."
                : proof.bed() ? "Both bed positions match the saved result. Finish the audit without changing blocks."
                : proof.chestShell() ? "The empty chest matches the saved result. Finish the audit without changing the chest."
                : proof.falling() ? "Both falling-block positions match. Finish the audit without changing blocks."
                : "The tiles match the saved result. Finish the audit without changing blocks.");
            label="[Finish recovery]";
            hover="Record the saved tile restoration and release the recovery lock";
        } else {
            var candidate=JournalPlainRecovery.preview(store,world);
            recoveryApprovals.put(key,new ApprovedRecovery(id,now+300_000,candidate,null,null,null,null,null,null));
            ctx.info("Cancel interrupted rollback "+candidate.record().id()+": restore "+candidate.writes()
                +" of "+candidate.evidence().size()+" original block positions, then save the world.");
            label="[Cancel interrupted rollback]";
            hover="Restore the original plain blocks and release the recovery lock";
        }
        String command="/world audit recovery-confirm world:"+world.getName()+" preview:"+id;
        if (player!=null && linkable(world))
            player.sendMessage(auditLink(label,ChatMenuStyle.ACTION_WARNING,command,hover));
        else ctx.info("Confirm within five minutes: "+command);
    }

    private void confirmRecovery(CommandContext ctx,Player player,World world,String token) {
        var key=approvalKey(player,world);
        var saved=recoveryApprovals.get(key);
        if (saved==null || !saved.id().toString().equals(token) || saved.expires()<System.currentTimeMillis())
            throw new IllegalArgumentException("That recovery preview is stale. Preview again.");
        requireRecoveryPermission(ctx,world);
        recoveryApprovals.remove(key);
        if (saved.mob()!=null) {
            JournalMobSettlement.reconcile(api,store,world,saved.mob(),ctx.getSenderName(),
                player==null?null:player.getUniqueId(),player==null?null:player.getGameMode().name());
            ctx.info("Mob recovery recorded. Lock cleared; no world changes.");
            return;
        }
        if (saved.drop()!=null) {
            JournalDropSettlement.reconcile(api,store,world,saved.drop(),ctx.getSenderName(),
                player==null?null:player.getUniqueId(),player==null?null:player.getGameMode().name());
            ctx.info("Item recovery recorded. Lock cleared; no world changes.");
            return;
        }
        if (saved.death()!=null) {
            JournalDeathSettlement.reconcile(api,store,world,saved.death(),ctx.getSenderName(),
                player==null?null:player.getUniqueId(),player==null?null:player.getGameMode().name());
            ctx.info("Death return audit completed. Both locks cleared. No items moved.");
            return;
        }
        if (saved.player()!=null) {
            JournalPlayerSettlement.reconcile(api,store,world,saved.player(),ctx.getSenderName(),
                player==null?null:player.getUniqueId(),player==null?null:player.getGameMode().name());
            ctx.info("Inventory recovery recorded. Lock cleared; no items moved.");
            return;
        }
        if (saved.tile()!=null) {
            JournalTileSettlement.reconcile(api,store,world,saved.tile(),ctx.getSenderName(),
                player==null?null:player.getUniqueId(),player==null?null:player.getGameMode().name());
            ctx.info(saved.tile().inventory() ? "Container recovery recorded. Lock cleared; no items moved."
                : saved.tile().door() ? "Door recovery recorded. Lock cleared; no blocks changed."
                : saved.tile().bed() ? "Bed recovery recorded. Lock cleared without changing blocks."
                : saved.tile().chestShell() ? "Empty chest recovery recorded. Lock cleared; no items moved."
                : saved.tile().falling() ? "Falling-block recovery recorded. Lock cleared; no blocks changed."
                : "Tile recovery recorded. Lock cleared; no blocks changed.");
            return;
        }
        if (saved.environment()!=null) {
            JournalEnvironmentSettlement.reconcile(api,store,world,saved.environment(),ctx.getSenderName(),
                player==null?null:player.getUniqueId(),player==null?null:player.getGameMode().name());
            ctx.info("Environmental recovery recorded. Lock cleared; no blocks or items changed.");
            return;
        }
        JournalPlainRecovery.cancel(api,store,world,saved.candidate(),ctx.getSenderName(),player==null ? null : player.getUniqueId(),
            player==null ? null : player.getGameMode().name());
        ctx.info("Cancelled the interrupted rollback. Original blocks saved; the recovery lock is clear.");
    }

    private void showRecovery(CommandContext ctx,Player player,World world,int page) {
        if (!ctx.hasPermission(MANAGE_PERMISSION))
            throw new IllegalArgumentException("You cannot inspect rollback recovery records.");
        var recovery=store.recovery(world.getUID());
        if (recovery==null) { ctx.info("No unfinished rollback in "+world.getName()+"."); return; }
        ctx.warn("Rollback paused in "+world.getName()+". Recovery: "+recovery.id()+".");
        ctx.info("Started "+Instant.ofEpochMilli(recovery.time())+". Recorded drops: "+recovery.drops()+".");
        var mob=store.mobRecovery(recovery.id());
        if (mob!=null) {
            ctx.warn(mob.original().equals(mob.replacement()) ? "Mob removal interrupted: "+mob.original()+"."
                : "Mob restore interrupted: "+mob.original()+" → "+mob.replacement()+".");
            if (ctx.hasPermission("stemcraft.command.world.audit.rollback")) {
                try {
                    JournalMobSettlement.preview(api,world);
                    String command="/world audit recovery-preview world:"+world.getName();
                    if (player!=null && linkable(world)) player.sendMessage(auditLink("[Preview recovery]",
                        ChatMenuStyle.ACTION_WARNING,command,"Check the persisted mob result before finishing its audit"));
                    else ctx.info("Preview: "+command);
                } catch (IllegalArgumentException unproved) { ctx.info(unproved.getMessage()); }
            }
            return;
        }
        if (recovery.player()!=null && recovery.drops()>0) {
            ctx.warn("Death return interrupted for "+recovery.player()+".");
            if (ctx.hasPermission("stemcraft.command.world.audit.rollback")) {
                try {
                    JournalDeathSettlement.preview(api,store,world);
                    String command="/world audit recovery-preview world:"+world.getName();
                    if (player!=null && linkable(world)) player.sendMessage(auditLink("[Preview recovery]",
                        ChatMenuStyle.ACTION_WARNING,command,"Check the saved death return"));
                    else ctx.info("Preview: "+command);
                } catch (IllegalArgumentException unproved) { ctx.info(unproved.getMessage()); }
            }
            return;
        }
        if (ctx.hasPermission("stemcraft.command.world.audit.rollback") && JournalEnvironmentSettlement.hasReceipt(api,world)) {
            try {
                JournalEnvironmentSettlement.preview(api,store,world);
                String command="/world audit recovery-preview world:"+world.getName();
                if (player!=null && linkable(world)) player.sendMessage(auditLink("[Preview recovery]",
                    ChatMenuStyle.ACTION_WARNING,command,"Verify the saved environmental result"));
                else ctx.info("Preview: "+command);
                return;
            } catch (IllegalArgumentException unproved) { ctx.info(unproved.getMessage()); }
        }
        if (recovery.drops()>0 && ctx.hasPermission("stemcraft.command.world.audit.rollback")) {
            try {
                JournalDropSettlement.preview(api,store,world);
                String command="/world audit recovery-preview world:"+world.getName();
                if (player!=null && linkable(world)) player.sendMessage(auditLink("[Preview recovery]",
                    ChatMenuStyle.ACTION_WARNING,command,"Review the saved block and item outcome"));
                else ctx.info("Preview: "+command);
                return;
            } catch (IllegalArgumentException unproved) { ctx.info(unproved.getMessage()); }
        }
        if (recovery.player()!=null)
            ctx.warn("This rollback also touched player "+recovery.player()+". Check both saved inventories before changing either.");
        if (recovery.player()!=null && ctx.hasPermission("stemcraft.command.world.audit.rollback")) {
            try {
                JournalPlayerSettlement.preview(api,store,world);
                String command="/world audit recovery-preview world:"+world.getName();
                if (player!=null && linkable(world)) player.sendMessage(auditLink("[Preview recovery]",
                    ChatMenuStyle.ACTION_WARNING,command,"Review the saved player and container inventories"));
                else ctx.info("Preview: "+command);
                return;
            } catch (IllegalArgumentException unproved) { ctx.info(unproved.getMessage()); }
        }
        int before=0,after=0,changed=0,unloaded=0;
        var lines=new ArrayList<Component>();
        for (var cell:recovery.cells()) {
            String state;
            if (cell.y()<world.getMinHeight() || cell.y()>=world.getMaxHeight()
                || !world.isChunkLoaded(cell.x()>>4,cell.z()>>4)) {
                state="unavailable";
                unloaded++;
            } else {
                var block=world.getBlockAt(cell.x(),cell.y(),cell.z());
                String current=recovery.player()==null ? block.getBlockData().getAsString()
                    : new JournalPlacementRollback(world).read(new JournalRollbackPlanner.Cell(world.getUID(),cell.x(),cell.y(),cell.z()));
                if (cell.expected().equals(current) && !cell.replacement().equals(current)) { state="before"; before++; }
                else if (cell.replacement().equals(current) && !cell.expected().equals(current)) { state="after"; after++; }
                else { state="unverified"; changed++; }
            }
            lines.add(ChatMenuUtil.text(cell.x()+","+cell.y()+","+cell.z()+" "+state,ChatMenuStyle.VALUE)
                .hoverEvent(HoverEvent.showText(Component.text(shortData(cell.expected())+" → "+shortData(cell.replacement())))));
        }
        ctx.info("Blocks: "+before+" before, "+after+" after, "+changed+" unverified, "+unloaded+" unavailable.");
        if (player!=null && linkable(world) && !lines.isEmpty()) {
            ChatMenuUtil.render(player,"Rollback recovery","world audit recovery world:"+world.getName(),
                page,lines.size(),(start,count,isPlayer) -> lines.subList(start,start+count),"No recorded block positions.");
        }
        ctx.info("Read-only. The lock stays in place; verify separately saved items and block metadata before repairing.");
        if (ctx.hasPermission("stemcraft.command.world.audit.rollback") && JournalTileSettlement.hasReceipt(api,world)) {
            try {
                JournalTileSettlement.preview(api,store,world);
                String command="/world audit recovery-preview world:"+world.getName();
                if (player!=null && linkable(world)) player.sendMessage(auditLink("[Preview recovery]",
                    ChatMenuStyle.ACTION_WARNING,command,"Verify the saved tile states"));
                else ctx.info("Preview: "+command);
            } catch (IllegalArgumentException unproved) { ctx.info(unproved.getMessage()); }
        }
        if (recovery.plainAfterOperation()!=null && ctx.hasPermission("stemcraft.command.world.audit.rollback")) {
            String command="/world audit recovery-preview world:"+world.getName();
            if (player!=null && linkable(world)) player.sendMessage(auditLink("[Preview cancellation]",
                ChatMenuStyle.ACTION_WARNING,command,"Review restoring original plain blocks without changing the world"));
            else ctx.info("Preview cancellation: "+command);
        }
    }

    private void showCaptureStatus(CommandContext ctx,Player player,String world) {
        boolean enabled=tracks(world);
        String line="Audit "+world+": "+(enabled ? "on" : "off")+".";
        if (player==null || !ctx.hasPermission(MANAGE_PERMISSION) || !world.matches("[A-Za-z0-9_-]{1,64}")) {
            ctx.info(line);
            return;
        }
        player.sendMessage(ChatMenuUtil.text(line+" ",ChatMenuStyle.KEY).append(
            auditLink(enabled ? "[Disable]" : "[Enable]",ChatMenuStyle.ACTION_VIEW,
                "/world audit "+(enabled ? "disable" : "enable")+" world:"+world,"Change auditing for this world")));
    }

    private void showAudit(CommandContext ctx,World world,Player player,List<JournalStore.Entry> rows,Long operation) {
        String title="World journal: "+world.getName();
        showCaptureStatus(ctx,player,world.getName());
        if (failed) ctx.warn("Capture paused. History is incomplete.");
        else if (externalHookFailed || externalGaps.contains(world.getUID())) ctx.warn("External edit coverage is incomplete.");
        if (rows.isEmpty()) { ctx.info(title+": no matching changes."); return; }
        if (player==null) {
            ctx.info(title);
            for (var row:rows.stream().limit(QUERY_LIMIT).toList()) ctx.info(rowDetails(row));
            if (rows.size()>QUERY_LIMIT) ctx.info("Showing latest "+QUERY_LIMIT+". Narrow your filters.");
            return;
        }
        final int visible=Math.min(rows.size(),8);
        boolean links=linkable(world);
        boolean canPreview=ctx.hasPermission("stemcraft.command.world.audit.rollback");
        ChatMenuUtil.render(player,title,"/world audit lookup",1,visible,(start,count,isPlayer) -> {
            var lines=new ArrayList<Component>();
            for (var row:rows.subList(start,start+count)) {
                var c=row.change();
                String actor=row.actor()==null ? "Unknown" : row.actor();
                String coordinates=c.x()+","+c.y()+","+c.z();
                var line=ChatMenuUtil.text("#"+row.operation()+" "+row.action()+" "+actor+" @ "+coordinates,ChatMenuStyle.VALUE)
                    .hoverEvent(HoverEvent.showText(Component.text(rowDetails(row))));
                String exact=" world:"+world.getName()+" operation:"+row.operation();
                if (links && operation==null)
                    line=line.append(Component.space()).append(auditLink("[View]",ChatMenuStyle.ACTION_VIEW,
                        "/world audit lookup"+exact,"See this operation"));
                String path=canPreview && links ? previewAction(world,row) : null;
                if (path!=null)
                    line=line.append(Component.space()).append(auditLink("[Preview]",ChatMenuStyle.ACTION_WARNING,
                        "/world audit "+path+exact,"Review rollback; does not change blocks"));
                if (canPreview && links && operation!=null && row.incidentId()!=null && "bucket-empty".equals(row.action()))
                    line=line.append(Component.space()).append(auditLink("[Basin]",ChatMenuStyle.ACTION_WARNING,
                        "/world audit basin"+exact,"Preview removing one source from a verified enclosed basin"));
                lines.add(line);
                if (operation!=null)
                    lines.add(ChatMenuUtil.text(shortData(c.before())+" → "+shortData(c.after()),ChatMenuStyle.MUTED));
            }
            return lines;
        },"No matching changes.");
        if (rows.size()>visible) ctx.info("Showing latest "+visible+". Narrow your filters.");
    }

    private String previewAction(World world,JournalStore.Entry row) {
        if (row.operation()<=historyFloor(world).operation()) return null;
        if (JournalPlacementRollback.undoable(row)) return "undo";
        String rollback="rollback since:"+Instant.ofEpochMilli(row.time());
        if (row.operation()<=startup.operation() || row.time()<captureSince(world)) {
            if (reversibleBlock(row)) return rollback;
            return JournalPlacementRollback.blocksOnly(row) ? rollback+" drops:keep" : null;
        }
        if (row.action().equals("player-container-transfer")) return "inventory";
        if (JournalFallingBlocks.ACTION.equals(row.action())) return "falling";
        if (JournalPistonRollback.supportedAction(row.action()) && row.change().reversible()) return "piston";
        if (JournalSurvivalBreak.ACTION.equals(row.action())) return row.change().reversible() ? "reclaim" : null;
        if (row.incidentId()!=null)
            return row.action().startsWith("fire-") ? "fire" : row.action().startsWith("vine-") ? "vines" : "water";
        return JournalPlacementRollback.reversible(row) ? rollback : null;
    }

    private static String rowDetails(JournalStore.Entry row) {
        var c=row.change();
        return Instant.ofEpochMilli(row.time())+" "+(row.actor()==null ? "Unattributed" : row.actor())
            +(row.mode()==null ? "" : " ("+row.mode().toLowerCase(Locale.ROOT)+")")+" "+row.action()
            +" #"+row.operation()+(row.incidentId()==null ? "" : row.action().startsWith("fire-") ? " [fire]"
                : row.action().startsWith("vine-") ? " [vines]" : " [water]")
            +" at "+c.x()+","+c.y()+","+c.z()+": "+c.before()+" → "+c.after()
            +(Arrays.equals(c.beforeItems(),c.afterItems()) ? "" : " (tile data changed)");
    }

    private static String shortData(String data) {
        if (data==null) return "?";
        int props=data.indexOf('[');
        String name=props<0 ? data : data.substring(0,props);
        return name.startsWith("minecraft:") ? name.substring("minecraft:".length()) : name;
    }

    private static boolean linkable(World world) { return world.getName().matches("[A-Za-z0-9_-]{1,64}"); }
    private static Component auditLink(String label,ChatMenuStyle style,String command,String detail) {
        return ChatMenuUtil.actionButton(label,style,ClickEvent.runCommand(command),detail);
    }

    private String approvalId(ApprovalKey key) {
        var inv=inventoryApprovals.get(key);
        if (inv!=null) return inv.id().toString();
        var piston=pistonApprovals.get(key);
        if (piston!=null) return piston.id().toString();
        var incident=incidentApprovals.get(key);
        if (incident!=null) return incident.id().toString();
        var reclaim=reclaimApprovals.get(key);
        if (reclaim!=null) return reclaim.id().toString();
        var basin=basinApprovals.get(key);
        if (basin!=null) return basin.id().toString();
        var water=waterApprovals.get(key);
        if (water!=null) return water.id().toString();
        var regular=approvals.get(key);
        return regular==null ? null : regular.id().toString();
    }

    private void showConfirm(CommandContext ctx,World world,Player player,UUID id) {
        if (player==null || !linkable(world)) {
            ctx.info("Review, then /world audit confirm world:"+world.getName()+" within five minutes.");
            return;
        }
        player.sendMessage(auditLink("[Confirm]",ChatMenuStyle.ACTION_DELETE,
            "/world audit confirm world:"+world.getName()+" preview:"+id,"Apply this preview (expires in five minutes)"));
    }

    private static ApprovalKey approvalKey(Player player, World world) {
        return new ApprovalKey(player == null ? "server-console" : player.getUniqueId().toString(),world.getUID());
    }

    private void preview(CommandContext ctx,World world,Player player,JournalStore.Filter filter,long after,
                         boolean strict,boolean keepDrops) {
        var key=approvalKey(player,world);
        approvals.remove(key);
        waterApprovals.remove(key);
        basinApprovals.remove(key);
        reclaimApprovals.remove(key);
        incidentApprovals.remove(key);
        pistonApprovals.remove(key);
        inventoryApprovals.remove(key);
        var reviewed=plan(world,filter,after,keepDrops);
        var plan=reviewed.plan();
        String summary="Journal preview: "+plan.changes().size()+" block positions to restore; "+plan.skippedOperations().size()+" skipped.";
        var radius=filter.radius();
        if (radius!=null) summary+=" Radius "+radius.blocks()+" at "+radius.x()+","+radius.y()+","+radius.z()+".";
        ctx.info(summary);
        if (!reviewed.drops().isEmpty())
            ctx.info("Confirmation will also remove "+reviewed.drops().size()+" original loose drops. Inventories stay unchanged.");
        if (!keepDrops && !plan.skippedOperations().isEmpty())
            ctx.info("For ordinary Survival or explosion damage, preview with drops:keep to leave all items in place.");
        if (keepDrops) ctx.info("Blocks only. All dropped and collected items stay with their holders or in the world. "
            +"Restoring a mined block can leave an extra copy of its materials.");
        if (pistonApplyBlocked(world)) {
            ctx.info("Preview only: piston or falling-block activity has not settled, or piston capture has an audit gap.");
            return;
        }
        String externalBlock=externalApplyBlock(world);
        if (externalBlock!=null) { ctx.info("Preview only: "+externalBlock); return; }
        if (!rollbackEnabled || !ctx.hasPermission("stemcraft.command.world.audit.rollback")
            || (strict && !plan.skippedOperations().isEmpty())
            || plan.changes().isEmpty() || plan.changes().size()>JournalPlainRecovery.limit(plan)) {
            ctx.info("Preview only: apply is disabled, has no safe changes or exceeds the batch limit.");
            return;
        }
        var access = new JournalPlacementRollback(world,keepDrops);
        var exactItems=new HashSet<UUID>();
        reviewed.drops().forEach(p -> exactItems.add(p.item()));
        if (plan.changes().stream().anyMatch(change -> !access.canWriteIgnoring(change,exactItems))) {
            ctx.info("Preview only: at least one block is near an entity, attached block, liquid or unloaded neighbour.");
            return;
        }
        long now=System.currentTimeMillis();
        approvals.values().removeIf(approval -> approval.expires()<now);
        if (approvals.size()>=32) throw new IllegalStateException("Too many pending rollback previews.");
        UUID id=UUID.randomUUID();
        approvals.put(key,new ApprovedRollback(id,filter,after,strict,keepDrops,now+300_000L,reviewed));
        int shown=0;
        for (var change : plan.changes()) {
            if (player!=null && shown++==12) {
                ctx.info("Showing 12 of "+plan.changes().size()+" positions. Narrow the search to inspect a smaller area.");
                break;
            }
            var cell=change.cell();
            var before=JournalInventoryState.decode(change.expected());
            var afterState=JournalInventoryState.decode(change.replacement());
            ctx.info(cell.x()+","+cell.y()+","+cell.z()+" "+ (before.items()!=null ? "metadata of "+before.block()
                : before.block()+" → "+afterState.block()));
        }
        showConfirm(ctx,world,player,id);
    }

    private String externalApplyBlock(World world) {
        var id=world.getUID();
        var plugins=Bukkit.getPluginManager();
        boolean fast=plugins.isPluginEnabled("FastAsyncWorldEdit");
        if (externalHookFailed || externalGaps.contains(id))
            return "External edit coverage has a gap. Restart capture after checking the observer.";
        if ((fast || plugins.isPluginEnabled("WorldEdit")) && (!externalEdits || externalBridge==null
            || (fast && !bridgeTracksFawe)))
            return "The installed editor is not being audited. Check external-edits and restart.";
        if (externalQueue.hasFaweWrites(id)) return "FAWE is still writing in this world.";
        if (externalQueue.hasPending(id)
            || recentFawe.containsKey(id) && System.nanoTime()-recentFawe.get(id)<2_000_000_000L)
            return "External edits are pending or recently observed. Wait, then preview again.";
        return null;
    }

    private void requireExternalApply(World world) {
        String reason=externalApplyBlock(world);
        if (reason!=null) throw new IllegalArgumentException(reason);
    }

    private record PistonPreview(JournalPistonRollback.Candidate candidate,List<JournalStore.Entry> rows) {}

    private PistonPreview planPiston(World world,long operation) {
        if (failed || !matches(world)) throw new IllegalArgumentException("Journal capture is not healthy for this world.");
        var filter=new JournalStore.Filter(world.getUID(),captureSince(world),null,null,null,null,null,null,
            null,operation);
        // Side-by-side payloads may need both a source and a distinct destination row per moved block.
        // Read one extra row so geometry validation refuses an oversized operation instead of a prefix.
        var rows=store.find(filter,0,JournalPistonRollback.MAX_FOOTPRINT_ROWS+1);
        var history=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null),
            operation,WATER_HISTORY_LIMIT+1);
        if (history.size()>WATER_HISTORY_LIMIT) throw new IllegalArgumentException("Too much newer history to verify this move.");
        var candidate=JournalPistonRollback.plan(world.getUID(),rows,history,cell -> JournalPistonRollback.read(world,cell));
        return new PistonPreview(candidate,rows);
    }

    private void previewPiston(CommandContext ctx,World world,Player player,long operation) {
        var key=approvalKey(player,world);
        approvals.remove(key);
        waterApprovals.remove(key);
        basinApprovals.remove(key);
        reclaimApprovals.remove(key);
        incidentApprovals.remove(key);
        pistonApprovals.remove(key);
        inventoryApprovals.remove(key);
        var preview=planPiston(world,operation);
        ctx.info("Piston preview: "+preview.candidate().plan().changes().size()+" positions to restore.");
        if (!rollbackEnabled || !ctx.hasPermission("stemcraft.command.world.audit.rollback")
            || preview.candidate().plan().changes().isEmpty() || externalApplyBlock(world)!=null || pistonApplyBlocked(world)) {
            ctx.info("Preview only: rollback is off or activity is unresolved.");
            return;
        }
        long now=System.currentTimeMillis();
        pistonApprovals.values().removeIf(approval -> approval.expires()<now);
        if (pistonApprovals.size()>=32) throw new IllegalStateException("Too many piston previews.");
        var id=UUID.randomUUID();
        pistonApprovals.put(key,new ApprovedPiston(id,operation,now+300_000L,preview.candidate()));
        for (var change:preview.candidate().plan().changes()) {
            var c=change.cell();
            ctx.info(c.x()+","+c.y()+","+c.z()+" "+shortData(change.expected())+" → "+shortData(change.replacement()));
        }
        showConfirm(ctx,world,player,id);
    }

    private void confirmPiston(CommandContext ctx,World world,Player player) {
        var saved=pistonApprovals.remove(approvalKey(player,world));
        if (!rollbackEnabled || !ctx.hasPermission("stemcraft.command.world.audit.rollback")
            || saved==null || saved.expires()<System.currentTimeMillis())
            throw new IllegalArgumentException("There is no current piston rollback preview.");
        if (pistonApplyBlocked(world)) throw new IllegalArgumentException("Piston or falling-block activity is unresolved.");
        requireExternalApply(world);
        var current=planPiston(world,saved.operation());
        if (!saved.candidate().equals(current.candidate()))
            throw new IllegalArgumentException("The piston move changed. Review a fresh preview.");
        requireExternalApply(world);
        JournalPistonRollback.apply(api,store,world,current.candidate(),current.rows(),ctx.getSenderName(),
            player==null ? null : player.getUniqueId(),player==null ? null : player.getGameMode().name());
        ctx.info("Restored "+current.candidate().plan().changes().size()+" positions from the piston move.");
    }

    private void requireReclaimRollback(CommandContext ctx,World world) {
        if (!rollbackEnabled || !ctx.hasPermission("stemcraft.command.world.audit.rollback")
            || failed || !matches(world) || pistonApplyBlocked(world))
            throw new IllegalArgumentException("Survival block rollback needs permission and healthy audit recording.");
        requireExternalApply(world);
    }

    private void previewReclaim(CommandContext ctx,World world,Player player,long operation) {
        var key=approvalKey(player,world);
        approvals.remove(key);
        waterApprovals.remove(key);
        basinApprovals.remove(key);
        incidentApprovals.remove(key);
        pistonApprovals.remove(key);
        inventoryApprovals.remove(key);
        reclaimApprovals.remove(key);
        requireReclaimRollback(ctx,world);
        long now=System.currentTimeMillis();
        var candidate=survivalBreaks.preview(world,store,operation,captureSince(world));
        reclaimApprovals.values().removeIf(approval -> approval.expires()<now);
        if (reclaimApprovals.size()>=32) throw new IllegalStateException("Too many open Survival block previews.");
        UUID id=UUID.randomUUID();
        reclaimApprovals.put(key,new ApprovedReclaim(id,now+240_000,candidate));
        var cell=candidate.proof().cell();
        ctx.info("Survival preview: reclaim the original dropped item and restore "+shortData(candidate.proof().original())
            +" at "+cell.x()+","+cell.y()+","+cell.z()+".");
        String command="/world audit confirm world:"+world.getName()+" preview:"+id;
        if (player!=null && linkable(world))
            player.sendMessage(auditLink("[Confirm]",ChatMenuStyle.ACTION_DELETE,command,"Restore only while the original item still exists"));
        else ctx.info("Confirm now while the original drop is available: "+command);
    }

    private void confirmReclaim(CommandContext ctx,World world,Player player) {
        var saved=reclaimApprovals.remove(approvalKey(player,world));
        requireReclaimRollback(ctx,world);
        if (saved==null || saved.expires()<System.currentTimeMillis())
            throw new IllegalArgumentException("There is no current Survival break preview.");
        var candidate=survivalBreaks.preview(world,store,saved.candidate().operation(),captureSince(world));
        if (!saved.candidate().equals(candidate))
            throw new IllegalArgumentException("The original break or drop changed. Review a fresh preview.");
        requireReclaimRollback(ctx,world);
        survivalBreaks.apply(api,store,world,candidate,ctx.getSenderName(),
            player==null ? null : player.getUniqueId(),player==null ? null : player.getGameMode().name());
        ctx.info("Reclaimed the original drop and restored the broken block.");
    }

    private void requireBasinRollback(CommandContext ctx,World world) {
        if (!rollbackEnabled || !ctx.hasPermission("stemcraft.command.world.audit.rollback")
            || failed || !matches(world) || pistonApplyBlocked(world))
            throw new IllegalArgumentException("Basin rollback requires permission, settled blocks and healthy recording.");
        requireExternalApply(world);
    }

    private void previewBasin(CommandContext ctx,World world,Player player,long operation) {
        var key=approvalKey(player,world);
        approvals.remove(key);
        waterApprovals.remove(key);
        basinApprovals.remove(key);
        reclaimApprovals.remove(key);
        incidentApprovals.remove(key);
        pistonApprovals.remove(key);
        inventoryApprovals.remove(key);
        requireBasinRollback(ctx,world);
        long now=System.currentTimeMillis();
        var candidate=new JournalWaterBasin(world).plan(store,operation,captureSince(world),now);
        basinApprovals.values().removeIf(approval -> approval.expires()<now);
        if (basinApprovals.size()>=32) throw new IllegalStateException("Too many open basin previews.");
        UUID id=UUID.randomUUID();
        basinApprovals.put(key,new ApprovedBasin(id,now+120_000,candidate));
        String others=candidate.preserved().stream().map(source -> "#"+source.operation())
            .collect(java.util.stream.Collectors.joining(", "));
        ctx.info("Basin preview: remove source #"+operation+", keep "+others
            +". Adjust "+candidate.plan().changes().size()+" water positions.");
        String command="/world audit confirm world:"+world.getName()+" preview:"+id;
        if (player!=null && linkable(world))
            player.sendMessage(auditLink("[Confirm]",ChatMenuStyle.ACTION_DELETE,command,"Apply while both bucket placements are recent"));
        else ctx.info("Confirm now while both bucket placements are recent: /world audit confirm world:"+world.getName());
    }

    private void confirmBasin(CommandContext ctx,World world,Player player) {
        var saved=basinApprovals.remove(approvalKey(player,world));
        requireBasinRollback(ctx,world);
        long now=System.currentTimeMillis();
        if (saved==null || saved.expires()<now)
            throw new IllegalArgumentException("There is no current basin preview for you in this world.");
        var access=new JournalWaterBasin(world);
        var current=access.plan(store,saved.candidate().removed(),captureSince(world),now);
        if (!saved.candidate().equals(current))
            throw new IllegalArgumentException("The basin or its history changed. Review a fresh preview.");
        requireBasinRollback(ctx,world);
        access.apply(api,store,current,ctx.getSenderName(),player==null ? null : player.getUniqueId(),
            player==null ? null : player.getGameMode().name());
        ctx.info("Removed one bucket source; preserved the other recorded water sources.");
    }

    private void previewWater(CommandContext ctx,World world,Player player,long operation) {
        var key=approvalKey(player,world);
        approvals.remove(key);
        waterApprovals.remove(key);
        basinApprovals.remove(key);
        reclaimApprovals.remove(key);
        incidentApprovals.remove(key);
        pistonApprovals.remove(key);
        inventoryApprovals.remove(key);
        var seed=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,null,operation),0,1);
        if (seed.isEmpty() || seed.getFirst().incidentId()==null
            || JournalIncidentRollback.incidentAction(seed.getFirst().action()))
            throw new IllegalArgumentException("That operation is not linked to an observed bucket spill.");
        UUID cause=seed.getFirst().incidentId();
        var candidate=planWater(world,cause);
        var plan=candidate.plan();
        if (plan.changes().isEmpty()) {
            ctx.info("Nothing to drain: the observed spill is already dry.");
            return;
        }
        ctx.info("Water rollback preview: drain " + plan.changes().size()
            + " positions from one observed bucket spill.");
        if (!candidate.drops().isEmpty()) ctx.info("Reclaim "+candidate.drops().size()+" original washout drops.");
        if (!rollbackEnabled || !ctx.hasPermission("stemcraft.command.world.audit.rollback")
            || externalApplyBlock(world)!=null || pistonApplyBlocked(world)) {
            String reason=externalApplyBlock(world);
            ctx.info("Preview only: "+(reason!=null ? reason : "rollback is disabled or piston/falling-block activity is unresolved."));
            return;
        }
        long now=System.currentTimeMillis();
        waterApprovals.values().removeIf(approval -> approval.expires()<now);
        if (waterApprovals.size()>=32) throw new IllegalStateException("Too many open spill previews.");
        UUID id=UUID.randomUUID();
        waterApprovals.put(key,new ApprovedWater(id,cause,now+300_000L,candidate));
        var positions=plan.changes().stream().map(JournalRollbackPlanner.Change::cell).toList();
        int minX=positions.stream().mapToInt(JournalRollbackPlanner.Cell::x).min().orElseThrow();
        int minY=positions.stream().mapToInt(JournalRollbackPlanner.Cell::y).min().orElseThrow();
        int minZ=positions.stream().mapToInt(JournalRollbackPlanner.Cell::z).min().orElseThrow();
        int maxX=positions.stream().mapToInt(JournalRollbackPlanner.Cell::x).max().orElseThrow();
        int maxY=positions.stream().mapToInt(JournalRollbackPlanner.Cell::y).max().orElseThrow();
        int maxZ=positions.stream().mapToInt(JournalRollbackPlanner.Cell::z).max().orElseThrow();
        ctx.info("Bounds: "+minX+","+minY+","+minZ+" to "+maxX+","+maxY+","+maxZ
            + ".");
        showConfirm(ctx,world,player,id);
    }

    private void confirmWater(CommandContext ctx,World world,Player player) {
        var saved=waterApprovals.remove(approvalKey(player,world));
        if (!rollbackEnabled || !ctx.hasPermission("stemcraft.command.world.audit.rollback")
            || saved==null || saved.expires()<System.currentTimeMillis())
            throw new IllegalArgumentException("There is no current water rollback preview for you in this world.");
        if (pistonApplyBlocked(world)) throw new IllegalArgumentException("Piston or falling-block coverage is incomplete.");
        requireExternalApply(world);
        var current=planWater(world,saved.cause());
        requireExternalApply(world);
        if (!saved.candidate().equals(current)) throw new IllegalArgumentException("The spill changed. Review a fresh preview.");
        new JournalWaterRollback(world).apply(api,store,current,ctx.getSenderName(),
            player==null ? null : player.getUniqueId(),player==null ? null : player.getGameMode().name());
        ctx.info("Drained "+current.plan().changes().size()+" recorded wet positions. No bucket was returned.");
    }

    private JournalWaterRollback.Candidate planWater(World world,UUID cause) {
        if (failed || !matches(world) || !waterOrigins.complete(cause))
            throw new IllegalArgumentException("This spill mixed with other water, has an unobserved change, or capture is paused.");
        var chain=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,null,null,cause),
            0,WATER_HISTORY_LIMIT+1);
        if (chain.isEmpty() || chain.size()>WATER_HISTORY_LIMIT)
            throw new IllegalArgumentException("The spill history is missing or too large.");
        if (chain.stream().mapToLong(JournalStore.Entry::time).min().orElseThrow()<captureSince(world))
            throw new IllegalArgumentException("This spill predates the current recording session.");
        long earliest=chain.stream().mapToLong(JournalStore.Entry::operation).min().orElseThrow();
        var newer=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null),
            earliest-1,WATER_HISTORY_LIMIT+1);
        if (newer.size()>WATER_HISTORY_LIMIT)
            throw new IllegalArgumentException("Too much intervening history to verify the entire spill.");
        var access=new JournalWaterRollback(world);
        var plan=JournalWaterRollback.plan(chain,newer,cause,access::read);
        if (!access.closedBoundary(plan))
            throw new IllegalArgumentException("The spill touches water outside the recorded area or an unloaded chunk.");
        if (plan.changes().stream().anyMatch(change -> !access.canWrite(change)))
            throw new IllegalArgumentException("A recorded washout cannot safely be restored in its current location.");
        var drops=new ArrayList<JournalWaterDrops.Proof>();
        var entities=new HashSet<UUID>();
        for (var row:chain) {
            if (!JournalWaterRollback.WASHOUT_DROP.equals(row.action())) continue;
            var change=row.change();
            var cell=new JournalWaterOrigins.Cell(world.getUID(),change.x(),change.y(),change.z());
            if (plan.changes().stream().noneMatch(c -> c.cell().x()==cell.x() && c.cell().y()==cell.y()
                && c.cell().z()==cell.z() && change.before().equals(c.replacement())))
                throw new IllegalArgumentException("A recorded washout no longer matches the planned restoration.");
            var drop=waterDrops.proof(cause,cell,Bukkit.getCurrentTick());
            if (drop==null || drop.material()!=JournalWaterRollback.washoutDrop(change.before())
                || JournalWaterDrops.live(drop,world)==null || !entities.add(drop.entity()))
                throw new IllegalArgumentException("An original washout drop was collected, merged or is no longer available.");
            drops.add(drop);
        }
        return new JournalWaterRollback.Candidate(plan,drops);
    }

    private void previewIncident(CommandContext ctx,World world,Player player,long operation,JournalIncidentOrigins.Kind kind) {
        var key=approvalKey(player,world);
        approvals.remove(key);
        waterApprovals.remove(key);
        basinApprovals.remove(key);
        reclaimApprovals.remove(key);
        incidentApprovals.remove(key);
        pistonApprovals.remove(key);
        inventoryApprovals.remove(key);
        var seed=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,null,operation),0,1);
        if (seed.isEmpty() || seed.getFirst().incidentId()==null)
            throw new IllegalArgumentException("That operation is not linked to an observed "+kind.command+" incident.");
        UUID cause=seed.getFirst().incidentId();
        var plan=planIncident(world,kind,cause);
        if (plan.changes().isEmpty()) { ctx.info("No recorded positions need restoring."); return; }
        var cells=plan.changes().stream().map(JournalRollbackPlanner.Change::cell).toList();
        var x=cells.stream().mapToInt(JournalRollbackPlanner.Cell::x).summaryStatistics();
        var y=cells.stream().mapToInt(JournalRollbackPlanner.Cell::y).summaryStatistics();
        var z=cells.stream().mapToInt(JournalRollbackPlanner.Cell::z).summaryStatistics();
        ctx.info("Journal "+kind.command+" preview: restore "+cells.size()+" positions in "+world.getName()
            +" from ("+x.getMin()+","+y.getMin()+","+z.getMin()+") to ("+x.getMax()+","+y.getMax()+","+z.getMax()+").");
        if (!rollbackEnabled || !ctx.hasPermission("stemcraft.command.world.audit.rollback")
            || externalApplyBlock(world)!=null || pistonApplyBlocked(world)) {
            String reason=externalApplyBlock(world);
            ctx.info("Preview only: "+(reason!=null ? reason : "rollback is disabled or coverage is incomplete."));
            return;
        }
        long now=System.currentTimeMillis();
        incidentApprovals.values().removeIf(approval -> approval.expires()<now);
        if (incidentApprovals.size()>=32) throw new IllegalStateException("Too many open incident previews.");
        UUID id=UUID.randomUUID();
        incidentApprovals.put(key,new ApprovedIncident(id,kind,cause,now+300_000L,plan));
        showConfirm(ctx,world,player,id);
    }

    private void confirmIncident(CommandContext ctx,World world,Player player) {
        var saved=incidentApprovals.remove(approvalKey(player,world));
        if (!rollbackEnabled || !ctx.hasPermission("stemcraft.command.world.audit.rollback")
            || saved==null || saved.expires()<System.currentTimeMillis())
            throw new IllegalArgumentException("There is no current incident preview for you in this world.");
        if (pistonApplyBlocked(world)) throw new IllegalArgumentException("Piston or falling-block coverage is incomplete.");
        requireExternalApply(world);
        var current=planIncident(world,saved.kind(),saved.cause());
        requireExternalApply(world);
        if (!JournalIncidentRollback.samePreview(saved.plan(),current))
            throw new IllegalArgumentException("The incident changed. Review a fresh preview.");
        var footprint=incidentOrigins.footprint(saved.cause(),saved.kind(),System.currentTimeMillis());
        new JournalIncidentRollback(world,saved.kind()).apply(api,store,current,footprint,ctx.getSenderName(),
            player==null ? null : player.getUniqueId(),player==null ? null : player.getGameMode().name());
        incidentOrigins.forget(saved.cause());
        ctx.info("Restored "+current.changes().size()+" positions in one "+saved.kind().command+" incident.");
    }

    private JournalRollbackPlanner.Plan planIncident(World world,JournalIncidentOrigins.Kind kind,UUID cause) {
        var footprint=incidentOrigins.footprint(cause,kind,System.currentTimeMillis());
        if (failed || !matches(world) || footprint.isEmpty())
            throw new IllegalArgumentException("Incident tracking expired, the area unloaded, or capture was interrupted.");
        var chain=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null,null,null,cause),
            0,WATER_HISTORY_LIMIT+1);
        if (chain.isEmpty() || chain.size()>WATER_HISTORY_LIMIT
            || chain.stream().anyMatch(row -> row.time()<captureSince(world)))
            throw new IllegalArgumentException("The incident history is incomplete or too large.");
        long earliest=chain.stream().mapToLong(JournalStore.Entry::operation).min().orElseThrow();
        var newer=store.find(new JournalStore.Filter(world.getUID(),null,null,null,null,null,null,null),
            earliest-1,WATER_HISTORY_LIMIT+1);
        if (newer.size()>WATER_HISTORY_LIMIT)
            throw new IllegalArgumentException("Too much intervening history to verify the entire incident.");
        var access=new JournalIncidentRollback(world,kind);
        var plan=JournalIncidentRollback.plan(kind,cause,footprint,chain,newer,access::read);
        if (!JournalIncidentRollback.closedBoundary(kind,footprint,access::boundaryState))
            throw new IllegalArgumentException("The incident borders untracked fire, vines, or an unloaded area.");
        return plan;
    }

    private void requireInventoryRollback(CommandContext ctx,World world) {
        if (!rollbackEnabled || !ctx.hasPermission("stemcraft.command.world.audit.rollback") || failed || !matches(world))
            throw new IllegalArgumentException("Inventory rollback requires permission and healthy recording in this world.");
        if (pistonApplyBlocked(world))
            throw new IllegalArgumentException("Wait for piston or falling-block activity to settle first.");
        requireExternalApply(world);
    }

    private void previewInventory(CommandContext ctx,World world,Player player,long operation) {
        requireInventoryRollback(ctx,world);
        var checked=playerTransfers.verify(world,operation);
        var key=approvalKey(player,world);
        approvals.remove(key);
        waterApprovals.remove(key);
        basinApprovals.remove(key);
        reclaimApprovals.remove(key);
        incidentApprovals.remove(key);
        pistonApprovals.remove(key);
        inventoryApprovals.values().removeIf(approval -> approval.expires()<System.currentTimeMillis());
        if (inventoryApprovals.size()>=64) throw new IllegalArgumentException("Too many pending inventory previews.");
        var id=UUID.randomUUID();
        inventoryApprovals.put(key,new ApprovedInventory(id,checked.expires(),checked));
        var move=checked.material();
        var cell=move.cell();
        String storage=move.chestData().startsWith("minecraft:barrel[") ? "barrel" : "chest";
        String kind=switch(move.source()) {
            case HOTBAR_SWAP -> "hotbar swap (key "+(move.sourceSlot()%9+1)+", "+storage+" slot "+(move.sourceSlot()/9+1)+")";
            case OFFHAND_SWAP -> "offhand swap ("+storage+" slot "+(move.sourceSlot()+1)+")";
            case CURSOR_CLOSE -> "whole stack returned on close";
            case COLLECT_CLOSE -> "multi-slot collection returned on close";
            case DRAG_DEPOSIT -> "deposit from the cursor";
            case DOUBLE_CHEST, DOUBLE_PLAYER -> "transfer involving both halves of a double chest";
            default -> "transfer";
        };
        ctx.info("Inventory preview: reverse one verified "+kind+" between "+checked.session().getName()+" and "+storage+" at "
            +cell.x()+","+cell.y()+","+cell.z()+". Both inventories must stay unchanged.");
        showConfirm(ctx,world,player,id);
    }

    private void confirmInventory(CommandContext ctx,World world,Player player) {
        var approval=inventoryApprovals.remove(approvalKey(player,world));
        requireInventoryRollback(ctx,world);
        if (approval==null || approval.expires()<System.currentTimeMillis())
            throw new IllegalArgumentException("No current inventory rollback preview.");
        playerTransfers.apply(world,approval.checked(),ctx.getSenderName(),
            player==null ? null : player.getUniqueId(),player==null ? null : player.getGameMode().name());
        ctx.info("Restored one verified player/container inventory operation and recorded it in the journal.");
    }

    private void confirm(CommandContext ctx,World world,Player player) {
        var saved=approvals.remove(approvalKey(player,world));
        if (!rollbackEnabled || !ctx.hasPermission("stemcraft.command.world.audit.rollback") || saved==null || saved.expires()<System.currentTimeMillis())
            throw new IllegalArgumentException("There is no current rollback preview for you in this world.");
        var reviewed=plan(world,saved.filter(),saved.after(),saved.keepDrops());
        var live=reviewed.plan();
        if (!saved.reviewed().equals(reviewed) || (saved.strict() && !live.skippedOperations().isEmpty()))
            throw new IllegalArgumentException("The journal or current blocks changed. Review a fresh preview.");
        if (pistonApplyBlocked(world))
            throw new IllegalArgumentException("Piston or falling-block activity has not settled, or piston capture has an audit gap.");
        requireExternalApply(world);
        var admin=player==null ? null : player.getUniqueId();
        var mode=player==null ? null : player.getGameMode().name();
        if (reviewed.drops().isEmpty())
            JournalPlacementRollback.apply(api,store,world,live,ctx.getSenderName(),admin,mode,saved.keepDrops());
        else survivalBreaks.apply(api,store,world,live,reviewed.drops(),ctx.getSenderName(),admin,mode);
        ctx.info("Restored " + live.changes().size() + " block positions. The journal saved this rollback.");
    }

    private boolean reversibleBlock(JournalStore.Entry row) {
        // An exact pair of inventory snapshots cannot establish custody across a restart.
        return (row.operation()>startup.operation() || !"container-transfer".equals(row.action())) && row.incidentId()==null
            && JournalPlacementRollback.reversible(row);
    }

    private ReviewedRollback plan(World world,JournalStore.Filter filter,long after,boolean keepDrops) {
        if (failed || !matches(world)) throw new IllegalArgumentException("Journal capture is not healthy for this world.");
        var selected=store.find(filter,after,ROLLBACK_PREVIEW_LIMIT+1);
        if (selected.isEmpty()) return new ReviewedRollback(new JournalRollbackPlanner.Plan(List.of(),List.of(),Map.of()),List.of());
        if (selected.size()>ROLLBACK_PREVIEW_LIMIT)
            throw new IllegalArgumentException("Too many matching edits for a preview. Narrow the timeframe.");
        if (store.recovery(world.getUID())!=null)
            throw new IllegalArgumentException("Review the unfinished rollback in this world first.");
        long floor=historyFloor(world).operation();
        if (selected.stream().anyMatch(row -> row.operation()<=floor))
            throw new IllegalArgumentException("Matching edits predate a break in recording. Narrow the selection.");
        var all=store.findRollbackHistory(world.getUID(),selected,ROLLBACK_PREVIEW_LIMIT+1);
        if (all.size()>ROLLBACK_PREVIEW_LIMIT)
            throw new IllegalArgumentException("Too much intervening history to verify a complete preview.");
        List<JournalSurvivalBreak.Proof> drops=keepDrops ? List.of() : survivalBreaks.batch(world,selected);
        boolean inverse=filter.operation()!=null && JournalPlacementRollback.applied(filter.action());
        var edits=all.stream().map(row -> {
            var c=row.change();
            return new JournalRollbackPlanner.Edit(row.id(),row.operation(),new JournalRollbackPlanner.Cell(row.world(),c.x(),c.y(),c.z()),
                JournalInventoryState.encode(c.before(),JournalPlacementRollback.chestShell(row) ? JournalEmptyChest.emptyContents() : c.beforeItems()),
                JournalInventoryState.encode(c.after(),c.afterItems()),
                (keepDrops || !drops.isEmpty() ? JournalPlacementRollback.blocksOnly(row)
                    : reversibleBlock(row))
                    || inverse && filter.operation()==row.operation() && JournalPlacementRollback.undoable(row));
        }).toList();
        var ids=new HashSet<Long>(); selected.forEach(row -> ids.add(row.id()));
        var live=new HashMap<JournalRollbackPlanner.Cell,String>();
        var access=new JournalPlacementRollback(world);
        for (var edit: edits) {
            if (!ids.contains(edit.id())) continue;
            var cell=edit.cell();
            if (world.isChunkLoaded(cell.x()>>4,cell.z()>>4)) {
                var state=access.read(cell);
                if (state!=null) live.put(cell,state);
            }
        }
        var plan=JournalRollbackPlanner.plan(edits,ids,live);
        if (!drops.isEmpty() && (plan.changes().size()!=drops.size() || !plan.skippedOperations().isEmpty()))
            throw new IllegalArgumentException("A selected break has newer activity or no longer matches. No items were reclaimed.");
        if (!JournalBlockPair.complete(plan.changes()))
            throw new IllegalArgumentException("A door or bed is missing its matching half. No rollback was prepared.");
        boolean inventory=plan.changes().stream().anyMatch(change -> JournalInventoryState.hasInventory(change.expected())
            || JournalInventoryState.hasInventory(change.replacement()));
        if (!inventory) {
            var ordered=JournalFallingBlocks.order(plan.changes()).orElseThrow(() ->
                new IllegalArgumentException("Select a settled falling-block move on its own with /world audit falling operation:<number>."));
            if (ordered.stream().anyMatch(change -> JournalFallingBlocks.supported(change.expected())
                || JournalFallingBlocks.supported(change.replacement())) && ordered.stream().anyMatch(change -> !access.canWrite(change)))
                throw new IllegalArgumentException("The falling block needs solid plain support at both ends and safe surroundings.");
            return new ReviewedRollback(new JournalRollbackPlanner.Plan(ordered,plan.appliedEditIds(),plan.skippedOperations()),drops);
        }
        var applied=new HashSet<>(plan.appliedEditIds());
        var operations=edits.stream().filter(edit -> applied.contains(edit.id())).map(JournalRollbackPlanner.Edit::operation)
            .distinct().toList();
        if (operations.size()!=1 || !plan.skippedOperations().isEmpty())
            throw new IllegalArgumentException("Preview exactly one uninterrupted container transfer using operation:<number>.");
        if (plan.changes().stream().anyMatch(JournalEmptyChest::restoration)
            && plan.changes().stream().anyMatch(change -> !access.canWrite(change)))
            throw new IllegalArgumentException("An empty chest cannot be restored safely at its recorded position.");
        var ordered=JournalEmptyChest.order(plan.changes()).or(() -> JournalInventoryState.orderPair(plan.changes())).orElseThrow(() ->
            new IllegalArgumentException("Select one complete, conserved container transfer or one explosion affecting only ordinary single chests."));
        return new ReviewedRollback(new JournalRollbackPlanner.Plan(ordered,plan.appliedEditIds(),plan.skippedOperations()),drops);
    }

    private static long time(String value) {
        if (value.matches("[1-9][0-9]{0,3}[mhd]")) {
            long count=Long.parseLong(value.substring(0,value.length()-1));
            long seconds=count*switch(value.charAt(value.length()-1)) { case 'm' -> 60; case 'h' -> 3600; default -> 86400; };
            return Instant.now().minusSeconds(seconds).toEpochMilli();
        }
        try { return Instant.parse(value).toEpochMilli(); }
        catch (RuntimeException e) { throw new IllegalArgumentException("Use a duration like 7d or a UTC time like 2026-12-14T06:00:00Z."); }
    }
}

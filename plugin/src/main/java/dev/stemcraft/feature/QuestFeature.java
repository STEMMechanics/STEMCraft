package dev.stemcraft.feature;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.command.CommandContext;
import dev.stemcraft.api.service.mailbox.MailSendRequest;
import dev.stemcraft.api.service.playerstats.PlayerStatDefinition;
import dev.stemcraft.api.service.playerreset.*;
import dev.stemcraft.api.service.mailbox.MailSendResult;
import dev.stemcraft.api.service.editor.WebViewAdvanced;
import dev.stemcraft.api.service.editor.WebViewStarters;
import dev.stemcraft.api.service.editor.EditorWebContext;
import dev.stemcraft.api.service.editor.EditorWebModule;
import dev.stemcraft.api.service.editor.EditorWebResponse;
import dev.stemcraft.api.service.editor.WebView;
import dev.stemcraft.api.service.editor.WebViewBadge;
import dev.stemcraft.api.service.editor.WebViewButton;
import dev.stemcraft.api.service.editor.WebViewCards;
import dev.stemcraft.api.service.editor.WebViewNotice;
import dev.stemcraft.api.service.editor.WebViewComponent;
import dev.stemcraft.api.service.editor.WebViewDialog;
import dev.stemcraft.api.service.editor.WebViewEmpty;
import dev.stemcraft.api.service.editor.WebViewField;
import dev.stemcraft.api.service.editor.WebViewFields;
import dev.stemcraft.api.service.editor.WebViewForm;
import dev.stemcraft.api.service.editor.WebViewItem;
import dev.stemcraft.api.service.editor.WebViewLink;
import dev.stemcraft.api.service.editor.WebViewList;
import dev.stemcraft.api.service.editor.WebViewOption;
import dev.stemcraft.api.service.editor.WebViewPanel;
import dev.stemcraft.api.service.editor.WebViewRepeater;
import dev.stemcraft.api.service.editor.WebViewSidebarItem;
import dev.stemcraft.api.service.editor.WebViewSubview;
import dev.stemcraft.api.service.editor.WebViewTabs;
import dev.stemcraft.api.service.editor.WebViewTree;
import dev.stemcraft.api.service.web.WebServiceRequest;
import dev.stemcraft.api.util.chatmenu.ChatMenuUtil;
import dev.stemcraft.api.util.chatmenu.ChatMenuStyle;
import dev.stemcraft.api.util.PlayerUtil;
import dev.stemcraft.api.util.TextUtil;
import dev.stemcraft.api.util.PatternUtil;
import dev.stemcraft.feature.quest.QuestDefinition;
import dev.stemcraft.feature.quest.QuestDefinitionStore;
import dev.stemcraft.feature.quest.QuestObjective;
import dev.stemcraft.feature.quest.QuestProgress;
import dev.stemcraft.feature.quest.QuestRewardItem;
import dev.stemcraft.feature.quest.QuestNpcProfile;
import dev.stemcraft.feature.quest.QuestNpcProfileStore;
import dev.stemcraft.feature.quest.QuestNpcSpawnRules;
import dev.stemcraft.feature.quest.CitizensQuestNpcSupport;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.HeightMap;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.TimeSkipEvent;
import org.bukkit.generator.structure.GeneratedStructure;
import org.bukkit.generator.structure.Structure;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Book-driven, player-private quest system with NPC hologram markers. */
public final class QuestFeature extends BaseFeature {
    private static final String HOLOGRAM_TYPE = "quest";
    private static final String PERMISSION_ADMIN = "stemcraft.quest.admin";
    private static final String EXAMPLE_RESOURCE = "quests/examples.yml";
    private static final String NPC_EXAMPLE_RESOURCE = "quests/npc-examples.yml";
    private static final String CAMPAIGN_RESOURCE = "quests/survival-campaign.yml";
    private static final String NPC_TASK = "quest:npc-lifecycle";
    private static final String NPC_BEHAVIOUR_TASK = "quest:npc-behaviour";
    private static final String TIMEOUT_TASK = "quest:timeouts";
    private static final String BIOME_TASK = "quest:biome-stays";
    private static final String TRACKING_TASK = "quest:tracking";
    private static final int NPC_OVERHEAD_CLEARANCE_BLOCKS = 3;
    private static final int NPC_OPEN_AREA_RADIUS = 5;
    private static final int NPC_INTERACTED_RELOCATION_RADIUS = 250;
    private static final long AUTO_TRACK_ACTIVITY_MS = TimeUnit.SECONDS.toMillis(5);
    private static final long URGENT_TIMED_QUEST_SECONDS = TimeUnit.MINUTES.toSeconds(5);
    private static final Pattern EXPERIENCE_REWARD = Pattern.compile("(?i)^(?:experience|xp)\\s+add\\s+\\{player}\\s+(\\d+)\\s+points$");
    private static final Gson EDITOR_GSON = new GsonBuilder().serializeNulls().create();
    private final Map<String, QuestDefinition> quests = new LinkedHashMap<>();
    private final Map<UUID, Map<String, QuestProgress>> active = new HashMap<>();
    private final Map<UUID, Set<String>> completed = new HashMap<>();
    private final Map<UUID, Map<String, Integer>> revisions = new HashMap<>();
    private final Map<UUID, Map<String, Long>> attemptStarted = new HashMap<>();
    private final Map<UUID, Map<String, Long>> timedQuestRemaining = new HashMap<>();
    private final Map<String, QuestNpcProfile> npcProfiles = new LinkedHashMap<>();
    private final Map<String, Location> npcWanderOrigins = new HashMap<>();
    private final Map<String, Long> npcNextMovement = new HashMap<>();
    private final Map<String, UUID> npcAttentionPlayers = new HashMap<>();
    private final Map<String, Long> npcAttentionUntil = new HashMap<>();
    private final Map<String, Long> npcInteractionUntil = new HashMap<>();
    private final Map<String, Long> npcDepartureDue = new HashMap<>();
    private final Map<String, Long> npcLeavingSince = new HashMap<>();
    private final Map<UUID, String> npcMenuEngagements = new HashMap<>();
    private final Map<UUID, UUID> questMenuSessions = new HashMap<>();
    private final Map<UUID, String> trackedQuests = new HashMap<>();
    private final Map<UUID, String> autoTrackActivityQuests = new HashMap<>();
    private final Map<UUID, Long> autoTrackActivityUntil = new HashMap<>();
    private final Set<UUID> autoTrackPlayers = new HashSet<>();
    private final Set<UUID> trackingPreferencePlayers = new HashSet<>();
    private final Map<UUID, BossBar> trackingBossBars = new HashMap<>();
    private List<String> npcNames = List.of("Rokar", "Tailor", "Mira", "Bram", "Elowen", "Tobin", "Nessa", "Orin");
    private List<Pattern> trackingWorlds = List.of(PatternUtil.globToRegex("survival*"));
    private int npcLeavingRandomDelayTicks = 500;
    private int npcLeavingPlayerDistance = 150;
    private int npcLeavingTimeoutTicks = 3600;
    private dev.stemcraft.feature.quest.PracticeQuestGuide practiceGuide;
    private File questFile;
    private File npcFile;
    private NamespacedKey questIdKey;
    private NamespacedKey questOwnerKey;
    private NamespacedKey questRevisionKey;
    private NamespacedKey questMenuSessionKey;
    private NamespacedKey npcProfileKey;

    public QuestFeature(STEMCraftAPI api) {
        super(api);
    }

    @Override
    public void onEnable() {
        api.playerStats().register(new PlayerStatDefinition("quests_completed_total", "Quests Completed",
            "Total quest turn-ins, including repeatable quests.", "stemcraft", "quest", "all"));
        api.playerStats().register(new PlayerStatDefinition("quests_completed_unique", "Unique Quests Completed",
            "Different quests completed at least once.", "stemcraft", "quest", "unique"));
        questFile = new File(STEMCraft.getPlugin().getDataFolder(), "quests/quests.yml");
        npcFile = new File(STEMCraft.getPlugin().getDataFolder(), "quests/npcs.yml");
        questIdKey = new NamespacedKey(STEMCraft.getPlugin(), "quest-id");
        questOwnerKey = new NamespacedKey(STEMCraft.getPlugin(), "quest-owner");
        questRevisionKey = new NamespacedKey(STEMCraft.getPlugin(), "quest-revision");
        questMenuSessionKey = new NamespacedKey(STEMCraft.getPlugin(), "quest-menu-session");
        npcProfileKey = new NamespacedKey(STEMCraft.getPlugin(), "quest-npc-profile");
        boolean initializeDefinitions = !questFile.exists();
        reloadSettings();
        ensureStorage();
        reloadDefinitions();
        npcProfiles.clear();
        npcProfiles.putAll(QuestNpcProfileStore.load(npcFile));
        if (initializeDefinitions) initializeBundledDefinitions();
        migrateBundledNpcProfiles();
        loadPlayerState();
        registerEvents();
        registerCommands();
        registerQuestCommand();
        if (api.editorWeb() != null) api.editorWeb().registerModule(new EditorWebModule() {
            @Override public @NotNull String id() { return "quests"; }
            @Override public @NotNull String title() { return "Quests"; }
            @Override public @NotNull String icon() { return "scroll"; }
            @Override public @NotNull String description() { return "Create and manage quests."; }
            @Override public @NotNull String readPermission() { return PERMISSION_ADMIN; }
            @Override public @NotNull String writePermission() { return PERMISSION_ADMIN; }
            @Override public @NotNull WebView view(@NotNull EditorWebContext context,
                                                    @NotNull WebServiceRequest request) {
                return questEditorView(context, request);
            }
            @Override public @NotNull EditorWebResponse handle(@NotNull EditorWebContext context, @NotNull String path,
                                                                 @NotNull WebServiceRequest request) {
                return handleEditorRequest(context, path, request);
            }
        });
        registerMarkers();
        startNpcLifecycle();
        api.tasks().repeating(TIMEOUT_TASK, 20L, 20L, this::expireTimedQuests);
        api.tasks().repeating(BIOME_TASK, 20L, 20L, this::tickBiomeObjectives);
        api.tasks().repeating(TRACKING_TASK, 20L, 10L, this::tickQuestTracking);
        api.playerResets().register(new PlayerResetHandler() {
            public @NotNull String id() { return "quests"; }
            public @NotNull Set<PlayerResetScope> scopes() { return Set.of(PlayerResetScope.PROGRESSION, PlayerResetScope.GAMEPLAY, PlayerResetScope.COMPLETE); }
            public int priority() { return 120; }
            public @NotNull PlayerResetPreview preview(@NotNull PlayerResetContext context) {
                return new PlayerResetPreview("Quest progress, completions and tracking", active.getOrDefault(context.playerUuid(), Map.of()).size() + completed.getOrDefault(context.playerUuid(), Set.of()).size());
            }
            public void reset(@NotNull PlayerResetContext context) {
                UUID uuid = context.playerUuid();
                active.remove(uuid); completed.remove(uuid); revisions.remove(uuid); attemptStarted.remove(uuid); timedQuestRemaining.remove(uuid);
                trackedQuests.remove(uuid); autoTrackPlayers.remove(uuid); trackingPreferencePlayers.remove(uuid);
                autoTrackActivityQuests.remove(uuid); autoTrackActivityUntil.remove(uuid);
                BossBar bar = trackingBossBars.remove(uuid); if (bar != null) Bukkit.getOnlinePlayers().forEach(bar::removeViewer);
                questMenuSessions.remove(uuid);
                npcMenuEngagements.remove(uuid);
            }
        });
        practiceGuide = new dev.stemcraft.feature.quest.PracticeQuestGuide(api, STEMCraft.getPlugin());
        practiceGuide.enable();
    }

    @Override
    public void onReload() {
        if (practiceGuide != null) practiceGuide.clear();
        super.onReload();
        reloadSettings();
        reloadDefinitions();
        npcProfiles.clear();
        npcProfiles.putAll(QuestNpcProfileStore.load(npcFile));
        registerMarkers();
    }

    private void reloadSettings() {
        List<String> configured = getConfigSection().getStringList("npc-names").stream()
            .map(String::trim).filter(value -> !value.isEmpty()).toList();
        if (!configured.isEmpty()) npcNames = configured;
        List<Pattern> configuredWorlds = getConfigSection().getStringList("tracking-worlds").stream()
            .map(String::trim).filter(value -> !value.isEmpty())
            .map(value -> PatternUtil.globToRegex(value.toLowerCase(Locale.ROOT))).toList();
        trackingWorlds = configuredWorlds.isEmpty()
            ? List.of(PatternUtil.globToRegex("survival*")) : configuredWorlds;
        npcLeavingRandomDelayTicks = Math.max(0, getConfigSection().getInt("npc-leaving.random-delay-ticks", 500));
        npcLeavingPlayerDistance = Math.max(16, getConfigSection().getInt("npc-leaving.player-distance", 150));
        npcLeavingTimeoutTicks = Math.max(20, getConfigSection().getInt("npc-leaving.timeout-ticks", 3600));
    }

    @Override
    public void onDisable() {
        if (practiceGuide != null) practiceGuide.disable();
        api.tasks().cancel(NPC_TASK);
        api.tasks().cancel(NPC_BEHAVIOUR_TASK);
        api.tasks().cancel(TIMEOUT_TASK);
        api.tasks().cancel(BIOME_TASK);
        api.tasks().cancel(TRACKING_TASK);
        for (Map.Entry<UUID, BossBar> entry : trackingBossBars.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null) player.hideBossBar(entry.getValue());
        }
        trackingBossBars.clear();
        timedQuestRemaining.clear();
        questMenuSessions.clear();
        for (QuestDefinition quest : quests.values()) deleteMarkers(quest);
    }

    private void startNpcLifecycle() {
        api.tasks().cancel(NPC_TASK);
        api.tasks().repeating(NPC_TASK, 100L, 200L, this::tickNpcProfiles);
        api.tasks().cancel(NPC_BEHAVIOUR_TASK);
        api.tasks().repeating(NPC_BEHAVIOUR_TASK, 120L, 20L, this::tickNativeNpcBehaviour);
    }

    private void tickNpcProfiles() {
        for (QuestNpcProfile profile : npcProfiles.values()) {
            Player trackingPlayer = trackingPlayerForProfile(profile.id());
            Entity existing = reconcileProfileEntities(profile);
            if (existing != null && existing.isValid()) {
                if (trackingPlayer == null && profile.lifetimeSeconds() > 0 && profile.spawnedAt() > 0
                    && System.currentTimeMillis() - profile.spawnedAt() >= profile.lifetimeSeconds() * 1000L) {
                    queueNpcDeparture(profile, System.currentTimeMillis());
                }
                boolean nearby = existing.getWorld().getPlayers().stream().anyMatch(player ->
                    player.getLocation().distanceSquared(existing.getLocation()) <= (double) profile.despawnRadius() * profile.despawnRadius());
                if (trackingPlayer == null && !nearby) { despawnProfileEntity(profile, existing, false); profile.spawnedEntity(null); saveNpcProfiles(); registerMarkers(); }
                continue;
            }
            profile.spawnedEntity(null);
            if (npcDiedToday(profile)) continue;
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (!profileRelevant(profile.id(), player)) continue;
                long period = npcSpawnPeriod(profile, player.getWorld().getFullTime());
                Location anchor = profile.anchorPeriod() == period ? npcAnchor(profile) : null;
                String eligibilityBiome = anchor != null && anchor.getWorld().equals(player.getWorld())
                    ? anchor.getBlock().getBiome().getKey().getKey()
                    : player.getLocation().getBlock().getBiome().getKey().getKey();
                if (!QuestNpcSpawnRules.eligible(profile, player.getWorld().getName(), player.getLevel(),
                    player.getWorld().getTime(), eligibilityBiome)) continue;
                if (anchor != null) {
                    if (!anchor.getWorld().equals(player.getWorld())
                        || player.getLocation().distanceSquared(anchor) > (double) profile.despawnRadius() * profile.despawnRadius()) continue;
                } else if (!dailySpawnAllowed(player, profile)) continue;
                Location location = anchor != null ? anchor : findNpcSpawn(profile, player,
                    profile.hasAnchor() && profile.anchorInteracted() ? NPC_INTERACTED_RELOCATION_RADIUS : 0);
                if (location == null) continue;
                LivingEntity living = spawnProfileEntity(profile, location);
                if (living == null) continue;
                profile.spawnedEntity(living.getUniqueId());
                profile.spawnedAt(System.currentTimeMillis());
                if (anchor == null) profile.anchor(location.getWorld().getName(), location.getX(), location.getY(), location.getZ(), period);
                saveNpcProfiles();
                registerMarkers();
                break;
            }
        }
    }

    private @Nullable Player trackingPlayerForProfile(String profileId) {
        for (Player player : Bukkit.getOnlinePlayers()) {
            String questId = trackedQuests.get(player.getUniqueId());
            QuestDefinition quest = questId == null ? null : quests.get(questId);
            QuestProgress progress = quest == null ? null : progress(player, questId);
            if (quest == null || progress == null || !hasOwnedQuestBook(player, questId)) continue;
            QuestObjective objective = currentObjective(quest, progress);
            if (objective != null && objective.type() == QuestObjective.Type.NPC
                && objective.target().equals("profile:" + profileId)) return player;
        }
        return null;
    }

    private @Nullable Entity reconcileProfileEntities(QuestNpcProfile profile) {
        List<Entity> tagged = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) {
            for (Entity entity : world.getEntities()) {
                String id = entity.getPersistentDataContainer().get(npcProfileKey, PersistentDataType.STRING);
                if (profile.id().equals(id) && entity.isValid()) tagged.add(entity);
            }
        }
        boolean expectsCitizens = citizensAvailable() && profile.npcType() == EntityType.PLAYER;
        if (expectsCitizens) {
            for (Entity entity : List.copyOf(tagged)) {
                if (CitizensQuestNpcSupport.isCitizensNpc(entity)) continue;
                entity.remove();
                tagged.remove(entity);
            }
        }
        Entity citizensEntity = expectsCitizens
            ? CitizensQuestNpcSupport.spawnedEntity(profile) : null;
        boolean knownCitizensEntity = citizensEntity != null && citizensEntity.isValid();
        Entity preferred = knownCitizensEntity ? citizensEntity
            : profile.spawnedEntity() == null ? null : Bukkit.getEntity(profile.spawnedEntity());
        // Citizens keeps its own registry and older NPCs may not have STEMCraft's PDC tag yet.
        // A Citizens entity resolved by the profile's registry id is authoritative even when it
        // is absent from the tagged Bukkit entity scan; tag it below so future scans can find it.
        if (preferred == null || (!tagged.contains(preferred) && !knownCitizensEntity))
            preferred = tagged.isEmpty() ? null : tagged.getFirst();
        for (Entity duplicate : tagged) if (!duplicate.equals(preferred)) duplicate.remove();
        if (preferred != null) {
            preferred.getPersistentDataContainer().set(npcProfileKey, PersistentDataType.STRING, profile.id());
        }
        UUID resolved = preferred == null ? null : preferred.getUniqueId();
        if (!Objects.equals(profile.spawnedEntity(), resolved)) {
            profile.spawnedEntity(resolved);
            saveNpcProfiles();
            registerMarkers();
        }
        return preferred;
    }

    private void removeProfileEntities(QuestNpcProfile profile) {
        if (citizensAvailable() && profile.citizensNpcId() != null)
            CitizensQuestNpcSupport.despawn(profile, true);
        for (World world : Bukkit.getWorlds()) {
            for (Entity entity : world.getEntities()) {
                String id = entity.getPersistentDataContainer().get(npcProfileKey, PersistentDataType.STRING);
                if (profile.id().equals(id)) entity.remove();
            }
        }
        profile.spawnedEntity(null);
        profile.spawnedAt(0);
    }

    private boolean citizensAvailable() {
        try { return CitizensQuestNpcSupport.available(); }
        catch (LinkageError ignored) { return false; }
    }

    private @Nullable LivingEntity spawnProfileEntity(QuestNpcProfile profile, Location location) {
        Entity spawned;
        if (profile.npcType() == EntityType.PLAYER && citizensAvailable()) {
            spawned = CitizensQuestNpcSupport.spawn(profile, location, npcProfileKey);
        } else {
            EntityType nativeType = profile.npcType() == EntityType.PLAYER ? EntityType.VILLAGER : profile.npcType();
            if (!nativeType.isAlive() || !nativeType.isSpawnable()) return null;
            spawned = location.getWorld().spawnEntity(location, nativeType);
        }
        if (!(spawned instanceof LivingEntity living)) {
            if (spawned != null) spawned.remove();
            return null;
        }
        living.customName(Component.text(profile.name()));
        living.setCustomNameVisible(true);
        living.setPersistent(true);
        living.setRemoveWhenFarAway(false);
        living.setInvulnerable(profile.invulnerable());
        if (!(profile.npcType() == EntityType.PLAYER && citizensAvailable())) {
            living.setAI(profile.behaviour() == QuestNpcProfile.Behaviour.WANDER);
        }
        living.getPersistentDataContainer().set(npcProfileKey, PersistentDataType.STRING, profile.id());
        npcWanderOrigins.put(profile.id(), location.clone());
        return living;
    }

    private void despawnProfileEntity(QuestNpcProfile profile, Entity entity, boolean destroy) {
        if (profile.npcType() == EntityType.PLAYER && citizensAvailable() && profile.citizensNpcId() != null)
            CitizensQuestNpcSupport.despawn(profile, destroy);
        else entity.remove();
        npcWanderOrigins.remove(profile.id());
        npcNextMovement.remove(profile.id());
        npcAttentionPlayers.remove(profile.id());
        npcAttentionUntil.remove(profile.id());
        npcInteractionUntil.remove(profile.id());
        npcDepartureDue.remove(profile.id());
        npcLeavingSince.remove(profile.id());
    }

    private boolean profileRelevant(String profileId, Player player) {
        for (QuestDefinition quest : quests.values()) {
            if (!quest.enabled()) continue;
            QuestProgress progress = progress(player, quest.id());
            if (profileId.equals(quest.startNpcProfile()) && progress == null && isAvailable(player, quest)) return true;
            if (profileId.equals(quest.endNpcProfile()) && progress != null) return true;
            QuestObjective objective = progress == null ? null : currentObjective(quest, progress);
            if (objective != null && objective.type() == QuestObjective.Type.NPC
                && objective.target().equals("profile:" + profileId)) return true;
        }
        return false;
    }

    private void tickNativeNpcBehaviour() {
        long now = System.currentTimeMillis();
        for (QuestNpcProfile profile : npcProfiles.values()) {
            Entity entity = reconcileProfileEntity(profile);
            if (entity == null || !entity.isValid()) continue;
            if (trackingPlayerForProfile(profile.id()) == null
                && availabilityEnded(profile, entity.getWorld().getTime())
                && !npcDepartureDue.containsKey(profile.id()) && !npcLeavingSince.containsKey(profile.id())) {
                long delay = isNpcEngaged(profile.id()) ? 0L
                    : ThreadLocalRandom.current().nextLong(npcLeavingRandomDelayTicks + 1L) * 50L;
                npcDepartureDue.put(profile.id(), now + delay);
            }
            Long departureDue = npcDepartureDue.get(profile.id());
            if (!npcLeavingSince.containsKey(profile.id()) && departureDue != null && departureDue <= now
                && !isNpcEngaged(profile.id())) npcLeavingSince.put(profile.id(), now);
            if (npcLeavingSince.containsKey(profile.id())) {
                tickLeavingNpc(profile, entity, now);
                continue;
            }
            Player attention = attentionPlayer(profile, entity, now);
            if (profile.npcType() == EntityType.PLAYER && citizensAvailable()) {
                CitizensQuestNpcSupport.setPaused(profile, attention != null);
                if (attention != null || profile.behaviour() == QuestNpcProfile.Behaviour.STATIONARY) continue;
                Location origin = npcWanderOrigins.computeIfAbsent(profile.id(), ignored -> entity.getLocation().clone());
                if (!origin.getWorld().equals(entity.getWorld())) {
                    origin = entity.getLocation().clone();
                    npcWanderOrigins.put(profile.id(), origin);
                }
                if (entity.getLocation().distanceSquared(origin) > (double) profile.wanderRadius() * profile.wanderRadius()) {
                    CitizensQuestNpcSupport.moveTo(profile, origin, 1D);
                    continue;
                }
                if (CitizensQuestNpcSupport.isNavigating(profile)
                    || npcNextMovement.getOrDefault(profile.id(), 0L) > now) continue;
                Location destination = findWanderDestination(origin, profile);
                if (destination != null) CitizensQuestNpcSupport.moveTo(profile, destination, 0.8D);
                npcNextMovement.put(profile.id(), now + profile.wanderDelaySeconds() * 1000L);
                continue;
            }
            if (!(entity instanceof Mob mob)) continue;
            if (profile.behaviour() == QuestNpcProfile.Behaviour.STATIONARY) {
                mob.setAI(false);
                if (attention != null) mob.lookAt(attention);
                continue;
            }
            mob.setAI(true);
            if (attention != null) {
                mob.getPathfinder().stopPathfinding();
                mob.lookAt(attention);
                npcNextMovement.put(profile.id(), now + 2000L);
                continue;
            }
            Location origin = npcWanderOrigins.computeIfAbsent(profile.id(), ignored -> mob.getLocation().clone());
            if (!origin.getWorld().equals(mob.getWorld())) {
                origin = mob.getLocation().clone();
                npcWanderOrigins.put(profile.id(), origin);
            }
            if (mob.getLocation().distanceSquared(origin) > (double) profile.wanderRadius() * profile.wanderRadius()) {
                mob.getPathfinder().moveTo(origin, 1D);
                continue;
            }
            if (mob.getPathfinder().hasPath() || npcNextMovement.getOrDefault(profile.id(), 0L) > now) continue;
            Location destination = findWanderDestination(origin, profile);
            if (destination != null) mob.getPathfinder().moveTo(destination, 0.8D);
            npcNextMovement.put(profile.id(), now + profile.wanderDelaySeconds() * 1000L);
            if (profile.lookAtPlayers() && destination == null) {
                mob.getWorld().getPlayers().stream()
                    .filter(player -> player.getLocation().distanceSquared(mob.getLocation()) <= 100D)
                    .min(java.util.Comparator.comparingDouble(player -> player.getLocation().distanceSquared(mob.getLocation())))
                    .ifPresent(mob::lookAt);
            }
        }
    }

    private boolean availabilityEnded(QuestNpcProfile profile, long worldTime) {
        if (profile.timeUntil() == 24000) return false;
        long tick = Math.floorMod(worldTime, 24000);
        return profile.timeFrom() <= profile.timeUntil()
            ? tick >= profile.timeUntil()
            : tick >= profile.timeUntil() && tick < profile.timeFrom();
    }

    private boolean isNpcEngaged(String profileId) {
        return npcMenuEngagements.containsValue(profileId)
            || npcInteractionUntil.getOrDefault(profileId, 0L) > System.currentTimeMillis();
    }

    private void queueNpcDeparture(QuestNpcProfile profile, long now) {
        if (npcLeavingSince.containsKey(profile.id()) || npcDepartureDue.containsKey(profile.id())) return;
        long delay = isNpcEngaged(profile.id()) ? 0L
            : ThreadLocalRandom.current().nextLong(npcLeavingRandomDelayTicks + 1L) * 50L;
        npcDepartureDue.put(profile.id(), now + delay);
    }

    private void tickLeavingNpc(QuestNpcProfile profile, Entity entity, long now) {
        long timeoutMillis = npcLeavingTimeoutTicks * 50L;
        boolean farEnough = entity.getWorld().getPlayers().stream().allMatch(player ->
            player.getLocation().distanceSquared(entity.getLocation()) >= (double) npcLeavingPlayerDistance * npcLeavingPlayerDistance);
        if (farEnough || now - npcLeavingSince.get(profile.id()) >= timeoutMillis) {
            if (profile.lifetimeSeconds() > 0) recordNpcDeath(profile, entity.getWorld());
            despawnProfileEntity(profile, entity, false);
            profile.spawnedEntity(null);
            profile.spawnedAt(0);
            saveNpcProfiles();
            registerMarkers();
            return;
        }
        Location destination = leavingDestination(entity);
        if (destination == null) return;
        if (profile.npcType() == EntityType.PLAYER && citizensAvailable()) {
            CitizensQuestNpcSupport.setPaused(profile, false);
            CitizensQuestNpcSupport.moveTo(profile, destination, 1D);
        } else if (entity instanceof Mob mob) {
            mob.setAI(true);
            mob.getPathfinder().moveTo(destination, 1D);
        }
    }

    private @Nullable Location leavingDestination(Entity entity) {
        List<Player> players = entity.getWorld().getPlayers();
        if (players.isEmpty()) return null;
        double awayX = 0D, awayZ = 0D;
        for (Player player : players) {
            double dx = entity.getLocation().getX() - player.getLocation().getX();
            double dz = entity.getLocation().getZ() - player.getLocation().getZ();
            double length = Math.max(0.001D, Math.hypot(dx, dz));
            awayX += dx / length;
            awayZ += dz / length;
        }
        double length = Math.hypot(awayX, awayZ);
        if (length < 0.001D) {
            double angle = ThreadLocalRandom.current().nextDouble(Math.PI * 2D);
            awayX = Math.cos(angle); awayZ = Math.sin(angle); length = 1D;
        }
        Location current = entity.getLocation();
        int x = (int) Math.floor(current.getX() + awayX / length * 24D);
        int z = (int) Math.floor(current.getZ() + awayZ / length * 24D);
        Integer y = findSafeNpcY(entity.getWorld(), x, z, current.getBlockY());
        return y == null ? null : new Location(entity.getWorld(), x + .5D, y, z + .5D);
    }

    private @Nullable Entity reconcileProfileEntity(QuestNpcProfile profile) {
        if (profile.npcType() == EntityType.PLAYER && citizensAvailable())
            return CitizensQuestNpcSupport.spawnedEntity(profile);
        return profile.spawnedEntity() == null ? null : Bukkit.getEntity(profile.spawnedEntity());
    }

    private @Nullable Player attentionPlayer(QuestNpcProfile profile, Entity entity, long now) {
        if (!profile.lookAtPlayers()) return null;
        Player nearby = entity.getWorld().getPlayers().stream()
            .filter(player -> player.getLocation().distanceSquared(entity.getLocation()) <= 36D)
            .min(java.util.Comparator.comparingDouble(player -> player.getLocation().distanceSquared(entity.getLocation())))
            .orElse(null);
        if (nearby != null) {
            npcAttentionPlayers.put(profile.id(), nearby.getUniqueId());
            npcAttentionUntil.put(profile.id(), now + 2000L);
            return nearby;
        }
        if (npcAttentionUntil.getOrDefault(profile.id(), 0L) <= now) {
            npcAttentionPlayers.remove(profile.id());
            npcAttentionUntil.remove(profile.id());
            return null;
        }
        Player player = Bukkit.getPlayer(npcAttentionPlayers.get(profile.id()));
        return player != null && player.getWorld().equals(entity.getWorld()) ? player : null;
    }

    private void focusNpcOnPlayer(Entity entity, Player player) {
        String profileId = entity.getPersistentDataContainer().get(npcProfileKey, PersistentDataType.STRING);
        QuestNpcProfile profile = profileId == null ? null : npcProfiles.get(profileId);
        if (profile == null) return;
        if (!profile.anchorInteracted()) {
            profile.anchorInteracted(true);
            saveNpcProfiles();
        }
        if (!profile.lookAtPlayers()) return;
        npcAttentionPlayers.put(profileId, player.getUniqueId());
        npcAttentionUntil.put(profileId, System.currentTimeMillis() + 8000L);
        npcInteractionUntil.put(profileId, System.currentTimeMillis() + 8000L);
        if (profile.npcType() == EntityType.PLAYER && citizensAvailable()) {
            CitizensQuestNpcSupport.setPaused(profile, true);
        } else if (entity instanceof Mob mob) {
            mob.getPathfinder().stopPathfinding();
            mob.lookAt(player);
        }
    }

    private @Nullable Location findWanderDestination(Location origin, QuestNpcProfile profile) {
        World world = origin.getWorld();
        for (int attempt = 0; attempt < 12; attempt++) {
            double angle = ThreadLocalRandom.current().nextDouble(Math.PI * 2D);
            double distance = ThreadLocalRandom.current().nextDouble(1D, profile.wanderRadius() + 1D);
            int x = (int) Math.floor(origin.getX() + Math.cos(angle) * distance);
            int z = (int) Math.floor(origin.getZ() + Math.sin(angle) * distance);
            Integer y = findSafeNpcY(world, x, z, origin.getBlockY());
            if (y == null) continue;
            if (Math.abs(y - origin.getBlockY()) > profile.wanderVerticalRadius()) continue;
            if (!profileAllowsBiome(profile, world, x, y, z)) continue;
            return new Location(world, x + .5D, y, z + .5D);
        }
        return null;
    }

    private @Nullable Location findNpcSpawn(QuestNpcProfile profile, Player player) {
        return findNpcSpawn(profile, player, 0);
    }

    private @Nullable Location findNpcSpawn(QuestNpcProfile profile, Player player, int maximumAnchorDistance) {
        World world = player.getWorld();
        for (int attempt = 0; attempt < 32; attempt++) {
            double angle = ThreadLocalRandom.current().nextDouble(Math.PI * 2D);
            double distance = ThreadLocalRandom.current().nextDouble(profile.minDistance(), profile.maxDistance() + 1D);
            int x = (int) Math.floor(player.getLocation().getX() + Math.cos(angle) * distance);
            int z = (int) Math.floor(player.getLocation().getZ() + Math.sin(angle) * distance);
            Integer y = findSafeNpcY(world, x, z, player.getLocation().getBlockY());
            if (y == null) continue;
            Location candidate = new Location(world, x + .5D, y, z + .5D);
            Location previousAnchor = maximumAnchorDistance > 0 ? npcAnchor(profile) : null;
            if (previousAnchor != null && (!previousAnchor.getWorld().equals(world)
                || previousAnchor.distanceSquared(candidate) > (double) maximumAnchorDistance * maximumAnchorDistance)) continue;
            String biome = world.getBiome(x, y, z).getKey().getKey();
            if (!profile.biomes().isEmpty() && profile.biomes().stream().noneMatch(value -> value.equalsIgnoreCase(biome))) continue;
            return preferOpenNpcSpawn(profile, candidate, true);
        }
        return null;
    }

    static long npcSpawnPeriod(QuestNpcProfile profile, long fullTime) {
        return Math.floorDiv(fullTime - profile.timeFrom(), 24000L);
    }

    private @Nullable Location npcAnchor(QuestNpcProfile profile) {
        if (!profile.hasAnchor()) return null;
        World world = Bukkit.getWorld(profile.anchorWorld());
        if (world == null) return null;
        int x = (int) Math.floor(profile.anchorX()), z = (int) Math.floor(profile.anchorZ());
        Integer y = findSafeNpcY(world, x, z, (int) Math.floor(profile.anchorY()));
        return y == null ? null : new Location(world, profile.anchorX(), y, profile.anchorZ());
    }

    /** Prefer nearby headroom for the NPC marker, while retaining the original safe spawn as a fallback. */
    private Location preferOpenNpcSpawn(QuestNpcProfile profile, Location fallback, boolean enforceBiome) {
        World world = fallback.getWorld();
        int fallbackX = fallback.getBlockX();
        int fallbackY = fallback.getBlockY();
        int fallbackZ = fallback.getBlockZ();
        if (hasNpcClearance(world, fallbackX, fallbackY, fallbackZ)) return fallback;

        for (int radius = 1; radius <= NPC_OPEN_AREA_RADIUS; radius++) {
            for (int xOffset = -radius; xOffset <= radius; xOffset++) {
                for (int zOffset = -radius; zOffset <= radius; zOffset++) {
                    if (Math.max(Math.abs(xOffset), Math.abs(zOffset)) != radius) continue;
                    int x = fallbackX + xOffset;
                    int z = fallbackZ + zOffset;
                    Integer y = findSafeNpcY(world, x, z, fallbackY);
                    if (y == null || !hasNpcClearance(world, x, y, z)) continue;
                    if (enforceBiome && !profileAllowsBiome(profile, world, x, y, z)) continue;
                    return new Location(world, x + .5D, y, z + .5D, fallback.getYaw(), fallback.getPitch());
                }
            }
        }
        return fallback;
    }

    private boolean profileAllowsBiome(QuestNpcProfile profile, World world, int x, int y, int z) {
        if (profile.biomes().isEmpty()) return true;
        String biome = world.getBiome(x, y, z).getKey().getKey();
        return profile.biomes().stream().anyMatch(value -> value.equalsIgnoreCase(biome));
    }

    static boolean hasNpcClearance(World world, int x, int y, int z) {
        for (int offset = 0; offset <= NPC_OVERHEAD_CLEARANCE_BLOCKS; offset++) {
            if (!world.getBlockAt(x, y + offset, z).isPassable()) return false;
        }
        return true;
    }

    private @Nullable Integer findSafeNpcY(World world, int x, int z, int preferredY) {
        if (world.getEnvironment() != World.Environment.NETHER) {
            int surface = world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1;
            return safeNpcSpace(world, x, surface, z) ? surface : null;
        }
        int minimum = world.getMinHeight() + 1;
        int maximum = world.getMaxHeight() - 2;
        int centre = Math.max(minimum, Math.min(maximum, preferredY));
        for (int offset = 0; offset <= 48; offset++) {
            int above = centre + offset;
            if (above <= maximum && safeNpcSpace(world, x, above, z)) return above;
            int below = centre - offset;
            if (offset > 0 && below >= minimum && safeNpcSpace(world, x, below, z)) return below;
        }
        return null;
    }

    private boolean safeNpcSpace(World world, int x, int y, int z) {
        return safeNpcGround(world.getBlockAt(x, y - 1, z).getType())
            && world.getBlockAt(x, y, z).isPassable()
            && world.getBlockAt(x, y + 1, z).isPassable();
    }

    private boolean safeNpcGround(Material ground) {
        return ground.isSolid() && ground != Material.MAGMA_BLOCK && ground != Material.CACTUS
            && !Tag.LEAVES.isTagged(ground) && !Tag.LOGS.isTagged(ground);
    }

    private void saveNpcProfiles() {
        try { QuestNpcProfileStore.save(npcFile, npcProfiles); }
        catch (IOException ex) { api.messages().error("Could not save quest NPC profiles: {error}", "error", ex.getMessage()); }
    }

    private void migrateBundledNpcProfiles() {
        if (api.database().migrationVersion("quest-npc-profiles") >= 1) return;
        if (migrateLegacySeleneProfile(npcProfiles.get("expansion-selene"))) saveNpcProfiles();
        api.database().setMigrationVersion("quest-npc-profiles", 1);
    }

    static boolean migrateLegacySeleneProfile(QuestNpcProfile profile) {
        if (profile == null || profile.timeFrom() != 0 || profile.timeUntil() != 24000) return false;
        Set<String> biomes = profile.biomes().stream()
            .map(value -> value.toUpperCase(Locale.ROOT)).collect(java.util.stream.Collectors.toSet());
        if (!biomes.equals(Set.of("LUSH_CAVES", "DRIPSTONE_CAVES", "PLAINS"))) return false;
        profile.timeUntil(12000);
        profile.biomes().removeIf(value -> value.equalsIgnoreCase("PLAINS"));
        return true;
    }

    private void ensureStorage() {
        api.database().execute("""
            CREATE TABLE IF NOT EXISTS quest_progress (
              player_uuid TEXT NOT NULL,
              quest_id TEXT NOT NULL,
              objective_index INTEGER NOT NULL DEFAULT 0,
              objective_progress INTEGER NOT NULL DEFAULT 0,
              state TEXT NOT NULL DEFAULT 'ACTIVE',
              PRIMARY KEY (player_uuid, quest_id)
            );
            """);
        api.database().execute("""
            CREATE TABLE IF NOT EXISTS quest_npc_daily_roll (
              player_uuid TEXT NOT NULL,
              profile_id TEXT NOT NULL,
              minecraft_day INTEGER NOT NULL,
              allowed INTEGER NOT NULL,
              PRIMARY KEY (player_uuid, profile_id, minecraft_day)
            );
            """);
        api.database().execute("""
            CREATE TABLE IF NOT EXISTS quest_completed (
              player_uuid TEXT NOT NULL,
              quest_id TEXT NOT NULL,
              completed_at INTEGER NOT NULL,
              PRIMARY KEY (player_uuid, quest_id)
            );
            """);
        api.database().execute("""
            CREATE TABLE IF NOT EXISTS quest_attempt_revision (
              player_uuid TEXT NOT NULL,
              quest_id TEXT NOT NULL,
              revision INTEGER NOT NULL,
              PRIMARY KEY (player_uuid, quest_id)
            );
            """);
        api.database().execute("""
            CREATE TABLE IF NOT EXISTS quest_npc_death_day (
              profile_id TEXT PRIMARY KEY,
              minecraft_day INTEGER NOT NULL
            );
            """);
        api.database().execute("""
            CREATE TABLE IF NOT EXISTS quest_attempt_timing (
              player_uuid TEXT NOT NULL, quest_id TEXT NOT NULL, started_at INTEGER NOT NULL,
              PRIMARY KEY (player_uuid, quest_id)
            );
            """);
        api.database().execute("""
            CREATE TABLE IF NOT EXISTS quest_failure (
              player_uuid TEXT NOT NULL, quest_id TEXT NOT NULL, failed_at INTEGER NOT NULL, reason TEXT NOT NULL,
              PRIMARY KEY (player_uuid, quest_id)
            );
            """);
        api.database().execute("""
            CREATE TABLE IF NOT EXISTS quest_tracking (
              player_uuid TEXT PRIMARY KEY, quest_id TEXT NOT NULL
            );
            """);
        api.database().execute("""
            CREATE TABLE IF NOT EXISTS quest_tracking_preferences (
              player_uuid TEXT PRIMARY KEY, auto_enabled INTEGER NOT NULL
            );
            """);
        api.database().execute("""
            INSERT OR IGNORE INTO quest_attempt_revision(player_uuid, quest_id, revision)
            SELECT player_uuid, quest_id, 1 FROM quest_progress;
            """);
    }

    boolean dailySpawnAllowed(Player player, QuestNpcProfile profile) {
        long day = player.getWorld().getFullTime() / 24000L;
        Boolean stored = api.database().querySingleMapped(
            "SELECT allowed FROM quest_npc_daily_roll WHERE player_uuid=? AND profile_id=? AND minecraft_day=?",
            statement -> { statement.setString(1, player.getUniqueId().toString()); statement.setString(2, profile.id()); statement.setLong(3, day); },
            result -> result.getInt("allowed") != 0
        );
        if (stored != null) return stored;
        boolean allowed = QuestNpcSpawnRules.dailyRoll(profile.dailyChance(), ThreadLocalRandom.current().nextDouble());
        api.database().update("INSERT INTO quest_npc_daily_roll(player_uuid,profile_id,minecraft_day,allowed) VALUES(?,?,?,?)", statement -> {
            statement.setString(1, player.getUniqueId().toString()); statement.setString(2, profile.id()); statement.setLong(3, day); statement.setInt(4, allowed ? 1 : 0);
        });
        api.database().update("DELETE FROM quest_npc_daily_roll WHERE minecraft_day < ?", statement -> statement.setLong(1, day - 7));
        return allowed;
    }

    private boolean npcDiedToday(QuestNpcProfile profile) {
        World world = Bukkit.getWorld(profile.world());
        if (world == null) return false;
        long today = world.getFullTime() / 24000L;
        Long deathDay = api.database().querySingleMapped("SELECT minecraft_day FROM quest_npc_death_day WHERE profile_id=?",
            statement -> statement.setString(1, profile.id()), result -> result.getLong("minecraft_day"));
        return deathDay != null && deathDay >= today;
    }

    private void recordNpcDeath(QuestNpcProfile profile, World world) {
        long day = world.getFullTime() / 24000L;
        api.database().update("INSERT OR REPLACE INTO quest_npc_death_day(profile_id,minecraft_day) VALUES(?,?)", statement -> {
            statement.setString(1, profile.id()); statement.setLong(2, day);
        });
    }

    private void loadPlayerState() {
        active.clear();
        completed.clear();
        revisions.clear();
        attemptStarted.clear();
        trackedQuests.clear();
        autoTrackPlayers.clear();
        trackingPreferencePlayers.clear();
        api.database().queryEach("SELECT player_uuid, quest_id FROM quest_tracking", null, rs ->
            trackedQuests.put(UUID.fromString(rs.getString("player_uuid")), rs.getString("quest_id")));
        api.database().queryEach("SELECT player_uuid, auto_enabled FROM quest_tracking_preferences", null, rs -> {
            UUID player = UUID.fromString(rs.getString("player_uuid"));
            trackingPreferencePlayers.add(player);
            if (rs.getInt("auto_enabled") != 0) autoTrackPlayers.add(player);
        });
        api.database().queryEach("SELECT player_uuid, quest_id, started_at FROM quest_attempt_timing", null, rs ->
            attemptStarted.computeIfAbsent(UUID.fromString(rs.getString("player_uuid")), ignored -> new HashMap<>())
                .put(rs.getString("quest_id"), rs.getLong("started_at")));
        api.database().queryEach("SELECT player_uuid, quest_id, objective_index, objective_progress, state FROM quest_progress", null, rs -> {
            UUID player = UUID.fromString(rs.getString("player_uuid"));
            QuestProgress progress = new QuestProgress(player, rs.getString("quest_id"), rs.getInt("objective_index"),
                rs.getInt("objective_progress"), QuestProgress.State.valueOf(rs.getString("state")));
            active.computeIfAbsent(player, ignored -> new HashMap<>()).put(progress.questId(), progress);
        });
        api.database().queryEach("SELECT player_uuid, quest_id FROM quest_completed", null, rs ->
            completed.computeIfAbsent(UUID.fromString(rs.getString("player_uuid")), ignored -> new java.util.HashSet<>())
                .add(rs.getString("quest_id")));
        api.database().queryEach("SELECT player_uuid, quest_id, revision FROM quest_attempt_revision", null, rs ->
            revisions.computeIfAbsent(UUID.fromString(rs.getString("player_uuid")), ignored -> new HashMap<>())
                .put(rs.getString("quest_id"), rs.getInt("revision")));
    }

    private void reloadDefinitions() {
        for (QuestDefinition quest : quests.values()) deleteMarkers(quest);
        quests.clear();
        quests.putAll(QuestDefinitionStore.load(questFile));
    }

    private void saveDefinitions() {
        try {
            QuestDefinitionStore.save(questFile, quests);
        } catch (IOException ex) {
            api.messages().error("Could not save quests.yml: {error}", "error", ex.getMessage());
        }
    }

    private void registerEvents() {
        // Citizens may cancel its Bukkit interaction event before quest dialogue is handled. Receive cancelled events,
        // then restrict them to managed quest NPCs in onNpcClick so protected unrelated entities remain ignored.
        api.events().register(PlayerInteractEntityEvent.class, this::onNpcClick, EventPriority.NORMAL, false);
        api.events().register(EntityDeathEvent.class, this::onEntityDeath, EventPriority.HIGHEST, true);
        api.events().register(PlayerMoveEvent.class, this::onPlayerMove, EventPriority.MONITOR, true);
        api.events().register(TimeSkipEvent.class, this::onTimeSkip, EventPriority.MONITOR, true);
        api.events().register(PlayerQuitEvent.class, event -> {
            BossBar bar = trackingBossBars.remove(event.getPlayer().getUniqueId());
            if (bar != null) event.getPlayer().hideBossBar(bar);
            timedQuestRemaining.remove(event.getPlayer().getUniqueId());
            autoTrackActivityQuests.remove(event.getPlayer().getUniqueId());
            autoTrackActivityUntil.remove(event.getPlayer().getUniqueId());
            npcMenuEngagements.remove(event.getPlayer().getUniqueId());
        }, EventPriority.MONITOR, true);
        api.events().register(EntityPickupItemEvent.class, event -> {
            if (!(event.getEntity() instanceof Player player)) return;
            if (!isCurrentQuestBook(event.getItem().getItemStack())) {
                event.setCancelled(true);
                event.getItem().remove();
                return;
            }
            api.tasks().nextTick(() -> {
                validateInventory(player.getInventory());
                syncCollectObjectives(player);
                reconcileAutomaticTracking(player);
            });
        }, EventPriority.HIGHEST, true);
        api.events().register(PlayerItemConsumeEvent.class, event -> api.tasks().nextTick(() -> {
            Player player = event.getPlayer();
            refreshOwnedBooks(player);
            refreshMarkers(player);
            if (isAutoTracking(player.getUniqueId())) updateAutomaticTracking(player);
        }), EventPriority.MONITOR, true);
        api.events().register(InventoryClickEvent.class, event -> {
            if (!(event.getWhoClicked() instanceof Player player)) return;
            api.tasks().nextTick(() -> {
                validateInventory(event.getView().getTopInventory());
                validateInventory(player.getInventory());
                refreshOwnedBooks(player);
                reconcileAutomaticTracking(player);
            });
        }, EventPriority.HIGHEST, true);
        api.events().register(InventoryOpenEvent.class, event -> {
            validateInventory(event.getInventory());
            if (event.getPlayer() instanceof Player player) {
                validateInventory(player.getInventory());
                refreshOwnedBooks(player);
            }
        }, EventPriority.HIGHEST, true);
        api.events().register(InventoryCloseEvent.class, this::onQuestNpcInventoryClose, EventPriority.HIGHEST, true);
        api.events().register(PlayerInteractEvent.class, this::onQuestBookOpen, EventPriority.HIGHEST, true);
    }

    void registerQuestCommand() {
        api.tabComplete().register("quest", (player, args, currentArgument) -> new ArrayList<>(quests.keySet()));
        api.tabComplete().register("active-quest", (player, args, currentArgument) ->
            new ArrayList<>(active.getOrDefault(player.getUniqueId(), Map.of()).keySet()));
        api.commands().create("quest")
            .description("Manage and play book quests.")
            .usage("/quest [view|track|abandon|abandon-all|admin]")
            .tabCompletion("abandon", "{active-quest}")
            .tabCompletion("abandon-all", "confirm")
            .tabCompletion("track", "{active-quest}")
            .tabCompletion("view", "{active-quest}")
            .tabCompletion("track", "off")
            .tabCompletion("track", "auto")
            .tabCompletion("admin")
            .tabCompletion("admin", "create")
            .tabCompletion("admin", "edit", "{quest}")
            .tabCompletion("admin", "delete", "{quest}")
            .tabCompletion("admin", "npc-spawned")
            .tabCompletion("admin", "player")
            .tabCompletion("admin", "reload")
            .executor((unused, command, context) -> execute(context))
            .register(STEMCraft.getPlugin());
    }

    private void registerCommands() {
        // Registration is performed in registerTabCompletion so command and suggestions stay together.
    }

    private void execute(CommandContext ctx) {
        if (ctx.args().isEmpty()) {
            showPlayerMenu(ctx);
            return;
        }
        switch (ctx.getArgLower(0)) {
            case "abandon" -> cancelCommand(ctx);
            case "abandon-all" -> cancelAllCommand(ctx);
            case "track" -> trackCommand(ctx);
            case "view" -> viewQuestBook(ctx);
            case "admin" -> adminCommand(ctx);
            default -> {
                if (ctx.getArg(0).matches("\\d+")) showPlayerMenu(ctx);
                else ctx.error("Use /quest, /quest view <id>, /quest track <id|off|auto>, /quest abandon <id>, /quest abandon-all, or /quest admin.");
            }
        }
    }

    private void showPlayerMenu(CommandContext ctx) {
        Player player = ctx.asPlayer();
        List<QuestDefinition> visible = activeFor(player).values().stream()
            .map(progress -> quests.get(progress.questId())).filter(Objects::nonNull)
            .sorted(Comparator.comparing(QuestDefinition::title, String.CASE_INSENSITIVE_ORDER)).toList();
        int page = ChatMenuUtil.getPageFromArgs(ctx.args(), 0, 1);
        ChatMenuUtil.render(ctx.getSender(), "Active quests", "quest", page, visible.size(), (start, count, interactive) -> {
            List<Component> lines = new ArrayList<>();
            for (QuestDefinition quest : visible.subList(start, start + count)) {
                String state = questState(player, quest);
                Component line = ChatMenuUtil.text("[" + state + "] ", state.equals("READY")
                        ? ChatMenuStyle.ACTION_NAVIGATION : ChatMenuStyle.MUTED)
                    .append(ChatMenuUtil.text(quest.title(), ChatMenuStyle.VALUE))
                    .append(ChatMenuUtil.text(" — given by " + questGiverName(quest), ChatMenuStyle.MUTED));
                if (!PlayerUtil.isBedrock(player)) {
                    line = line.append(Component.space()).append(hasOwnedQuestBook(player, quest.id())
                        ? button("[View]", "/quest view " + quest.id(), "Open your quest book")
                        : disabledButton("[View]", "Carry your current quest book to view it"));
                }
                line = line.append(Component.space())
                    .append(hasOwnedQuestBook(player, quest.id())
                        ? button("[Track]", "/quest track " + quest.id(), "Track this quest")
                        : disabledButton("[Track]", "Carry your current quest book to track it"))
                    .append(Component.space()).append(button("[Abandon]", ChatMenuStyle.ACTION_DELETE,
                        "/quest abandon " + quest.id(), "Abandon this quest"));
                lines.add(line);
            }
            return lines;
        }, "You have no active quests.");
    }

    private String questGiverName(QuestDefinition quest) {
        QuestNpcProfile profile = quest.startNpcProfile() == null ? null : npcProfiles.get(quest.startNpcProfile());
        if (profile != null && profile.name() != null && !profile.name().isBlank()) return profile.name();
        if (quest.startNpcName() != null && !quest.startNpcName().isBlank()) return quest.startNpcName();
        return quest.author();
    }

    private Component disabledButton(String text, String hover) {
        return ChatMenuUtil.text(text, ChatMenuStyle.DISABLED)
            .hoverEvent(HoverEvent.showText(ChatMenuUtil.text(hover, ChatMenuStyle.MUTED)));
    }

    private void viewQuestBook(CommandContext ctx) {
        if (!ctx.isPlayer()) { ctx.error("This command can only be used by a player."); return; }
        Player player = ctx.asPlayer();
        if (PlayerUtil.isBedrock(player)) { ctx.error("Open the quest book in your inventory to read it."); return; }
        String requested = ctx.getArg(1, "");
        if (requested.isBlank()) {
            ctx.error("You haven't selected a quest to view. Use /quest view <id>."); return;
        }
        String questId = normalizeId(requested);
        if (progress(player, questId) == null) {
            ctx.error("You don't currently have that quest book in your inventory."); return;
        }
        refreshOwnedBooks(player);
        ItemStack book = ownedQuestBook(player, questId);
        if (book == null) { ctx.error("You don't currently have that quest book in your inventory."); return; }
        player.openBook(book);
    }

    private void showQuest(CommandContext ctx, String id) {
        QuestDefinition quest = quest(id, ctx);
        if (quest == null) return;
        ctx.getSender().sendMessage(Component.text(quest.title(), NamedTextColor.AQUA)
            .append(Component.text(" by " + quest.author(), NamedTextColor.GRAY)));
        ctx.getSender().sendMessage(Component.text(quest.description(), NamedTextColor.WHITE));
        for (int i = 0; i < quest.objectives().size(); i++) {
            ctx.getSender().sendMessage(Component.text("  " + (i + 1) + ". " + quest.objectives().get(i).label(), NamedTextColor.YELLOW));
        }
        if (ctx.hasPermission(PERMISSION_ADMIN)) {
            ctx.getSender().sendMessage(adminActions(quest));
        }
    }

    private Component adminActions(QuestDefinition quest) {
        return button("[Edit]", ChatMenuStyle.ACTION_EDIT, "/quest admin edit " + quest.id(), "Edit this quest")
            .append(Component.space())
            .append(button("[Delete]", ChatMenuStyle.ACTION_DELETE,
                "/quest admin delete " + quest.id() + " confirm", "Delete this quest"));
    }

    private Component button(String text, String command, String hover) {
        return button(text, ChatMenuStyle.ACTION_VIEW, command, hover);
    }

    private Component button(String text, ChatMenuStyle style, String command, String hover) {
        return ChatMenuUtil.actionButton(text, style, ClickEvent.runCommand(command), hover);
    }

    private EditorWebResponse handleEditorRequest(EditorWebContext context, String path, WebServiceRequest request) {
        if ("/create".equals(path) && "POST".equalsIgnoreCase(request.method())) {
            if (!context.writable()) return new EditorWebResponse(403, "text/plain; charset=utf-8", "This editor is read-only.");
            try {
                Map<?, ?> body = EDITOR_GSON.fromJson(request.bodyAsString(), Map.class);
                String type = Objects.toString(body.get("type"), "quest");
                String title = Objects.toString(body.get("title"), "").trim();
                String requestedId = Objects.toString(body.get("id"), "").trim();
                if (requestedId.isBlank()) {
                    requestedId = title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
                    if (requestedId.isBlank()) throw new IllegalArgumentException("Give it a name containing a letter or number.");
                }
                String id = requireEditorId(requestedId, "quest".equals(type) ? "Quest" : "NPC");
                EditorData current = editorData();
                List<EditorQuest> questValues = new ArrayList<>(current.quests());
                List<EditorNpc> npcValues = new ArrayList<>(current.npcs());
                if ("quest".equals(type)) {
                    if (questValues.stream().anyMatch(value -> value.id().equals(id))) throw new IllegalArgumentException("That quest ID already exists.");
                    Map<String, List<String>> dialogue = new LinkedHashMap<>();
                    for (String state : List.of("offer", "idle", "incomplete", "objective", "complete")) dialogue.put(state, List.of());
                    String starter = Objects.toString(body.get("starter"), "");
                    boolean gather = "gather-logs".equals(starter);
                    boolean defend = "defend-village".equals(starter);
                    questValues.add(new EditorQuest(id, title.isBlank() ? "New Quest" : title, "Quest Giver",
                        gather ? "Bring back five oak logs to help build the village."
                            : defend ? "Defeat three zombies to protect the village." : "Tell this quest as a story.", "",
                        gather ? "Earn an emerald." : defend ? "Earn a golden apple." : "A reward awaits.", false, false, 0, 0, 0, null, null, "Quest Giver", "Quest Contact",
                        dialogue, List.of(),
                        gather ? List.of(new EditorObjective("COLLECT", "OAK_LOG", 5, false, "Collect oak logs", null, 0, 64, 0, 2))
                            : defend ? List.of(new EditorObjective("KILL", "ZOMBIE", 3, false, "Defeat zombies", null, 0, 64, 0, 2)) : List.of(),
                        gather || defend ? List.of(new EditorReward(gather ? "EMERALD" : "GOLDEN_APPLE", 1, "", List.of(), false))
                            : List.of(), List.of()));
                } else if ("npc".equals(type)) {
                    if (npcValues.stream().anyMatch(value -> value.id().equals(id))) throw new IllegalArgumentException("That NPC ID already exists.");
                    npcValues.add(new EditorNpc(id, title.isBlank() ? "New NPC" : title, "VILLAGER", true, "survival", 30, 100,
                        1200, 150, 0, 0, 24000, .25, 0, List.of(), List.of()));
                } else throw new IllegalArgumentException("Choose quest or npc.");
                String result = saveStructuredEditor(new EditorData("quests", questValues, npcValues,
                    current.materials(), current.entityTypes()), type, id, false);
                return editorJson(200, Map.of("message", "quest".equals(type) ?
                    "Quest draft saved. It won’t appear in Minecraft until you turn it on." : result,
                    "editorQuery", "quest".equals(type) ? Map.of("quest", id, "list", "quests") : Map.of("npc", id, "list", "npcs")));
            } catch (Exception exception) {
                return new EditorWebResponse(400, "text/plain; charset=utf-8", "Not created: " + exception.getMessage());
            }
        }
        if ("/delete".equals(path) && "POST".equalsIgnoreCase(request.method())) {
            if (!context.writable()) return new EditorWebResponse(403, "text/plain; charset=utf-8", "This editor is read-only.");
            try {
                Map<?, ?> body = EDITOR_GSON.fromJson(request.bodyAsString(), Map.class);
                String type = Objects.toString(body.get("type"), "quest");
                String id = requireEditorId(Objects.toString(body.get("id"), ""), "quest".equals(type) ? "Quest" : "NPC");
                EditorData current = editorData();
                List<EditorQuest> questValues = new ArrayList<>(current.quests());
                List<EditorNpc> npcValues = new ArrayList<>(current.npcs());
                boolean removed = "quest".equals(type) ? questValues.removeIf(value -> value.id().equals(id))
                    : "npc".equals(type) && npcValues.removeIf(value -> value.id().equals(id));
                if (!removed) throw new IllegalArgumentException("The selected definition no longer exists.");
                String result = saveStructuredEditor(new EditorData("quests", questValues, npcValues,
                    current.materials(), current.entityTypes()), type, id, true);
                return editorJson(200, Map.of("message", result));
            } catch (Exception exception) {
                return new EditorWebResponse(400, "text/plain; charset=utf-8", "Not deleted: " + exception.getMessage());
            }
        }
        if ("/data".equals(path)) {
            if ("GET".equalsIgnoreCase(request.method())) {
                return editorJson(200, editorData());
            }
            if ("PUT".equalsIgnoreCase(request.method())) {
                if (!context.writable()) return new EditorWebResponse(403, "text/plain; charset=utf-8", "This editor is read-only.");
                if (request.body().length > 2_000_000) return new EditorWebResponse(413, "text/plain; charset=utf-8", "Editor data is too large");
                try {
                    String result = onServerThread(() -> saveEditorRequest(request.bodyAsString()));
                    return editorJson(200, Map.of("message", result));
                } catch (Exception ex) {
                    return new EditorWebResponse(400, "text/plain; charset=utf-8", "Not saved: " + ex.getMessage());
                }
            }
            return new EditorWebResponse(405, "text/plain; charset=utf-8", "Method not allowed");
        }
        return new EditorWebResponse(404, "text/plain; charset=utf-8", "Not found");
    }

    private EditorWebResponse editorJson(int status, Object value) {
        return new EditorWebResponse(status, "application/json; charset=utf-8", EDITOR_GSON.toJson(value));
    }

    private EditorData editorData() {
        List<EditorQuest> questValues = quests.values().stream().map(quest -> new EditorQuest(
            quest.id(), quest.title(), quest.author(), quest.description(), quest.shortDescription(), quest.rewardText(), quest.enabled(), quest.repeatable(),
            quest.timeLimitSeconds(), quest.restartCooldownSeconds(), quest.globalMaxCompletions(),
            quest.startNpcProfile(), quest.endNpcProfile(), quest.startNpcName(), quest.endNpcName(),
            new LinkedHashMap<>(quest.dialogue()), new ArrayList<>(quest.requirements()),
            quest.objectives().stream().map(objective -> new EditorObjective(objective.type().name(), objective.target(), objective.amount(),
                objective.consume(), objective.label(), objective.world(), objective.x(), objective.y(), objective.z(), objective.radius())).toList(),
            quest.rewardItems().stream().map(item -> new EditorReward(item.material().name(), item.amount(), item.name(), item.lore(), item.unbreakable())).toList(),
            new ArrayList<>(quest.rewardCommands()))).toList();
        List<EditorNpc> npcValues = npcProfiles.values().stream().map(profile -> new EditorNpc(profile.id(), profile.name(),
            profile.entityType().name(), profile.ai(), profile.world(), profile.minDistance(), profile.maxDistance(),
            profile.uniquenessRadius(), profile.despawnRadius(), profile.minimumLevel(), profile.timeFrom(), profile.timeUntil(),
            profile.dailyChance(), profile.lifetimeSeconds(), new ArrayList<>(profile.biomes()), new ArrayList<>(profile.idleDialogue()))).toList();
        List<String> materials = java.util.Arrays.stream(Material.values()).filter(Material::isItem).map(Enum::name).toList();
        List<String> entities = java.util.Arrays.stream(EntityType.values()).filter(EntityType::isAlive).map(Enum::name).toList();
        return new EditorData("quests", questValues, npcValues, materials, entities);
    }

    private @NotNull WebView questEditorView(@NotNull EditorWebContext context,
                                             @NotNull WebServiceRequest request) {
        EditorData data = editorData();
        String questId = request.queryParam("quest");
        String npcId = request.queryParam("npc");
        if (questId != null && !questId.isBlank()) {
            int index = indexOfQuest(data.quests(), questId);
            if (index < 0) return new WebView("quests", "Quests", "", context.writable(), List.of(
                new WebViewSubview(questId, WebViewButton.navigate("back", "Back", Map.of("list", "quests"))),
                new WebViewEmpty("Quest not found."))).withSidebarItems(questSidebarItems("quests"));
            EditorQuest quest = data.quests().get(index);
            return questDetailView(context, data, quest, request.queryParam("list"));
        }
        if (npcId != null && !npcId.isBlank()) {
            int index = indexOfNpc(data.npcs(), npcId);
            if (index < 0) return new WebView("quests", "Quests", "", context.writable(), List.of(
                new WebViewSubview(npcId, WebViewButton.navigate("back", "Back", Map.of("list", "npcs"))),
                new WebViewEmpty("Character not found."))).withSidebarItems(questSidebarItems("npcs"));
            return npcDetailView(context, data, data.npcs().get(index));
        }

        boolean showNpcs = "npcs".equalsIgnoreCase(request.queryParam("list"));
        List<WebViewTabs.Tab> tabs = List.of(
            new WebViewTabs.Tab("quests", "Quests", WebViewButton.navigate("quests-tab", "Quests", Map.of("list", "quests")), !showNpcs),
            new WebViewTabs.Tab("npcs", "Characters", WebViewButton.navigate("npcs-tab", "Characters", Map.of("list", "npcs")), showNpcs)
        );
        List<WebViewItem> items = showNpcs ? data.npcs().stream()
            .sorted(Comparator.comparing(EditorNpc::name, String.CASE_INSENSITIVE_ORDER))
            .map(npc -> new WebViewItem(npc.id(), npc.name(), minecraftLabel(npc.entityType()), List.of(),
                WebViewButton.navigate("npc-" + npc.id(), "Open character", Map.of("npc", npc.id(), "list", "npcs")))).toList()
            : data.quests().stream()
                .sorted(Comparator.comparing(EditorQuest::title, String.CASE_INSENSITIVE_ORDER))
                .map(quest -> new WebViewItem(quest.id(), quest.title(), questSummary(quest),
                    List.of(new WebViewBadge(quest.enabled() ? "On in Minecraft" : "Off", quest.enabled() ? "good" : "default")),
                    WebViewButton.navigate("quest-" + quest.id(), "Open quest", Map.of("quest", quest.id(), "list", "quests")))).toList();
        List<WebViewComponent> components = new ArrayList<>(List.of(new WebViewTabs(tabs)));
        if (context.writable()) {
            components.add(showNpcs
                ? new WebViewPanel("Make a character", "Create a character players can meet and talk to in a quest.", 1,
                    List.of(new WebViewStarters(List.of(new WebViewStarters.Starter("New character", "Name your character and choose what they look like.", "users",
                        createQuestDefinitionAction(true, ""))))), List.of(), "")
                : new WebViewPanel("Make a quest", "Pick an example to change, or start from scratch. New quests start off.", 1,
                    List.of(new WebViewStarters(List.of(
                        new WebViewStarters.Starter("Gather oak logs", "Collect five logs to earn an emerald.", "tree",
                            createQuestDefinitionAction(false, "gather-logs")),
                        new WebViewStarters.Starter("Defend the village", "Defeat three zombies to earn a golden apple.", "sword",
                            createQuestDefinitionAction(false, "defend-village")),
                        new WebViewStarters.Starter("Start from scratch", "Write a story and add your own goals and rewards.", "scroll",
                            createQuestDefinitionAction(false, ""))))), List.of(), ""));
        }
        components.add(new WebViewPanel(showNpcs ? "Your characters" : "Your quests", 1,
            List.of(new WebViewCards(items, 3,
                showNpcs ? "No characters yet." : "No quests yet.",
                showNpcs ? "Find a character" : "Find a quest"))));
        if (!showNpcs && data.quests().stream().anyMatch(quest -> !quest.requirements().isEmpty()))
            components.add(new WebViewAdvanced("See how quests unlock", List.of(questDefinitionTree(data.quests()))));
        return new WebView("quests", showNpcs ? "Quest characters" : "Quests", "", context.writable(), components)
            .withSidebarItems(questSidebarItems(showNpcs ? "npcs" : "quests"));
    }

    private static String questSummary(EditorQuest quest) {
        int goals = quest.objectives().size();
        String count = goals + (goals == 1 ? " goal" : " goals");
        String overview = quest.shortDescription();
        if (overview == null || overview.isBlank()) return count;
        String shortText = overview.strip().replaceAll("\\s+", " ");
        return (shortText.length() > 120 ? shortText.substring(0, 117) + "…" : shortText) + " · " + count;
    }

    private static String minecraftLabel(String id) {
        return java.util.Arrays.stream(id.toLowerCase(Locale.ROOT).replaceFirst("^minecraft:", "").split("_"))
            .filter(word -> !word.isEmpty())
            .map(word -> Character.toUpperCase(word.charAt(0)) + word.substring(1))
            .collect(java.util.stream.Collectors.joining(" "));
    }

    private static List<WebViewSidebarItem> questSidebarItems(String active) {
        return List.of(
            new WebViewSidebarItem("quests", "Quest list", "scroll",
                WebViewButton.navigate("sidebar-quests", "Quest list", Map.of("list", "quests")), "quests".equals(active)),
            new WebViewSidebarItem("npcs", "Characters", "users",
                WebViewButton.navigate("sidebar-npcs", "Characters", Map.of("list", "npcs")), "npcs".equals(active))
        );
    }

    private static WebViewTree questDefinitionTree(List<EditorQuest> quests) {
        List<EditorQuest> ordered = quests.stream()
            .sorted(Comparator.comparing(EditorQuest::title, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(EditorQuest::id, String.CASE_INSENSITIVE_ORDER)).toList();
        Map<String, EditorQuest> byId = new LinkedHashMap<>();
        ordered.forEach(quest -> byId.put(quest.id(), quest));
        Map<String, String> parentById = new LinkedHashMap<>();
        for (EditorQuest quest : ordered) {
            quest.requirements().stream().filter(byId::containsKey).sorted(String.CASE_INSENSITIVE_ORDER)
                .filter(parent -> !wouldCreateQuestTreeCycle(quest.id(), parent, parentById))
                .findFirst().ifPresent(parent -> parentById.put(quest.id(), parent));
        }
        Map<String, List<EditorQuest>> children = new LinkedHashMap<>();
        for (EditorQuest quest : ordered) {
            String parent = parentById.get(quest.id());
            if (parent != null) children.computeIfAbsent(parent, ignored -> new ArrayList<>()).add(quest);
        }
        List<WebViewTree.Node> roots = ordered.stream().filter(quest -> !parentById.containsKey(quest.id()))
            .map(quest -> questTreeNode(quest, children, byId)).toList();
        return new WebViewTree("Quest progression", roots, true, "No quests have been defined.");
    }

    private static boolean wouldCreateQuestTreeCycle(String child, String parent, Map<String, String> parentById) {
        Set<String> visited = new HashSet<>();
        String current = parent;
        while (current != null && visited.add(current)) {
            if (current.equals(child)) return true;
            current = parentById.get(current);
        }
        return false;
    }

    private static WebViewTree.Node questTreeNode(EditorQuest quest, Map<String, List<EditorQuest>> children,
                                                   Map<String, EditorQuest> byId) {
        List<WebViewTree.Node> nested = children.getOrDefault(quest.id(), List.of()).stream()
            .map(child -> questTreeNode(child, children, byId)).toList();
        String description = quest.id() + " · " + quest.objectives().size() + " objectives";
        List<String> requirements = quest.requirements().stream()
            .map(id -> byId.containsKey(id) ? byId.get(id).title() : id).toList();
        if (!requirements.isEmpty()) description += " · requires " + String.join(", ", requirements);
        List<WebViewBadge> badges = List.of(new WebViewBadge(quest.enabled() ? "Enabled" : "Disabled",
            quest.enabled() ? "good" : "default"));
        return new WebViewTree.Node(quest.id(), quest.title(), description, badges, nested,
            WebViewButton.navigate("quest-" + quest.id(), "Open", Map.of("quest", quest.id(), "list", "quests")), false);
    }

    private @NotNull WebViewButton createQuestDefinitionAction(boolean npc, String starter) {
        String title = npc ? "New character" : switch (starter) {
            case "gather-logs" -> "Gather oak logs";
            case "defend-village" -> "Defend the village";
            default -> "New quest";
        };
        String example = npc ? "The Village Carpenter" : "Help the village";
        return WebViewButton.dialog(starter.isBlank() ? "create" : "create-" + starter, title, "primary", "create",
            starter.isBlank() ? Map.of("type", npc ? "npc" : "quest") : Map.of("type", "quest", "starter", starter),
            new WebViewDialog(title, npc ? "Create character" : "Create draft",
                List.of(WebViewField.text("title", npc ? "Character name" : "Quest name", example, true, null)
                    .withValue(starter.isBlank() ? "" : title)), 1));
    }

    private @NotNull WebView questDetailView(EditorWebContext context, EditorData data, EditorQuest quest,
                                              String requestedBackList) {
        String backList = "npcs".equalsIgnoreCase(requestedBackList) ? "npcs" : "quests";
        String prefix = "quests.0.";
        List<WebViewOption> npcOptions = new ArrayList<>();
        npcOptions.add(new WebViewOption("", "None"));
        data.npcs().forEach(npc -> npcOptions.add(new WebViewOption(npc.id(), npc.name())));
        List<WebViewOption> questOptions = data.quests().stream().filter(value -> !value.id().equals(quest.id()))
            .map(value -> new WebViewOption(value.id(), value.title())).toList();
        List<WebViewOption> objectiveTypes = List.of(
            new WebViewOption("COLLECT", "Collect items"), new WebViewOption("KILL", "Defeat mobs"),
            new WebViewOption("LOCATION", "Visit a location"), new WebViewOption("NPC", "Talk to a character"),
            new WebViewOption("BIOME", "Find a biome"), new WebViewOption("ALTITUDE_ABOVE", "Go above a height"),
            new WebViewOption("ALTITUDE_BELOW", "Go below a height"), new WebViewOption("STRUCTURE", "Find a structure"),
            new WebViewOption("SLEEP", "Sleep in a bed"), new WebViewOption("INTERACT", "Interact with a mob"),
            new WebViewOption("UNDERWATER", "Go underwater"), new WebViewOption("NIGHT", "Wait for night"));
        List<WebViewOption> items = data.materials().stream().map(value -> new WebViewOption(value, minecraftLabel(value))).toList();
        List<WebViewOption> mobs = data.entityTypes().stream().map(value -> new WebViewOption(value, minecraftLabel(value))).toList();
        List<WebViewOption> npcs = data.npcs().stream().map(value -> new WebViewOption("profile:" + value.id(), value.name())).toList();
        List<WebViewField> objectiveFields = List.of(
            new WebViewField("select", "type", "What should the player do?", "COLLECT", "", true, null, objectiveTypes),
            WebViewField.suggestion("target", "Item to collect", "Search Minecraft items", items, true).visibleWhen("type", "COLLECT"),
            WebViewField.suggestion("target", "Which mob?", "Search Minecraft mobs", mobs, true).visibleWhen("type", "KILL", "INTERACT"),
            WebViewField.suggestion("target", "Which character?", "Search characters", npcs, true).visibleWhen("type", "NPC")
                .withLink(new WebViewLink("quests", "npc", "Open character", Map.of("list", "npcs"), "profile:")),
            WebViewField.text("target", "Biome", "For example: minecraft:forest", true, null).visibleWhen("type", "BIOME"),
            WebViewField.suggestion("target", "Structure", "Search structures",
                List.of("SHIPWRECK", "SHIPWRECK_BEACHED", "PILLAGER_OUTPOST", "OCEAN_RUIN_COLD", "OCEAN_RUIN_WARM",
                    "RUINED_PORTAL", "MINESHAFT", "BURIED_TREASURE").stream().map(key -> new WebViewOption(key, key)).toList(), true)
                .visibleWhen("type", "STRUCTURE"),
            WebViewField.text("target", "Height or depth in blocks", "For example: 20", true, "-?[0-9]+")
                .visibleWhen("type", "ALTITUDE_ABOVE", "ALTITUDE_BELOW", "UNDERWATER"),
            WebViewField.number("amount", "How many?", "1", "For example: 10", true, "1", null, "1").visibleWhen("type", "COLLECT", "KILL"),
            WebViewField.checkbox("consume", "Take the collected items from the player", false).visibleWhen("type", "COLLECT"),
            WebViewField.text("label", "Goal shown to players", "For example: Collect oak logs", false, null),
            WebViewField.text("world", "World", "survival", false, null).visibleWhen("type", "LOCATION"),
            WebViewField.number("x", "Location X", "0", "", false, null, null, "any").visibleWhen("type", "LOCATION"),
            WebViewField.number("y", "Location Y", "64", "", false, null, null, "any").visibleWhen("type", "LOCATION"),
            WebViewField.number("z", "Location Z", "0", "", false, null, null, "any").visibleWhen("type", "LOCATION"),
            WebViewField.number("radius", "How close the player must get (blocks)", "2", "", false, "0", null, "any").visibleWhen("type", "LOCATION")
        );
        List<WebViewField> rewardFields = List.of(
            WebViewField.suggestion("material", "Minecraft item", "Search items", data.materials().stream()
                .map(value -> new WebViewOption(value, minecraftLabel(value))).toList(), true)
                .withHelp("Choose the item players receive. Long lists are searchable."),
            WebViewField.number("amount", "How many items?", "1", "", true, "1", null, "1"),
            WebViewField.text("name", "Custom name (optional)", "For example: Explorer's Pickaxe", false, null),
            new WebViewField("lines", "lore", "Item description (one line per row)", "", "", false, null, List.of(), Map.of(), true),
            WebViewField.checkbox("unbreakable", "Never breaks", false)
        );
        List<WebViewComponent> allSections = List.of(
            new WebViewPanel("1. Tell the story", "Give your quest a name and tell players why they are doing it.", 1,
                List.of(new WebViewFields(List.of(
                    editorField("text", prefix + "title", "Quest name", quest.title()),
                    editorField("textarea", prefix + "description", "What’s happening in the story?", quest.description(), true),
                    editorField("textarea", prefix + "shortDescription", "Short note for the quest book", quest.shortDescription(), true)
                ), 1)), List.of(), ""),
            new WebViewPanel("Names above characters", 1, List.of(new WebViewFields(List.of(
                editorField("text", prefix + "startNpcName", "Name shown above the starting NPC", quest.startNpcName()),
                editorField("text", prefix + "endNpcName", "Name shown above the turn-in NPC", quest.endNpcName())
            ), 2))),
            new WebViewPanel("Extra rules", 1, List.of(new WebViewFields(List.of(
                editorField("text", prefix + "author", "Quest giver’s name", quest.author()),
                WebViewField.checkbox(prefix + "repeatable", "Players can do this quest again", quest.repeatable()),
                editorNumber(prefix + "timeLimitSeconds", "Time to finish (seconds; 0 = no limit)", quest.timeLimitSeconds(), "0", null),
                editorNumber(prefix + "restartCooldownSeconds", "Wait before the quest can be repeated (seconds)", quest.restartCooldownSeconds(), "0", null),
                editorNumber(prefix + "globalMaxCompletions", "Maximum completions by all players (0 = unlimited)", quest.globalMaxCompletions(), "0", null)
            ), 2))),
            new WebViewPanel("Requirements", 1, List.of(new WebViewFields(List.of(
                new WebViewField("multiselect", prefix + "requirements", "Required quests",
                    String.join("|", quest.requirements()), "", false, null, questOptions,
                    Map.of("size", "5"), true)
                    .withHelp("Choose quests players must finish first. Search the list and tick every required quest.")
            ), 1))),
            new WebViewPanel("2. Add goals", 1, List.of(new WebViewRepeater(prefix + "objectives", "", "Goal",
                "Add goal", objectiveFields, Map.of("type", "COLLECT", "target", "OAK_LOG", "amount", 1,
                    "consume", false, "label", "", "world", "survival", "x", 0, "y", 64, "z", 0, "radius", 2), 2, true))),
            new WebViewPanel("3. Give a reward", 1, List.of(
                new WebViewFields(List.of(editorField("textarea", prefix + "rewardText", "Reward message in the quest book", quest.rewardText(), true)), 1),
                new WebViewRepeater(prefix + "rewardItems", "", "Reward item", "Add reward item", rewardFields,
                    Map.of("material", "EMERALD", "amount", 1, "name", "", "lore", List.of(), "unbreakable", false), 2, false)
            )),
            new WebViewPanel("Dialogue", 1, List.of(new WebViewFields(List.of(
                editorLines(prefix + "dialogue.offer", "Offer", quest.dialogue().get("offer")),
                editorLines(prefix + "dialogue.idle", "Idle", quest.dialogue().get("idle")),
                editorLines(prefix + "dialogue.incomplete", "Incomplete", quest.dialogue().get("incomplete")),
                editorLines(prefix + "dialogue.objective", "Objective", quest.dialogue().get("objective")),
                editorLines(prefix + "dialogue.complete", "Complete", quest.dialogue().get("complete"))
            ), 2)))
        );
        List<WebViewComponent> sections = List.of(allSections.get(0), allSections.get(4), allSections.get(5),
            new WebViewPanel("4. Try it in Minecraft", "Choose who gives the quest, then save and talk to them in Minecraft.", 1,
                List.of(new WebViewFields(List.of(
                    editorSelect(prefix + "startNpcProfile", "Who gives the quest?", quest.startNpcProfile(), npcOptions)
                        .withHelp("Make a character in the Characters tab if you don’t have one yet.")
                        .withLink(new WebViewLink("quests", "npc", "Open character", Map.of("list", "npcs"))),
                    editorSelect(prefix + "endNpcProfile", "Who receives the completed quest?", quest.endNpcProfile(), npcOptions)
                        .withHelp("Choose the same character if players should return to the person who gave them the quest.")
                        .withLink(new WebViewLink("quests", "npc", "Open character", Map.of("list", "npcs"))),
                    WebViewField.checkbox(prefix + "enabled", "Turn this quest on in Minecraft", quest.enabled())
                        .withHelp("Leave this off if you’re still working on the quest.")
                ), 2)), List.of(), ""),
            new WebViewAdvanced("Advanced quest options", List.of(allSections.get(1), allSections.get(2),
                allSections.get(3), allSections.get(6), new WebViewFields(List.of(
                    new WebViewField("lines", prefix + "rewardCommands", "Console reward commands (one per line)",
                        String.join("\n", quest.rewardCommands()), "", false, null, List.of(), Map.of(), true)), 1))));
        WebViewButton save = new WebViewButton("request", "save", "Save quest", "primary", "data", "PUT",
            Map.of("recordType", "quest", "recordId", quest.id(), "recordRevision", editorRecordRevision(quest)),
            Map.of(), null, Map.of());
        WebViewButton delete = new WebViewButton("request", "delete", "Delete quest", "danger", "delete", "POST",
            Map.of("type", "quest", "id", quest.id()), Map.of(), null, Map.of("query", Map.of("list", backList)),
            "Delete quest '" + quest.id() + "'?");
        WebViewForm form = new WebViewForm("quest-editor", List.of(), sections, context.writable() ? List.of(save) : List.of(), 1, "", true, "");
        return new WebView("quests", quest.title(), "", context.writable(), List.of(
            new WebViewSubview("", WebViewButton.navigate("back", "npcs".equals(backList) ? "Back to characters" : "Back to quests", Map.of("list", backList))),
            form,
            new WebViewAdvanced("Quest ID and removal", context.writable()
                ? List.of(new WebViewPanel("Manage quest", 1, List.of(new WebViewNotice("Quest ID: " + quest.id())), List.of(delete), ""))
                : List.of(new WebViewNotice("Quest ID: " + quest.id())))),
            new EditorData("quests", List.of(quest), List.of(), List.of(), List.of()))
            .withSidebarItems(questSidebarItems(backList));
    }

    private @NotNull WebView npcDetailView(EditorWebContext context, EditorData data, EditorNpc npc) {
        String prefix = "npcs.0.";
        List<WebViewOption> entityOptions = data.entityTypes().stream()
            .map(value -> new WebViewOption(value, minecraftLabel(value))).toList();
        List<WebViewOption> biomeOptions = RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME).keyStream().sorted()
            .map(key -> new WebViewOption(key.toString(), key.getKey().replace('_', ' '))).toList();
        List<WebViewField> fields = List.of(
            editorField("text", prefix + "name", "Name players see", npc.name()),
            new WebViewField("select", prefix + "entityType", "Minecraft creature", npc.entityType(), "", true, null, entityOptions)
                .withHelp("Choose what this NPC looks like. Search the list to find a creature."),
            WebViewField.checkbox(prefix + "ai", "Can walk around", npc.ai())
                .withHelp("Turn this off to keep the NPC standing still."),
            WebViewField.suggestion(prefix + "world", "World where this NPC can appear", "Search loaded worlds",
                Bukkit.getWorlds().stream().map(world -> new WebViewOption(world.getName(), world.getName())).toList(), false)
                .withHelp("Enter the world name as it appears on the server."),
            editorNumber(prefix + "minimumLevel", "Minimum player level to see this NPC", npc.minimumLevel(), "0", null),
            editorNumber(prefix + "dailyChance", "Chance to appear each day (0–1)", npc.dailyChance(), "For example: 0.25", "0.01")
                .withHelp("0.25 means a 25% chance. Use 1 for certain and 0 for never."),
            editorNumber(prefix + "minDistance", "Closest distance from a player (blocks)", npc.minDistance(), "", null),
            editorNumber(prefix + "maxDistance", "Farthest distance from a player (blocks)", npc.maxDistance(), "", null),
            editorNumber(prefix + "uniquenessRadius", "Keep this far from other NPCs (blocks)", npc.uniquenessRadius(), "", null),
            editorNumber(prefix + "despawnRadius", "Remove NPC when players are farther than this (blocks)", npc.despawnRadius(), "", null),
            editorNumber(prefix + "timeFrom", "Earliest world time (ticks)", npc.timeFrom(), "0", null)
                .withHelp("Minecraft's day runs from 0 to 24,000 ticks. 0 is sunrise."),
            editorNumber(prefix + "timeUntil", "Latest world time (ticks)", npc.timeUntil(), "24000", null)
                .withHelp("Use 24,000 to allow this NPC at any time of day."),
            editorNumber(prefix + "lifetimeSeconds", "How long this NPC stays (seconds; 0 = no limit)", npc.lifetimeSeconds(), "0", null),
            new WebViewField("multiselect", prefix + "biomes", "Biomes where this NPC can appear",
                String.join("|", npc.biomes()), "", false, null, biomeOptions, Map.of(), true)
                .withHelp("Tick the biomes where this NPC may appear. Leave all unchecked to allow every biome."),
            editorLines(prefix + "idleDialogue", "What can this character say?", npc.idleDialogue())
                .withHelp("Add one short sentence per line. The NPC can choose any of these while idle.")
        );
        List<WebViewItem> linkedQuests = new ArrayList<>();
        for (EditorQuest quest : data.quests()) {
            if (npc.id().equals(quest.startNpcProfile()) || npc.id().equals(quest.endNpcProfile())) {
                linkedQuests.add(new WebViewItem(quest.id(), quest.title(), quest.id(), List.of(),
                    WebViewButton.navigate("open-" + quest.id(), "Open", Map.of("quest", quest.id(), "list", "npcs"))));
            }
        }
        WebViewForm form = new WebViewForm("npc-editor", List.of(), List.of(
            new WebViewPanel("Meet your character", 1, List.of(new WebViewFields(fields.subList(0, 4), 2),
                new WebViewFields(List.of(fields.getLast()), 1))),
            new WebViewAdvanced("Where and when they appear", List.of(new WebViewFields(fields.subList(4, fields.size() - 1), 2)))
        ), context.writable() ? List.of(
            new WebViewButton("request", "save", "Save character", "primary", "data", "PUT",
                Map.of("recordType", "npc", "recordId", npc.id(), "recordRevision", editorRecordRevision(npc)),
                Map.of(), null, Map.of())
        ) : List.of(), 2, "", true, "");
        WebViewButton delete = new WebViewButton("request", "delete", "Delete character", "danger", "delete", "POST",
            Map.of("type", "npc", "id", npc.id()), Map.of(), null, Map.of("query", Map.of("list", "npcs")),
            "Delete NPC profile '" + npc.id() + "'?");
        List<WebViewComponent> components = List.of(
            new WebViewSubview("", WebViewButton.navigate("back", "Back to characters", Map.of("list", "npcs"))),
            form,
            new WebViewPanel("Quests with this character", 1, List.of(new WebViewList("", linkedQuests,
                false, "Search quests", "This character isn’t part of a quest yet."))),
            new WebViewAdvanced("Character ID and removal", context.writable()
                ? List.of(new WebViewPanel("Manage character", 1, List.of(new WebViewNotice("Character ID: " + npc.id())), List.of(delete), ""))
                : List.of(new WebViewNotice("Character ID: " + npc.id())))
        );
        return new WebView("quests", npc.name(), "", context.writable(), components,
            new EditorData("quests", List.of(), List.of(npc), List.of(), List.of()))
            .withSidebarItems(questSidebarItems("npcs"));
    }

    private static int indexOfQuest(List<EditorQuest> quests, String id) {
        for (int index = 0; index < quests.size(); index++) if (quests.get(index).id().equals(id)) return index;
        return -1;
    }

    private static int indexOfNpc(List<EditorNpc> npcs, String id) {
        for (int index = 0; index < npcs.size(); index++) if (npcs.get(index).id().equals(id)) return index;
        return -1;
    }

    private static WebViewField editorField(String type, String path, String label, String value) {
        return editorField(type, path, label, value, false);
    }

    private static WebViewField editorField(String type, String path, String label, String value, boolean wide) {
        return new WebViewField(type, path, label, Objects.toString(value, ""), "", false, null, List.of(), Map.of(), wide);
    }

    private static WebViewField editorNumber(String path, String label, Number value, String placeholder, String step) {
        return WebViewField.number(path, label, String.valueOf(value), placeholder, false, "0", null,
            step == null ? "1" : step);
    }

    private static WebViewField editorSelect(String path, String label, String value, List<WebViewOption> options) {
        return new WebViewField("select", path, label, Objects.toString(value, ""), "", false, null, options);
    }

    private static WebViewField editorLines(String path, String label, List<String> values) {
        return new WebViewField("lines", path, label, values == null ? "" : String.join("\n", values), "", false,
            null, List.of(), Map.of(), true);
    }

    private static String editorRecordRevision(Object record) {
        return UUID.nameUUIDFromBytes(EDITOR_GSON.toJson(record).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    private String saveEditorRequest(String json) throws IOException {
        EditorData data;
        com.google.gson.JsonObject request;
        try {
            request = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
            data = EDITOR_GSON.fromJson(request, EditorData.class);
        } catch (RuntimeException ex) { throw new IllegalArgumentException("Invalid editor data", ex); }
        if (!request.has("recordType")) return saveStructuredEditor(data, "", "", false);
        String type = request.get("recordType").getAsString();
        if (!Set.of("quest", "npc").contains(type)) throw new IllegalArgumentException("Choose a quest or NPC to save.");
        String id = requireEditorId(request.get("recordId").getAsString(), type);
        EditorData latest = editorData();
        Object current = "quest".equals(type) ? latest.quests().stream().filter(q -> q.id().equals(id)).findFirst().orElse(null)
            : latest.npcs().stream().filter(n -> n.id().equals(id)).findFirst().orElse(null);
        if (current == null || !editorRecordRevision(current).equals(request.get("recordRevision").getAsString()))
            throw new IllegalArgumentException("This record changed elsewhere. Reload it before saving.");
        return saveStructuredEditor(data, type, id, false);
    }

    private String saveStructuredEditor(EditorData data, String recordType, String recordId, boolean delete) throws IOException {
        if (data == null || data.quests() == null || data.npcs() == null) throw new IllegalArgumentException("Quest and NPC lists are required");
        boolean bulk = recordType.isEmpty();
        boolean writeQuests = bulk || "quest".equals(recordType);
        boolean writeNpcs = bulk || "npc".equals(recordType);
        if (!writeQuests && !writeNpcs) throw new IllegalArgumentException("Choose a quest or NPC.");

        Map<String, QuestNpcProfile> newProfiles = new LinkedHashMap<>(bulk ? Map.of() : npcProfiles);
        if (!bulk && writeNpcs) newProfiles.remove(recordId);
        for (EditorNpc value : data.npcs()) {
            if (!bulk && (!writeNpcs || delete || !recordId.equals(value.id()))) continue;
            String id = requireEditorId(value.id(), "NPC");
            if (newProfiles.containsKey(id)) throw new IllegalArgumentException("Duplicate NPC ID: " + id);
            EntityType entityType;
            try { entityType = EntityType.valueOf(value.entityType()); }
            catch (RuntimeException ex) { throw new IllegalArgumentException("Invalid entity type for " + id); }
            if (!entityType.isAlive()) throw new IllegalArgumentException("NPC entity must be living: " + id);
            QuestNpcProfile profile = new QuestNpcProfile(id, required(value.name(), "NPC name", id));
            profile.entityType(entityType); profile.ai(value.ai()); profile.world(required(value.world(), "world", id));
            profile.minDistance(value.minDistance()); profile.maxDistance(value.maxDistance());
            profile.uniquenessRadius(value.uniquenessRadius()); profile.despawnRadius(value.despawnRadius());
            profile.minimumLevel(value.minimumLevel()); profile.timeFrom(value.timeFrom()); profile.timeUntil(value.timeUntil());
            profile.dailyChance(value.dailyChance()); profile.lifetimeSeconds(value.lifetimeSeconds());
            if (value.biomes() != null) profile.biomes().addAll(value.biomes().stream().filter(Objects::nonNull).map(String::trim).filter(entry -> !entry.isEmpty()).toList());
            if (value.idleDialogue() != null) profile.idleDialogue().addAll(value.idleDialogue().stream().filter(Objects::nonNull).map(String::trim).filter(entry -> !entry.isEmpty()).toList());
            QuestNpcProfile existing = npcProfiles.get(id);
            if (existing != null) {
                profile.spawnedEntity(existing.spawnedEntity());
                profile.spawnedAt(existing.spawnedAt());
                if (existing.hasAnchor()) {
                    profile.anchor(existing.anchorWorld(), existing.anchorX(), existing.anchorY(), existing.anchorZ(), existing.anchorPeriod());
                    profile.anchorInteracted(existing.anchorInteracted());
                }
            }
            newProfiles.put(id, profile);
        }

        Map<String, QuestDefinition> newQuests = new LinkedHashMap<>(bulk ? Map.of() : quests);
        if (!bulk && writeQuests) newQuests.remove(recordId);
        for (EditorQuest value : data.quests()) {
            if (!bulk && (!writeQuests || delete || !recordId.equals(value.id()))) continue;
            String id = requireEditorId(value.id(), "Quest");
            if (newQuests.containsKey(id)) throw new IllegalArgumentException("Duplicate quest ID: " + id);
            QuestDefinition quest = new QuestDefinition(id, required(value.title(), "title", id));
            quest.author(required(value.author(), "author", id)); quest.description(required(value.description(), "story", id));
            quest.shortDescription(value.shortDescription() == null || value.shortDescription().isBlank()
                ? quest.description() : value.shortDescription().trim());
            quest.rewardText(required(value.rewardText(), "reward description", id)); quest.enabled(value.enabled()); quest.repeatable(value.repeatable());
            quest.timeLimitSeconds(value.timeLimitSeconds()); quest.restartCooldownSeconds(value.restartCooldownSeconds());
            quest.globalMaxCompletions(value.globalMaxCompletions());
            quest.startNpcProfile(optionalProfile(value.startNpcProfile(), newProfiles, id));
            quest.endNpcProfile(optionalProfile(value.endNpcProfile(), newProfiles, id));
            quest.startNpcName(required(value.startNpcName(), "start NPC name", id)); quest.endNpcName(required(value.endNpcName(), "end NPC name", id));
            QuestDefinition existing = quests.get(id);
            if (existing != null) { quest.startNpc(existing.startNpc()); quest.endNpc(existing.endNpc()); }
            quest.dialogue().clear();
            if (value.dialogue() != null) value.dialogue().forEach((state, lines) -> quest.dialogue(state).addAll(
                lines == null ? List.of() : lines.stream().filter(Objects::nonNull).map(String::trim).filter(line -> !line.isEmpty()).toList()));
            if (value.requirements() != null) quest.requirements().addAll(value.requirements().stream().filter(Objects::nonNull).map(String::trim).filter(entry -> !entry.isEmpty()).toList());
            if (value.objectives() != null) for (EditorObjective objective : value.objectives()) {
                QuestObjective.Type type;
                try { type = QuestObjective.Type.valueOf(objective.type()); }
                catch (RuntimeException ex) { throw new IllegalArgumentException("Invalid objective type in " + id); }
                String target = Objects.toString(objective.target(), "");
                switch (type) {
                    case COLLECT -> {
                        Material material = Material.matchMaterial(target);
                        if (material == null || !material.isItem()) throw new IllegalArgumentException("Invalid collection material in " + id);
                        target = material.name();
                    }
                    case KILL -> {
                        try { if (!"HOSTILE".equals(target) && !EntityType.valueOf(target).isAlive()) throw new IllegalArgumentException(); }
                        catch (RuntimeException ex) { throw new IllegalArgumentException("Choose a mob for " + id + "."); }
                    }
                    case NPC -> {
                        if (target.startsWith("profile:")) {
                            if (!newProfiles.containsKey(target.substring(8)))
                                throw new IllegalArgumentException("Choose an existing character for " + id + ".");
                        } else {
                            try { UUID.fromString(target); }
                            catch (IllegalArgumentException ex) {
                                throw new IllegalArgumentException("Choose a character for " + id + ".");
                            }
                        }
                    }
                    case BIOME -> { if (target.isBlank()) throw new IllegalArgumentException("Missing biome target in " + id); }
                    case ALTITUDE_ABOVE, ALTITUDE_BELOW, UNDERWATER -> {
                        try { Double.parseDouble(target); }
                        catch (NumberFormatException ex) { throw new IllegalArgumentException("Invalid altitude target in " + id); }
                    }
                    case STRUCTURE -> {
                        if (!Set.of("SHIPWRECK", "SHIPWRECK_BEACHED", "PILLAGER_OUTPOST", "OCEAN_RUIN_COLD", "OCEAN_RUIN_WARM",
                            "RUINED_PORTAL", "MINESHAFT", "BURIED_TREASURE").contains(target))
                            throw new IllegalArgumentException("Invalid structure target in " + id);
                    }
                    case INTERACT -> {
                        try { if (!EntityType.valueOf(target).isAlive()) throw new IllegalArgumentException(); }
                        catch (RuntimeException ex) { throw new IllegalArgumentException("Invalid interaction entity in " + id); }
                    }
                    case SLEEP, NIGHT -> target = "";
                    case LOCATION -> target = "";
                }
                quest.objectives().add(new QuestObjective(type, target, objective.amount(), objective.consume(),
                    objective.label(), objective.world(), objective.x(), objective.y(), objective.z(), objective.radius()));
            }
            if (value.rewardItems() != null) for (EditorReward reward : value.rewardItems()) {
                Material material = Material.matchMaterial(Objects.toString(reward.material(), ""));
                if (material == null || !material.isItem()) throw new IllegalArgumentException("Invalid reward material in " + id);
                quest.rewardItems().add(new QuestRewardItem(material, reward.amount(), reward.name(), reward.lore(), reward.unbreakable()));
            }
            if (value.rewardCommands() != null) quest.rewardCommands().addAll(value.rewardCommands().stream().filter(Objects::nonNull).map(String::trim).filter(command -> !command.isEmpty()).toList());
            newQuests.put(id, quest);
        }
        if (!bulk && !delete && (writeQuests ? !newQuests.containsKey(recordId) : !newProfiles.containsKey(recordId)))
            throw new IllegalArgumentException("The editor did not submit the selected record.");
        for (QuestDefinition quest : newQuests.values()) {
            if (bulk || (writeQuests && recordId.equals(quest.id()))) {
                for (String required : quest.requirements()) if (!newQuests.containsKey(required))
                    throw new IllegalArgumentException("Quest " + quest.id() + " requires unknown quest " + required);
            } else if (delete && writeQuests && quest.requirements().contains(recordId)) {
                throw new IllegalArgumentException("Remove this quest from “" + quest.title() + "” before deleting it.");
            } else if (delete && writeNpcs && (recordId.equals(quest.startNpcProfile()) || recordId.equals(quest.endNpcProfile())
                    || quest.objectives().stream().anyMatch(objective -> ("profile:" + recordId).equals(objective.target())))) {
                throw new IllegalArgumentException("Remove this NPC from “" + quest.title() + "” before deleting it.");
            }
        }

        if (writeQuests) {
            File temp = File.createTempFile("quests-", ".yml", questFile.getParentFile());
            try {
                QuestDefinitionStore.save(temp, newQuests);
                replaceEditorFile(temp, questFile);
            } finally { Files.deleteIfExists(temp.toPath()); }
        }
        if (writeNpcs) {
            File temp = File.createTempFile("npcs-", ".yml", npcFile.getParentFile());
            try {
                QuestNpcProfileStore.save(temp, newProfiles);
                replaceEditorFile(temp, npcFile);
            } finally { Files.deleteIfExists(temp.toPath()); }
        }
        for (QuestNpcProfile existing : npcProfiles.values()) if (!newProfiles.containsKey(existing.id())) removeProfileEntities(existing);
        quests.clear(); quests.putAll(newQuests); npcProfiles.clear(); npcProfiles.putAll(newProfiles); registerMarkers();
        return bulk ? "Saved " + quests.size() + " quests and " + npcProfiles.size() + " NPC profiles" :
            (delete ? "Removed " : "Saved ") + (writeQuests ? "quest." : "NPC.");
    }

    private static void replaceEditorFile(File temp, File destination) throws IOException {
        if (destination.exists()) Files.copy(destination.toPath(), destination.toPath().resolveSibling(destination.getName() + ".bak"),
            StandardCopyOption.REPLACE_EXISTING);
        Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    private String requireEditorId(String raw, String type) {
        String id = normalizeId(raw);
        if (raw == null || !id.equals(raw) || id.isBlank()) throw new IllegalArgumentException(type + " ID must use lowercase letters, numbers, hyphens or underscores: " + raw);
        return id;
    }

    private String required(String value, String field, String id) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing " + field + " for " + id);
        return value.trim();
    }

    private @Nullable String optionalProfile(@Nullable String profile, Map<String, QuestNpcProfile> profiles, String questId) {
        if (profile == null || profile.isBlank()) return null;
        if (!profiles.containsKey(profile)) throw new IllegalArgumentException("Quest " + questId + " references unknown NPC " + profile);
        return profile;
    }

    private record EditorData(String kind, List<EditorQuest> quests, List<EditorNpc> npcs, List<String> materials, List<String> entityTypes) { }
    private record EditorQuest(String id, String title, String author, String description, String shortDescription, String rewardText, boolean enabled,
        boolean repeatable, long timeLimitSeconds, long restartCooldownSeconds, int globalMaxCompletions,
        @Nullable String startNpcProfile, @Nullable String endNpcProfile, String startNpcName, String endNpcName,
        Map<String, List<String>> dialogue, List<String> requirements, List<EditorObjective> objectives,
        List<EditorReward> rewardItems, List<String> rewardCommands) { }
    private record EditorObjective(String type, String target, int amount, boolean consume, String label, @Nullable String world,
        double x, double y, double z, double radius) { }
    private record EditorReward(String material, int amount, String name, List<String> lore, boolean unbreakable) { }
    private record EditorNpc(String id, String name, String entityType, boolean ai, String world, int minDistance, int maxDistance,
        int uniquenessRadius, int despawnRadius, int minimumLevel, long timeFrom, long timeUntil, double dailyChance, long lifetimeSeconds,
        List<String> biomes, List<String> idleDialogue) { }

    private <T> T onServerThread(Callable<T> task) throws Exception {
        if (Bukkit.isPrimaryThread()) return task.call();
        return Bukkit.getScheduler().callSyncMethod(STEMCraft.getPlugin(), task).get(10, TimeUnit.SECONDS);
    }


    private void cancelCommand(CommandContext ctx) {
        if (!ctx.isPlayer()) { ctx.error("This command is player-only."); return; }
        QuestDefinition quest = quest(ctx.getArg(1), ctx);
        if (quest == null) return;
        if (progress(ctx.asPlayer(), quest.id()) == null) { ctx.error("That quest is not active."); return; }
        if (cancelQuest(ctx.asPlayer().getUniqueId(), quest.id())) {
            removeQuestBooks(ctx.asPlayer(), quest.id());
            questMessage(ctx.asPlayer(), "abandoned", "<yellow>Quest {quest} abandoned.</yellow>",
                "quest", renderQuestText(quest, quest.title()));
            refreshMarkers(ctx.asPlayer());
        } else ctx.error("That quest is not active.");
    }

    private void cancelAllCommand(CommandContext ctx) {
        if (!ctx.isPlayer()) { ctx.error("This command is player-only."); return; }
        Player player = ctx.asPlayer();
        List<String> questIds = new ArrayList<>(activeFor(player).keySet());
        if (questIds.isEmpty()) { ctx.error("You do not have any active quests to abandon."); return; }
        if (!"confirm".equalsIgnoreCase(ctx.getArg(1, ""))) {
            questMessage(player, "abandon-all-warning", "<yellow>This will abandon all {count} active quests.</yellow>",
                "count", questIds.size());
            player.sendMessage(Component.text("Quest progress will be lost. Confirm with /quest abandon-all confirm ", NamedTextColor.RED)
                .append(button("[Abandon all quests]", ChatMenuStyle.ACTION_DELETE,
                    "/quest abandon-all confirm", "Confirm abandoning every active quest")));
            return;
        }
        int abandoned = 0;
        for (String questId : questIds) {
            if (!cancelQuest(player.getUniqueId(), questId)) continue;
            removeQuestBooks(player, questId);
            abandoned++;
        }
        refreshMarkers(player);
        questMessage(player, abandoned == 1 ? "abandoned-all-one" : "abandoned-all-many",
            abandoned == 1 ? "<yellow>Abandoned {count} active quest.</yellow>" : "<yellow>Abandoned {count} active quests.</yellow>",
            "count", abandoned);
    }

    private void trackCommand(CommandContext ctx) {
        if (!ctx.isPlayer()) { ctx.error("This command is player-only."); return; }
        Player player = ctx.asPlayer();
        String requested = ctx.getArg(1);
        if (requested == null) {
            String tracked = trackedQuests.get(player.getUniqueId());
            if (isAutoTracking(player.getUniqueId())) {
                if (tracked == null) questMessage(player, "tracking-auto-empty", "<yellow>Quest tracking mode: automatic. No quest is currently active.</yellow>");
                else {
                    QuestDefinition quest = quests.get(tracked);
                    questMessage(player, "tracking-auto", "<yellow>Quest tracking mode: automatic. Tracking {quest}.</yellow>",
                        "quest", quest == null ? tracked : renderQuestText(quest, quest.title()));
                }
            } else if (tracked != null) {
                QuestDefinition quest = quests.get(tracked);
                questMessage(player, "tracking-specific", "<yellow>Quest tracking mode: specific. Tracking {quest}.</yellow>",
                    "quest", quest == null ? tracked : renderQuestText(quest, quest.title()));
            } else questMessage(player, "tracking-off-status", "<yellow>Quest tracking mode: off.</yellow>");
            return;
        }
        if ("auto".equalsIgnoreCase(requested)) {
            setAutoTracking(player.getUniqueId(), true);
            updateAutomaticTracking(player);
            questMessage(player, "tracking-auto-enabled", "<yellow>Quest automatic tracking enabled.</yellow>");
            return;
        }
        if ("off".equalsIgnoreCase(requested)) {
            setAutoTracking(player.getUniqueId(), false);
            stopTracking(player.getUniqueId());
            questMessage(player, "tracking-off", "<yellow>Quest tracking turned off.</yellow>");
            return;
        }
        QuestDefinition quest = quest(requested, ctx);
        if (quest == null) return;
        if (progress(player, quest.id()) == null) { ctx.error("That quest is not active."); return; }
        if (!hasOwnedQuestBook(player, quest.id())) { ctx.error("Carry that quest book in your inventory to track it."); return; }
        setAutoTracking(player.getUniqueId(), false);
        trackQuest(player, quest.id());
        questMessage(player, "tracking-quest", "<yellow>Tracking quest {quest}.</yellow>",
            "quest", renderQuestText(quest, quest.title()));
    }

    private void setAutoTracking(UUID playerId, boolean enabled) {
        trackingPreferencePlayers.add(playerId);
        if (enabled) autoTrackPlayers.add(playerId);
        else {
            autoTrackPlayers.remove(playerId);
            autoTrackActivityQuests.remove(playerId);
            autoTrackActivityUntil.remove(playerId);
        }
        api.database().update("INSERT OR REPLACE INTO quest_tracking_preferences(player_uuid,auto_enabled) VALUES(?,?)", statement -> {
            statement.setString(1, playerId.toString()); statement.setInt(2, enabled ? 1 : 0);
        });
    }

    private boolean isAutoTracking(UUID playerId) {
        return autoTrackingEnabled(trackingPreferencePlayers.contains(playerId), autoTrackPlayers.contains(playerId));
    }

    static boolean autoTrackingEnabled(boolean preferenceExists, boolean preferenceEnabled) {
        return !preferenceExists || preferenceEnabled;
    }

    private void trackQuest(Player player, String questId) {
        if (questId.equals(trackedQuests.get(player.getUniqueId()))) {
            updateQuestTracking(player);
            return;
        }
        trackedQuests.put(player.getUniqueId(), questId);
        api.database().update("INSERT OR REPLACE INTO quest_tracking(player_uuid,quest_id) VALUES(?,?)", statement -> {
            statement.setString(1, player.getUniqueId().toString()); statement.setString(2, questId);
        });
        updateQuestTracking(player);
    }

    private void trackMostRecentQuest(UUID playerId) {
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) { stopTracking(playerId); return; }
        String questId = active.getOrDefault(playerId, Map.of()).keySet().stream()
            .filter(id -> hasOwnedQuestBook(player, id))
            .max(Comparator.comparingLong(id -> attemptStarted.getOrDefault(playerId, Map.of()).getOrDefault(id, 0L)))
            .orElse(null);
        if (questId == null) {
            stopTracking(playerId);
            return;
        }
        trackQuest(player, questId);
    }

    private void stopTracking(UUID playerId) {
        trackedQuests.remove(playerId);
        api.database().update("DELETE FROM quest_tracking WHERE player_uuid=?", statement -> statement.setString(1, playerId.toString()));
        BossBar bar = trackingBossBars.remove(playerId);
        Player player = Bukkit.getPlayer(playerId);
        if (bar != null && player != null) player.hideBossBar(bar);
    }

    private void adminCommand(CommandContext ctx) {
        if (!ctx.hasPermission(PERMISSION_ADMIN)) { ctx.error("COMMAND_NO_PERMISSION"); return; }
        String action = ctx.getArgLower(1);
        if (action == null) { showAdminMenu(ctx); return; }
        switch (action) {
            case "create" -> adminCreate(ctx);
            case "edit" -> adminEdit(ctx);
            case "delete" -> adminDelete(ctx);
            case "npcs" -> showNpcProfiles(ctx);
            case "npc" -> adminNpc(ctx);
            case "npc-spawned" -> showSpawnedNpcs(ctx);
            case "player" -> showPlayerQuestState(ctx);
            case "reload" -> { reloadDefinitions(); registerMarkers(); ctx.success("Quest definitions reloaded."); }
            default -> showAdminMenu(ctx);
        }
    }

    private void showAdminMenu(CommandContext ctx) {
        List<QuestDefinition> values = new ArrayList<>(quests.values());
        int page = ChatMenuUtil.getPageFromArgs(ctx.args(), 1, 1);
        Component title = ChatMenuUtil.text("Quest administration", ChatMenuStyle.TITLE);
        if (ctx.getSender() instanceof Player) title = title.append(Component.space())
            .append(suggestButton("[Create]", ChatMenuStyle.ACTION_CREATE,
                "/quest admin create new-quest New Quest", "Create a quest"));
        ChatMenuUtil.render(ctx.getSender(), title,
            "quest admin", page, values.size(), (start, count, interactive) -> {
                List<Component> lines = new ArrayList<>();
                if (interactive) lines.add(button("[NPC profiles]", ChatMenuStyle.ACTION_VIEW, "/quest admin npcs", "Manage conditional NPCs")
                    .append(Component.space()).append(button("[Spawned NPCs]", ChatMenuStyle.ACTION_VIEW,
                        "/quest admin npc-spawned", "Inspect spawned quest NPCs"))
                    .append(Component.space()).append(button("[Web editor]", ChatMenuStyle.ACTION_VIEW,
                        "/editor", "Open the shared STEMCraft editor"))
                    .append(Component.space()).append(button("[Reload]", ChatMenuStyle.ACTION_WARNING,
                        "/quest admin reload", "Reload quests.yml")));
                for (QuestDefinition quest : values.subList(start, start + count)) {
                    Component line = ChatMenuUtil.text(quest.title(), ChatMenuStyle.VALUE)
                        .append(ChatMenuUtil.text(" (" + quest.id() + ") — ", ChatMenuStyle.MUTED))
                        .append(ChatMenuUtil.text(quest.enabled() ? "enabled" : "disabled",
                            quest.enabled() ? ChatMenuStyle.ACTION_ADD : ChatMenuStyle.DISABLED));
                    if (interactive) line = line.append(Component.space()).append(button("[Edit]", ChatMenuStyle.ACTION_EDIT,
                        "/quest admin edit " + quest.id(), "Open quest editor"));
                    lines.add(line);
                }
                return lines;
            }, "No quests are configured.");
    }

    private void adminCreate(CommandContext ctx) {
        if (ctx.numArgs() < 4) { ctx.error("Usage: /quest admin create <id> <title...>"); return; }
        String id = normalizeId(ctx.getArg(2));
        if (id.isBlank() || quests.containsKey(id)) { ctx.error("That quest ID is invalid or already exists."); return; }
        QuestDefinition quest = new QuestDefinition(id, join(ctx.args(), 3));
        quests.put(id, quest);
        saveDefinitions();
        ctx.success("Created quest {quest}.", "quest", id);
        showQuest(ctx, id);
    }

    private void adminEdit(CommandContext ctx) {
        QuestDefinition quest = quest(ctx.getArg(2), ctx);
        if (quest == null) return;
        String field = ctx.getArgLower(3);
        if (field == null) { showEditMenu(ctx, quest); return; }
        boolean changed = switch (field) {
            case "title" -> setText(ctx, quest::title, 4);
            case "author" -> setText(ctx, quest::author, 4);
            case "description" -> setText(ctx, quest::description, 4);
            case "shortdescription" -> setText(ctx, quest::shortDescription, 4);
            case "rewardtext" -> setText(ctx, quest::rewardText, 4);
            case "startname" -> setNpcName(ctx, quest, true);
            case "endname" -> setNpcName(ctx, quest, false);
            case "startprofile" -> setProfile(ctx, quest, true);
            case "endprofile" -> setProfile(ctx, quest, false);
            case "enabled" -> setBoolean(ctx, quest::enabled, 4);
            case "repeatable" -> setBoolean(ctx, quest::repeatable, 4);
            case "timelimit" -> setNonNegativeLong(ctx, quest::timeLimitSeconds, 4);
            case "cooldown" -> setNonNegativeLong(ctx, quest::restartCooldownSeconds, 4);
            case "globalmax" -> setNonNegativeInt(ctx, quest::globalMaxCompletions, 4);
            case "startnpc" -> bindNpc(ctx, quest, true);
            case "endnpc" -> bindNpc(ctx, quest, false);
            case "require" -> editRequirement(ctx, quest);
            case "reward" -> editReward(ctx, quest);
            case "rewarditem" -> editRewardItem(ctx, quest);
            case "objective" -> editObjective(ctx, quest);
            case "spawnnpc" -> spawnNpc(ctx, quest);
            case "dialogue" -> editDialogue(ctx, quest);
            default -> false;
        };
        if (!changed) {
            ctx.error("Unknown or invalid edit. Open /quest admin edit {quest} for examples.", "quest", quest.id());
            return;
        }
        saveDefinitions();
        registerMarkers();
        ctx.success("Quest {quest} updated.", "quest", quest.id());
        showEditMenu(ctx, quest);
    }

    private void showEditMenu(CommandContext ctx, QuestDefinition quest) {
        String base = "/quest admin edit " + quest.id() + " ";
        ctx.getSender().sendMessage(ChatMenuUtil.text("Quest editor", ChatMenuStyle.TITLE));
        ctx.getSender().sendMessage(ChatMenuUtil.text(quest.title(), ChatMenuStyle.VALUE)
            .append(ChatMenuUtil.text("  " + quest.id(), ChatMenuStyle.MUTED)));
        ctx.getSender().sendMessage(editField("Title", quest.title(), base + "title "));
        ctx.getSender().sendMessage(editField("Author", quest.author(), base + "author "));
        ctx.getSender().sendMessage(editField("Description", quest.description(), base + "description "));
        ctx.getSender().sendMessage(editField("Tooltip summary", quest.shortDescription(), base + "shortdescription "));
        ctx.getSender().sendMessage(editField("Reward shown", quest.rewardText(), base + "rewardtext "));
        ctx.getSender().sendMessage(editField("Start NPC name", quest.startNpcName(), base + "startname "));
        ctx.getSender().sendMessage(editField("End NPC name", quest.endNpcName(), base + "endname "));
        ctx.getSender().sendMessage(ChatMenuUtil.text("Enabled: ", ChatMenuStyle.KEY)
            .append(toggle(quest.enabled(), base + "enabled " + !quest.enabled()))
            .append(ChatMenuUtil.text("   Repeatable: ", ChatMenuStyle.KEY))
            .append(toggle(quest.repeatable(), base + "repeatable " + !quest.repeatable())));
        ctx.getSender().sendMessage(suggestButton("[time limit " + quest.timeLimitSeconds() + "s]", base + "timelimit ", "Seconds; 0 disables")
            .append(Component.space()).append(suggestButton("[restart cooldown " + quest.restartCooldownSeconds() + "s]", base + "cooldown ", "Seconds after completion or failure"))
            .append(Component.space()).append(suggestButton("[global max " + quest.globalMaxCompletions() + "]", base + "globalmax ", "0 means unlimited")));

        ctx.getSender().sendMessage(ChatMenuUtil.text("NPCs  ", ChatMenuStyle.KEY)
            .append(button("[Bind start]", base + "startnpc", "Look at a living entity first"))
            .append(Component.space()).append(button("[Bind end]", base + "endnpc", "The ! appears here when ready"))
            .append(Component.space()).append(button("[Spawn start]", base + "spawnnpc start 0", "Spawn and bind a fixed villager"))
            .append(Component.space()).append(button("[Spawn end]", base + "spawnnpc end 0", "Spawn and bind a fixed villager")));
        ctx.getSender().sendMessage(suggestButton("[Link start profile]", base + "startprofile ", "Enter an NPC profile ID")
            .append(Component.space()).append(suggestButton("[Link end profile]", base + "endprofile ", "Enter an NPC profile ID")));

        ctx.getSender().sendMessage(ChatMenuUtil.text("Objectives", ChatMenuStyle.KEY));
        if (quest.objectives().isEmpty()) ctx.getSender().sendMessage(ChatMenuUtil.text("  None yet", ChatMenuStyle.DISABLED));
        for (int i = 0; i < quest.objectives().size(); i++) {
            QuestObjective objective = quest.objectives().get(i);
            ctx.getSender().sendMessage(ChatMenuUtil.text("  " + (i + 1) + ". " + objective.label(), ChatMenuStyle.VALUE)
                .append(Component.space()).append(button("[Remove]", ChatMenuStyle.ACTION_DELETE,
                    base + "objective remove " + (i + 1), "Remove objective")));
        }
        ctx.getSender().sendMessage(suggestButton("[Collect]", ChatMenuStyle.ACTION_ADD,
                base + "objective add collect OAK_LOG 8 consume Gather 8 oak logs", "Add item objective")
            .append(Component.space()).append(suggestButton("[Kill]", ChatMenuStyle.ACTION_ADD,
                base + "objective add kill ZOMBIE 3 Defeat 3 zombies", "Add kill objective"))
            .append(Component.space()).append(suggestButton("[Location]", ChatMenuStyle.ACTION_ADD,
                base + "objective add location 8 Visit this location", "Uses your current location"))
            .append(Component.space()).append(suggestButton("[NPC]", ChatMenuStyle.ACTION_ADD,
                base + "objective add npc Speak to this NPC", "Look at the NPC before sending")));

        ctx.getSender().sendMessage(ChatMenuUtil.text("Prerequisites", ChatMenuStyle.KEY));
        if (quest.requirements().isEmpty()) ctx.getSender().sendMessage(ChatMenuUtil.text("  None", ChatMenuStyle.DISABLED));
        for (String requirement : quest.requirements()) ctx.getSender().sendMessage(ChatMenuUtil.text("  " + requirement, ChatMenuStyle.VALUE)
            .append(Component.space()).append(button("[Remove]", ChatMenuStyle.ACTION_DELETE,
                base + "require remove " + requirement, "Remove prerequisite")));
        ctx.getSender().sendMessage(suggestButton("[Add prerequisite]", ChatMenuStyle.ACTION_ADD,
            base + "require add ", "Add required quest ID"));

        ctx.getSender().sendMessage(ChatMenuUtil.text("Reward commands", ChatMenuStyle.KEY));
        if (quest.rewardCommands().isEmpty()) ctx.getSender().sendMessage(ChatMenuUtil.text("  None", ChatMenuStyle.DISABLED));
        for (int i = 0; i < quest.rewardCommands().size(); i++) ctx.getSender().sendMessage(ChatMenuUtil.text("  /" + quest.rewardCommands().get(i), ChatMenuStyle.VALUE)
            .append(Component.space()).append(button("[Remove]", ChatMenuStyle.ACTION_DELETE,
                base + "reward remove " + (i + 1), "Remove reward command")));
        ctx.getSender().sendMessage(suggestButton("[Add reward command]", ChatMenuStyle.ACTION_ADD,
            base + "reward add give {player} emerald 1", "Command runs as console"));
        ctx.getSender().sendMessage(ChatMenuUtil.text("Reward items", ChatMenuStyle.KEY));
        if (quest.rewardItems().isEmpty()) ctx.getSender().sendMessage(ChatMenuUtil.text("  None", ChatMenuStyle.DISABLED));
        for (int i = 0; i < quest.rewardItems().size(); i++) {
            QuestRewardItem item = quest.rewardItems().get(i);
            ctx.getSender().sendMessage(ChatMenuUtil.text("  " + item.amount() + " x " + item.material().name().toLowerCase(Locale.ROOT).replace('_', ' '), ChatMenuStyle.VALUE)
                .append(Component.space()).append(button("[Remove]", ChatMenuStyle.ACTION_DELETE,
                    base + "rewarditem remove " + (i + 1), "Remove reward item")));
        }
        ctx.getSender().sendMessage(suggestButton("[Add reward item]", ChatMenuStyle.ACTION_ADD,
            base + "rewarditem add EMERALD 1", "Safely delivered; overflow goes to mail"));
        ctx.getSender().sendMessage(ChatMenuUtil.text("NPC dialogue", ChatMenuStyle.KEY));
        for (String state : List.of("offer", "idle", "incomplete", "objective", "complete")) {
            List<String> lines = quest.dialogue(state);
            ctx.getSender().sendMessage(ChatMenuUtil.text("  " + state + ": ", ChatMenuStyle.KEY)
                .append(ChatMenuUtil.text(lines.isEmpty() ? "None" : lines.size() + " line(s)", ChatMenuStyle.VALUE))
                .append(Component.space()).append(suggestButton("[Add]", ChatMenuStyle.ACTION_ADD,
                    base + "dialogue add " + state + " ", "Add a random " + state + " line")));
            for (int i = 0; i < lines.size(); i++) {
                ctx.getSender().sendMessage(ChatMenuUtil.text("    “" + lines.get(i) + "”", ChatMenuStyle.MUTED)
                    .append(Component.space()).append(button("[Remove]", ChatMenuStyle.ACTION_DELETE,
                        base + "dialogue remove " + state + " " + (i + 1), "Remove line")));
            }
        }
        ctx.getSender().sendMessage(button("[Back]", ChatMenuStyle.ACTION_NAVIGATION, "/quest admin", "Back to quest list")
            .append(Component.space()).append(button("[Delete]", ChatMenuStyle.ACTION_DELETE,
                "/quest admin delete " + quest.id() + " confirm", "Delete permanently")));
    }

    private Component editField(String label, String value, String command) {
        return ChatMenuUtil.text(label + ": ", ChatMenuStyle.KEY)
            .append(ChatMenuUtil.text(value, ChatMenuStyle.VALUE))
            .append(Component.space()).append(suggestButton("[Edit]", ChatMenuStyle.ACTION_EDIT, command,
                "Click, edit the command, then send"));
    }

    private Component toggle(boolean enabled, String command) {
        return ChatMenuUtil.actionButton(enabled ? "[ON]" : "[OFF]",
            enabled ? ChatMenuStyle.ACTION_ADD : ChatMenuStyle.ACTION_DELETE,
            ClickEvent.runCommand(command), "Click to toggle");
    }

    private Component suggestButton(String text, String command, String hover) {
        return suggestButton(text, ChatMenuStyle.ACTION_EDIT, command, hover);
    }

    private Component suggestButton(String text, ChatMenuStyle style, String command, String hover) {
        return ChatMenuUtil.actionButton(text, style, ClickEvent.suggestCommand(command), hover);
    }

    private boolean setText(CommandContext ctx, java.util.function.Consumer<String> setter, int index) {
        if (ctx.numArgs() <= index) return false;
        setter.accept(join(ctx.args(), index));
        return true;
    }

    private boolean setBoolean(CommandContext ctx, java.util.function.Consumer<Boolean> setter, int index) {
        if (ctx.numArgs() <= index) return false;
        String value = ctx.getArgLower(index);
        if (!value.equals("true") && !value.equals("false")) return false;
        setter.accept(Boolean.parseBoolean(value));
        return true;
    }

    private boolean setNonNegativeLong(CommandContext ctx, java.util.function.LongConsumer setter, int index) {
        try { long value = Long.parseLong(ctx.getArg(index)); if (value < 0) return false; setter.accept(value); return true; }
        catch (RuntimeException ex) { return false; }
    }

    private boolean setNonNegativeInt(CommandContext ctx, java.util.function.IntConsumer setter, int index) {
        try { int value = Integer.parseInt(ctx.getArg(index)); if (value < 0) return false; setter.accept(value); return true; }
        catch (RuntimeException ex) { return false; }
    }

    private boolean setNpcName(CommandContext ctx, QuestDefinition quest, boolean start) {
        if (ctx.numArgs() <= 4) return false;
        String name = join(ctx.args(), 4);
        if (start) quest.startNpcName(name); else quest.endNpcName(name);
        UUID uuid = start ? quest.startNpc() : quest.endNpc();
        if (uuid != null && uuid.equals(quest.startNpc())) quest.startNpcName(name);
        if (uuid != null && uuid.equals(quest.endNpc())) quest.endNpcName(name);
        Entity entity = uuid == null ? null : Bukkit.getEntity(uuid);
        if (entity != null) {
            entity.customName(Component.text(name));
            entity.setCustomNameVisible(true);
        }
        return true;
    }

    private boolean setProfile(CommandContext ctx, QuestDefinition quest, boolean start) {
        String id = ctx.getArgLower(4);
        if (id == null || (!"clear".equals(id) && !npcProfiles.containsKey(id))) return false;
        if (start) quest.startNpcProfile("clear".equals(id) ? null : id);
        else quest.endNpcProfile("clear".equals(id) ? null : id);
        return true;
    }

    private void showNpcProfiles(CommandContext ctx) {
        List<QuestNpcProfile> profiles = new ArrayList<>(npcProfiles.values());
        int page = ChatMenuUtil.getPageFromArgs(ctx.args(), 2, 1);
        Component title = ChatMenuUtil.text("Quest NPC profiles", ChatMenuStyle.TITLE);
        if (ctx.getSender() instanceof Player) title = title.append(Component.space())
            .append(suggestButton("[Create]", ChatMenuStyle.ACTION_CREATE,
                "/quest admin npc create new-npc New NPC", "Create profile"));
        ChatMenuUtil.render(ctx.getSender(), title, "quest admin npcs", page, profiles.size(), (start, count, interactive) -> {
            List<Component> lines = new ArrayList<>();
            for (QuestNpcProfile profile : profiles.subList(start, start + count)) {
                Entity entity = reconcileProfileEntities(profile);
                Component line = ChatMenuUtil.text(profile.name() + " (" + profile.id() + ") — ", ChatMenuStyle.VALUE)
                    .append(ChatMenuUtil.text(entity == null ? "not spawned" : "spawned",
                        entity == null ? ChatMenuStyle.DISABLED : ChatMenuStyle.ACTION_ADD));
                if (interactive) line = line.append(Component.space()).append(button("[Edit]", ChatMenuStyle.ACTION_EDIT,
                    "/quest admin npc edit " + profile.id(), "Edit profile"))
                    .append(Component.space()).append(button(entity == null ? "[Spawn]" : "[Despawn]",
                        entity == null ? ChatMenuStyle.ACTION_ADD : ChatMenuStyle.ACTION_WARNING,
                        "/quest admin npc " + (entity == null ? "spawn " : "despawn ") + profile.id(), "Manage entity"))
                    .append(Component.space()).append(button("[Quests]", ChatMenuStyle.ACTION_VIEW,
                        "/quest admin npc quests " + profile.id(), "View linked quests"));
                lines.add(line);
            }
            return lines;
        }, "No NPC profiles are configured.");
    }

    private void showNpcSpawnResult(CommandContext ctx, QuestNpcProfile profile, Entity entity, String message) {
        Location location = entity.getLocation();
        ctx.getSender().sendMessage(Component.text(message + " " + profile.name() + " at ", NamedTextColor.GREEN)
            .append(Component.text(location.getWorld().getName() + " " + location.getBlockX() + ", "
                + location.getBlockY() + ", " + location.getBlockZ(), NamedTextColor.WHITE)));
        ctx.getSender().sendMessage(button("[Teleport]", ChatMenuStyle.ACTION_VIEW,
                "/quest admin npc teleport " + profile.id(), "Teleport to this NPC")
            .append(Component.space()).append(button("[Quests]", ChatMenuStyle.ACTION_VIEW,
                "/quest admin npc quests " + profile.id(), "View linked quests"))
            .append(Component.space()).append(button("[NPC profiles]", ChatMenuStyle.ACTION_NAVIGATION,
                "/quest admin npcs", "Return to the NPC menu")));
    }

    private Location npcTeleportLocation(Entity entity) {
        Location npc = entity.getLocation();
        org.bukkit.util.Vector forward = npc.getDirection().setY(0);
        if (forward.lengthSquared() < 0.01D) forward.setZ(1);
        forward.normalize();
        for (double angle : new double[]{0D, Math.PI / 2D, -Math.PI / 2D, Math.PI}) {
            org.bukkit.util.Vector offset = forward.clone().rotateAroundY(angle).multiply(1.75D);
            Location candidate = npc.clone().add(offset);
            if (!candidate.getBlock().isPassable() || !candidate.clone().add(0, 1, 0).getBlock().isPassable()
                || !safeNpcGround(candidate.clone().add(0, -1, 0).getBlock().getType())) continue;
            candidate.setDirection(npc.toVector().subtract(candidate.toVector()));
            return candidate;
        }
        Location fallback = npc.clone().add(forward.multiply(1.25D));
        fallback.setDirection(npc.toVector().subtract(fallback.toVector()));
        return fallback;
    }

    private void showSpawnedNpcs(CommandContext ctx) {
        Integer radius = null;
        if (ctx.getArg(2) != null) {
            try {
                radius = Integer.parseInt(ctx.getArg(2));
                if (radius < 1) throw new NumberFormatException();
            } catch (NumberFormatException ex) {
                ctx.error("Usage: /quest admin npc-spawned [radius] [player]");
                return;
            }
        }
        Player reference = ctx.getArg(3) == null ? (ctx.isPlayer() ? ctx.asPlayer() : null) : Bukkit.getPlayerExact(ctx.getArg(3));
        if (ctx.getArg(3) != null && reference == null) { ctx.error("That player is not online."); return; }
        if (radius != null && reference == null) { ctx.error("A radius requires an online player when run from console."); return; }

        List<Map.Entry<QuestNpcProfile, Entity>> spawned = new ArrayList<>();
        for (QuestNpcProfile profile : npcProfiles.values()) {
            Entity entity = reconcileProfileEntities(profile);
            if (entity == null || !entity.isValid()) continue;
            if (radius != null && (!entity.getWorld().equals(reference.getWorld())
                || entity.getLocation().distanceSquared(reference.getLocation()) > (double) radius * radius)) continue;
            spawned.add(Map.entry(profile, entity));
        }
        spawned.sort(java.util.Comparator.comparing(entry -> entry.getKey().name(), String.CASE_INSENSITIVE_ORDER));
        String scope = radius == null ? "all worlds" : "within " + radius + " blocks of " + reference.getName();
        ctx.getSender().sendMessage(ChatMenuUtil.text("Spawned quest NPCs — " + scope, ChatMenuStyle.TITLE));
        if (spawned.isEmpty()) { ctx.getSender().sendMessage(ChatMenuUtil.text("No spawned quest NPCs matched.", ChatMenuStyle.DISABLED)); return; }
        for (Map.Entry<QuestNpcProfile, Entity> entry : spawned) {
            QuestNpcProfile profile = entry.getKey();
            Location location = entry.getValue().getLocation();
            String targetSuffix = reference == null ? "" : " " + reference.getName();
            ctx.getSender().sendMessage(ChatMenuUtil.text(profile.name() + " (" + profile.id() + ")", ChatMenuStyle.VALUE)
                .append(ChatMenuUtil.text(" — " + location.getWorld().getName() + " " + location.getBlockX() + ", "
                    + location.getBlockY() + ", " + location.getBlockZ(), ChatMenuStyle.MUTED))
                .append(Component.space()).append(button("[Teleport]", "/quest admin npc teleport " + profile.id(), "Teleport to this NPC"))
                .append(Component.space()).append(button("[Quests]", "/quest admin npc quests " + profile.id() + targetSuffix,
                    "View every quest linked to this NPC")));
        }
    }

    private void showPlayerQuestState(CommandContext ctx) {
        Player player = ctx.getArg(2) == null ? (ctx.isPlayer() ? ctx.asPlayer() : null) : Bukkit.getPlayerExact(ctx.getArg(2));
        if (player == null) { ctx.error("Usage: /quest admin player <online-player>"); return; }
        Map<String, List<QuestDefinition>> groups = new LinkedHashMap<>();
        for (String state : List.of("ACTIVE", "READY", "AVAILABLE", "COOLDOWN", "COMPLETED", "LOCKED", "DISABLED"))
            groups.put(state, new ArrayList<>());
        for (QuestDefinition quest : quests.values()) groups.get(adminQuestState(player, quest)).add(quest);
        String filter = ctx.getArgUpper(3);
        if (filter == null) {
            ctx.getSender().sendMessage(ChatMenuUtil.text("Quest state for " + player.getName(), ChatMenuStyle.TITLE));
            for (Map.Entry<String, List<QuestDefinition>> group : groups.entrySet()) {
                Component summary = ChatMenuUtil.text(group.getKey() + ": " + group.getValue().size(),
                    group.getValue().isEmpty() ? ChatMenuStyle.DISABLED : ChatMenuStyle.KEY);
                if (!group.getValue().isEmpty()) summary = summary.clickEvent(ClickEvent.runCommand("/quest admin player "
                    + player.getName() + " " + group.getKey().toLowerCase(Locale.ROOT)))
                    .hoverEvent(HoverEvent.showText(Component.text("View " + group.getKey().toLowerCase(Locale.ROOT) + " quests")));
                ctx.getSender().sendMessage(summary);
            }
            return;
        }
        List<QuestDefinition> selected = groups.get(filter);
        if (selected == null) { ctx.error("State must be active, ready, available, cooldown, completed, locked, or disabled."); return; }
        int page = ChatMenuUtil.getPageFromArgs(ctx.args(), 4, 1);
        ChatMenuUtil.render(ctx.getSender(), filter + " quests for " + player.getName(), "quest admin player "
            + player.getName() + " " + filter.toLowerCase(Locale.ROOT), page, selected.size(), (start, count, interactive) -> {
            List<Component> lines = new ArrayList<>();
            for (QuestDefinition quest : selected.subList(start, start + count)) {
                QuestProgress progress = progress(player, quest.id());
                String detail = progress == null ? "" : " — objective " + Math.min(progress.objectiveIndex() + 1, quest.objectives().size())
                    + "/" + quest.objectives().size();
                lines.add(ChatMenuUtil.text(quest.title() + " (" + quest.id() + ")" + detail, ChatMenuStyle.VALUE)
                    .clickEvent(ClickEvent.runCommand("/quest admin edit " + quest.id()))
                    .hoverEvent(HoverEvent.showText(Component.text("Edit quest definition"))));
            }
            return lines;
        }, "No quests have that state.");
    }

    private String adminQuestState(Player player, QuestDefinition quest) {
        if (!quest.enabled()) return "DISABLED";
        QuestProgress progress = progress(player, quest.id());
        if (progress != null) return progress.state() == QuestProgress.State.READY ? "READY" : "ACTIVE";
        if (isAvailable(player, quest)) return "AVAILABLE";
        if (quest.restartCooldownSeconds() > 0 && cooldownActive(player, quest)) return "COOLDOWN";
        if (completed.getOrDefault(player.getUniqueId(), Set.of()).contains(quest.id())) return "COMPLETED";
        return "LOCKED";
    }

    private boolean cooldownActive(Player player, QuestDefinition quest) {
        long newest = 0;
        Long failedAt = api.database().querySingleMapped("SELECT failed_at FROM quest_failure WHERE player_uuid=? AND quest_id=?",
            statement -> { statement.setString(1, player.getUniqueId().toString()); statement.setString(2, quest.id()); },
            result -> result.getLong("failed_at"));
        Long completedAt = api.database().querySingleMapped("SELECT completed_at FROM quest_completed WHERE player_uuid=? AND quest_id=?",
            statement -> { statement.setString(1, player.getUniqueId().toString()); statement.setString(2, quest.id()); },
            result -> result.getLong("completed_at"));
        if (failedAt != null) newest = Math.max(newest, failedAt);
        if (completedAt != null) newest = Math.max(newest, completedAt);
        return newest > 0 && System.currentTimeMillis() - newest < quest.restartCooldownSeconds() * 1000L;
    }

    private void showNpcLinkedQuests(CommandContext ctx, QuestNpcProfile profile) {
        Player player = ctx.getArg(4) == null ? (ctx.isPlayer() ? ctx.asPlayer() : null) : Bukkit.getPlayerExact(ctx.getArg(4));
        if (ctx.getArg(4) != null && player == null) { ctx.error("That player is not online."); return; }
        List<QuestDefinition> linked = quests.values().stream().filter(quest -> profile.id().equals(quest.startNpcProfile())
            || profile.id().equals(quest.endNpcProfile()) || quest.objectives().stream().anyMatch(objective ->
                objective.type() == QuestObjective.Type.NPC && objective.target().equals("profile:" + profile.id()))).toList();
        ctx.getSender().sendMessage(ChatMenuUtil.text("Quests linked to " + profile.name(), ChatMenuStyle.TITLE));
        if (linked.isEmpty()) { ctx.getSender().sendMessage(ChatMenuUtil.text("No quests are linked.", ChatMenuStyle.DISABLED)); return; }
        for (QuestDefinition quest : linked) {
            String state = player == null ? (quest.enabled() ? "ENABLED" : "DISABLED") : adminQuestState(player, quest);
            ctx.getSender().sendMessage(ChatMenuUtil.text("[" + state + "] " + quest.title() + " (" + quest.id() + ")", ChatMenuStyle.VALUE)
                .clickEvent(ClickEvent.runCommand("/quest admin edit " + quest.id()))
                .hoverEvent(HoverEvent.showText(Component.text("Edit quest definition"))));
        }
    }

    private void adminNpc(CommandContext ctx) {
        String action = ctx.getArgLower(2);
        String id = normalizeId(ctx.getArg(3));
        if ("create".equals(action)) {
            if (id.isBlank() || npcProfiles.containsKey(id) || ctx.numArgs() < 5) { ctx.error("Usage: /quest admin npc create <id> <name...>"); return; }
            npcProfiles.put(id, new QuestNpcProfile(id, join(ctx.args(), 4))); saveNpcProfiles(); showNpcProfiles(ctx); return;
        }
        QuestNpcProfile profile = npcProfiles.get(id);
        if (profile == null) { ctx.error("Character not found."); return; }
        switch (action) {
            case "edit" -> editNpcProfile(ctx, profile);
            case "teleport" -> {
                if (!ctx.isPlayer()) { ctx.error("Run this command in-game to teleport."); return; }
                Entity entity = reconcileProfileEntities(profile);
                if (entity == null || !entity.isValid()) { ctx.error("That NPC is not currently spawned."); return; }
                ctx.asPlayer().teleport(npcTeleportLocation(entity));
                showNpcSpawnResult(ctx, profile, entity, "Teleported to:");
            }
            case "quests" -> showNpcLinkedQuests(ctx, profile);
            case "spawn" -> {
                if (!ctx.isPlayer()) { ctx.error("Run this in-game."); return; }
                Entity existing = reconcileProfileEntities(profile);
                if (existing != null) {
                    showNpcSpawnResult(ctx, profile, existing, "Already spawned:");
                    return;
                }
                Location location = findNpcSpawn(profile, ctx.asPlayer());
                if (location == null) { ctx.error("No safe profile-compatible spawn location was found nearby."); return; }
                LivingEntity living = spawnProfileEntity(profile, location);
                if (living == null) { ctx.error("NPC type could not be spawned here."); return; }
                profile.spawnedEntity(living.getUniqueId()); profile.spawnedAt(System.currentTimeMillis()); saveNpcProfiles(); registerMarkers();
                showNpcSpawnResult(ctx, profile, living, "NPC spawned for testing:");
            }
            case "despawn" -> { removeProfileEntities(profile); saveNpcProfiles(); registerMarkers(); ctx.success("NPC despawned."); showNpcProfiles(ctx); }
            case "delete" -> { if (!"confirm".equalsIgnoreCase(ctx.getArg(4, ""))) { ctx.error("Add confirm to delete."); return; } removeProfileEntities(profile); npcProfiles.remove(id); saveNpcProfiles(); registerMarkers(); ctx.success("NPC profile deleted."); showNpcProfiles(ctx); }
            default -> ctx.error("Use create, edit, spawn, despawn, teleport, quests, or delete.");
        }
    }

    private void editNpcProfile(CommandContext ctx, QuestNpcProfile profile) {
        String field = ctx.getArgLower(4);
        if (field == null) { showNpcProfileEditor(ctx, profile); return; }
        try {
            switch (field) {
                case "name" -> profile.name(join(ctx.args(), 5));
                case "level" -> profile.minimumLevel(Integer.parseInt(ctx.getArg(5)));
                case "distance" -> { profile.minDistance(Integer.parseInt(ctx.getArg(5))); profile.maxDistance(Integer.parseInt(ctx.getArg(6))); }
                case "unique" -> profile.uniquenessRadius(Integer.parseInt(ctx.getArg(5)));
                case "despawn" -> profile.despawnRadius(Integer.parseInt(ctx.getArg(5)));
                case "time" -> { profile.timeFrom(Long.parseLong(ctx.getArg(5))); profile.timeUntil(Long.parseLong(ctx.getArg(6))); }
                case "chance" -> profile.dailyChance(Double.parseDouble(ctx.getArg(5)));
                case "lifetime" -> profile.lifetimeSeconds(Long.parseLong(ctx.getArg(5)));
                case "biome" -> { if ("clear".equalsIgnoreCase(ctx.getArg(5))) profile.biomes().clear(); else profile.biomes().add(ctx.getArgUpper(5)); }
                case "idle" -> profile.idleDialogue().add(join(ctx.args(), 5));
                default -> { ctx.error("Unknown NPC field."); return; }
            }
            saveNpcProfiles(); ctx.success("NPC profile updated."); showNpcProfileEditor(ctx, profile);
        } catch (RuntimeException ex) { ctx.error("Invalid value for that field."); }
    }

    private void showNpcProfileEditor(CommandContext ctx, QuestNpcProfile p) {
        String base = "/quest admin npc edit " + p.id() + " ";
        ctx.getSender().sendMessage(ChatMenuUtil.text("NPC: " + p.name() + " (" + p.id() + ")", ChatMenuStyle.TITLE));
        ctx.getSender().sendMessage(suggestButton("[name]", base + "name ", "Change name").append(Component.space())
            .append(suggestButton("[level " + p.minimumLevel() + "]", base + "level ", "Minimum level")).append(Component.space())
            .append(suggestButton("[distance " + p.minDistance() + "-" + p.maxDistance() + "]", base + "distance ", "Spawn ring")));
        ctx.getSender().sendMessage(suggestButton("[chance " + p.dailyChance() + "]", base + "chance ", "Daily chance 0-1").append(Component.space())
            .append(suggestButton("[time " + p.timeFrom() + "-" + p.timeUntil() + "]", base + "time ", "Minecraft ticks")).append(Component.space())
            .append(suggestButton("[lifetime " + p.lifetimeSeconds() + "s]", base + "lifetime ", "Maximum appearance; 0 means unlimited")).append(Component.space())
            .append(suggestButton("[biome]", base + "biome ", "Add biome or clear")));
        ctx.getSender().sendMessage(suggestButton("[Add idle saying]", ChatMenuStyle.ACTION_ADD,
            base + "idle ", "Add random idle dialogue"));
        ctx.getSender().sendMessage(button("[Profiles]", ChatMenuStyle.ACTION_NAVIGATION, "/quest admin npcs", "Back"));
    }

    private boolean bindNpc(CommandContext ctx, QuestDefinition quest, boolean start) {
        Entity entity = targetedEntity(ctx);
        if (entity == null) return false;
        String name = entity.customName() == null || TextUtil.plain(entity.customName()).isBlank()
            ? randomNpcName() : TextUtil.plain(entity.customName());
        entity.customName(Component.text(name));
        entity.setCustomNameVisible(true);
        if (start) { quest.startNpc(entity.getUniqueId()); quest.startNpcName(name); }
        else { quest.endNpc(entity.getUniqueId()); quest.endNpcName(name); }
        return true;
    }

    private boolean editDialogue(CommandContext ctx, QuestDefinition quest) {
        String operation = ctx.getArgLower(4);
        String state = ctx.getArgLower(5);
        if (!List.of("offer", "idle", "incomplete", "objective", "complete").contains(state)) return false;
        if ("add".equals(operation) && ctx.numArgs() > 6) return quest.dialogue(state).add(join(ctx.args(), 6));
        if ("remove".equals(operation)) {
            try { quest.dialogue(state).remove(Integer.parseInt(ctx.getArg(6)) - 1); return true; }
            catch (RuntimeException ignored) { return false; }
        }
        return false;
    }

    private boolean editRequirement(CommandContext ctx, QuestDefinition quest) {
        String operation = ctx.getArgLower(4);
        String required = normalizeId(ctx.getArg(5));
        if (required.isBlank() || !quests.containsKey(required) || required.equals(quest.id())) return false;
        return "add".equals(operation) ? quest.requirements().add(required) : "remove".equals(operation) && quest.requirements().remove(required);
    }

    private boolean editReward(CommandContext ctx, QuestDefinition quest) {
        String operation = ctx.getArgLower(4);
        if (ctx.numArgs() < 6) return false;
        if ("add".equals(operation)) { quest.rewardCommands().add(join(ctx.args(), 5)); return true; }
        if ("remove".equals(operation)) {
            try { return quest.rewardCommands().remove(Integer.parseInt(ctx.getArg(5)) - 1) != null; }
            catch (RuntimeException ignored) { return false; }
        }
        return false;
    }

    private boolean editRewardItem(CommandContext ctx, QuestDefinition quest) {
        String operation = ctx.getArgLower(4);
        if ("add".equals(operation)) {
            Material material = Material.matchMaterial(ctx.getArg(5, ""));
            try {
                int amount = Integer.parseInt(ctx.getArg(6, "1"));
                quest.rewardItems().add(new QuestRewardItem(material, amount));
                return true;
            } catch (IllegalArgumentException ex) { return false; }
        }
        if ("remove".equals(operation)) {
            try { quest.rewardItems().remove(Integer.parseInt(ctx.getArg(5)) - 1); return true; }
            catch (RuntimeException ignored) { return false; }
        }
        return false;
    }

    private boolean editObjective(CommandContext ctx, QuestDefinition quest) {
        String operation = ctx.getArgLower(4);
        if ("remove".equals(operation)) {
            try { quest.objectives().remove(Integer.parseInt(ctx.getArg(5)) - 1); return true; }
            catch (RuntimeException ignored) { return false; }
        }
        if (!"add".equals(operation)) return false;
        String type = ctx.getArgLower(5);
        try {
            switch (type) {
                case "collect" -> {
                    Material material = Material.matchMaterial(ctx.getArg(6));
                    int amount = Integer.parseInt(ctx.getArg(7));
                    if (material == null || !material.isItem() || amount < 1) return false;
                    boolean consume = "consume".equalsIgnoreCase(ctx.getArg(8, ""));
                    int labelStart = consume ? 9 : 8;
                    quest.objectives().add(QuestObjective.collect(material, amount, consume,
                        ctx.numArgs() > labelStart ? join(ctx.args(), labelStart) : ""));
                }
                case "kill" -> {
                    EntityType entity = EntityType.valueOf(ctx.getArgUpper(6));
                    int amount = Integer.parseInt(ctx.getArg(7));
                    quest.objectives().add(QuestObjective.kill(entity, amount, ctx.numArgs() > 8 ? join(ctx.args(), 8) : ""));
                }
                case "location" -> {
                    if (!ctx.isPlayer()) return false;
                    double radius = Double.parseDouble(ctx.getArg(6));
                    quest.objectives().add(QuestObjective.location(ctx.asPlayer().getLocation(), radius,
                        ctx.numArgs() > 7 ? join(ctx.args(), 7) : ""));
                }
                case "npc" -> {
                    Entity entity = targetedEntity(ctx);
                    if (entity == null) return false;
                    quest.objectives().add(QuestObjective.npc(entity.getUniqueId(), ctx.numArgs() > 6 ? join(ctx.args(), 6) : ""));
                }
                case "biome" -> quest.objectives().add(new QuestObjective(QuestObjective.Type.BIOME, ctx.getArgLower(6), 1, false,
                    ctx.numArgs() > 7 ? join(ctx.args(), 7) : "", null, 0, 0, 0, 1));
                case "above", "below", "underwater" -> {
                    String y = String.valueOf(Double.parseDouble(ctx.getArg(6)));
                    QuestObjective.Type objectiveType = "above".equals(type) ? QuestObjective.Type.ALTITUDE_ABOVE
                        : "below".equals(type) ? QuestObjective.Type.ALTITUDE_BELOW : QuestObjective.Type.UNDERWATER;
                    quest.objectives().add(new QuestObjective(objectiveType, y, 1, false,
                        ctx.numArgs() > 7 ? join(ctx.args(), 7) : "", null, 0, 0, 0, 1));
                }
                case "structure" -> quest.objectives().add(new QuestObjective(QuestObjective.Type.STRUCTURE, ctx.getArgUpper(6), 1, false,
                    ctx.numArgs() > 7 ? join(ctx.args(), 7) : "", null, 0, 0, 0, 1));
                case "sleep", "night" -> quest.objectives().add(new QuestObjective("sleep".equals(type) ? QuestObjective.Type.SLEEP : QuestObjective.Type.NIGHT,
                    "", 1, false, ctx.numArgs() > 6 ? join(ctx.args(), 6) : "", null, 0, 0, 0, 1));
                case "interact" -> {
                    EntityType entity = EntityType.valueOf(ctx.getArgUpper(6));
                    quest.objectives().add(new QuestObjective(QuestObjective.Type.INTERACT, entity.name(), 1, false,
                        ctx.numArgs() > 7 ? join(ctx.args(), 7) : "", null, 0, 0, 0, 1));
                }
                default -> { return false; }
            }
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private boolean spawnNpc(CommandContext ctx, QuestDefinition quest) {
        if (!ctx.isPlayer()) return false;
        String role = ctx.getArgLower(4);
        if (!"start".equals(role) && !"end".equals(role)) return false;
        double radius;
        try { radius = Math.max(0D, Double.parseDouble(ctx.getArg(5, "0"))); }
        catch (NumberFormatException ex) { return false; }
        Location location = ctx.asPlayer().getLocation().clone();
        if (radius > 0) {
            double angle = ThreadLocalRandom.current().nextDouble(Math.PI * 2D);
            double distance = Math.sqrt(ThreadLocalRandom.current().nextDouble()) * radius;
            location.add(Math.cos(angle) * distance, 0, Math.sin(angle) * distance);
            location.setY(location.getWorld().getHighestBlockYAt(location) + 1D);
        }
        Villager villager = (Villager) location.getWorld().spawnEntity(location, EntityType.VILLAGER);
        String name = randomNpcName();
        villager.customName(Component.text(name));
        villager.setCustomNameVisible(true);
        villager.setAI(false);
        villager.setInvulnerable(true);
        villager.setPersistent(true);
        if ("start".equals(role)) { quest.startNpc(villager.getUniqueId()); quest.startNpcName(name); }
        else { quest.endNpc(villager.getUniqueId()); quest.endNpcName(name); }
        return true;
    }

    private String randomNpcName() {
        return npcNames.get(ThreadLocalRandom.current().nextInt(npcNames.size()));
    }

    private void adminDelete(CommandContext ctx) {
        QuestDefinition quest = quest(ctx.getArg(2), ctx);
        if (quest == null) return;
        if (!"confirm".equalsIgnoreCase(ctx.getArg(3, ""))) { ctx.error("Add 'confirm' to delete this quest."); return; }
        quests.remove(quest.id());
        deleteMarkers(quest);
        saveDefinitions();
        ctx.success("Deleted quest {quest}.", "quest", quest.id());
    }

    private void onNpcClick(PlayerInteractEntityEvent event) {
        if (!isPrimaryNpcInteraction(event.getHand())) return;
        Player player = event.getPlayer();
        Entity clickedEntity = event.getRightClicked();
        QuestNpcProfile clickedProfile = profileForEntity(clickedEntity);
        if (clickedProfile != null) {
            clickedEntity.getPersistentDataContainer().set(npcProfileKey, PersistentDataType.STRING, clickedProfile.id());
            if (!clickedEntity.getUniqueId().equals(clickedProfile.spawnedEntity())) {
                clickedProfile.spawnedEntity(clickedEntity.getUniqueId());
                saveNpcProfiles();
                registerMarkers();
            }
        }
        String clickedProfileId = clickedProfile == null
            ? clickedEntity.getPersistentDataContainer().get(npcProfileKey, PersistentDataType.STRING)
            : clickedProfile.id();
        boolean managedQuestNpc = clickedProfile != null
            || (clickedProfileId != null && npcProfiles.containsKey(clickedProfileId))
            || npcProfiles.values().stream().anyMatch(profile -> event.getRightClicked().getUniqueId().equals(profile.spawnedEntity()));
        if (event.isCancelled() && !managedQuestNpc) return;
        if (clickedProfileId != null && npcLeavingSince.containsKey(clickedProfileId)) {
            event.setCancelled(true);
            QuestNpcProfile profile = npcProfiles.get(clickedProfileId);
            String message = profile == null || profile.leavingDialogue().isEmpty()
                ? "I'm heading home for now. I will see you next time."
                : profile.leavingDialogue().get(ThreadLocalRandom.current().nextInt(profile.leavingDialogue().size()));
            player.sendMessage(Component.text((profile == null ? npcName(event.getRightClicked(), "Quest Giver") : profile.name()) + ": ", NamedTextColor.GOLD)
                .append(Component.text(message, NamedTextColor.WHITE)));
            return;
        }
        focusNpcOnPlayer(event.getRightClicked(), player);
        for (QuestProgress progress : activeFor(player).values()) {
            QuestDefinition quest = quests.get(progress.questId());
            QuestObjective objective = currentObjective(quest, progress);
            if (objective != null && objective.type() == QuestObjective.Type.INTERACT
                && objective.target().equals(event.getRightClicked().getType().name())) {
                advance(player, quest, progress);
                break;
            }
        }
        UUID npc = event.getRightClicked().getUniqueId();

        // Completing or advancing an existing quest always takes priority over opening offers.
        for (QuestDefinition quest : quests.values()) {
            QuestProgress progress = progress(player, quest.id());
            if (progress == null) continue;
            syncCollectObjective(player, quest, progress);
            UUID endNpc = npcUuid(quest.endNpcProfile(), quest.endNpc());
            if (progress.state() == QuestProgress.State.READY && npc.equals(endNpc)) {
                event.setCancelled(true);
                if (turnIn(player, quest, progress)) speak(player, quest, "complete", quest.endNpcName());
                return;
            }
            QuestObjective objective = currentObjective(quest, progress);
            if (objective != null && objective.type() == QuestObjective.Type.NPC
                && matchesNpcObjective(event.getRightClicked(), objective.target())) {
                event.setCancelled(true);
                speak(player, quest, "objective", npcName(event.getRightClicked(), quest.endNpcName()));
                advance(player, quest, progress);
                return;
            }
        }

        List<QuestDefinition> available = quests.values().stream()
            .filter(QuestDefinition::enabled)
            .filter(quest -> npc.equals(npcUuid(quest.startNpcProfile(), quest.startNpc())))
            .filter(quest -> progress(player, quest.id()) == null && isAvailable(player, quest))
            .toList();
        if (!available.isEmpty()) {
            event.setCancelled(true);
            openQuestNpcInventory(player, event.getRightClicked(), available);
            return;
        }

        QuestDefinition idleQuest = null;
        String idleName = null;
        for (QuestDefinition quest : quests.values()) {
            if (!quest.enabled()) continue;
            UUID startNpc = npcUuid(quest.startNpcProfile(), quest.startNpc());
            UUID endNpc = npcUuid(quest.endNpcProfile(), quest.endNpc());
            QuestProgress progress = progress(player, quest.id());
            if (progress != null) syncCollectObjective(player, quest, progress);
            if (progress == null && npc.equals(startNpc)) {
                event.setCancelled(true);
                idleQuest = quest;
                idleName = quest.startNpcName();
                continue;
            }
            if (progress == null && npc.equals(endNpc)) {
                idleQuest = quest;
                idleName = quest.endNpcName();
                continue;
            }
            if (progress == null) continue;
            if (npc.equals(startNpc) || npc.equals(endNpc)) {
                event.setCancelled(true);
                if (!speak(player, quest, "incomplete", npc.equals(startNpc) ? quest.startNpcName() : quest.endNpcName()))
                    speakNpcProfileIdle(player, event.getRightClicked());
                return;
            }
        }
        if (idleQuest != null) {
            event.setCancelled(true);
            if (!speak(player, idleQuest, "idle", idleName)) speakNpcProfileIdle(player, event.getRightClicked());
        } else if (event.getRightClicked().getPersistentDataContainer().has(npcProfileKey, PersistentDataType.STRING)) {
            event.setCancelled(true);
            speakNpcProfileIdle(player, event.getRightClicked());
        }
    }

    private @Nullable QuestNpcProfile profileForEntity(Entity entity) {
        String taggedId = entity.getPersistentDataContainer().get(npcProfileKey, PersistentDataType.STRING);
        if (taggedId != null) {
            QuestNpcProfile tagged = npcProfiles.get(taggedId);
            if (tagged != null) return tagged;
        }
        for (QuestNpcProfile profile : npcProfiles.values()) {
            if (entity.getUniqueId().equals(profile.spawnedEntity())) return profile;
            if (profile.npcType() == EntityType.PLAYER && citizensAvailable() && profile.citizensNpcId() != null) {
                Entity citizensEntity = CitizensQuestNpcSupport.spawnedEntity(profile);
                if (entity.equals(citizensEntity)) return profile;
            }
        }
        return null;
    }

    static boolean isPrimaryNpcInteraction(EquipmentSlot hand) {
        return hand == EquipmentSlot.HAND;
    }

    private void openQuestNpcInventory(Player player, Entity npc, List<QuestDefinition> available) {
        int size = Math.min(54, Math.max(9, ((available.size() + 8) / 9) * 9));
        String profileId = npc.getPersistentDataContainer().get(npcProfileKey, PersistentDataType.STRING);
        QuestNpcInventoryHolder holder = new QuestNpcInventoryHolder(player.getUniqueId(), UUID.randomUUID(), profileId, npc.getLocation().clone());
        Inventory inventory = Bukkit.createInventory(holder, size, Component.text(npcName(npc, "Quest Giver") + "'s Quests"));
        holder.inventory(inventory);
        for (int slot = 0; slot < Math.min(size, available.size()); slot++) {
            QuestDefinition quest = available.get(slot);
            QuestProgress preview = new QuestProgress(player.getUniqueId(), quest.id(), 0, 0,
                quest.objectives().isEmpty() ? QuestProgress.State.READY : QuestProgress.State.ACTIVE);
            ItemStack book = createBook(player, quest, preview, currentRevision(player.getUniqueId(), quest.id()) + 1);
            BookMeta meta = (BookMeta) book.getItemMeta();
            meta.getPersistentDataContainer().set(questMenuSessionKey, PersistentDataType.STRING, holder.sessionId().toString());
            book.setItemMeta(meta);
            inventory.setItem(slot, book);
        }
        questMenuSessions.put(player.getUniqueId(), holder.sessionId());
        if (profileId != null) npcMenuEngagements.put(player.getUniqueId(), profileId);
        player.openInventory(inventory);
    }

    private void onQuestNpcInventoryClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)
            || !(event.getInventory().getHolder(false) instanceof QuestNpcInventoryHolder holder)
            || !holder.playerId().equals(player.getUniqueId())) return;

        boolean cancelledAny = false;
        for (ItemStack item : event.getInventory().getContents()) {
            if (item == null || item.getType().isAir() || isQuestMenuOffer(item, holder.sessionId())) continue;
            String questId = bookQuestId(item);
            if (questId != null && player.getUniqueId().equals(bookOwner(item)) && progress(player, questId) != null) {
                if (cancelQuest(player.getUniqueId(), questId)) {
                    removeQuestBooks(player, questId);
                    QuestDefinition quest = quests.get(questId);
                    questMessage(player, "abandoned", "<yellow>Quest {quest} abandoned.</yellow>",
                        "quest", quest == null ? questId : renderQuestText(quest, quest.title()));
                    cancelledAny = true;
                }
            } else {
                holder.dropLocation().getWorld().dropItemNaturally(holder.dropLocation(), item.clone());
            }
        }
        event.getInventory().clear();
        if (cancelledAny) refreshMarkers(player);
        api.tasks().nextTick(() -> {
            acceptTakenQuestOffers(player, holder.sessionId());
            questMenuSessions.remove(player.getUniqueId(), holder.sessionId());
            npcMenuEngagements.remove(player.getUniqueId(), holder.npcProfileId());
            validateInventory(player.getInventory());
        });
    }

    private void acceptTakenQuestOffers(Player player, UUID sessionId) {
        Map<String,Integer> selected = new LinkedHashMap<>();
        PlayerInventory inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            ItemStack item = inventory.getItem(slot);
            if (!isQuestMenuOffer(item, sessionId)) continue;
            String questId = bookQuestId(item);
            inventory.setItem(slot, null);
            if (questId != null) selected.putIfAbsent(questId,slot);
        }
        ItemStack cursor = player.getItemOnCursor();
        if (isQuestMenuOffer(cursor, sessionId)) {
            String questId = bookQuestId(cursor);
            player.setItemOnCursor(null);
            if (questId != null) selected.putIfAbsent(questId,-1);
        }

        int accepted = 0;
        for (Map.Entry<String,Integer> selection : selected.entrySet()) {
            String questId=selection.getKey();
            QuestDefinition quest = quests.get(questId);
            if (quest == null || !startQuest(player, quest, false, false,selection.getValue())) continue;
            questMessage(player, "accepted", "<yellow>Quest {quest} accepted.</yellow>",
                "quest", renderQuestText(quest, quest.title()));
            if (quest.timeLimitSeconds() > 0)
                questMessage(player, "time-limit", "<yellow>Time limit: {duration}.</yellow>",
                    "duration", formatDuration(quest.timeLimitSeconds()));
            accepted++;
        }
        if (accepted > 0) playQuestStartedSound(player);
    }

    private boolean isQuestMenuOffer(@Nullable ItemStack item, UUID sessionId) {
        if (item == null || !(item.getItemMeta() instanceof BookMeta meta)) return false;
        return sessionId.toString().equals(meta.getPersistentDataContainer().get(questMenuSessionKey, PersistentDataType.STRING));
    }

    private boolean isQuestMenuOffer(@Nullable ItemStack item) {
        if (item == null || !(item.getItemMeta() instanceof BookMeta meta)) return false;
        String rawSession = meta.getPersistentDataContainer().get(questMenuSessionKey, PersistentDataType.STRING);
        UUID owner = bookOwner(item);
        try { return owner != null && UUID.fromString(rawSession).equals(questMenuSessions.get(owner)); }
        catch (IllegalArgumentException | NullPointerException ignored) { return false; }
    }

    private static final class QuestNpcInventoryHolder implements InventoryHolder {
        private final UUID playerId;
        private final UUID sessionId;
        private final String npcProfileId;
        private final Location dropLocation;
        private Inventory inventory;

        private QuestNpcInventoryHolder(UUID playerId, UUID sessionId, String npcProfileId, Location dropLocation) {
            this.playerId = playerId;
            this.sessionId = sessionId;
            this.npcProfileId = npcProfileId;
            this.dropLocation = dropLocation;
        }

        private UUID playerId() { return playerId; }
        private UUID sessionId() { return sessionId; }
        private String npcProfileId() { return npcProfileId; }
        private Location dropLocation() { return dropLocation; }
        private void inventory(Inventory value) { inventory = value; }
        @Override public Inventory getInventory() { return inventory; }
    }

    private @Nullable UUID npcUuid(@Nullable String profileId, @Nullable UUID fixedUuid) {
        QuestNpcProfile profile = profileId == null ? null : npcProfiles.get(profileId);
        return profile != null ? profile.spawnedEntity() : fixedUuid;
    }

    private boolean matchesNpcObjective(Entity entity, String target) {
        if (target.startsWith("profile:")) {
            String actual = entity.getPersistentDataContainer().get(npcProfileKey, PersistentDataType.STRING);
            return target.substring("profile:".length()).equals(actual);
        }
        return entity.getUniqueId().toString().equals(target);
    }

    private void onEntityDeath(EntityDeathEvent event) {
        String profileId = event.getEntity().getPersistentDataContainer().get(npcProfileKey, PersistentDataType.STRING);
        if (profileId != null) {
            event.getDrops().clear();
            event.setDroppedExp(0);
            QuestNpcProfile profile = npcProfiles.get(profileId);
            if (profile != null) {
                profile.spawnedEntity(null);
                recordNpcDeath(profile, event.getEntity().getWorld());
                saveNpcProfiles();
                registerMarkers();
            }
        }
        Player player = event.getEntity().getKiller();
        if (player == null) return;
        for (QuestProgress progress : activeFor(player).values()) {
            QuestDefinition quest = quests.get(progress.questId());
            QuestObjective objective = currentObjective(quest, progress);
            if (objective != null && objective.type() == QuestObjective.Type.KILL
                && (objective.target().equals(event.getEntityType().name())
                    || (objective.target().equals("HOSTILE") && event.getEntity() instanceof Monster))) {
                increment(player, quest, progress, 1);
            }
        }
    }

    private void onPlayerMove(PlayerMoveEvent event) {
        if (event.getTo() == null || event.getFrom().getBlock().equals(event.getTo().getBlock())) return;
        Player player = event.getPlayer();
        for (QuestProgress progress : activeFor(player).values()) {
            QuestDefinition quest = quests.get(progress.questId());
            syncCollectObjective(player, quest, progress);
            QuestObjective objective = currentObjective(quest, progress);
            if (objective == null) continue;
            Location to = event.getTo();
            boolean complete = switch (objective.type()) {
                case LOCATION -> objective.world() != null && objective.world().equals(to.getWorld().getName())
                    && distanceSquared(to, objective) <= objective.radius() * objective.radius();
                case BIOME -> false;
                case ALTITUDE_ABOVE -> to.getY() > objectiveTargetNumber(objective);
                case ALTITUDE_BELOW -> to.getY() < objectiveTargetNumber(objective);
                case UNDERWATER -> (to.getBlock().getType() == Material.WATER || to.getBlock().getType() == Material.BUBBLE_COLUMN)
                    && to.getY() < objectiveTargetNumber(objective);
                case NIGHT -> to.getWorld().getTime() >= 13000 && to.getWorld().getTime() <= 23000;
                case STRUCTURE -> insideStructure(to, objective.target());
                default -> false;
            };
            if (complete) advance(player, quest, progress);
        }
    }

    private void tickBiomeObjectives() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            for (QuestProgress progress : activeFor(player).values()) {
                QuestDefinition quest = quests.get(progress.questId());
                QuestObjective objective = currentObjective(quest, progress);
                if (objective == null || objective.type() != QuestObjective.Type.BIOME) continue;
                boolean inside = player.getLocation().getBlock().getBiome().getKey().getKey().equalsIgnoreCase(objective.target());
                if (inside) {
                    increment(player, quest, progress, 1);
                } else if (progress.objectiveProgress() != 0) {
                    progress.objectiveProgress(0);
                    saveProgress(progress);
                    updateQuestBook(player, quest, progress);
                }
            }
        }
    }

    private void tickQuestTracking() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (isAutoTracking(player.getUniqueId())) updateAutomaticTracking(player);
            else if (trackedQuests.containsKey(player.getUniqueId())) updateQuestTracking(player);
        }
    }

    private void updateAutomaticTracking(Player player) {
        String selected = selectAutomaticQuest(player, System.currentTimeMillis());
        if (selected == null) {
            if (trackedQuests.containsKey(player.getUniqueId())) stopTracking(player.getUniqueId());
        } else trackQuest(player, selected);
    }

    private @Nullable String selectAutomaticQuest(Player player, long now) {
        UUID playerId = player.getUniqueId();
        String activityQuest = autoTrackActivityUntil.getOrDefault(playerId, 0L) > now
            ? autoTrackActivityQuests.get(playerId) : null;
        if (activityQuest == null) {
            autoTrackActivityQuests.remove(playerId);
            autoTrackActivityUntil.remove(playerId);
        }
        return active.getOrDefault(playerId, Map.of()).entrySet().stream()
            .filter(entry -> hasOwnedQuestBook(player, entry.getKey()))
            .map(entry -> automaticTrackingCandidate(playerId, entry.getKey(), entry.getValue(), activityQuest, now))
            .filter(Objects::nonNull)
            .max(Comparator.comparingInt(AutoTrackingCandidate::priority)
                .thenComparingLong(AutoTrackingCandidate::tieBreaker))
            .map(AutoTrackingCandidate::questId).orElse(null);
    }

    private @Nullable AutoTrackingCandidate automaticTrackingCandidate(UUID playerId, String questId,
                                                                         QuestProgress progress,
                                                                         @Nullable String activityQuest,
                                                                         long now) {
        QuestDefinition quest = quests.get(questId);
        if (quest == null) return null;
        QuestObjective objective = currentObjective(quest, progress);
        long remaining = timedQuestSecondsRemaining(playerId, quest, now);
        boolean timed = remaining >= 0;
        boolean urgent = timed && remaining < URGENT_TIMED_QUEST_SECONDS;
        boolean activity = questId.equals(activityQuest);
        boolean ready = isReadyToTurnIn(Bukkit.getPlayer(playerId), quest, progress);
        boolean npc = objective != null && objective.type() == QuestObjective.Type.NPC;
        int priority = automaticTrackingPriority(urgent, activity, ready, npc, timed);
        long tieBreaker = timed && (urgent || priority == 200) ? -remaining
            : attemptStarted.getOrDefault(playerId, Map.of()).getOrDefault(questId, 0L);
        return new AutoTrackingCandidate(questId, priority, tieBreaker);
    }

    static int automaticTrackingPriority(boolean urgentTimed, boolean recentActivity, boolean ready,
                                         boolean npc, boolean timed) {
        if (urgentTimed) return 500;
        if (recentActivity) return 400;
        if (ready) return 300;
        if (npc) return 250;
        if (timed) return 200;
        return 100;
    }

    private record AutoTrackingCandidate(String questId, int priority, long tieBreaker) {}

    private void noteAutomaticTrackingActivity(Player player, QuestDefinition quest) {
        if (!isAutoTracking(player.getUniqueId()) || !hasOwnedQuestBook(player, quest.id())) return;
        autoTrackActivityQuests.put(player.getUniqueId(), quest.id());
        autoTrackActivityUntil.put(player.getUniqueId(), System.currentTimeMillis() + AUTO_TRACK_ACTIVITY_MS);
        updateAutomaticTracking(player);
    }

    private void reconcileAutomaticTracking(Player player) {
        UUID playerId = player.getUniqueId();
        if (!isAutoTracking(playerId) || trackedQuests.containsKey(playerId)) return;
        boolean hasTrackableQuest = active.getOrDefault(playerId, Map.of()).keySet().stream()
            .anyMatch(id -> hasOwnedQuestBook(player, id));
        if (hasTrackableQuest) updateAutomaticTracking(player);
    }

    private void updateQuestTracking(Player player) {
        String questId = trackedQuests.get(player.getUniqueId());
        QuestDefinition quest = questId == null ? null : quests.get(questId);
        QuestProgress progress = quest == null ? null : progress(player, questId);
        if (quest == null || progress == null) {
            stopTracking(player.getUniqueId());
            return;
        }
        if (!hasOwnedQuestBook(player, questId)) {
            if (isAutoTracking(player.getUniqueId())) {
                trackMostRecentQuest(player.getUniqueId());
                return;
            }
            BossBar hidden = trackingBossBars.remove(player.getUniqueId());
            if (hidden != null) player.hideBossBar(hidden);
            return;
        }
        if (!matchesTrackingWorld(trackingWorlds, player.getWorld().getName())) {
            BossBar hidden = trackingBossBars.remove(player.getUniqueId());
            if (hidden != null) player.hideBossBar(hidden);
            return;
        }

        Location target = trackingTarget(player, quest, progress);
        boolean npcDestination = trackingNpcDestination(player, quest, progress);
        String indicator = trackingIndicator(player.getLocation(), target, npcDestination, System.currentTimeMillis());
        String objective = trackingObjectiveText(player, quest, progress);
        Component title = glyph("question_yellow", "!").color(NamedTextColor.YELLOW)
            .append(Component.text(" " + trackingQuestTitle(quest.title()), NamedTextColor.YELLOW))
            .append(Component.text(" - " + (indicator.isEmpty() ? "" : indicator + " ") + objective, NamedTextColor.WHITE));
        BossBar bar = trackingBossBars.computeIfAbsent(player.getUniqueId(), ignored -> {
            BossBar created = BossBar.bossBar(Component.empty(), 0F, BossBar.Color.WHITE, BossBar.Overlay.PROGRESS);
            player.showBossBar(created);
            return created;
        });
        bar.name(title);
        bar.progress(0F);
    }

    static boolean matchesTrackingWorld(List<Pattern> patterns, String worldName) {
        String normalized = worldName.toLowerCase(Locale.ROOT);
        return patterns.stream().anyMatch(pattern -> pattern.matcher(normalized).matches());
    }

    static String trackingQuestTitle(String title) {
        int separator = title.lastIndexOf(": ");
        return separator < 0 ? title : title.substring(separator + 2).trim();
    }

    static String trackingIndicator(Location player, @Nullable Location target, boolean npcDestination, long now) {
        if (target != null && player.getWorld() != null && player.getWorld().equals(target.getWorld()))
            return trackingArrow(player, target);
        return npcDestination && Math.floorDiv(now, 500L) % 2L == 0L ? "·" : "";
    }

    private boolean trackingNpcDestination(Player player, QuestDefinition quest, QuestProgress progress) {
        if (isReadyToTurnIn(player, quest, progress)) return true;
        QuestObjective objective = currentObjective(quest, progress);
        return objective != null && objective.type() == QuestObjective.Type.NPC;
    }

    private String trackingObjectiveText(Player player, QuestDefinition quest, QuestProgress progress) {
        if (isReadyToTurnIn(player, quest, progress))
            return "Return to " + renderQuestText(quest, quest.endNpcName());
        QuestObjective objective = progress.state() == QuestProgress.State.READY
            ? firstMissingCollectObjective(player, quest) : currentObjective(quest, progress);
        if (objective == null) return "Ready";
        String label = renderQuestText(quest, objective.label());
        int objectiveProgress = progress.state() == QuestProgress.State.READY
            ? Math.min(objective.amount(), countMaterial(player.getInventory(), Material.valueOf(objective.target())))
            : progress.objectiveProgress();
        String text = switch (objective.type()) {
            case COLLECT, KILL -> formatTrackedObjective(label, objectiveProgress, objective.amount());
            case BIOME -> label + ": " + progress.objectiveProgress() + "/" + objective.amount() + " seconds";
            case ALTITUDE_ABOVE, ALTITUDE_BELOW -> label + " (Y " + player.getLocation().getBlockY() + ")";
            default -> label;
        };
        long remaining=timedQuestSecondsRemaining(player.getUniqueId(),quest,System.currentTimeMillis());
        if(remaining<0)return text;
        return text.replaceFirst("(?i)\\s+within\\s+.+$", "")+" within "+formatCountdownDisplay(remaining);
    }

    static String formatTrackedObjective(String label, int progress, int amount) {
        label = label.replaceFirst("(?i)\\s+for\\s+.+$", "");
        String count = progress + "/" + amount;
        Matcher amountMatcher = Pattern.compile("(?<!\\d)" + amount + "(?!\\d)").matcher(label);
        String formatted;
        if (amountMatcher.find()) {
            formatted = label.substring(0, amountMatcher.start()) + count + label.substring(amountMatcher.end());
        } else {
            int separator = label.indexOf(' ');
            if (separator < 0) return label + " " + count;
            String subject = label.substring(separator + 1).replaceFirst("(?i)^(?:a|an)\\s+", "");
            formatted = label.substring(0, separator) + " " + count + " " + subject;
        }

        int subjectStart = formatted.indexOf(count) + count.length();
        String prefix = formatted.substring(0, subjectStart);
        String subject = formatted.substring(subjectStart).trim();
        String[] words = subject.split("\\s+");
        StringBuilder titled = new StringBuilder();
        for (String word : words) {
            if (!titled.isEmpty()) titled.append(' ');
            titled.append(word.isEmpty() ? word : Character.toUpperCase(word.charAt(0)) + word.substring(1));
        }
        return prefix + (titled.isEmpty() ? "" : " " + titled);
    }

    private @Nullable Location trackingTarget(Player player, QuestDefinition quest, QuestProgress progress) {
        if (isReadyToTurnIn(player, quest, progress))
            return npcProfileLocation(quest.endNpcProfile(), quest.endNpc());
        if (progress.state() == QuestProgress.State.READY) return null;
        QuestObjective objective = currentObjective(quest, progress);
        if (objective == null) return null;
        return switch (objective.type()) {
            case LOCATION -> objective.world() == null || Bukkit.getWorld(objective.world()) == null ? null
                : new Location(Bukkit.getWorld(objective.world()), objective.x(), objective.y(), objective.z());
            case NPC -> objective.target().startsWith("profile:")
                ? npcProfileLocation(objective.target().substring("profile:".length()), null)
                : entityLocation(objective.target());
            case KILL -> player.getWorld().getNearbyLivingEntities(player.getLocation(), 64D, 64D, 64D,
                    entity -> (entity.getType().name().equals(objective.target())
                        || (objective.target().equals("HOSTILE") && entity instanceof Monster)) && !entity.isDead()).stream()
                .min(java.util.Comparator.comparingDouble(entity -> entity.getLocation().distanceSquared(player.getLocation())))
                .map(Entity::getLocation).orElse(null);
            default -> null;
        };
    }

    private @Nullable Location npcProfileLocation(@Nullable String profileId, @Nullable UUID fixedNpc) {
        if (profileId != null) {
            QuestNpcProfile profile = npcProfiles.get(profileId);
            if (profile == null) return null;
            Entity entity = profile.spawnedEntity() == null ? null : Bukkit.getEntity(profile.spawnedEntity());
            if (entity != null && entity.isValid()) return entity.getLocation();
            return null;
        }
        Entity entity = fixedNpc == null ? null : Bukkit.getEntity(fixedNpc);
        return entity == null ? null : entity.getLocation();
    }

    private @Nullable Location entityLocation(String uuid) {
        try {
            Entity entity = Bukkit.getEntity(UUID.fromString(uuid));
            return entity == null ? null : entity.getLocation();
        } catch (IllegalArgumentException ignored) { return null; }
    }

    static String trackingArrow(Location from, Location target) {
        if (from.getWorld() == null || target.getWorld() == null || !from.getWorld().equals(target.getWorld())) return "";
        double dx = target.getX() - from.getX();
        double dz = target.getZ() - from.getZ();
        if (dx * dx + dz * dz < 4D) return "↑";
        double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));
        double relative = Math.IEEEremainder(targetYaw - from.getYaw(), 360D);
        if (relative >= -45D && relative <= 45D) return "↑";
        if (relative > 45D && relative < 135D) return "→";
        if (relative < -45D && relative > -135D) return "←";
        return "↓";
    }

    private void onTimeSkip(TimeSkipEvent event) {
        if (!"NIGHT_SKIP".equals(event.getSkipReason().name())) return;
        for (Player player : event.getWorld().getPlayers()) {
            if (!player.isSleeping()) continue;
            for (QuestProgress progress : activeFor(player).values()) {
                QuestDefinition quest = quests.get(progress.questId());
                QuestObjective objective = currentObjective(quest, progress);
                if (objective != null && objective.type() == QuestObjective.Type.SLEEP) increment(player, quest, progress, 1);
            }
        }
    }

    private double objectiveTargetNumber(QuestObjective objective) {
        try { return Double.parseDouble(objective.target()); }
        catch (NumberFormatException ignored) { return 0D; }
    }

    private boolean insideStructure(Location location, String target) {
        Structure structure = switch (target.toUpperCase(Locale.ROOT)) {
            case "SHIPWRECK" -> Structure.SHIPWRECK;
            case "SHIPWRECK_BEACHED" -> Structure.SHIPWRECK_BEACHED;
            case "PILLAGER_OUTPOST" -> Structure.PILLAGER_OUTPOST;
            case "OCEAN_RUIN_COLD" -> Structure.OCEAN_RUIN_COLD;
            case "OCEAN_RUIN_WARM" -> Structure.OCEAN_RUIN_WARM;
            case "RUINED_PORTAL" -> Structure.RUINED_PORTAL;
            case "MINESHAFT" -> Structure.MINESHAFT;
            case "BURIED_TREASURE" -> Structure.BURIED_TREASURE;
            default -> null;
        };
        if (structure == null) return false;
        for (GeneratedStructure generated : location.getWorld().getStructures(location.getChunk().getX(), location.getChunk().getZ(), structure))
            if (generated.getBoundingBox().contains(location.getX(), location.getY(), location.getZ())) return true;
        return false;
    }

    private void syncCollectObjective(Player player, @Nullable QuestDefinition quest, QuestProgress progress) {
        QuestObjective objective = currentObjective(quest, progress);
        if (objective == null || objective.type() != QuestObjective.Type.COLLECT) return;
        int previous = progress.objectiveProgress();
        int count = Math.min(objective.amount(), countMaterial(player.getInventory(), Material.valueOf(objective.target())));
        if (count >= objective.amount()) advance(player, quest, progress);
        else if (count != progress.objectiveProgress()) {
            progress.objectiveProgress(count);
            saveProgress(progress);
            updateQuestBook(player, quest, progress);
        }
        if (quest != null && count > previous) noteAutomaticTrackingActivity(player, quest);
    }

    private void syncCollectObjectives(Player player) {
        for (QuestProgress progress : activeFor(player).values()) {
            syncCollectObjective(player, quests.get(progress.questId()), progress);
        }
    }

    private boolean startQuest(Player player, QuestDefinition quest, boolean force) {
        return startQuest(player, quest, force, true);
    }

    private boolean startQuest(Player player, QuestDefinition quest, boolean force, boolean announce) {
        return startQuest(player,quest,force,announce,-1);
    }

    private boolean startQuest(Player player, QuestDefinition quest, boolean force, boolean announce,int preferredSlot) {
        if (!force && !isAvailable(player, quest)) {
            if (announce) questMessage(player, "unavailable", "/error/That quest is not available.");
            return false;
        }
        if (progress(player, quest.id()) != null) {
            if (announce) questMessage(player, "already-active", "/warn/That quest is already active.");
            return false;
        }
        int revision = currentRevision(player.getUniqueId(), quest.id()) + 1;
        ItemStack book = createBook(player, quest, new QuestProgress(player.getUniqueId(), quest.id(), 0, 0,
            quest.objectives().isEmpty() ? QuestProgress.State.READY : QuestProgress.State.ACTIVE), revision);
        PlayerInventory inventory=player.getInventory();
        Map<Integer,ItemStack> overflow;
        if(preferredSlot>=0&&preferredSlot<inventory.getSize()&&inventory.getItem(preferredSlot)==null){
            inventory.setItem(preferredSlot,book);overflow=Map.of();
        }else overflow=inventory.addItem(book);
        if (!overflow.isEmpty()) {
            if (announce) questMessage(player, "inventory-space-required", "/error/Make room in your inventory for the quest book.");
            return false;
        }
        QuestProgress progress = new QuestProgress(player.getUniqueId(), quest.id(), 0, 0,
            quest.objectives().isEmpty() ? QuestProgress.State.READY : QuestProgress.State.ACTIVE);
        activeFor(player).put(quest.id(), progress);
        long startedAt = System.currentTimeMillis();
        attemptStarted.computeIfAbsent(player.getUniqueId(), ignored -> new HashMap<>()).put(quest.id(), startedAt);
        api.database().update("INSERT OR REPLACE INTO quest_attempt_timing(player_uuid,quest_id,started_at) VALUES(?,?,?)", statement -> {
            statement.setString(1, player.getUniqueId().toString()); statement.setString(2, quest.id()); statement.setLong(3, startedAt);
        });
        saveRevision(player.getUniqueId(), quest.id(), revision);
        saveProgress(progress);
        if (isAutoTracking(player.getUniqueId()) && !trackedQuests.containsKey(player.getUniqueId()))
            trackQuest(player, quest.id());
        if (announce) {
            questMessage(player, "started", "/success/Quest started: {quest}", "quest", quest.title());
            if (quest.timeLimitSeconds() > 0) questMessage(player, "time-limit", "<yellow>Time limit: {duration}.</yellow>",
                "duration", formatDuration(quest.timeLimitSeconds()));
            playQuestStartedSound(player);
        }
        refreshMarkers(player);
        return true;
    }

    private void increment(Player player, QuestDefinition quest, QuestProgress progress, int amount) {
        QuestObjective objective = currentObjective(quest, progress);
        if (objective == null) return;
        progress.objectiveProgress(Math.min(objective.amount(), progress.objectiveProgress() + amount));
        if (progress.objectiveProgress() >= objective.amount()) advance(player, quest, progress);
        else { saveProgress(progress); updateQuestBook(player, quest, progress); }
        noteAutomaticTrackingActivity(player, quest);
    }

    private void advance(Player player, QuestDefinition quest, QuestProgress progress) {
        progress.objectiveIndex(progress.objectiveIndex() + 1);
        progress.objectiveProgress(0);
        if (progress.objectiveIndex() >= quest.objectives().size()) {
            progress.state(QuestProgress.State.READY);
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BELL, 1.0F, 1.7F);
            questMessage(player, "ready-to-return", "<yellow>{quest} is complete. Return to {npc}.</yellow>",
                "quest", renderQuestText(quest, quest.title()), "npc", quest.endNpcName());
        } else questMessage(player, "objective-complete", "/success/Quest objective complete.");
        saveProgress(progress);
        updateQuestBook(player, quest, progress);
        refreshMarkers(player);
    }

    private boolean turnIn(Player player, QuestDefinition quest, QuestProgress progress) {
        if (!hasOwnedQuestBook(player, quest.id())) {
            questMessage(player, "book-required", "/error/You must be carrying your quest book to claim the reward.");
            return false;
        }
        if (quest.globalMaxCompletions() > 0 && globalCompletionCount(quest.id()) >= quest.globalMaxCompletions()) {
            failQuest(player, quest, "limited-completed", "Another player completed this limited quest first.");
            return false;
        }
        if (!collectObjectivesSatisfied(player, quest)) {
            questMessage(player, "required-items-missing", "/error/You do not have all required quest items.");
            return false;
        }
        ItemStack[] inventorySnapshot = cloneItems(player.getInventory().getContents());
        for (QuestObjective objective : quest.objectives()) {
            if (objective.type() == QuestObjective.Type.COLLECT && objective.consume()) {
                removeMaterial(player.getInventory(), Material.valueOf(objective.target()), objective.amount());
            }
        }
        List<ItemStack> rewards = createRewardItems(quest);
        Map<Integer, ItemStack> overflow = player.getInventory().addItem(rewards.toArray(ItemStack[]::new));
        if (!overflow.isEmpty()) {
            MailSendResult mailed = api.mailboxes() == null ? MailSendResult.failure("Mailbox feature is unavailable")
                : api.mailboxes().send(new MailSendRequest("Quest Rewards", player.getUniqueId(),
                    "Inventory overflow from quest: " + renderQuestText(quest, quest.title()), new ArrayList<>(overflow.values())));
            if (!mailed.queued()) {
                player.getInventory().setContents(inventorySnapshot);
                questMessage(player, "reward-delivery-failed", "/error/Your reward could not fit and could not be mailed. Make inventory space and try again.");
                return false;
            }
            questMessage(player, "rewards-mailed", "/info/Your inventory was full, so some quest rewards were sent to your mailbox.");
        }
        boolean firstCompletion = completed.computeIfAbsent(player.getUniqueId(), ignored -> new java.util.HashSet<>()).add(quest.id());
        try {
            api.database().update("INSERT OR REPLACE INTO quest_completed(player_uuid,quest_id,completed_at) VALUES(?,?,?)", statement -> {
                statement.setString(1, player.getUniqueId().toString()); statement.setString(2, quest.id()); statement.setLong(3, System.currentTimeMillis());
            });
            cancelQuest(player.getUniqueId(), quest.id());
            removeQuestBooks(player, quest.id());
        } catch (RuntimeException exception) {
            completed.getOrDefault(player.getUniqueId(), Set.of()).remove(quest.id());
            player.getInventory().setContents(inventorySnapshot);
            STEMCraft.getPlugin().getLogger().log(java.util.logging.Level.SEVERE,
                "Could not complete quest '" + quest.id() + "' for " + player.getName(), exception);
            questMessage(player, "save-failed", "/error/The quest could not be saved. Your items were restored; please try again.");
            return false;
        }
        questMessage(player, "completed", "<yellow>Quest {quest} completed.</yellow>",
            "quest", renderQuestText(quest, quest.title()));
        playQuestCompletedSound(player);
        refreshMarkers(player);
        runCompletionSideEffects(player, quest, firstCompletion);
        return true;
    }

    private void runCompletionSideEffects(Player player, QuestDefinition quest, boolean firstCompletion) {
        try {
            api.playerStats().increment(player.getUniqueId(), player.getName(), "quests_completed_total", 1);
            if (firstCompletion) api.playerStats().increment(player.getUniqueId(), player.getName(), "quests_completed_unique", 1);
            STEMCraft.getPlugin().entitlements().onFactsChanged(player.getUniqueId());
        } catch (RuntimeException exception) {
            STEMCraft.getPlugin().getLogger().log(java.util.logging.Level.SEVERE,
                "Quest completion progression failed for '" + quest.id() + "' and " + player.getName(), exception);
        }
        for (String command : quest.rewardCommands()) {
            try {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command
                    .replace("{player}", player.getName()).replace("{uuid}", player.getUniqueId().toString()));
            } catch (RuntimeException exception) {
                STEMCraft.getPlugin().getLogger().log(java.util.logging.Level.SEVERE,
                    "Quest reward command failed for '" + quest.id() + "': " + command, exception);
            }
        }
    }

    private void playQuestStartedSound(Player player) {
        player.playSound(player.getLocation(), Sound.ITEM_BOOK_PAGE_TURN, 0.9F, 0.8F);
        player.playSound(player.getLocation(), Sound.BLOCK_END_PORTAL_FRAME_FILL, 0.75F, 1.25F);
        api.tasks().runLater(5L, () -> {
            if (!player.isOnline()) return;
            player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8F, 1.45F);
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.7F, 1.8F);
        });
    }

    private void playQuestCompletedSound(Player player) {
        player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0F, 1.0F);
        player.playSound(player.getLocation(), Sound.ENTITY_FIREWORK_ROCKET_BLAST, 0.75F, 1.1F);
        api.tasks().runLater(6L, () -> {
            if (!player.isOnline()) return;
            player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0F, 0.9F);
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8F, 1.5F);
        });
        api.tasks().runLater(12L, () -> {
            if (player.isOnline()) player.playSound(player.getLocation(), Sound.ENTITY_FIREWORK_ROCKET_TWINKLE, 0.7F, 1.2F);
        });
    }

    static List<ItemStack> createRewardItems(QuestDefinition quest) {
        List<ItemStack> result = new ArrayList<>();
        for (QuestRewardItem reward : quest.rewardItems()) {
            int remaining = reward.amount();
            int stackSize = reward.material().getMaxStackSize();
            while (remaining > 0) {
                int amount = Math.min(stackSize, remaining);
                ItemStack item = new ItemStack(reward.material(), amount);
                if (reward.name() != null || !reward.lore().isEmpty() || reward.unbreakable()) {
                    var meta = item.getItemMeta();
                    if (reward.name() != null) meta.displayName(Component.text(reward.name(), NamedTextColor.GOLD)
                        .decoration(TextDecoration.ITALIC, false));
                    if (!reward.lore().isEmpty()) meta.lore(reward.lore().stream().map(line ->
                        Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)).toList());
                    meta.setUnbreakable(reward.unbreakable());
                    item.setItemMeta(meta);
                }
                result.add(item);
                remaining -= amount;
            }
        }
        return result;
    }

    private static ItemStack[] cloneItems(ItemStack[] items) {
        ItemStack[] copy = new ItemStack[items.length];
        for (int i = 0; i < items.length; i++) copy[i] = items[i] == null ? null : items[i].clone();
        return copy;
    }

    private boolean speak(Player player, QuestDefinition quest, String state, String npcName) {
        List<String> choices = quest.dialogue(state);
        if (choices.isEmpty()) return false;
        String line = choices.get(ThreadLocalRandom.current().nextInt(choices.size()));
        line = renderQuestText(quest, line).replace("{npc}", npcName);
        player.sendMessage(Component.text(npcName + ": ", NamedTextColor.GOLD)
            .append(Component.text(line, NamedTextColor.WHITE)));
        return true;
    }

    private boolean speakNpcProfileIdle(Player player, Entity entity) {
        String profileId = entity.getPersistentDataContainer().get(npcProfileKey, PersistentDataType.STRING);
        QuestNpcProfile profile = profileId == null ? null : npcProfiles.get(profileId);
        if (profile == null) {
            profile = npcProfiles.values().stream()
                .filter(candidate -> entity.getUniqueId().equals(candidate.spawnedEntity()))
                .findFirst().orElse(null);
        }
        if (profile == null || profile.idleDialogue().isEmpty()) return false;
        String line = profile.idleDialogue().get(ThreadLocalRandom.current().nextInt(profile.idleDialogue().size()));
        player.sendMessage(Component.text(profile.name() + ": ", NamedTextColor.GOLD)
            .append(Component.text(line, NamedTextColor.WHITE)));
        return true;
    }

    private String npcName(Entity entity, String fallback) {
        return entity.customName() == null || TextUtil.plain(entity.customName()).isBlank()
            ? fallback : TextUtil.plain(entity.customName());
    }

    private String renderQuestText(QuestDefinition quest, String text) {
        return text.replace("{start-npc}", quest.startNpcName()).replace("{end-npc}", quest.endNpcName());
    }

    private static boolean collectObjectivesSatisfied(Player player, QuestDefinition quest) {
        return firstMissingCollectObjective(player, quest) == null;
    }

    static boolean isReadyToTurnIn(@Nullable Player player, QuestDefinition quest, QuestProgress progress) {
        return player != null && progress.state() == QuestProgress.State.READY
            && collectObjectivesSatisfied(player, quest);
    }

    static @Nullable QuestObjective firstMissingCollectObjective(Player player, QuestDefinition quest) {
        for (QuestObjective objective : quest.objectives()) {
            if (objective.type() == QuestObjective.Type.COLLECT
                && countMaterial(player.getInventory(), Material.valueOf(objective.target())) < objective.amount()) return objective;
        }
        return null;
    }

    private boolean isAvailable(Player player, QuestDefinition quest) {
        if (!quest.enabled() || progress(player, quest.id()) != null) return false;
        if (quest.globalMaxCompletions() > 0 && globalCompletionCount(quest.id()) >= quest.globalMaxCompletions()) return false;
        if (quest.restartCooldownSeconds() > 0 && cooldownActive(player, quest)) return false;
        Set<String> done = completed.getOrDefault(player.getUniqueId(), Set.of());
        return (quest.repeatable() || !done.contains(quest.id())) && done.containsAll(quest.requirements());
    }

    private String questState(@Nullable Player player, QuestDefinition quest) {
        if (player == null) return quest.enabled() ? "ENABLED" : "DISABLED";
        QuestProgress progress = progress(player, quest.id());
        if (progress != null) return progress.state().name();
        if (completed.getOrDefault(player.getUniqueId(), Set.of()).contains(quest.id())) return "DONE";
        return isAvailable(player, quest) ? "AVAILABLE" : "LOCKED";
    }

    private void registerMarkers() {
        for (QuestDefinition quest : quests.values()) {
            deleteMarkers(quest);
            if (!quest.enabled()) continue;
            UUID startNpc = npcUuid(quest.startNpcProfile(), quest.startNpc());
            UUID endNpc = npcUuid(quest.endNpcProfile(), quest.endNpc());
            if (startNpc != null) api.holograms().createDynamic(HOLOGRAM_TYPE, markerKey(quest, "start"), startNpc, 3.0D,
                player -> isAvailable(player, quest), player -> glyph("question_yellow", "?"));
            if (endNpc != null) api.holograms().createDynamic(HOLOGRAM_TYPE, markerKey(quest, "end"), endNpc, 3.0D,
                player -> { QuestProgress progress = progress(player, quest.id()); return progress != null && isReadyToTurnIn(player, quest, progress); },
                player -> glyph("exclamation_yellow", "!"));
            for (int i = 0; i < quest.objectives().size(); i++) {
                QuestObjective objective = quest.objectives().get(i);
                if (objective.type() != QuestObjective.Type.NPC) continue;
                try {
                    int index = i;
                    api.holograms().createDynamic(HOLOGRAM_TYPE, markerKey(quest, "objective-" + i), UUID.fromString(objective.target()), 3.0D,
                        player -> { QuestProgress progress = progress(player, quest.id()); return progress != null && progress.objectiveIndex() == index; },
                        player -> glyph("exclamation_yellow", "!"));
                } catch (IllegalArgumentException ignored) { }
            }
        }
    }

    private void deleteMarkers(QuestDefinition quest) {
        api.holograms().deleteDynamic(HOLOGRAM_TYPE, markerKey(quest, "start"));
        api.holograms().deleteDynamic(HOLOGRAM_TYPE, markerKey(quest, "end"));
        for (int i = 0; i < quest.objectives().size(); i++) api.holograms().deleteDynamic(HOLOGRAM_TYPE, markerKey(quest, "objective-" + i));
    }

    private void refreshMarkers(Player player) {
        for (QuestDefinition quest : quests.values()) {
            api.holograms().refreshDynamic(HOLOGRAM_TYPE, markerKey(quest, "start"), player);
            api.holograms().refreshDynamic(HOLOGRAM_TYPE, markerKey(quest, "end"), player);
            for (int i = 0; i < quest.objectives().size(); i++) api.holograms().refreshDynamic(HOLOGRAM_TYPE, markerKey(quest, "objective-" + i), player);
        }
    }

    private String markerKey(QuestDefinition quest, String role) { return quest.id() + ":" + role; }

    private Component glyph(String token, String fallback) {
        String marker = ":" + token + ":";
        String resolved = api.messages().tokens().apply(marker);
        return Component.text(marker.equals(resolved) ? fallback : resolved);
    }

    private void initializeBundledDefinitions() {
        try {
            loadBundledDefinitions(EXAMPLE_RESOURCE);
            loadBundledNpcProfiles(NPC_EXAMPLE_RESOURCE);
            loadBundledDefinitions(CAMPAIGN_RESOURCE);
            loadBundledNpcProfiles(CAMPAIGN_RESOURCE);
            saveDefinitions();
            saveNpcProfiles();
        } catch (IOException ex) {
            api.messages().error("Could not initialize bundled quests: {error}", "error", ex.getMessage());
        }
    }

    private void loadBundledDefinitions(String resource) throws IOException {
        try (InputStream stream = STEMCraft.getPlugin().getResource(resource)) {
            if (stream == null) throw new IOException("Missing resource " + resource);
            QuestDefinitionStore.load(new InputStreamReader(stream, StandardCharsets.UTF_8)).forEach(quests::putIfAbsent);
        }
    }

    private void loadBundledNpcProfiles(String resource) throws IOException {
        try (InputStream stream = STEMCraft.getPlugin().getResource(resource)) {
            if (stream == null) throw new IOException("Missing resource " + resource);
            QuestNpcProfileStore.load(new InputStreamReader(stream, StandardCharsets.UTF_8)).forEach(npcProfiles::putIfAbsent);
        }
    }

    private ItemStack createBook(Player owner, QuestDefinition quest, QuestProgress progress, int revision) {
        ItemStack item = new ItemStack(Material.WRITTEN_BOOK);
        BookMeta meta = (BookMeta) item.getItemMeta();
        meta.title(Component.text(renderQuestText(quest, quest.title())));
        meta.author(Component.text(quest.author()));
        meta.displayName(nonItalic(renderQuestText(quest, quest.title()), NamedTextColor.GOLD));
        meta.lore(bookLore(owner, quest, progress));
        meta.addPages(bookPages(quest, progress, PlayerUtil.isBedrock(owner)).toArray(Component[]::new));
        meta.getPersistentDataContainer().set(questIdKey, PersistentDataType.STRING, quest.id());
        meta.getPersistentDataContainer().set(questOwnerKey, PersistentDataType.STRING, owner.getUniqueId().toString());
        meta.getPersistentDataContainer().set(questRevisionKey, PersistentDataType.INTEGER, revision);
        item.setItemMeta(meta);
        return item;
    }

    private List<Component> bookLore(Player player, QuestDefinition quest, QuestProgress progress) {
        List<Component> lore = new ArrayList<>();
        lore.add(nonItalic("Quest Book", NamedTextColor.YELLOW));
        lore.add(nonItalic("By " + quest.author(), NamedTextColor.GRAY));
        lore.add(Component.empty());
        appendWrappedLore(lore, renderQuestText(quest, quest.shortDescription()), NamedTextColor.WHITE);
        lore.add(Component.empty());
        if (!quest.objectives().isEmpty()) {
            QuestObjective missing = progress.state() == QuestProgress.State.READY
                ? firstMissingCollectObjective(player, quest) : null;
            int index = Math.min(progress.objectiveIndex(), quest.objectives().size() - 1);
            QuestObjective objective = missing == null ? quest.objectives().get(index) : missing;
            int amount = missing != null
                ? Math.min(objective.amount(), countMaterial(player.getInventory(), Material.valueOf(objective.target())))
                : progress.state() == QuestProgress.State.READY ? objective.amount() : progress.objectiveProgress();
            lore.add(nonItalic(objectiveProgressName(quest, objective) + ": " + amount + "/" + objective.amount(), NamedTextColor.GRAY));
        }
        lore.add(Component.empty());
        appendWrappedLore(lore, "Rewards: " + renderQuestText(quest, quest.rewardText()), NamedTextColor.GREEN);
        return lore;
    }

    private void appendWrappedLore(List<Component> lore, String text, NamedTextColor color) {
        for (String line : wrapLoreText(text, 38)) lore.add(nonItalic(line, color));
    }

    static List<String> wrapLoreText(String text, int maxLength) {
        if (text == null || text.isBlank()) return List.of();
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.trim().split("\\s+")) {
            if (line.isEmpty()) {
                line.append(word);
            } else if (line.length() + 1 + word.length() <= maxLength) {
                line.append(' ').append(word);
            } else {
                lines.add(line.toString());
                line.setLength(0);
                line.append(word);
            }
        }
        if (!line.isEmpty()) lines.add(line.toString());
        return lines;
    }

    private Component nonItalic(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private List<Component> bookPages(QuestDefinition quest, QuestProgress progress, boolean bedrock) {
        List<Component> pages = new ArrayList<>();
        pages.add(Component.text(renderQuestText(quest, quest.title()) + "\n\n", NamedTextColor.BLACK, TextDecoration.BOLD)
            .append(Component.text(renderQuestText(quest, quest.description()), NamedTextColor.BLACK).decoration(TextDecoration.BOLD, false))
            .append(quest.timeLimitSeconds() > 0 ? Component.text("\n\nTime limit: " + formatDuration(quest.timeLimitSeconds()), NamedTextColor.DARK_RED) : Component.empty()));
        Component objectives = Component.text("Objectives\n\n", NamedTextColor.BLACK, TextDecoration.BOLD);
        for (int i = 0; i < quest.objectives().size(); i++) {
            QuestObjective objective = quest.objectives().get(i);
            objectives = objectives.append(Component.text(renderQuestText(quest, objective.label()) + "\n", NamedTextColor.BLACK)
                .decoration(TextDecoration.BOLD, false));
        }
        Component rewards = Component.text("\nRewards\n", NamedTextColor.BLACK, TextDecoration.BOLD)
            .append(Component.text("You will receive:\n", NamedTextColor.BLACK).decoration(TextDecoration.BOLD, false));
        if (quest.rewardItems().isEmpty()) rewards = rewards.append(Component.text("- "
            + renderQuestText(quest, quest.rewardText()) + "\n", NamedTextColor.BLACK).decoration(TextDecoration.BOLD, false));
        else for (QuestRewardItem item : quest.rewardItems()) rewards = rewards.append(Component.text("- "
            + rewardItemName(item) + "\n", NamedTextColor.BLACK).decoration(TextDecoration.BOLD, false));
        int experience = experienceReward(quest);
        if (experience > 0) rewards = rewards.append(Component.text("- " + experience + " XP\n", NamedTextColor.BLACK)
            .decoration(TextDecoration.BOLD, false));
        pages.add(objectives.append(rewards));
        pages.add(bookActions(quest.id(), renderQuestText(quest, quest.title()), bedrock));
        return pages;
    }

    static Component bookActions(String questId, String questTitle, boolean bedrock) {
        String trackCommand = "/quest track " + questId;
        String abandonCommand = "/quest abandon " + questId;
        Component actions = Component.text("Quest actions\n\n", NamedTextColor.BLACK, TextDecoration.BOLD);
        if (bedrock) {
            actions = actions.append(Component.text(trackCommand + "\n\n" + abandonCommand, NamedTextColor.DARK_RED)
                .decoration(TextDecoration.BOLD, false));
        } else {
            actions = actions.append(Component.text("[Track]", NamedTextColor.DARK_GREEN)
                    .decoration(TextDecoration.BOLD, false)
                    .clickEvent(ClickEvent.runCommand(trackCommand))
                    .hoverEvent(HoverEvent.showText(Component.text("Track " + questTitle))))
                .append(Component.text("  "))
                .append(Component.text("[Abandon]", NamedTextColor.DARK_RED)
                    .decoration(TextDecoration.BOLD, false)
                    .clickEvent(ClickEvent.runCommand(abandonCommand))
                    .hoverEvent(HoverEvent.showText(Component.text("Abandon " + questTitle))));
        }
        return actions;
    }

    private String objectiveProgressName(QuestDefinition quest, QuestObjective objective) {
        if ((objective.type() == QuestObjective.Type.COLLECT || objective.type() == QuestObjective.Type.KILL)
            && objective.target() != null && !objective.target().isBlank()) return friendlyName(objective.target());
        return objective.label() == null || objective.label().isBlank() ? "Progress" : renderQuestText(quest, objective.label());
    }

    private String rewardItemName(QuestRewardItem item) {
        String name = item.name() == null ? friendlyName(item.material().name()) : item.name();
        return item.amount() + " " + name + (item.name() != null || item.amount() == 1 || uncountable(item.material()) ? "" : "s");
    }

    static int experienceReward(QuestDefinition quest) {
        int total = 0;
        for (String command : quest.rewardCommands()) {
            Matcher matcher = EXPERIENCE_REWARD.matcher(command.trim());
            if (matcher.matches()) total += Integer.parseInt(matcher.group(1));
        }
        return total;
    }

    private String friendlyName(String value) {
        String[] words = value.toLowerCase(Locale.ROOT).replace('_', ' ').split(" ");
        StringBuilder result = new StringBuilder();
        for (String word : words) {
            if (!result.isEmpty()) result.append(' ');
            result.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return result.toString();
    }

    private boolean uncountable(Material material) {
        return Set.of(Material.COD, Material.COOKED_COD, Material.SALMON, Material.COOKED_SALMON, Material.BREAD).contains(material);
    }


    private void updateQuestBook(Player player, QuestDefinition quest, QuestProgress progress) {
        PlayerInventory inventory = player.getInventory();
        for (int i = 0; i < inventory.getSize(); i++) {
            ItemStack item = inventory.getItem(i);
            if (quest.id().equals(bookQuestId(item)) && player.getUniqueId().equals(bookOwner(item)) && isCurrentQuestBook(item))
                inventory.setItem(i, createBook(player, quest, progress, currentRevision(player.getUniqueId(), quest.id())));
        }
    }

    private ItemStack obfuscatedCopy(ItemStack item) {
        ItemStack copy = item.clone();
        if (!(copy.getItemMeta() instanceof BookMeta meta)) return copy;
        int shift = ThreadLocalRandom.current().nextInt(1, 26);
        List<Component> scrambledPages = meta.pages().stream()
            .map(PlainTextComponentSerializer.plainText()::serialize)
            .<Component>map(page -> Component.text(obfuscateBookText(page, shift), NamedTextColor.DARK_GRAY))
            .toList();
        meta.pages(scrambledPages);
        copy.setItemMeta(meta);
        return copy;
    }

    private void onQuestBookOpen(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK)) return;
        ItemStack book = event.getItem();
        UUID owner = bookOwner(book);
        if (owner == null) return;
        if (!isCurrentQuestBook(book)) {
            event.setCancelled(true);
            event.getPlayer().getInventory().setItemInMainHand(null);
            questMessage(event.getPlayer(), "old-book-removed", "/warn/This old quest book fades away.");
            return;
        }
        if (owner.equals(event.getPlayer().getUniqueId())) {
            refreshOwnedBooks(event.getPlayer());
            return;
        }
        event.setCancelled(true);
        event.getPlayer().openBook(obfuscatedCopy(book));
    }

    private void validateInventory(Inventory inventory) {
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            ItemStack item = inventory.getItem(slot);
            if (bookQuestId(item) != null && !isQuestMenuOffer(item) && !isCurrentQuestBook(item)) inventory.setItem(slot, null);
        }
    }

    private void refreshOwnedBooks(Player player) {
        for (QuestProgress progress : activeFor(player).values()) {
            QuestDefinition quest = quests.get(progress.questId());
            if (quest != null) updateQuestBook(player, quest, progress);
        }
    }

    static String obfuscateBookText(String text, int shift) {
        int letterShift = Math.floorMod(shift, 26);
        int numberShift = Math.floorMod(shift, 10);
        StringBuilder result = new StringBuilder(text.length());
        for (char character : text.toCharArray()) {
            if (character >= 'a' && character <= 'z') result.append((char) ('a' + (character - 'a' + letterShift) % 26));
            else if (character >= 'A' && character <= 'Z') result.append((char) ('A' + (character - 'A' + letterShift) % 26));
            else if (character >= '0' && character <= '9') result.append((char) ('0' + (character - '0' + numberShift) % 10));
            else result.append(character);
        }
        return result.toString();
    }

    private boolean cancelQuest(UUID player, String questId) {
        Map<String, QuestProgress> values = active.get(player);
        if (values == null || values.remove(questId) == null) return false;
        boolean wasTracked = questId.equals(trackedQuests.get(player));
        if (wasTracked) stopTracking(player);
        api.database().update("DELETE FROM quest_progress WHERE player_uuid=? AND quest_id=?", statement -> {
            statement.setString(1, player.toString()); statement.setString(2, questId);
        });
        Map<String, Long> timings = attemptStarted.get(player);
        if (timings != null) timings.remove(questId);
        Map<String, Long> countdowns = timedQuestRemaining.get(player);
        if (countdowns != null) countdowns.remove(questId);
        api.database().update("DELETE FROM quest_attempt_timing WHERE player_uuid=? AND quest_id=?", statement -> {
            statement.setString(1, player.toString()); statement.setString(2, questId);
        });
        if (wasTracked && isAutoTracking(player)) trackMostRecentQuest(player);
        return true;
    }

    private int globalCompletionCount(String questId) {
        Integer count = api.database().querySingleMapped("SELECT COUNT(*) AS total FROM quest_completed WHERE quest_id=?",
            statement -> statement.setString(1, questId), result -> result.getInt("total"));
        return count == null ? 0 : count;
    }

    private void expireTimedQuests() {
        long now = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) {
            List<QuestDefinition> expired = new ArrayList<>();
            for (QuestProgress progress : activeFor(player).values()) {
                QuestDefinition quest = quests.get(progress.questId());
                long started = attemptStarted.getOrDefault(player.getUniqueId(), Map.of()).getOrDefault(progress.questId(), now);
                if (quest != null && quest.timeLimitSeconds() > 0) {
                    long remaining=Math.max(0L,(started+quest.timeLimitSeconds()*1000L-now+999L)/1000L);
                    announceTimedQuestCountdown(player,quest,remaining);
                    if(remaining==0)expired.add(quest);
                }
            }
            for (QuestDefinition quest : expired) failQuest(player, quest, "time-ran-out", "Time ran out.");
        }
    }

    private void announceTimedQuestCountdown(Player player,QuestDefinition quest,long remaining){
        Map<String,Long> values=timedQuestRemaining.computeIfAbsent(player.getUniqueId(),ignored->new HashMap<>());
        Long previous=values.put(quest.id(),remaining);if(previous==null)return;
        long threshold=countdownThresholdCrossed(quest.timeLimitSeconds(),previous,remaining);
        if(threshold<=0)return;
        boolean urgent = threshold <= 15;
        questMessage(player, urgent ? "countdown-urgent" : "countdown",
            urgent ? "<red>{quest}: {remaining} remaining.</red>" : "<yellow>{quest}: {remaining} remaining.</yellow>",
            "quest", quest.title(), "remaining", formatCountdownExact(threshold));
    }

    static long countdownThresholdCrossed(long total,long previous,long remaining){
        long crossed=-1;
        long highestQuarterHour=(total/900)*900;
        for(long threshold=highestQuarterHour;threshold>=900;threshold-=900)
            if(threshold<total&&previous>threshold&&remaining<=threshold)crossed=threshold;
        for(long threshold:new long[]{600,300,120,60,45,30,15,10,5})
            if(threshold<total&&previous>threshold&&remaining<=threshold)crossed=threshold;
        return crossed;
    }

    private long timedQuestSecondsRemaining(UUID playerId,QuestDefinition quest,long now){
        if(quest.timeLimitSeconds()<=0)return -1;
        Long started=attemptStarted.getOrDefault(playerId,Map.of()).get(quest.id());
        return started==null?-1:Math.max(0L,(started+quest.timeLimitSeconds()*1000L-now+999L)/1000L);
    }

    static String formatCountdownDisplay(long remaining){
        if(remaining>60)return ((remaining+59)/60)+" minutes";
        if(remaining==60)return "1 minute";
        if(remaining>45)return "1 minute";
        if(remaining>30)return "45 seconds";
        if(remaining>15)return "30 seconds";
        if(remaining>10)return "15 seconds";
        if(remaining>5)return "10 seconds";
        if(remaining>0)return "5 seconds";
        return "0 seconds";
    }

    private static String formatCountdownExact(long seconds){
        if(seconds>=60&&seconds%60==0)return (seconds/60)+" minute"+(seconds==60?"":"s");
        return seconds+" seconds";
    }

    private void failQuest(Player player, QuestDefinition quest, String reasonKey, String fallbackReason) {
        long failedAt = System.currentTimeMillis();
        String reason = questMessageText("failure-reasons." + reasonKey, fallbackReason);
        cancelQuest(player.getUniqueId(), quest.id());
        removeQuestBooks(player, quest.id());
        api.database().update("INSERT OR REPLACE INTO quest_failure(player_uuid,quest_id,failed_at,reason) VALUES(?,?,?,?)", statement -> {
            statement.setString(1, player.getUniqueId().toString()); statement.setString(2, quest.id());
            statement.setLong(3, failedAt); statement.setString(4, reason);
        });
        questMessage(player, "failed", "<red>{quest} failed. {reason}</red>",
            "quest", quest.title(), "reason", reason);
        refreshMarkers(player);
    }

    private String questMessageText(String key, String fallback) {
        return getConfigSection().getString("messages." + key, fallback);
    }

    private void questMessage(Player player, String key, String fallback, Object... placeholders) {
        api.messages().send(player, questMessageText(key, fallback), placeholders);
    }

    private String formatDuration(long seconds) {
        if (seconds % 86400 == 0) return (seconds / 86400) + " day" + (seconds == 86400 ? "" : "s");
        if (seconds % 3600 == 0) return (seconds / 3600) + " hour" + (seconds == 3600 ? "" : "s");
        if (seconds % 60 == 0) return (seconds / 60) + " minute" + (seconds == 60 ? "" : "s");
        return seconds + " seconds";
    }

    private void saveProgress(QuestProgress progress) {
        api.database().update("INSERT OR REPLACE INTO quest_progress(player_uuid,quest_id,objective_index,objective_progress,state) VALUES(?,?,?,?,?)", statement -> {
            statement.setString(1, progress.playerUuid().toString()); statement.setString(2, progress.questId());
            statement.setInt(3, progress.objectiveIndex()); statement.setInt(4, progress.objectiveProgress()); statement.setString(5, progress.state().name());
        });
    }

    private Map<String, QuestProgress> activeFor(Player player) { return active.computeIfAbsent(player.getUniqueId(), ignored -> new HashMap<>()); }
    private @Nullable QuestProgress progress(Player player, String questId) { return activeFor(player).get(questId); }
    private @Nullable QuestObjective currentObjective(@Nullable QuestDefinition quest, QuestProgress progress) {
        return quest == null || progress.state() == QuestProgress.State.READY || progress.objectiveIndex() >= quest.objectives().size()
            ? null : quest.objectives().get(progress.objectiveIndex());
    }

    private @Nullable QuestDefinition quest(String id, CommandContext ctx) {
        QuestDefinition value = id == null ? null : quests.get(normalizeId(id));
        if (value == null) ctx.error("Quest not found: {quest}", "quest", String.valueOf(id));
        return value;
    }

    private @Nullable Entity targetedEntity(CommandContext ctx) {
        if (!ctx.isPlayer()) return null;
        Entity entity = ctx.asPlayer().getTargetEntity(8);
        if (!(entity instanceof LivingEntity)) { ctx.error("Look directly at a living entity within 8 blocks."); return null; }
        return entity;
    }

    private String bookQuestId(@Nullable ItemStack item) {
        return item == null || !(item.getItemMeta() instanceof BookMeta meta) ? null
            : meta.getPersistentDataContainer().get(questIdKey, PersistentDataType.STRING);
    }

    private @Nullable UUID bookOwner(@Nullable ItemStack item) {
        if (item == null || !(item.getItemMeta() instanceof BookMeta meta)) return null;
        String raw = meta.getPersistentDataContainer().get(questOwnerKey, PersistentDataType.STRING);
        try { return raw == null ? null : UUID.fromString(raw); } catch (IllegalArgumentException ignored) { return null; }
    }

    private @Nullable Integer bookRevision(@Nullable ItemStack item) {
        return item == null || !(item.getItemMeta() instanceof BookMeta meta) ? null
            : meta.getPersistentDataContainer().get(questRevisionKey, PersistentDataType.INTEGER);
    }

    private int currentRevision(UUID player, String questId) {
        return revisions.getOrDefault(player, Map.of()).getOrDefault(questId, 0);
    }

    private void saveRevision(UUID player, String questId, int revision) {
        revisions.computeIfAbsent(player, ignored -> new HashMap<>()).put(questId, revision);
        api.database().update("INSERT OR REPLACE INTO quest_attempt_revision(player_uuid,quest_id,revision) VALUES(?,?,?)", statement -> {
            statement.setString(1, player.toString()); statement.setString(2, questId); statement.setInt(3, revision);
        });
    }

    private boolean isCurrentQuestBook(@Nullable ItemStack item) {
        String questId = bookQuestId(item);
        UUID owner = bookOwner(item);
        if (questId == null || owner == null) return true;
        QuestProgress progress = active.getOrDefault(owner, Map.of()).get(questId);
        if (progress == null) return false;
        int current = currentRevision(owner, questId);
        Integer bookRevision = bookRevision(item);
        return bookRevision != null ? bookRevision == current : current == 1;
    }

    private boolean hasOwnedQuestBook(Player player, String questId) {
        return ownedQuestBook(player, questId) != null;
    }

    private @Nullable ItemStack ownedQuestBook(Player player, String questId) {
        for (ItemStack item : player.getInventory().getContents())
            if (questId.equals(bookQuestId(item)) && player.getUniqueId().equals(bookOwner(item)) && isCurrentQuestBook(item)) return item;
        return null;
    }

    private void removeQuestBooks(Player player, String questId) {
        PlayerInventory inventory = player.getInventory();
        for (int i = 0; i < inventory.getSize(); i++) {
            ItemStack item = inventory.getItem(i);
            if (questId.equals(bookQuestId(item)) && player.getUniqueId().equals(bookOwner(item))) inventory.setItem(i, null);
        }
    }

    static int countMaterial(PlayerInventory inventory, Material material) {
        int count = 0;
        for (ItemStack item : inventory.getStorageContents()) if (item != null && item.getType() == material) count += item.getAmount();
        return count;
    }

    static void removeMaterial(PlayerInventory inventory, Material material, int amount) {
        int remaining = amount;
        for (int i = 0; i < inventory.getStorageContents().length && remaining > 0; i++) {
            ItemStack item = inventory.getItem(i);
            if (item == null || item.getType() != material) continue;
            int take = Math.min(remaining, item.getAmount());
            item.setAmount(item.getAmount() - take);
            remaining -= take;
        }
    }

    static double distanceSquared(Location location, QuestObjective objective) {
        double dx = location.getX() - objective.x();
        double dy = location.getY() - objective.y();
        double dz = location.getZ() - objective.z();
        return dx * dx + dy * dy + dz * dz;
    }

    static String normalizeId(String raw) {
        if (raw == null) return "";
        return raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]+", "-").replaceAll("^-+|-+$", "");
    }

    private static String join(List<String> values, int start) { return String.join(" ", values.subList(start, values.size())); }
    private static int countMaterial(PlayerInventory inventory, String material) { return countMaterial(inventory, Material.valueOf(material)); }
}

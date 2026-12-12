package dev.stemcraft.service;

import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.command.CommandContext;
import dev.stemcraft.api.config.ConfigSection;
import dev.stemcraft.api.config.ConfigSectionView;
import dev.stemcraft.api.service.player.PlayerService.ResolvedPlayer;
import dev.stemcraft.api.service.playerstats.PlayerStatDefinition;
import dev.stemcraft.api.service.playerreset.*;
import dev.stemcraft.api.util.PermissionUtil;
import dev.stemcraft.api.util.chatmenu.ChatMenuUtil;
import dev.stemcraft.api.util.chatmenu.ChatMenuStyle;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.node.Node;
import net.luckperms.api.node.NodeType;
import net.luckperms.api.node.types.InheritanceNode;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Central source of truth for calculated/manual entitlements and visible badges. */
public final class EntitlementService extends BaseService {
    private static final String ADMIN_PERMISSION = "stemcraft.entitlements.admin";
    private static final Pattern ID = Pattern.compile("^[a-z0-9][a-z0-9_.-]*$");
    private static final Pattern BADGE_PLACEHOLDER = Pattern.compile("\\{badge(?:-([1-9][0-9]*))?}");
    private static final Pattern DURATION = Pattern.compile("^([1-9][0-9]*)([dhw])$", Pattern.CASE_INSENSITIVE);
    private static final long HOURLY_TICKS = 20L * 60L * 60L;
    private static final String BADGE_EXPIRY_TASK = "entitlements:badge-expiry";

    private final MiniMessage miniMessage = MiniMessage.miniMessage();
    private final Map<String, EntitlementDefinition> entitlements = new LinkedHashMap<>();
    private final Map<String, BadgeDefinition> badges = new LinkedHashMap<>();
    private final Map<UUID, Set<String>> applied = new ConcurrentHashMap<>();
    private final Map<UUID, Set<String>> directBadges = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, Long>> directBadgeExpiries = new ConcurrentHashMap<>();
    private final Map<UUID, Set<String>> manualEntitlements = new ConcurrentHashMap<>();
    private final Map<UUID, Set<String>> revokedEntitlements = new ConcurrentHashMap<>();
    private final Map<UUID, Set<String>> revokedBadges = new ConcurrentHashMap<>();
    private String badgePrefix = " ";
    private String badgeSeparator = "";
    private String badgeSuffix = "";

    public EntitlementService(STEMCraft plugin, STEMCraftAPI api) {
        super(plugin, api, "entitlements");
    }

    @Override
    public void onEnable() {
        createTables();
        loadConfig();
        loadApplied();
        repairCalculatedManualAwards();
        registerCommands();
        api.events().register(PlayerJoinEvent.class, event -> recalculate(event.getPlayer().getUniqueId()));
        api.tasks().repeating("entitlements:rolling-recalculation", HOURLY_TICKS, HOURLY_TICKS,
            () -> knownPlayers().forEach(this::recalculate));
        api.tasks().repeating(BADGE_EXPIRY_TASK, 1200L, 1200L, this::expireDirectBadges);
        Bukkit.getOnlinePlayers().forEach(player -> recalculate(player.getUniqueId()));
        api.playerResets().register(new PlayerResetHandler() {
            public @NotNull String id() { return "entitlements-and-badges"; }
            public @NotNull Set<PlayerResetScope> scopes() { return Set.of(PlayerResetScope.PROGRESSION, PlayerResetScope.GAMEPLAY, PlayerResetScope.COMPLETE); }
            public int priority() { return 110; }
            public @NotNull PlayerResetPreview preview(@NotNull PlayerResetContext context) {
                int count = applied.getOrDefault(context.playerUuid(), Set.of()).size() + directBadges.getOrDefault(context.playerUuid(), Set.of()).size();
                return new PlayerResetPreview("Entitlements, badges and reset suppressions", count);
            }
            public void reset(@NotNull PlayerResetContext context) {
                resetAll(context.playerUuid());
            }
        });
    }

    @Override
    public void onReload() {
        super.onReload();
        loadConfig();
        repairCalculatedManualAwards();
        knownPlayers().forEach(this::recalculate);
    }

    @Override
    public void onDisable() {
        api.tasks().cancel("entitlements:rolling-recalculation");
        api.tasks().cancel(BADGE_EXPIRY_TASK);
    }

    /** Called by fact-producing services after a player's stats change. */
    public void onFactsChanged(@NotNull UUID uuid) {
        recalculate(uuid);
    }

    /** Records the common played/won facts shared by all completed minigames. */
    public void recordMinigameResult(@NotNull String minigame, @NotNull Collection<Player> participants,
                                     @NotNull Collection<UUID> winners) {
        String normalized = normalize(minigame);
        String playedKey = "minigame_" + normalized + "_games_played";
        String winsKey = "minigame_" + normalized + "_wins";
        if (api.playerStats().getDefinition(playedKey) == null) api.playerStats().register(new PlayerStatDefinition(
            playedKey, normalized + " Games Played", "Completed " + normalized + " games.", normalized, "minigame", normalized));
        if (api.playerStats().getDefinition(winsKey) == null) api.playerStats().register(new PlayerStatDefinition(
            winsKey, normalized + " Games Won", "Won " + normalized + " games.", normalized, "minigame", normalized));
        Set<UUID> seen = new HashSet<>();
        for (Player player : participants) {
            if (!seen.add(player.getUniqueId())) continue;
            api.playerStats().increment(player.getUniqueId(), player.getName(), playedKey, 1);
            if (winners.contains(player.getUniqueId())) api.playerStats().increment(player.getUniqueId(), player.getName(), winsKey, 1);
        }
    }

    public void recalculate(@NotNull UUID uuid) {
        Set<String> current = applied.computeIfAbsent(uuid, ignored -> ConcurrentHashMap.newKeySet());
        for (EntitlementDefinition definition : entitlements.values()) {
            if (definition.manual()) continue;
            if (revokedEntitlements.getOrDefault(uuid, Set.of()).contains(definition.id())) continue;
            if (current.contains(definition.id()) && !definition.rolling()) {
                syncEntitlementPermissions(uuid, definition);
                continue;
            }
            boolean qualified = qualifies(uuid, definition);
            Set<String> badgesBefore = ownedBadgeIds(uuid);
            Set<String> permissionsBefore = ownedPermissions(uuid);
            if (qualified && current.add(definition.id())) {
                persistEntitlement(uuid, definition.id(), "calculated");
                syncEntitlementPermissions(uuid, definition);
                notifyEntitlementChange(uuid, definition, true, badgesBefore, permissionsBefore);
            } else if (!qualified && definition.rolling()
                && !manualEntitlements.getOrDefault(uuid, Set.of()).contains(definition.id())
                && current.remove(definition.id())) {
                deleteEntitlement(uuid, definition.id());
                syncEntitlementPermissions(uuid, definition);
                notifyEntitlementChange(uuid, definition, false, badgesBefore, permissionsBefore);
            } else if (current.contains(definition.id())) {
                syncEntitlementPermissions(uuid, definition);
            }
        }
    }

    public @NotNull List<BadgeDefinition> appliedBadges(@NotNull UUID uuid) {
        LinkedHashSet<String> ids = directBadges.getOrDefault(uuid, Set.of()).stream()
            .filter(id -> directBadgeActive(uuid, id, System.currentTimeMillis()))
            .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        for (String entitlementId : applied.getOrDefault(uuid, Set.of())) {
            EntitlementDefinition definition = entitlements.get(entitlementId);
            if (definition != null) ids.addAll(definition.badges());
        }
        for (BadgeDefinition badge : badges.values()) {
            if (hasBadgePermission(uuid, badge)) ids.add(badge.id());
        }
        Set<String> suppressed = revokedBadges.getOrDefault(uuid, Set.of());
        return ids.stream().filter(id -> !suppressed.contains(id)).map(badges::get).filter(Objects::nonNull)
            .sorted(Comparator.comparingInt(BadgeDefinition::priority).reversed().thenComparing(BadgeDefinition::id))
            .toList();
    }

    public @NotNull String renderBadges(@NotNull UUID uuid, int limit) {
        List<BadgeDefinition> values = appliedBadges(uuid);
        if (limit > 0 && values.size() > limit) values = values.subList(0, limit);
        if (values.isEmpty()) return "";
        return badgePrefix + String.join(badgeSeparator, values.stream().map(this::renderBadgeDisplay).toList()) + badgeSuffix;
    }

    public @NotNull String applyBadgePlaceholders(@NotNull UUID uuid, @Nullable String input) {
        if (input == null || input.isEmpty()) return input == null ? "" : input;
        Matcher matcher = BADGE_PLACEHOLDER.matcher(input);
        StringBuilder output = new StringBuilder();
        while (matcher.find()) {
            int limit = matcher.group(1) == null ? 0 : Integer.parseInt(matcher.group(1));
            matcher.appendReplacement(output, Matcher.quoteReplacement(renderBadges(uuid, limit)));
        }
        matcher.appendTail(output);
        return output.toString();
    }

    public boolean grantEntitlement(@NotNull UUID uuid, @NotNull String id, @NotNull String source) {
        EntitlementDefinition definition = entitlements.get(normalize(id));
        if (definition == null) return false;
        revokedEntitlements.computeIfAbsent(uuid, ignored -> ConcurrentHashMap.newKeySet()).remove(definition.id());
        api.database().update("DELETE FROM player_entitlement_revocations WHERE player_uuid=? AND entitlement_id=?", ps -> {
            ps.setString(1, uuid.toString()); ps.setString(2, definition.id());
        });
        Set<String> badgesBefore = ownedBadgeIds(uuid);
        Set<String> permissionsBefore = ownedPermissions(uuid);
        boolean added = applied.computeIfAbsent(uuid, ignored -> ConcurrentHashMap.newKeySet()).add(definition.id());
        if (added) {
            persistEntitlement(uuid, definition.id(), source);
        }
        if ("manual".equalsIgnoreCase(source)) {
            manualEntitlements.computeIfAbsent(uuid, ignored -> ConcurrentHashMap.newKeySet()).add(definition.id());
            persistEntitlement(uuid, definition.id(), "manual");
        }
        syncEntitlementPermissions(uuid, definition);
        if (added) notifyEntitlementChange(uuid, definition, true, badgesBefore, permissionsBefore);
        return true;
    }

    public boolean revokeEntitlement(@NotNull UUID uuid, @NotNull String id) {
        EntitlementDefinition definition = entitlements.get(normalize(id));
        if (definition == null) return false;
        Set<String> badgesBefore = ownedBadgeIds(uuid);
        Set<String> permissionsBefore = ownedPermissions(uuid);
        boolean removed = applied.computeIfAbsent(uuid, ignored -> ConcurrentHashMap.newKeySet()).remove(definition.id());
        manualEntitlements.computeIfAbsent(uuid, ignored -> ConcurrentHashMap.newKeySet()).remove(definition.id());
        revokedEntitlements.computeIfAbsent(uuid, ignored -> ConcurrentHashMap.newKeySet()).add(definition.id());
        api.database().update("INSERT OR REPLACE INTO player_entitlement_revocations(player_uuid,entitlement_id,revoked_at) VALUES(?,?,?)", ps -> {
            ps.setString(1, uuid.toString()); ps.setString(2, definition.id()); ps.setLong(3, System.currentTimeMillis());
        });
        deleteEntitlement(uuid, definition.id());
        syncEntitlementPermissions(uuid, definition);
        if (removed) notifyEntitlementChange(uuid, definition, false, badgesBefore, permissionsBefore);
        return true;
    }

    /** Only the server administrator can make a permission-free badge awardable by scripts. */
    public boolean grantScriptBadge(@NotNull UUID uuid,@NotNull String id) {
        var badge = badges.get(normalize(id));
        var config = api.config().load("config.yml",false);
        if (badge == null || config == null || (badge.permission() != null && !badge.permission().isBlank())
            || !config.getStringList("entitlements.scriptblocks-badges").contains(badge.id())) return false;
        if (appliedBadges(uuid).stream().anyMatch(active -> active.id().equals(badge.id()))) return true;
        return grantBadge(uuid,badge.id());
    }

    public boolean grantBadge(@NotNull UUID uuid, @NotNull String id) {
        return grantBadge(uuid, id, -1L);
    }

    /**
     * Grant a direct badge, optionally expiring it after the supplied number of seconds.
     * A duration of {@code -1} keeps the badge permanently.
     */
    public boolean grantBadge(@NotNull UUID uuid, @NotNull String id, long durationSeconds) {
        if (durationSeconds < -1L) throw new IllegalArgumentException("durationSeconds must be -1 or greater");
        BadgeDefinition badge = badges.get(normalize(id));
        if (badge == null) return false;
        long expiresAt = durationSeconds < 0 ? -1L : System.currentTimeMillis() + durationSeconds * 1000L;
        revokedBadges.computeIfAbsent(uuid, ignored -> ConcurrentHashMap.newKeySet()).remove(badge.id());
        api.database().update("DELETE FROM player_badge_revocations WHERE player_uuid=? AND badge_id=?", ps -> {
            ps.setString(1, uuid.toString()); ps.setString(2, badge.id());
        });
        Set<String> before = ownedBadgeIds(uuid);
        boolean added = directBadges.computeIfAbsent(uuid, ignored -> ConcurrentHashMap.newKeySet()).add(badge.id());
        directBadgeExpiries.computeIfAbsent(uuid, ignored -> new ConcurrentHashMap<>()).put(badge.id(), expiresAt);
        api.database().update("INSERT OR REPLACE INTO player_badges(player_uuid,badge_id,granted_at) VALUES(?,?,?)", ps -> {
            ps.setString(1, uuid.toString()); ps.setString(2, badge.id()); ps.setLong(3, System.currentTimeMillis());
        });
        api.database().update("INSERT OR REPLACE INTO player_badge_expiries(player_uuid,badge_id,expires_at) VALUES(?,?,?)", ps -> {
            ps.setString(1, uuid.toString()); ps.setString(2, badge.id()); ps.setLong(3, expiresAt);
        });
        syncBadgePermission(uuid, badge, true);
        if (added) notifyBadgeChanges(uuid, before);
        return true;
    }

    public boolean revokeBadge(@NotNull UUID uuid, @NotNull String id) {
        BadgeDefinition badge = badges.get(normalize(id));
        if (badge == null) return false;
        Set<String> before = ownedBadgeIds(uuid);
        boolean removed = directBadges.computeIfAbsent(uuid, ignored -> ConcurrentHashMap.newKeySet()).remove(badge.id());
        Map<String, Long> expiries = directBadgeExpiries.get(uuid);
        if (expiries != null) {
            expiries.remove(badge.id());
            if (expiries.isEmpty()) directBadgeExpiries.remove(uuid);
        }
        revokedBadges.computeIfAbsent(uuid, ignored -> ConcurrentHashMap.newKeySet()).add(badge.id());
        api.database().update("INSERT OR REPLACE INTO player_badge_revocations(player_uuid,badge_id,revoked_at) VALUES(?,?,?)", ps -> {
            ps.setString(1, uuid.toString()); ps.setString(2, badge.id()); ps.setLong(3, System.currentTimeMillis());
        });
        api.database().update("DELETE FROM player_badges WHERE player_uuid=? AND badge_id=?", ps -> {
            ps.setString(1, uuid.toString()); ps.setString(2, badge.id());
        });
        api.database().update("DELETE FROM player_badge_expiries WHERE player_uuid=? AND badge_id=?", ps -> {
            ps.setString(1, uuid.toString()); ps.setString(2, badge.id());
        });
        if (appliedBadges(uuid).stream().noneMatch(value -> value.id().equals(badge.id()))) syncBadgePermission(uuid, badge, false);
        if (removed || before.contains(badge.id())) notifyBadgeChanges(uuid, before);
        return true;
    }

    private Set<String> ownedBadgeIds(UUID uuid) {
        long now = System.currentTimeMillis();
        LinkedHashSet<String> result = directBadges.getOrDefault(uuid, Set.of()).stream()
            .filter(id -> directBadgeActive(uuid, id, now))
            .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        for (String entitlementId : applied.getOrDefault(uuid, Set.of())) {
            EntitlementDefinition definition = entitlements.get(entitlementId);
            if (definition != null) result.addAll(definition.badges());
        }
        result.removeAll(revokedBadges.getOrDefault(uuid, Set.of()));
        return result;
    }

    private Set<String> ownedPermissions(UUID uuid) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String entitlementId : applied.getOrDefault(uuid, Set.of())) {
            EntitlementDefinition definition = entitlements.get(entitlementId);
            if (definition != null) result.addAll(definition.permissions());
        }
        return result;
    }

    private void notifyEntitlementChange(UUID uuid, EntitlementDefinition definition, boolean gained,
                                         Set<String> badgesBefore, Set<String> permissionsBefore) {
        Player player = Bukkit.getPlayer(uuid);
        if (player == null || !getConfigSection().getBoolean("notifications.enabled", true)) return;
        Set<String> permissionsAfter = ownedPermissions(uuid);
        boolean permissionsChanged = gained
            ? permissionsAfter.stream().anyMatch(permission -> !permissionsBefore.contains(permission))
            : permissionsBefore.stream().anyMatch(permission -> !permissionsAfter.contains(permission));
        if (permissionsChanged) {
            String path = gained ? "notifications.ability-gained" : "notifications.ability-lost";
            api.messages().send(player, getConfigSection().getString(path,
                gained ? "/success/New ability: <yellow>{name}</yellow> — {description}"
                    : "/warn/Ability lost: <yellow>{name}</yellow> — {description}"),
                "name", definition.name(), "description", definition.description());
        }
        notifyBadgeChanges(uuid, badgesBefore);
    }

    private void notifyBadgeChanges(UUID uuid, Set<String> before) {
        Player player = Bukkit.getPlayer(uuid);
        if (player == null || !getConfigSection().getBoolean("notifications.enabled", true)) return;
        Set<String> after = ownedBadgeIds(uuid);
        for (String id : after) if (!before.contains(id)) notifyBadge(player, id, true);
        for (String id : before) if (!after.contains(id)) notifyBadge(player, id, false);
    }

    private void notifyBadge(Player player, String id, boolean gained) {
        BadgeDefinition badge = badges.get(id);
        if (badge == null) return;
        String path = gained ? "notifications.badge-gained" : "notifications.badge-lost";
        api.messages().send(player, getConfigSection().getString(path,
            gained ? "/success/Badge earned: {badge} {description}" : "/warn/Badge lost: {badge} {description}"),
            "badge", badge.display(), "description", badge.description());
    }

    private static String friendlyName(String id) {
        String[] words = id.replace('.', '-').replace('_', '-').split("-");
        StringJoiner result = new StringJoiner(" ");
        for (String word : words) if (!word.isBlank())
            result.add(Character.toUpperCase(word.charAt(0)) + word.substring(1));
        return result.toString();
    }

    private void resetAll(UUID uuid) {
        Set<String> affectedPermissions = desiredPermissions(uuid);
        applied.remove(uuid); directBadges.remove(uuid); directBadgeExpiries.remove(uuid); manualEntitlements.remove(uuid);
        revokedEntitlements.remove(uuid); revokedBadges.remove(uuid);
        for (String table : List.of("player_entitlements", "player_badges", "player_entitlement_revocations", "player_badge_revocations", "player_badge_expiries")) {
            api.database().update("DELETE FROM " + table + " WHERE player_uuid=?", ps -> ps.setString(1, uuid.toString()));
        }
        syncPermissions(uuid, affectedPermissions);
    }

    private boolean qualifies(UUID uuid, EntitlementDefinition definition) {
        for (StatCondition condition : definition.stats()) {
            if (api.playerStats().getDefinition(condition.key()) == null) return false;
            if (api.playerStats().total(uuid, condition.key(), condition.duration()) < condition.atLeast()) return false;
        }
        if (definition.questsCompleted() != null) {
            Integer count = api.database().querySingleMapped(
                "SELECT COUNT(*) FROM quest_completed WHERE player_uuid=?", ps -> ps.setString(1, uuid.toString()), rs -> rs.getInt(1));
            if ((count == null ? 0 : count) < definition.questsCompleted()) return false;
        }
        for (String quest : definition.quests()) {
            Integer found = api.database().querySingleMapped(
                "SELECT COUNT(*) FROM quest_completed WHERE player_uuid=? AND quest_id=?", ps -> {
                    ps.setString(1, uuid.toString()); ps.setString(2, quest);
                }, rs -> rs.getInt(1));
            if (found == null || found == 0) return false;
        }
        for (String permission : definition.requiresPermissions()) {
            if (!PermissionUtil.hasPermission(uuid, permission)) return false;
        }
        return definition.condition() == null || matches(uuid, definition.condition());
    }

    private boolean matches(UUID uuid, Condition condition) {
        if (condition instanceof ConditionGroup group) return group.all()
            ? group.conditions().stream().allMatch(child -> matches(uuid, child))
            : group.conditions().stream().anyMatch(child -> matches(uuid, child));
        if (condition instanceof NotCondition not) return !matches(uuid, not.condition());
        if (condition instanceof PermissionCondition permission)
            return PermissionUtil.hasPermission(uuid, permission.permission());
        if (condition instanceof StatCondition stat)
            return api.playerStats().getDefinition(stat.key()) != null
                && api.playerStats().total(uuid, stat.key(), stat.duration()) >= stat.atLeast();
        if (condition instanceof QuestCondition quest) {
            Integer found = api.database().querySingleMapped(
                "SELECT COUNT(*) FROM quest_completed WHERE player_uuid=? AND quest_id=?", ps -> {
                    ps.setString(1, uuid.toString()); ps.setString(2, quest.quest());
                }, rs -> rs.getInt(1));
            return found != null && found > 0;
        }
        if (condition instanceof QuestCountCondition count) {
            Integer found = api.database().querySingleMapped(
                "SELECT COUNT(*) FROM quest_completed WHERE player_uuid=?", ps -> ps.setString(1, uuid.toString()), rs -> rs.getInt(1));
            return (found == null ? 0 : found) >= count.atLeast();
        }
        return false;
    }

    private boolean hasBadgePermission(UUID uuid, BadgeDefinition badge) {
        if (badge.permission().isBlank()) return false;
        Player online = Bukkit.getPlayer(uuid);
        return online != null ? online.hasPermission(badge.permission()) : PermissionUtil.hasPermission(uuid, badge.permission());
    }

    private void createTables() {
        api.database().execute("CREATE TABLE IF NOT EXISTS player_entitlements (player_uuid TEXT NOT NULL, entitlement_id TEXT NOT NULL, source TEXT NOT NULL, granted_at INTEGER NOT NULL, PRIMARY KEY(player_uuid,entitlement_id))");
        api.database().execute("CREATE TABLE IF NOT EXISTS player_badges (player_uuid TEXT NOT NULL, badge_id TEXT NOT NULL, granted_at INTEGER NOT NULL, PRIMARY KEY(player_uuid,badge_id))");
        api.database().execute("CREATE TABLE IF NOT EXISTS player_badge_expiries (player_uuid TEXT NOT NULL, badge_id TEXT NOT NULL, expires_at INTEGER NOT NULL, PRIMARY KEY(player_uuid,badge_id))");
        api.database().execute("CREATE TABLE IF NOT EXISTS player_entitlement_revocations (player_uuid TEXT NOT NULL, entitlement_id TEXT NOT NULL, revoked_at INTEGER NOT NULL, PRIMARY KEY(player_uuid,entitlement_id))");
        api.database().execute("CREATE TABLE IF NOT EXISTS player_badge_revocations (player_uuid TEXT NOT NULL, badge_id TEXT NOT NULL, revoked_at INTEGER NOT NULL, PRIMARY KEY(player_uuid,badge_id))");
        api.database().execute("CREATE TABLE IF NOT EXISTS player_managed_permissions (player_uuid TEXT NOT NULL, permission TEXT NOT NULL, granted_at INTEGER NOT NULL, PRIMARY KEY(player_uuid,permission))");
    }

    private void loadApplied() {
        applied.clear(); directBadges.clear(); directBadgeExpiries.clear(); manualEntitlements.clear(); revokedEntitlements.clear(); revokedBadges.clear();
        api.database().queryEach("SELECT player_uuid,entitlement_id,source FROM player_entitlements", null, rs -> {
            UUID uuid = UUID.fromString(rs.getString(1));
            applied.computeIfAbsent(uuid, ignored -> ConcurrentHashMap.newKeySet()).add(rs.getString(2));
            if ("manual".equalsIgnoreCase(rs.getString(3))) manualEntitlements.computeIfAbsent(uuid, ignored -> ConcurrentHashMap.newKeySet()).add(rs.getString(2));
        });
        api.database().queryEach("SELECT player_uuid,badge_id FROM player_badges", null, rs -> {
            UUID uuid = UUID.fromString(rs.getString(1));
            directBadges.computeIfAbsent(uuid, ignored -> ConcurrentHashMap.newKeySet()).add(rs.getString(2));
            directBadgeExpiries.computeIfAbsent(uuid, ignored -> new ConcurrentHashMap<>()).put(rs.getString(2), -1L);
        });
        api.database().queryEach("SELECT player_uuid,badge_id,expires_at FROM player_badge_expiries", null, rs ->
            directBadgeExpiries.computeIfAbsent(UUID.fromString(rs.getString(1)), ignored -> new ConcurrentHashMap<>())
                .put(rs.getString(2), rs.getLong(3)));
        api.database().queryEach("SELECT player_uuid,entitlement_id FROM player_entitlement_revocations", null, rs ->
            revokedEntitlements.computeIfAbsent(UUID.fromString(rs.getString(1)), ignored -> ConcurrentHashMap.newKeySet()).add(rs.getString(2)));
        api.database().queryEach("SELECT player_uuid,badge_id FROM player_badge_revocations", null, rs ->
            revokedBadges.computeIfAbsent(UUID.fromString(rs.getString(1)), ignored -> ConcurrentHashMap.newKeySet()).add(rs.getString(2)));
    }

    /** Remove only calculated grants for definitions with no automatic requirements. */
    private void repairCalculatedManualAwards() {
        Map<UUID, Set<String>> invalid = new LinkedHashMap<>();
        api.database().queryEach("SELECT player_uuid,entitlement_id FROM player_entitlements WHERE source='calculated'", null, rs -> {
            EntitlementDefinition definition = entitlements.get(rs.getString(2));
            if (definition != null && definition.manual()) {
                invalid.computeIfAbsent(UUID.fromString(rs.getString(1)), ignored -> new LinkedHashSet<>()).add(definition.id());
            }
        });
        int removed = 0;
        for (var entry : invalid.entrySet()) {
            for (String id : entry.getValue()) {
                int changed = api.database().update(
                    "DELETE FROM player_entitlements WHERE player_uuid=? AND entitlement_id=? AND source='calculated'", ps -> {
                        ps.setString(1, entry.getKey().toString()); ps.setString(2, id);
                    });
                if (changed > 0) {
                    if (applied.containsKey(entry.getKey())) applied.get(entry.getKey()).remove(id);
                    removed += changed;
                }
            }
        }
        if (removed > 0) plugin.getLogger().info("Removed " + removed + " incorrectly calculated manual-only entitlement awards.");

        // Reconcile tracked nodes even after a restart interrupted an earlier cleanup.
        // syncPermissions preserves direct badge awards, other entitlement owners and
        // permissions which were not originally added by this plugin.
        Map<UUID, Set<String>> managed = new LinkedHashMap<>();
        api.database().queryEach("SELECT player_uuid,permission FROM player_managed_permissions", null, rs ->
            managed.computeIfAbsent(UUID.fromString(rs.getString(1)), ignored -> new LinkedHashSet<>()).add(rs.getString(2)));
        managed.forEach(this::syncPermissions);
    }

    private Set<UUID> knownPlayers() {
        Set<UUID> uuids = new LinkedHashSet<>(applied.keySet());
        uuids.addAll(directBadges.keySet());
        uuids.addAll(revokedEntitlements.keySet());
        uuids.addAll(revokedBadges.keySet());
        Bukkit.getOnlinePlayers().forEach(player -> uuids.add(player.getUniqueId()));
        if (tableExists("player_logins")) {
            api.database().queryEach("SELECT uuid FROM player_logins", null, rs -> uuids.add(UUID.fromString(rs.getString(1))));
        }
        api.database().queryEach("SELECT DISTINCT player_uuid FROM player_stats_state", null, rs -> uuids.add(UUID.fromString(rs.getString(1))));
        return uuids;
    }

    /** Returns player identities known to the entitlement store for bulk awards. */
    public @NotNull Set<UUID> knownPlayerIds() {
        return Set.copyOf(knownPlayers());
    }

    private boolean directBadgeActive(UUID uuid, String badgeId, long now) {
        long expiresAt = directBadgeExpiries.getOrDefault(uuid, Map.of()).getOrDefault(badgeId, -1L);
        return expiresAt < 0L || expiresAt > now;
    }

    private boolean tableExists(String tableName) {
        Integer count = api.database().querySingleMapped(
            "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name=?",
            ps -> ps.setString(1, tableName), rs -> rs.getInt(1));
        return count != null && count > 0;
    }

    private void expireDirectBadges() {
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, Map<String, Long>> entry : new ArrayList<>(directBadgeExpiries.entrySet())) {
            UUID uuid = entry.getKey();
            for (Map.Entry<String, Long> expiry : new ArrayList<>(entry.getValue().entrySet())) {
                if (expiry.getValue() < 0L || expiry.getValue() > now) continue;
                String badgeId = expiry.getKey();
                Set<String> before = ownedBadgeIds(uuid);
                Set<String> direct = directBadges.get(uuid);
                if (direct != null && direct.remove(badgeId)) {
                    api.database().update("DELETE FROM player_badges WHERE player_uuid=? AND badge_id=?", ps -> {
                        ps.setString(1, uuid.toString()); ps.setString(2, badgeId);
                    });
                    api.database().update("DELETE FROM player_badge_expiries WHERE player_uuid=? AND badge_id=?", ps -> {
                        ps.setString(1, uuid.toString()); ps.setString(2, badgeId);
                    });
                    BadgeDefinition badge = badges.get(badgeId);
                    if (badge != null && appliedBadges(uuid).stream().noneMatch(value -> value.id().equals(badgeId))) {
                        syncBadgePermission(uuid, badge, false);
                    }
                    if (before.contains(badgeId)) notifyBadgeChanges(uuid, before);
                }
                entry.getValue().remove(badgeId);
            }
            if (entry.getValue().isEmpty()) directBadgeExpiries.remove(uuid);
        }
    }

    private void persistEntitlement(UUID uuid, String id, String source) {
        api.database().update("INSERT OR REPLACE INTO player_entitlements(player_uuid,entitlement_id,source,granted_at) VALUES(?,?,?,?)", ps -> {
            ps.setString(1, uuid.toString()); ps.setString(2, id); ps.setString(3, source); ps.setLong(4, System.currentTimeMillis());
        });
    }

    private void deleteEntitlement(UUID uuid, String id) {
        api.database().update("DELETE FROM player_entitlements WHERE player_uuid=? AND entitlement_id=?", ps -> {
            ps.setString(1, uuid.toString()); ps.setString(2, id);
        });
    }

    private void loadConfig() {
        entitlements.clear(); badges.clear();
        ConfigSection root = getConfigSection();
        for (String id : List.of("qol-tree-felling", "qol-vein-mining")) {
            String path = getResolvedConfigPath() + ".definitions." + id;
            if (!getRootConfigSection().contains(path)) dev.stemcraft.config.BundledConfigDefaults.restoreMissingSection(
                plugin, getRootConfigSection(), List.of(path));
        }
        badgePrefix = root.getString("badge-display.prefix", " ");
        badgeSeparator = root.getString("badge-display.separator", "");
        badgeSuffix = root.getString("badge-display.suffix", "");
        ConfigSectionView badgeRoot = root.getSection("badges");
        if (badgeRoot != null) for (String id : badgeRoot.getKeys(false)) {
            ConfigSectionView section = badgeRoot.getSection(id);
            if (section == null || !valid(id)) continue;
            String display = migrateDefaultBadgeDisplay(id, section.getString("display", "<gray>:star:</gray>"));
            badges.put(id, new BadgeDefinition(id, display,
                section.getString("description", id), section.getString("permission", "stemcraft.badge." + id),
                section.getInt("priority", 0)));
        }
        ConfigSectionView entitlementRoot = root.getSection("definitions");
        if (entitlementRoot != null) for (String id : entitlementRoot.getKeys(false)) {
            ConfigSectionView section = entitlementRoot.getSection(id);
            if (section == null || !valid(id)) continue;
            List<StatCondition> stats = readStats(section);
            List<String> quests = new ArrayList<>(section.contains("when.quests") ? section.getStringList("when.quests") : List.of());
            String quest = section.contains("when.quest-completed") ? section.getString("when.quest-completed", "") : "";
            if (!quest.isBlank()) quests.add(quest);
            Integer questCount = section.contains("when.quests-completed.at-least") ? section.getInt("when.quests-completed.at-least") : null;
            List<String> permissions = section.getStringList("grants.permissions");
            List<String> badgeIds = section.getStringList("grants.badges");
            List<String> requiredPermissions = section.contains("when.permissions") ? section.getStringList("when.permissions") : List.of();
            Condition condition = readConditionTree(section);
            // Empty sections left by older loaders must not turn a manual award
            // into an unconditional automatic entitlement.
            boolean manual = stats.isEmpty() && quests.isEmpty() && questCount == null
                && requiredPermissions.isEmpty() && condition == null;
            entitlements.put(id, new EntitlementDefinition(id,
                section.getString("name", friendlyName(id)), section.getString("description", friendlyName(id)),
                stats, quests, questCount, requiredPermissions,
                permissions, badgeIds, condition, manual,
                stats.stream().anyMatch(value -> value.duration() != null) || isRolling(condition)));
        }
    }

    private Condition readConditionTree(ConfigSectionView section) {
        List<Condition> roots = new ArrayList<>();
        addConditionGroup(roots, section.get("when.all"), true);
        addConditionGroup(roots, section.get("when.any"), false);
        Object not = section.get("when.not");
        if (not != null) {
            Condition child = readCondition(not);
            if (child != null) roots.add(new NotCondition(child));
        }
        return roots.isEmpty() ? null : roots.size() == 1 ? roots.getFirst() : new ConditionGroup(true, roots);
    }

    private void addConditionGroup(List<Condition> roots, Object raw, boolean all) {
        if (!(raw instanceof List<?> values)) return;
        List<Condition> children = values.stream().map(this::readCondition).filter(Objects::nonNull).toList();
        if (!children.isEmpty()) roots.add(new ConditionGroup(all, children));
    }

    private @Nullable Condition readCondition(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) return null;
        if (map.get("all") instanceof List<?> all) {
            List<Condition> children = all.stream().map(this::readCondition).filter(Objects::nonNull).toList();
            return children.isEmpty() ? null : new ConditionGroup(true, children);
        }
        if (map.get("any") instanceof List<?> any) {
            List<Condition> children = any.stream().map(this::readCondition).filter(Objects::nonNull).toList();
            return children.isEmpty() ? null : new ConditionGroup(false, children);
        }
        if (map.containsKey("not")) {
            Condition child = readCondition(map.get("not"));
            return child == null ? null : new NotCondition(child);
        }
        if (map.get("stat") instanceof Map<?, ?> stat) {
            String key = Objects.toString(stat.get("key"), "");
            return key.isBlank() ? null : new StatCondition(key, number(stat.get("at-least")),
                normalizeDuration(Objects.toString(stat.get("duration"), "")));
        }
        if (map.containsKey("permission")) {
            String permission = Objects.toString(map.get("permission"), "").trim();
            return permission.isEmpty() ? null : new PermissionCondition(permission);
        }
        if (map.containsKey("quest-completed")) {
            String quest = Objects.toString(map.get("quest-completed"), "").trim();
            return quest.isEmpty() ? null : new QuestCondition(quest);
        }
        if (map.get("quests-completed") instanceof Map<?, ?> count)
            return new QuestCountCondition((int) number(count.get("at-least")));
        return null;
    }

    private boolean isRolling(@Nullable Condition condition) {
        if (condition instanceof StatCondition stat) return stat.duration() != null;
        if (condition instanceof ConditionGroup group) return group.conditions().stream().anyMatch(this::isRolling);
        return condition instanceof NotCondition not && isRolling(not.condition());
    }

    private List<StatCondition> readStats(ConfigSectionView section) {
        List<StatCondition> result = new ArrayList<>();
        ConfigSectionView singular = section.isSection("when.stat") ? section.getSection("when.stat") : null;
        if (singular != null) addStat(result, singular);
        Object raw = section.get("when.stats");
        if (raw instanceof List<?> list) for (Object value : list) {
            if (value instanceof Map<?, ?> map) {
                String key = Objects.toString(map.get("key"), "");
                double atLeast = number(map.get("at-least"));
                String duration = normalizeDuration(Objects.toString(map.get("duration"), ""));
                if (!key.isBlank()) result.add(new StatCondition(key, atLeast, duration));
            }
        }
        return List.copyOf(result);
    }

    private void addStat(List<StatCondition> result, ConfigSectionView section) {
        String key = section.getString("key", "");
        if (!key.isBlank()) result.add(new StatCondition(key, section.getDouble("at-least", 0), normalizeDuration(section.getString("duration", ""))));
    }

    private void registerCommands() {
        api.tabComplete().register("entitlement-id", (player, args, currentArgument) -> entitlements.keySet().stream().sorted().toList());
        api.tabComplete().register("badge-id", (player, args, currentArgument) -> badges.keySet().stream().sorted().toList());
        api.commands().create("badges").description("View applied player badges.").usage("/badges [player]")
            .tabCompletion("{offline-player}").tabCompletion("{offline-player}", "{number}")
            .executor((unused, command, ctx) -> showBadges(ctx)).register(plugin);
        api.commands().create("entitlements").description("Manage entitlements and badges.")
            .usage("/entitlements <menu|list|badges|player|edit|condition|reload|recalculate|grant|revoke|badge|create|delete|set>")
            .permission(ADMIN_PERMISSION).tabCompletion("menu").tabCompletion("menu", "{number}")
            .tabCompletion("edit").tabCompletion("condition")
            .tabCompletion("list").tabCompletion("list", "{number}")
            .tabCompletion("badges").tabCompletion("badges", "{number}")
            .tabCompletion("player", "{offline-player}").tabCompletion("player", "{offline-player}", "{number}")
            .tabCompletion("reload").tabCompletion("recalculate", "{offline-player}")
            .tabCompletion("grant", "{offline-player}").tabCompletion("grant", "{offline-player}", "{entitlement-id}")
            .tabCompletion("revoke", "{offline-player}").tabCompletion("revoke", "{offline-player}", "{entitlement-id}")
            .tabCompletion("edit", "{entitlement-id}").tabCompletion("condition", "{entitlement-id}")
            .tabCompletion("badge", "list").tabCompletion("badge", "list", "{number}")
            .tabCompletion("badge", "grant", "{offline-player}").tabCompletion("badge", "grant", "{offline-player}", "{badge-id}")
            .tabCompletion("badge", "revoke", "{offline-player}").tabCompletion("badge", "revoke", "{offline-player}", "{badge-id}")
            .tabCompletion("badge", "create").tabCompletion("badge", "delete", "{badge-id}")
            .tabCompletion("badge", "set", "{badge-id}").tabCompletion("badge", "set", "{badge-id}", "display")
            .tabCompletion("create").tabCompletion("delete", "{entitlement-id}").tabCompletion("set", "{entitlement-id}")
            .executor((unused, command, ctx) -> manage(ctx)).register(plugin);
    }

    private void showBadges(CommandContext ctx) {
        ResolvedPlayer target;
        if (ctx.args().isEmpty()) {
            if (!ctx.isPlayer()) ctx.returnError("Console must specify a player.");
            target = ResolvedPlayer.of(ctx.asPlayer());
        } else {
            target = api.players().resolveIdentity(ctx.getArg(0));
            if (target == null) {
                ctx.returnError("Player not found.");
                return;
            }
        }
        List<BadgeDefinition> visible = appliedBadges(target.uuid());
        String targetArg = commandPlayerArgument(target.name());
        int page = boundedPage(ChatMenuUtil.getPageFromArgs(ctx.args(), ctx.args().size() > 1 ? 1 : -1, 1), visible.size());
        ChatMenuUtil.render(ctx.getSender(), "Badges for " + target.name(), "badges " + targetArg, page, visible.size(),
            (start, count, interactive) -> visible.subList(start, start + count).stream().<Component>map(badge ->
                Component.text("  ").append(miniMessage.deserialize(renderBadgeDisplay(badge)))
                    .append(ChatMenuUtil.text(" " + badge.description(), ChatMenuStyle.MUTED))).toList(),
            "No badges applied.");
    }

    private String renderBadgeDisplay(BadgeDefinition badge) {
        return api.messages().tokens().apply(badge.display());
    }

    static String migrateDefaultBadgeDisplay(String id, String display) {
        String legacy = switch (id) {
            case "explorer" -> "<green>✦</green>";
            case "quest-master" -> "<light_purple>✪</light_purple>";
            case "veteran" -> "<gold>★</gold>";
            case "survival-veteran" -> "<dark_green>♜</dark_green>";
            case "bedwars-player" -> "<red>⚔</red>";
            case "bedwars-champion" -> "<gold>♛</gold>";
            case "bridge-hot-streak" -> "<aqua>⚡</aqua>";
            case "builder" -> "<yellow>⌂</yellow>";
            case "event-winner" -> "<gradient:#ffd700:#ff8c00>🏆</gradient>";
            default -> null;
        };
        if (!display.equals(legacy)) return display;
        return switch (id) {
            case "explorer" -> ":compass:";
            case "quest-master" -> ":question_yellow:";
            case "veteran" -> ":clock:";
            case "survival-veteran" -> ":survival:";
            case "bedwars-player" -> ":swords:";
            case "bedwars-champion" -> ":crown:";
            case "bridge-hot-streak" -> ":star:";
            case "builder" -> ":crafting_table:";
            case "event-winner" -> ":trophy:";
            default -> display;
        };
    }

    private void manage(CommandContext ctx) {
        if (ctx.args().isEmpty()) { showEntitlementMenu(ctx); return; }
        String action = ctx.getArgLower(0);
        if ("menu".equals(action)) { showEntitlementMenu(ctx); return; }
        if ("edit".equals(action)) { showEntitlementEditor(ctx); return; }
        if ("condition".equals(action)) { editCondition(ctx); return; }
        if ("list".equals(action)) { showEntitlementMenu(ctx); return; }
        if ("badges".equals(action)) { showBadgeMenu(ctx, ChatMenuUtil.getPageFromArgs(ctx.args(), 1, 1)); return; }
        if ("player".equals(action)) {
            ResolvedPlayer player = requirePlayer(ctx, 1);
            showPlayerManagementMenu(ctx, player, ChatMenuUtil.getPageFromArgs(ctx.args(), 2, 1));
            return;
        }
        if ("reload".equals(action)) { onReload(); ctx.returnSuccess("Entitlements reloaded and recalculated."); }
        if ("recalculate".equals(action)) {
            ResolvedPlayer player = requirePlayer(ctx, 1); recalculate(player.uuid()); ctx.success("Recalculated " + player.name() + ".");
            showPlayerManagementMenu(ctx, player, 1);
            return;
        }
        if ("grant".equals(action) || "revoke".equals(action)) {
            ResolvedPlayer player = requirePlayer(ctx, 1); requireArgs(ctx, 3); String id = ctx.getArgLower(2);
            boolean ok = "grant".equals(action) ? grantEntitlement(player.uuid(), id, "manual") : revokeEntitlement(player.uuid(), id);
            if (!ok) ctx.returnError("Unknown entitlement '" + id + "'.");
            ctx.success(("grant".equals(action) ? "Granted " : "Revoked ") + id + " for " + player.name() + ".");
            showPlayerManagementMenu(ctx, player, 1);
            return;
        }
        if ("badge".equals(action)) { manageBadge(ctx); return; }
        if ("create".equals(action) || "delete".equals(action) || "set".equals(action)) { editEntitlement(ctx, action); return; }
        ctx.returnUsage();
    }

    private void showEntitlementMenu(CommandContext ctx) {
        List<EntitlementDefinition> values = new ArrayList<>(entitlements.values());
        int page = ChatMenuUtil.getPageFromArgs(ctx.args(), 1, 1);
        page = boundedPage(page, values.size());
        Component title = ChatMenuUtil.text("Ability administration", ChatMenuStyle.TITLE);
        if (ctx.getSender() instanceof org.bukkit.entity.Player) title = title.append(Component.space())
            .append(suggestButton("[Create]", ChatMenuStyle.ACTION_CREATE, "/entitlements create new-ability",
                "Click, replace the ID, then send"));
        ChatMenuUtil.render(ctx.getSender(), title, "entitlements menu", page, values.size(),
            (start, count, interactive) -> {
                List<Component> lines = new ArrayList<>();
                if (interactive) lines.add(button("[Badges]", ChatMenuStyle.ACTION_VIEW, "/entitlements badges",
                    "Browse badge definitions").append(Component.space())
                    .append(suggestButton("[Manage player]", ChatMenuStyle.ACTION_EDIT, "/entitlements player ",
                        "Enter an online or offline player name")).append(Component.space())
                    .append(button("[Reload]", ChatMenuStyle.ACTION_WARNING, "/entitlements reload", "Reload and recalculate")));
                lines.addAll(values.subList(start, start + count).stream().map(definition -> {
                    Component line = ChatMenuUtil.text(definition.name(), ChatMenuStyle.VALUE)
                        .append(ChatMenuUtil.text(" (" + definition.id() + ") — ", ChatMenuStyle.MUTED))
                        .append(Component.text(definition.manual() ? "manual" : "automatic",
                            definition.manual() ? ChatMenuStyle.MUTED.color() : ChatMenuStyle.ACTION_ADD.color()));
                    return interactive ? line.append(Component.space()).append(button("[Edit]", ChatMenuStyle.ACTION_EDIT,
                        "/entitlements edit " + definition.id(), "Open ability editor")) : line;
                }).toList());
                return lines;
            }, "No abilities are configured.");
    }

    private void showBadgeMenu(CommandContext ctx, int requestedPage) {
        List<BadgeDefinition> values = badges.values().stream()
            .sorted(Comparator.comparingInt(BadgeDefinition::priority).reversed().thenComparing(BadgeDefinition::id))
            .toList();
        int page = boundedPage(requestedPage, values.size());
        Component title = ChatMenuUtil.text("Badge administration", ChatMenuStyle.TITLE);
        if (ctx.getSender() instanceof org.bukkit.entity.Player) title = title.append(Component.space())
            .append(suggestButton("[Create badge]", ChatMenuStyle.ACTION_CREATE, "/entitlements badge create new-badge",
                "Click, replace the ID, then send"));
        ChatMenuUtil.render(ctx.getSender(), title, "entitlements badges", page, values.size(),
            (start, count, interactive) -> {
                List<Component> lines = new ArrayList<>();
                if (interactive) lines.add(suggestButton("[Manage player]", ChatMenuStyle.ACTION_EDIT, "/entitlements player ",
                    "Enter an online or offline player name").append(Component.space())
                    .append(button("[Abilities]", ChatMenuStyle.ACTION_VIEW, "/entitlements menu",
                        "Browse entitlement definitions")));
                lines.addAll(values.subList(start, start + count).stream().map(badge -> {
                    Component line = ChatMenuUtil.text(badge.id(), ChatMenuStyle.KEY)
                        .append(ChatMenuUtil.text(" — ", ChatMenuStyle.MUTED))
                        .append(miniMessage.deserialize(renderBadgeDisplay(badge)))
                        .append(ChatMenuUtil.text(" " + badge.description(), ChatMenuStyle.MUTED));
                    if (interactive) line = line.append(Component.space())
                        .append(suggestButton("[Edit]", ChatMenuStyle.ACTION_EDIT, "/entitlements badge set " + badge.id() + " display " + badge.display(),
                            "Edit this badge's display token"))
                        .append(Component.space()).append(suggestButton("[Delete]", ChatMenuStyle.ACTION_DELETE, "/entitlements badge delete " + badge.id(),
                            "Delete this badge definition"));
                    return line;
                }).toList());
                return lines;
            }, "No badges are configured.");
    }

    private void showPlayerManagementMenu(CommandContext ctx, ResolvedPlayer target, int requestedPage) {
        Set<String> ownedEntitlements = applied.getOrDefault(target.uuid(), Set.of());
        Set<String> ownedBadges = appliedBadges(target.uuid()).stream().map(BadgeDefinition::id).collect(java.util.stream.Collectors.toSet());
        List<PlayerAwardEntry> values = new ArrayList<>();
        entitlements.values().stream().sorted(Comparator.comparing(EntitlementDefinition::name, String.CASE_INSENSITIVE_ORDER))
            .forEach(definition -> values.add(new PlayerAwardEntry(false, definition.id(), definition.name(), definition.description(),
                ownedEntitlements.contains(definition.id()))));
        badges.values().stream().sorted(Comparator.comparing(BadgeDefinition::id, String.CASE_INSENSITIVE_ORDER))
            .forEach(badge -> values.add(new PlayerAwardEntry(true, badge.id(), badge.id(), badge.description(), ownedBadges.contains(badge.id()))));

        int page = boundedPage(requestedPage, values.size());
        String targetArg = commandPlayerArgument(target.name());
        Component title = ChatMenuUtil.text("Awards for " + target.name(), ChatMenuStyle.TITLE);
        if (ctx.getSender() instanceof org.bukkit.entity.Player) title = title.append(Component.space())
            .append(button("[Recalculate]", ChatMenuStyle.ACTION_WARNING, "/entitlements recalculate " + targetArg,
                "Recalculate this player's automatic entitlements"));
        ChatMenuUtil.render(ctx.getSender(), title, "entitlements player " + targetArg,
            page, values.size(), (start, count, interactive) -> {
                List<Component> lines = new ArrayList<>();
                if (interactive) lines.add(button("[Definitions]", ChatMenuStyle.ACTION_VIEW, "/entitlements menu",
                    "Back to entitlement definitions"));
                lines.addAll(values.subList(start, start + count).stream().map(entry -> {
                    String label = entry.badge() ? "Badge " + entry.name() : entry.name();
                    Component line = ChatMenuUtil.text(label, ChatMenuStyle.VALUE)
                        .append(ChatMenuUtil.text(" — " + entry.description(), ChatMenuStyle.MUTED));
                    if (interactive) {
                        String verb = entry.granted() ? "revoke" : "grant";
                        String command = entry.badge()
                            ? "/entitlements badge " + verb + " " + targetArg + " " + entry.id()
                            : "/entitlements " + verb + " " + targetArg + " " + entry.id();
                        line = line.append(Component.space()).append(Component.text(entry.granted() ? "granted" : "not granted",
                            entry.granted() ? ChatMenuStyle.ACTION_ADD.color() : ChatMenuStyle.ACTION_WARNING.color()))
                            .append(Component.space()).append(button(entry.granted() ? "[Revoke]" : "[Grant]",
                            entry.granted() ? ChatMenuStyle.ACTION_DELETE : ChatMenuStyle.ACTION_ADD, command,
                            (entry.granted() ? "Revoke " : "Grant ") + entry.name() + " for " + target.name()));
                    }
                    return line;
                }).toList());
                return lines;
            }, "No entitlements or badges are configured.");
    }

    private static int boundedPage(int requestedPage, int count) {
        int pageCount = Math.max(1, (int) Math.ceil(count / 8.0));
        return Math.max(1, Math.min(requestedPage, pageCount));
    }

    private static String commandPlayerArgument(String name) {
        if (name.matches("[A-Za-z0-9_]{1,16}")) return name;
        return "\"" + name.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private void showEntitlementEditor(CommandContext ctx) {
        requireArgs(ctx, 2);
        EntitlementDefinition definition = entitlements.get(ctx.getArgLower(1));
        if (definition == null) { ctx.returnError("Unknown entitlement '" + ctx.getArg(1) + "'."); return; }
        String base = "/entitlements set " + definition.id() + " ";
        ctx.getSender().sendMessage(ChatMenuUtil.text("Ability: " + definition.name(), ChatMenuStyle.TITLE));
        ctx.getSender().sendMessage(editField("Name", definition.name(), base + "name "));
        ctx.getSender().sendMessage(editField("Description", definition.description(), base + "description "));
        ctx.getSender().sendMessage(editField("Granted permissions", String.join(", ", definition.permissions()), base + "permissions "));
        ctx.getSender().sendMessage(editField("Granted badges", String.join(", ", definition.badges()), base + "badges "));
        ctx.getSender().sendMessage(ChatMenuUtil.text("Conditions", ChatMenuStyle.KEY));
        Condition root = combinedCondition(definition);
        if (root == null) ctx.getSender().sendMessage(ChatMenuUtil.text("  Manual grant only", ChatMenuStyle.MUTED));
        else renderCondition(ctx, definition.id(), root, "root", 0);
        if (!(root instanceof ConditionGroup)) ctx.getSender().sendMessage(conditionAddButtons(definition.id(), "root"));
        ctx.getSender().sendMessage(button("[Back]", ChatMenuStyle.ACTION_NAVIGATION, "/entitlements menu", "Back to ability list")
            .append(Component.space()).append(button("[Make manual]", ChatMenuStyle.ACTION_WARNING,
                "/entitlements set " + definition.id() + " manual true", "Remove all conditions"))
            .append(Component.space()).append(suggestButton("[Delete]", ChatMenuStyle.ACTION_DELETE,
                "/entitlements delete " + definition.id(), "Delete this ability")));
    }

    private void renderCondition(CommandContext ctx, String id, Condition condition, String path, int depth) {
        String indent = "  ".repeat(depth);
        Component controls = path.equals("root") ? Component.empty()
            : Component.space().append(button("[Remove]", ChatMenuStyle.ACTION_DELETE,
                "/entitlements condition " + id + " remove " + path, "Remove condition"));
        if (condition instanceof ConditionGroup group) {
            String operator = group.all() ? "ALL (AND)" : "ANY (OR)";
            ctx.getSender().sendMessage(ChatMenuUtil.text(indent + operator, ChatMenuStyle.ACTION_NAVIGATION)
                .append(Component.space()).append(button("[Toggle]", ChatMenuStyle.ACTION_WARNING, "/entitlements condition " + id + " operator " + path
                    + " " + (group.all() ? "any" : "all"), "Change AND/OR")).append(controls));
            for (int i = 0; i < group.conditions().size(); i++)
                renderCondition(ctx, id, group.conditions().get(i), childPath(path, i), depth + 1);
            ctx.getSender().sendMessage(Component.text(indent).append(conditionAddButtons(id, path)));
            return;
        }
        String label = conditionLabel(condition);
        Component line = ChatMenuUtil.text(indent + label, ChatMenuStyle.VALUE).append(controls);
        if (!(condition instanceof NotCondition)) line = line.append(Component.space())
            .append(button("[AND]", "/entitlements condition " + id + " wrap " + path + " all", "Wrap in an AND group"))
            .append(Component.space()).append(button("[OR]", "/entitlements condition " + id + " wrap " + path + " any", "Wrap in an OR group"))
            .append(Component.space()).append(button("[NOT]", "/entitlements condition " + id + " wrap " + path + " not", "Negate condition"));
        ctx.getSender().sendMessage(line);
        if (condition instanceof NotCondition not) renderCondition(ctx, id, not.condition(), childPath(path, 0), depth + 1);
    }

    private Component conditionAddButtons(String id, String path) {
        String base = "/entitlements condition " + id + " add " + path + " ";
        return suggestButton("[Add stat]", ChatMenuStyle.ACTION_ADD, base + "stat skill_mining_xp 400", "Add a skill/stat threshold")
            .append(Component.space()).append(suggestButton("[Add permission]", ChatMenuStyle.ACTION_ADD,
                base + "permission stemcraft.permission", "Require a permission"))
            .append(Component.space()).append(suggestButton("[Add NOT permission]", ChatMenuStyle.ACTION_ADD,
                base + "not-permission stemcraft.permission", "Require a missing permission"))
            .append(Component.space()).append(suggestButton("[Add quest]", ChatMenuStyle.ACTION_ADD,
                base + "quest quest-id", "Require a completed quest"));
    }

    private String conditionLabel(Condition condition) {
        if (condition instanceof StatCondition stat) return stat.key() + " ≥ " + formatThreshold(stat.atLeast())
            + (stat.duration() == null ? "" : " in " + stat.duration());
        if (condition instanceof PermissionCondition permission) return "has permission " + permission.permission();
        if (condition instanceof QuestCondition quest) return "completed quest " + quest.quest();
        if (condition instanceof QuestCountCondition count) return "completed at least " + count.atLeast() + " quests";
        if (condition instanceof NotCondition) return "NOT";
        return "condition";
    }

    private void editCondition(CommandContext ctx) {
        requireArgs(ctx, 4);
        String id = ctx.getArgLower(1);
        EntitlementDefinition definition = entitlements.get(id);
        if (definition == null) { ctx.returnError("Unknown entitlement '" + id + "'."); return; }
        String action = ctx.getArgLower(2);
        String path = ctx.getArgLower(3);
        Condition condition = combinedCondition(definition);
        try {
            switch (action) {
                case "add" -> {
                    requireArgs(ctx, 5);
                    Condition added = conditionFromCommand(ctx, 4);
                    condition = addAt(condition, conditionPath(path), added);
                }
                case "remove" -> condition = replaceAt(condition, conditionPath(path), ignored -> null);
                case "operator" -> {
                    requireArgs(ctx, 5);
                    boolean all = switch (ctx.getArgLower(4)) {
                        case "all", "and" -> true;
                        case "any", "or" -> false;
                        default -> throw new IllegalArgumentException("Operator must be all/and or any/or.");
                    };
                    condition = replaceAt(condition, conditionPath(path), current -> {
                        if (!(current instanceof ConditionGroup group)) throw new IllegalArgumentException("That condition is not a group.");
                        return new ConditionGroup(all, group.conditions());
                    });
                }
                case "wrap" -> {
                    requireArgs(ctx, 5);
                    String wrapper = ctx.getArgLower(4);
                    condition = replaceAt(condition, conditionPath(path), current -> switch (wrapper) {
                        case "all", "and" -> new ConditionGroup(true, List.of(current));
                        case "any", "or" -> new ConditionGroup(false, List.of(current));
                        case "not" -> current instanceof NotCondition not ? not.condition() : new NotCondition(current);
                        default -> throw new IllegalArgumentException("Wrapper must be all, any, or not.");
                    });
                }
                default -> throw new IllegalArgumentException("Use add, remove, operator, or wrap.");
            }
        } catch (IllegalArgumentException exception) {
            ctx.returnError(exception.getMessage());
            return;
        }
        ConfigSection root = getConfigSection();
        String configPath = "definitions." + id + ".when";
        root.remove(configPath);
        if (condition != null) {
            Condition stored = condition instanceof ConditionGroup ? condition : new ConditionGroup(true, List.of(condition));
            root.set(configPath, conditionMap(stored));
        }
        root.save();
        onReload();
        ctx.success("Ability conditions updated.");
        showEntitlementEditor(ctx);
    }

    private Condition conditionFromCommand(CommandContext ctx, int index) {
        String type = ctx.getArgLower(index);
        return switch (type) {
            case "stat" -> {
                requireArgs(ctx, index + 3);
                double threshold;
                try { threshold = Double.parseDouble(ctx.getArg(index + 2)); }
                catch (NumberFormatException exception) { throw new IllegalArgumentException("Stat threshold must be a number."); }
                String duration = normalizeDuration(ctx.getArg(index + 3, ""));
                yield new StatCondition(ctx.getArg(index + 1), threshold, duration);
            }
            case "permission" -> {
                requireArgs(ctx, index + 2);
                yield new PermissionCondition(ctx.getArg(index + 1));
            }
            case "not-permission" -> {
                requireArgs(ctx, index + 2);
                yield new NotCondition(new PermissionCondition(ctx.getArg(index + 1)));
            }
            case "quest" -> {
                requireArgs(ctx, index + 2);
                yield new QuestCondition(ctx.getArg(index + 1));
            }
            case "quests" -> {
                requireArgs(ctx, index + 2);
                try { yield new QuestCountCondition(Integer.parseInt(ctx.getArg(index + 1))); }
                catch (NumberFormatException exception) { throw new IllegalArgumentException("Quest count must be a whole number."); }
            }
            default -> throw new IllegalArgumentException("Condition type must be stat, permission, not-permission, quest, or quests.");
        };
    }

    private Condition combinedCondition(EntitlementDefinition definition) {
        List<Condition> values = new ArrayList<>();
        values.addAll(definition.stats());
        definition.quests().forEach(quest -> values.add(new QuestCondition(quest)));
        if (definition.questsCompleted() != null) values.add(new QuestCountCondition(definition.questsCompleted()));
        definition.requiresPermissions().forEach(permission -> values.add(new PermissionCondition(permission)));
        if (definition.condition() != null) values.add(definition.condition());
        return values.isEmpty() ? null : values.size() == 1 ? values.getFirst() : new ConditionGroup(true, List.copyOf(values));
    }

    private static List<Integer> conditionPath(String raw) {
        if (raw == null || raw.equals("root")) return List.of();
        try { return Arrays.stream(raw.split("\\.")).map(Integer::parseInt).toList(); }
        catch (NumberFormatException exception) { throw new IllegalArgumentException("Invalid condition path."); }
    }

    private static String childPath(String parent, int child) {
        return parent.equals("root") ? String.valueOf(child) : parent + "." + child;
    }

    private Condition addAt(@Nullable Condition root, List<Integer> path, Condition added) {
        if (root == null) return added;
        return replaceAt(root, path, current -> current instanceof ConditionGroup group
            ? new ConditionGroup(group.all(), append(group.conditions(), added))
            : new ConditionGroup(true, List.of(current, added)));
    }

    private static List<Condition> append(List<Condition> values, Condition added) {
        List<Condition> result = new ArrayList<>(values);
        result.add(added);
        return List.copyOf(result);
    }

    private @Nullable Condition replaceAt(@Nullable Condition root, List<Integer> path,
                                           java.util.function.Function<Condition, @Nullable Condition> change) {
        if (root == null) throw new IllegalArgumentException("There are no conditions at that path.");
        if (path.isEmpty()) return change.apply(root);
        int index = path.getFirst();
        List<Integer> remaining = path.subList(1, path.size());
        if (root instanceof ConditionGroup group) {
            if (index < 0 || index >= group.conditions().size()) throw new IllegalArgumentException("Condition path does not exist.");
            List<Condition> children = new ArrayList<>(group.conditions());
            Condition replacement = replaceAt(children.get(index), remaining, change);
            if (replacement == null) children.remove(index); else children.set(index, replacement);
            return children.isEmpty() ? null : new ConditionGroup(group.all(), List.copyOf(children));
        }
        if (root instanceof NotCondition not && index == 0) {
            Condition replacement = replaceAt(not.condition(), remaining, change);
            return replacement == null ? null : new NotCondition(replacement);
        }
        throw new IllegalArgumentException("Condition path does not exist.");
    }

    private Map<String, Object> conditionMap(Condition condition) {
        if (condition instanceof ConditionGroup group) return Map.of(group.all() ? "all" : "any",
            group.conditions().stream().map(this::conditionMap).toList());
        if (condition instanceof NotCondition not) return Map.of("not", conditionMap(not.condition()));
        if (condition instanceof PermissionCondition permission) return Map.of("permission", permission.permission());
        if (condition instanceof QuestCondition quest) return Map.of("quest-completed", quest.quest());
        if (condition instanceof QuestCountCondition count) return Map.of("quests-completed", Map.of("at-least", count.atLeast()));
        if (condition instanceof StatCondition stat) {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("key", stat.key()); value.put("at-least", stat.atLeast());
            if (stat.duration() != null) value.put("duration", stat.duration());
            return Map.of("stat", value);
        }
        throw new IllegalArgumentException("Unsupported condition.");
    }

    private Component editField(String label, String value, String command) {
        return ChatMenuUtil.text(label + ": ", ChatMenuStyle.KEY)
            .append(ChatMenuUtil.text(value.isBlank() ? "(none)" : value, ChatMenuStyle.VALUE))
            .append(Component.space()).append(suggestButton("[Edit]", ChatMenuStyle.ACTION_EDIT, command,
                "Click, edit the command, then send"));
    }

    private Component button(String text, String command, String hover) {
        return button(text, ChatMenuStyle.ACTION_VIEW, command, hover);
    }

    private Component button(String text, ChatMenuStyle style, String command, String hover) {
        return ChatMenuUtil.actionButton(text, style, ClickEvent.runCommand(command), hover);
    }

    private Component suggestButton(String text, String command, String hover) {
        return suggestButton(text, ChatMenuStyle.ACTION_EDIT, command, hover);
    }

    private Component suggestButton(String text, ChatMenuStyle style, String command, String hover) {
        return ChatMenuUtil.actionButton(text, style, ClickEvent.suggestCommand(command), hover);
    }

    private static String formatThreshold(double value) {
        return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value);
    }

    private void manageBadge(CommandContext ctx) {
        if (ctx.args().size() < 2) {
            showBadgeMenu(ctx, 1);
            return;
        }
        String sub = ctx.getArgLower(1);
        if ("list".equals(sub)) {
            showBadgeMenu(ctx, ChatMenuUtil.getPageFromArgs(ctx.args(), 2, 1));
            return;
        }
        if ("grant".equals(sub) || "revoke".equals(sub)) {
            requireArgs(ctx, 4); ResolvedPlayer player = requirePlayer(ctx, 2); String id = ctx.getArgLower(3);
            boolean ok = "grant".equals(sub) ? grantBadge(player.uuid(), id) : revokeBadge(player.uuid(), id);
            if (!ok) ctx.returnError("Unknown badge '" + id + "'.");
            ctx.success(("grant".equals(sub) ? "Granted " : "Revoked ") + id + " for " + player.name() + ".");
            showPlayerManagementMenu(ctx, player, 1);
            return;
        }
        requireArgs(ctx, 3);
        String id = ctx.getArgLower(2); if (!valid(id)) ctx.returnError("Invalid badge id.");
        ConfigSection root = getConfigSection();
        if ("create".equals(sub)) {
            if (badges.containsKey(id)) ctx.returnError("Badge already exists.");
            root.set("badges." + id + ".display", "<gray>:star:</gray>"); root.set("badges." + id + ".description", id);
            root.set("badges." + id + ".permission", "stemcraft.badge." + id); root.set("badges." + id + ".priority", 0);
        } else if ("delete".equals(sub)) {
            BadgeDefinition existing = badges.get(id);
            root.remove("badges." + id);
            root.save(); onReload();
            if (existing != null && !existing.permission().isBlank())
                knownPlayers().forEach(uuid -> syncPermissions(uuid, Set.of(existing.permission())));
            ctx.returnSuccess("Badge configuration updated.");
        } else if ("set".equals(sub)) {
            requireArgs(ctx, 5); String field = ctx.getArgLower(3); String value = join(ctx.rawArgs(), 4);
            if ("-".equals(value)) root.remove("badges." + id + "." + field);
            else root.set("badges." + id + "." + field, "priority".equals(field) ? Integer.parseInt(value) : value);
        }
        else ctx.returnUsage();
        root.save(); onReload(); ctx.returnSuccess("Badge configuration updated.");
    }

    private void editEntitlement(CommandContext ctx, String action) {
        requireArgs(ctx, 2); String id = ctx.getArgLower(1); if (!valid(id)) ctx.returnError("Invalid entitlement id.");
        ConfigSection root = getConfigSection();
        if ("create".equals(action)) {
            if (entitlements.containsKey(id)) ctx.returnError("Entitlement already exists.");
            root.set("definitions." + id + ".grants.badges", List.of());
        } else if ("delete".equals(action)) {
            EntitlementDefinition existing = entitlements.get(id);
            if (existing != null) knownPlayers().forEach(uuid -> {
                Set<String> values = applied.get(uuid);
                if (values != null) values.remove(id);
                deleteEntitlement(uuid, id);
                syncEntitlementPermissions(uuid, existing);
            });
            root.remove("definitions." + id);
        }
        else {
            requireArgs(ctx, 4); String field = ctx.getArgLower(2); String value = join(ctx.rawArgs(), 3);
            if ("manual".equals(field)) {
                if (!Boolean.parseBoolean(value)) ctx.returnError("Use 'manual true' to remove calculated conditions.");
                root.remove("definitions." + id + ".when");
                root.save(); onReload(); ctx.returnSuccess("Entitlement configuration updated.");
            }
            String path = switch (field) {
                case "stat" -> "when.stat.key"; case "at-least" -> "when.stat.at-least"; case "duration" -> "when.stat.duration";
                case "quest" -> "when.quest-completed"; case "quests-at-least" -> "when.quests-completed.at-least";
                case "badges" -> "grants.badges"; case "permissions" -> "grants.permissions"; default -> field;
            };
            if ("-".equals(value)) {
                root.remove("definitions." + id + "." + path);
                root.save(); onReload(); ctx.returnSuccess("Entitlement configuration updated.");
            }
            Object stored = switch (field) {
                case "at-least" -> Double.parseDouble(value); case "quests-at-least" -> Integer.parseInt(value);
                case "badges", "permissions" -> "none".equalsIgnoreCase(value) ? List.of()
                    : Arrays.stream(value.split(",")).map(String::trim).filter(v -> !v.isEmpty()).toList();
                default -> value;
            };
            root.set("definitions." + id + "." + path, stored);
        }
        root.save(); onReload(); ctx.returnSuccess("Entitlement configuration updated.");
    }

    private ResolvedPlayer requirePlayer(CommandContext ctx, int index) {
        requireArgs(ctx, index + 1); ResolvedPlayer value = api.players().resolveIdentity(ctx.getArg(index));
        if (value == null) ctx.returnError("Player not found."); return value;
    }

    private static void requireArgs(CommandContext ctx, int count) { if (ctx.args().size() < count) ctx.returnUsage(); }
    private static String join(List<String> args, int start) { return String.join(" ", args.subList(start, args.size())); }
    private static boolean valid(String id) { return id != null && ID.matcher(id).matches(); }
    private static String normalize(String id) { return id == null ? "" : id.trim().toLowerCase(Locale.ROOT); }
    private static double number(Object value) { return value instanceof Number n ? n.doubleValue() : 0.0; }

    private static @Nullable String normalizeDuration(String raw) {
        if (raw == null || raw.isBlank()) return null;
        Matcher matcher = DURATION.matcher(raw.trim());
        if (!matcher.matches()) return null;
        long amount = Long.parseLong(matcher.group(1));
        return switch (matcher.group(2).toLowerCase(Locale.ROOT)) {
            case "h" -> Math.max(1, (amount + 23) / 24) + "d";
            case "w" -> amount * 7 + "d";
            default -> amount + "d";
        };
    }

    private void syncEntitlementPermissions(UUID uuid, EntitlementDefinition definition) {
        syncPermissions(uuid, permissionsFor(uuid, definition));
    }

    private Set<String> permissionsFor(UUID uuid, EntitlementDefinition definition) {
        LinkedHashSet<String> result = new LinkedHashSet<>(definition.permissions());
        Set<String> suppressed = revokedBadges.getOrDefault(uuid, Set.of());
        for (String badgeId : definition.badges()) {
            BadgeDefinition badge = badges.get(badgeId);
            if (badge != null && !badge.permission().isBlank() && !suppressed.contains(badgeId)) result.add(badge.permission());
        }
        return result;
    }

    private Set<String> desiredPermissions(UUID uuid) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String id : applied.getOrDefault(uuid, Set.of())) {
            EntitlementDefinition definition = entitlements.get(id);
            if (definition != null) result.addAll(permissionsFor(uuid, definition));
        }
        Set<String> suppressed = revokedBadges.getOrDefault(uuid, Set.of());
        for (String id : directBadges.getOrDefault(uuid, Set.of())) {
            BadgeDefinition badge = badges.get(id);
            if (badge != null && !badge.permission().isBlank() && !suppressed.contains(id)) result.add(badge.permission());
        }
        return result;
    }

    private void syncPermissions(UUID uuid, Collection<String> affectedPermissions) {
        if (Bukkit.getPluginManager().getPlugin("LuckPerms") == null) return;
        try {
            LuckPerms luckPerms = LuckPermsProvider.get();
            Set<String> desired = desiredPermissions(uuid);
            luckPerms.getUserManager().loadUser(uuid).thenAccept(user -> {
                boolean changed = false;
                for (InheritanceNode inheritance : user.getNodes(NodeType.INHERITANCE)) {
                    if (inheritance.getGroupName().startsWith("stemcraft-entitlement-"))
                        changed |= user.data().remove(inheritance).wasSuccessful();
                }
                for (String permission : affectedPermissions) {
                    if (permission == null || permission.isBlank()) continue;
                    Node node = Node.builder(permission).build();
                    if (desired.contains(permission)) {
                        if (user.data().add(node).wasSuccessful()) {
                            changed = true;
                            recordManagedPermission(uuid, permission);
                        }
                    } else if (isManagedPermission(uuid, permission)) {
                        changed |= user.data().remove(node).wasSuccessful();
                        forgetManagedPermission(uuid, permission);
                    }
                }
                if (changed) luckPerms.getUserManager().saveUser(user);
            }).exceptionally(error -> {
                plugin.getLogger().warning("Could not synchronize direct LuckPerms permissions for " + uuid + ": " + error.getMessage());
                return null;
            });
        } catch (RuntimeException exception) {
            plugin.getLogger().warning("Could not synchronize direct LuckPerms permissions for " + uuid + ": " + exception.getMessage());
        }
    }

    private boolean isManagedPermission(UUID uuid, String permission) {
        Integer found = api.database().querySingleMapped(
            "SELECT 1 FROM player_managed_permissions WHERE player_uuid=? AND permission=?", ps -> {
                ps.setString(1, uuid.toString()); ps.setString(2, permission);
            }, rs -> rs.getInt(1));
        return found != null;
    }

    private void recordManagedPermission(UUID uuid, String permission) {
        api.database().update("INSERT OR IGNORE INTO player_managed_permissions(player_uuid,permission,granted_at) VALUES(?,?,?)", ps -> {
            ps.setString(1, uuid.toString()); ps.setString(2, permission); ps.setLong(3, System.currentTimeMillis());
        });
    }

    private void forgetManagedPermission(UUID uuid, String permission) {
        api.database().update("DELETE FROM player_managed_permissions WHERE player_uuid=? AND permission=?", ps -> {
            ps.setString(1, uuid.toString()); ps.setString(2, permission);
        });
    }

    private void syncBadgePermission(UUID uuid, BadgeDefinition badge, boolean add) {
        if (badge.permission().isBlank()) return;
        syncPermissions(uuid, Set.of(badge.permission()));
    }

    private record PlayerAwardEntry(boolean badge, String id, String name, String description, boolean granted) {}
    public record BadgeDefinition(String id, String display, String description, String permission, int priority) {}
    private interface Condition {}
    private record ConditionGroup(boolean all, List<Condition> conditions) implements Condition {}
    private record NotCondition(Condition condition) implements Condition {}
    private record PermissionCondition(String permission) implements Condition {}
    private record QuestCondition(String quest) implements Condition {}
    private record QuestCountCondition(int atLeast) implements Condition {}
    private record StatCondition(String key, double atLeast, @Nullable String duration) implements Condition {}
    private record EntitlementDefinition(String id, String name, String description,
        List<StatCondition> stats, List<String> quests,
        @Nullable Integer questsCompleted, List<String> requiresPermissions, List<String> permissions,
        List<String> badges, @Nullable Condition condition, boolean manual, boolean rolling) {}
}

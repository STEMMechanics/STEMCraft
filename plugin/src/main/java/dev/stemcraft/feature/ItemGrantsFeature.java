package dev.stemcraft.feature;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigSection;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

public final class ItemGrantsFeature extends BaseFeature {
    enum Trigger { LOGIN, WORLD_ENTRY, RESPAWN }
    enum Frequency { ONCE, DAILY, EVERY }
    private static final String ONCE_RECEIPT = "once";

    private final Clock clock;
    private List<Grant> grants = List.of();
    private final Set<String> warnedItems = new HashSet<>();

    public ItemGrantsFeature(STEMCraftAPI api) {
        this(api, Clock.systemUTC());
    }

    ItemGrantsFeature(STEMCraftAPI api, Clock clock) {
        super(api);
        this.clock = clock;
    }

    // Always register listeners so individual grants can be enabled on reload.
    @Override public boolean isEnabled() { return true; }

    @Override public void onEnable() {
        readGrants();
        api.events().register(PlayerJoinEvent.class,
            event -> queue(event.getPlayer(), event.getPlayer().getWorld(), Trigger.LOGIN), EventPriority.MONITOR, true);
        api.events().register(PlayerChangedWorldEvent.class,
            event -> queue(event.getPlayer(), event.getPlayer().getWorld(), Trigger.WORLD_ENTRY), EventPriority.MONITOR, true);
        api.events().register(PlayerRespawnEvent.class,
            event -> queue(event.getPlayer(), event.getRespawnLocation().getWorld(), Trigger.RESPAWN), EventPriority.MONITOR, true);
    }

    @Override public void onReload() {
        super.onReload();
        readGrants();
    }

    private void readGrants() {
        warnedItems.clear();
        ConfigSection root = getConfigSection();
        ConfigSection rules = root.getSection("grants", false);
        if (!root.getBoolean("enabled", true) || rules == null) {
            grants = List.of();
            return;
        }
        List<Grant> loaded = new ArrayList<>();
        for (String id : rules.getKeys()) {
            ConfigSection section = rules.getSection(id, false);
            if (section == null || !section.getBoolean("enabled", false)) continue;
            try {
                loaded.add(readGrant(id, section));
            } catch (IllegalArgumentException | java.time.DateTimeException exception) {
                api.messages().warn("Item grant '" + id + "' ignored: " + exception.getMessage());
            }
        }
        grants = List.copyOf(loaded);
    }

    static Grant readGrant(String id, ConfigSection section) {
        if (!id.matches("[a-z0-9_-]{1,48}")) throw new IllegalArgumentException("use a lowercase grant ID");
        Frequency frequency = Frequency.valueOf(enumValue(section.getString("frequency", "once")));
        List<String> triggerNames = section.getStringList("triggers");
        Set<Trigger> triggers = triggerNames.isEmpty() ? Set.of(Trigger.LOGIN, Trigger.WORLD_ENTRY)
            : new HashSet<>(triggerNames.stream().map(value -> Trigger.valueOf(enumValue(value))).toList());
        Set<String> worlds = new HashSet<>(nonBlank(section.getStringList("worlds")));
        if (worlds.isEmpty()) throw new IllegalArgumentException("specify at least one world (or '*')");
        List<String> items = nonBlank(section.getStringList("items"));
        if (items.isEmpty()) throw new IllegalArgumentException("specify at least one item");
        ZoneId timezone = ZoneId.of(section.getString("timezone", ZoneOffset.UTC.getId()).trim());
        LocalDate start = parseDate(section.getString("starts"));
        LocalDate end = parseDate(section.getString("ends"));
        if (start != null && end != null && end.isBefore(start)) {
            throw new IllegalArgumentException("ends must be on or after starts");
        }
        return new Grant(new NamespacedKey("stemcraft", "item_grants/" + id), frequency, Set.copyOf(triggers),
            Set.copyOf(worlds), items, section.getBoolean("if-missing", false), timezone, start, end);
    }

    private static String enumValue(String value) { return value.trim().replace('-', '_').toUpperCase(Locale.ROOT); }
    private static List<String> nonBlank(List<String> values) {
        return values.stream().map(String::trim).filter(value -> !value.isEmpty()).distinct().toList();
    }
    private static LocalDate parseDate(String value) {
        return value.isBlank() ? null : LocalDate.parse(value.trim());
    }

    private void queue(Player player, World world, Trigger trigger) {
        if (grants.isEmpty() || world == null) return;
        // Give after world/respawn inventory handling; never use the old world's inventory.
        api.tasks().nextTick(() -> {
            if (!player.isOnline() || !player.getWorld().equals(world)) return;
            for (Grant grant : grants) deliver(player, world.getName(), trigger, grant);
        });
    }

    void deliver(Player player, String world, Trigger trigger, Grant grant) {
        LocalDate today = LocalDate.ofInstant(clock.instant(), grant.timezone());
        if (!grant.applies(world, trigger, today)) return;
        String receipt = grant.receipt(today);
        var data = player.getPersistentDataContainer();
        if (receipt != null && receipt.equals(data.get(grant.key(), PersistentDataType.STRING))) return;

        String itemId = grant.items().get(ThreadLocalRandom.current().nextInt(grant.items().size()));
        ItemStack item = makeItem(itemId);
        if (item == null) {
            if (warnedItems.add(itemId)) api.messages().warn("Unknown item in item grant: " + itemId);
            return;
        }

        var inventory = player.getInventory();
        boolean missing = !grant.ifMissing()
            || Arrays.stream(inventory.getContents()).noneMatch(existing -> sameItem(item, existing));
        boolean hasSpace = Arrays.stream(inventory.getStorageContents()).anyMatch(existing ->
            existing == null || existing.getType().isAir() || (existing.isSimilar(item)
                && existing.getAmount() < Math.min(existing.getMaxStackSize(), inventory.getMaxStackSize())));
        // Never use equipment slots or drop overflow. A skipped attempt still counts for this period.
        if (missing && hasSpace) inventory.addItem(item);
        if (receipt != null) data.set(grant.key(), PersistentDataType.STRING, receipt);
    }

    private ItemStack makeItem(String id) {
        ItemStack custom = api.items().createCustomItem(id);
        if (custom != null) return custom.asOne();
        Material material = Material.matchMaterial(id);
        return material == null || material.isAir() || !material.isItem() ? null : new ItemStack(material);
    }

    private boolean sameItem(ItemStack reward, ItemStack existing) {
        if (existing == null || existing.getType().isAir()) return false;
        String customId = api.items().getCustomItemId(reward);
        String existingId = api.items().getCustomItemId(existing);
        return customId != null ? customId.equals(existingId)
            : existingId == null && reward.getType() == existing.getType();
    }

    record Grant(NamespacedKey key, Frequency frequency, Set<Trigger> triggers, Set<String> worlds,
                 List<String> items, boolean ifMissing, ZoneId timezone, LocalDate starts, LocalDate ends) {
        boolean applies(String world, Trigger trigger, LocalDate today) {
            return triggers.contains(trigger) && (worlds.contains("*") || worlds.contains(world))
                && (starts == null || !today.isBefore(starts)) && (ends == null || !today.isAfter(ends));
        }
        String receipt(LocalDate today) {
            return switch (frequency) {
                case ONCE -> ONCE_RECEIPT;
                case DAILY -> today.toString();
                case EVERY -> null;
            };
        }
    }
}

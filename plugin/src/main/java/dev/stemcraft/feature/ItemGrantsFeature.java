package dev.stemcraft.feature;

import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.command.Command;
import dev.stemcraft.api.command.CommandBuilder;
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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

public final class ItemGrantsFeature extends BaseFeature {
    enum Trigger { LOGIN, WORLD_ENTRY, RESPAWN }
    enum Frequency { ONCE, DAILY, EVERY }
    private static final String ONCE_RECEIPT = "once";
    private static final long ENTRY_DELAY_TICKS = 40L;

    private final Clock clock;
    private Command command;
    private List<Grant> grants = List.of();
    private final Set<String> warnedItems = new HashSet<>();

    public ItemGrantsFeature(STEMCraftAPI api) {
        this(api, Clock.systemDefaultZone());
    }

    ItemGrantsFeature(STEMCraftAPI api, Clock clock) {
        super(api);
        this.clock = clock;
    }

    // Always register listeners so individual grants can be enabled on reload.
    @Override public boolean isEnabled() { return true; }

    @Override public void onEnable() {
        readGrants();
        var editor = new ItemGrantsCommand(this);
        command = commandBuilder(editor)
            .register(STEMCraft.getPlugin());
        api.events().register(PlayerJoinEvent.class,
            event -> queue(event.getPlayer(), event.getPlayer().getWorld(), Trigger.LOGIN), EventPriority.MONITOR, true);
        api.events().register(PlayerChangedWorldEvent.class,
            event -> queue(event.getPlayer(), event.getPlayer().getWorld(), Trigger.WORLD_ENTRY), EventPriority.MONITOR, true);
        api.events().register(PlayerRespawnEvent.class,
            event -> queue(event.getPlayer(), event.getRespawnLocation().getWorld(), Trigger.RESPAWN), EventPriority.MONITOR, true);
    }

    CommandBuilder commandBuilder(ItemGrantsCommand editor) {
        return api.commands().create("itemgrants")
            .description("Manage configurable player item grants")
            .usage("/itemgrants help")
            .permission("stemcraft.command.itemgrants")
            .tabCompletion("list", "info", "create", "delete", "set", "unset", "add-item", "set-item",
                "remove-item", "enable", "disable", "global", "preview", "reset", "help")
            .executor((unused, registered, context) -> editor.execute(context));
    }

    @Override public void onReload() {
        super.onReload();
        readGrants();
    }

    @Override public void onDisable() {
        if (command != null) command.unregister();
    }

    ConfigSection settings() { return getConfigSection(); }

    LocalDate today() { return LocalDate.now(clock); }

    void readGrants() {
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
            if (section == null || !section.getBoolean("enabled", true)) continue;
            try {
                loaded.add(readGrant(id, section));
            } catch (IllegalArgumentException | java.time.DateTimeException exception) {
                api.messages().warn("Item grant '" + id + "' ignored: " + exception.getMessage());
            }
        }
        grants = List.copyOf(loaded);
    }

    static void checkId(String id) {
        if (!id.matches("[a-z0-9_-]{1,48}")) throw new IllegalArgumentException("use a lowercase grant ID");
    }

    static Grant readGrant(String id, ConfigSection section) {
        checkId(id);
        Frequency frequency = Frequency.valueOf(enumValue(section.getString("frequency", "once")));
        List<String> triggerNames = section.getStringList("triggers");
        Set<Trigger> triggers = triggerNames.isEmpty() ? Set.of(Trigger.LOGIN, Trigger.WORLD_ENTRY)
            : new HashSet<>(triggerNames.stream().map(value -> Trigger.valueOf(enumValue(value))).toList());
        List<String> worlds = nonBlank(section.getStringList("worlds"));
        if (worlds.isEmpty()) throw new IllegalArgumentException("specify at least one world (or '*')");
        List<Pattern> worldPatterns = worlds.stream().map(ItemGrantsFeature::worldPattern).toList();
        List<Reward> items = section.getList("items").stream().map(Reward::parse).toList();
        if (items.isEmpty()) throw new IllegalArgumentException("specify at least one item");
        Selection selection = Selection.valueOf(enumValue(section.getString("selection", "random")));
        LocalDate start = parseDate(section.get("starts"));
        LocalDate end = parseDate(section.get("ends"));
        if (start != null && end != null && end.isBefore(start)) {
            throw new IllegalArgumentException("ends must be on or after starts");
        }
        return new Grant(new NamespacedKey("stemcraft", "item_grants/" + id), frequency, Set.copyOf(triggers),
            worldPatterns, items, selection, section.getBoolean("if-missing", false), start, end);
    }

    static String enumValue(String value) { return value.trim().replace('-', '_').toUpperCase(Locale.ROOT); }
    private static List<String> nonBlank(List<String> values) {
        return values.stream().map(String::trim).filter(value -> !value.isEmpty()).distinct().toList();
    }
    private static LocalDate parseDate(Object value) {
        if (value == null) return null;
        if (!(value instanceof String date)) throw new IllegalArgumentException("dates must be quoted YYYY-MM-DD strings");
        return date.isBlank() ? null : LocalDate.parse(date.trim());
    }

    private static Pattern worldPattern(String rule) {
        if (rule.startsWith("regex:")) {
            if (rule.length() == 6) throw new IllegalArgumentException("empty world regex");
            return Pattern.compile(rule.substring(6));
        }
        String[] parts = rule.split("\\*", -1);
        return Pattern.compile(String.join(".*", Arrays.stream(parts).map(Pattern::quote).toList()));
    }

    void queue(Player player, World world, Trigger trigger) {
        if (grants.isEmpty() || world == null) return;
        Runnable grantAfterTransition = () -> {
            if (!player.isOnline() || !player.getWorld().equals(world)) return;
            for (Grant grant : grants) deliver(player, world.getName(), trigger, grant);
        };
        if (trigger == Trigger.RESPAWN) {
            api.tasks().nextTick(grantAfterTransition);
        } else {
            // Allow the world manager to settle, and replace any older queued entry for this player.
            api.tasks().runOnceDelay("item-grants:entry:" + player.getUniqueId(), ENTRY_DELAY_TICKS, grantAfterTransition);
        }
    }

    void deliver(Player player, String world, Trigger trigger, Grant grant) {
        LocalDate today = today();
        if (!grant.applies(world, trigger, today)) return;
        String receipt = grant.receipt(today);
        var data = player.getPersistentDataContainer();
        if (receipt != null && receipt.equals(data.get(grant.key(), PersistentDataType.STRING))) return;

        var inventory = player.getInventory();
        var random = ThreadLocalRandom.current();
        List<Reward> chosen = grant.selection() == Selection.ALL ? grant.items()
            : List.of(grant.items().get(random.nextInt(grant.items().size())));
        ItemStack[] planned = inventory.getStorageContents().clone();
        boolean changed = false;
        boolean fits = true;
        for (Reward reward : chosen) {
            int quantity = random.nextInt(reward.min(), reward.max() + 1);
            if (quantity == 0) continue;
            ItemStack item = makeItem(reward.id());
            if (item == null) {
                if (warnedItems.add(reward.id())) api.messages().warn("Unknown item in item grant: " + reward.id());
                return; // Don't consume the receipt if an item is not registered.
            }
            if (grant.ifMissing() && Arrays.stream(inventory.getContents()).anyMatch(existing -> sameItem(item, existing))) {
                continue;
            }
            if (!planAddition(planned, item, quantity, inventory.getMaxStackSize())) {
                fits = false;
                break;
            }
            changed = true;
        }
        // A bundle is atomic: never partially deliver or drop an overflow item.
        if (fits && changed) inventory.setStorageContents(planned);
        if (receipt != null) data.set(grant.key(), PersistentDataType.STRING, receipt);
    }

    private static boolean planAddition(ItemStack[] slots, ItemStack item, int remaining, int inventoryLimit) {
        int limit = Math.min(item.getMaxStackSize(), inventoryLimit);
        for (int i = 0; i < slots.length && remaining > 0; i++) {
            ItemStack slot = slots[i];
            if (slot == null || slot.getType().isAir() || !slot.isSimilar(item)) continue;
            int amount = Math.min(remaining, Math.max(0, limit - slot.getAmount()));
            if (amount > 0) slots[i] = slot.asQuantity(slot.getAmount() + amount);
            remaining -= amount;
        }
        for (int i = 0; i < slots.length && remaining > 0; i++) {
            if (slots[i] != null && !slots[i].getType().isAir()) continue;
            int amount = Math.min(remaining, limit);
            slots[i] = item.asQuantity(amount);
            remaining -= amount;
        }
        return remaining == 0;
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

    enum Selection { RANDOM, ALL }

    record Reward(String id, int min, int max) {
        static Reward parse(Object raw) {
            if (raw instanceof String item) return of(item, "1");
            if (raw instanceof Map<?, ?> map && map.get("id") instanceof String item) {
                Object quantity = map.get("quantity");
                return of(item, quantity == null ? "1" : quantity.toString());
            }
            throw new IllegalArgumentException("items must be item IDs or maps with id and quantity");
        }
        static Reward of(String id, String quantity) {
            if (id.isBlank() || !quantity.matches("[0-9]{1,4}(-[0-9]{1,4})?")) {
                throw new IllegalArgumentException("enter an item ID and a quantity such as 4 or 0-3");
            }
            String[] amounts = quantity.split("-");
            int min = Integer.parseInt(amounts[0]), max = Integer.parseInt(amounts[amounts.length - 1]);
            if (min > max || max > 2304) throw new IllegalArgumentException("quantity must be an ordered range within 0-2304");
            return new Reward(id.trim(), min, max);
        }
        Map<String, Object> config() {
            return Map.of("id", id, "quantity", min == max ? min : min + "-" + max);
        }
    }

    record Grant(NamespacedKey key, Frequency frequency, Set<Trigger> triggers, List<Pattern> worlds,
                 List<Reward> items, Selection selection, boolean ifMissing, LocalDate starts, LocalDate ends) {
        boolean applies(String world, Trigger trigger, LocalDate today) {
            return triggers.contains(trigger) && worlds.stream().anyMatch(pattern -> pattern.matcher(world).matches())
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

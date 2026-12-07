package dev.stemcraft.feature;

import dev.stemcraft.api.command.CommandContext;
import dev.stemcraft.api.config.ConfigSection;
import org.bukkit.Bukkit;
import org.bukkit.persistence.PersistentDataType;

import java.time.DateTimeException;
import java.util.ArrayList;
import java.util.List;

final class ItemGrantsCommand {
    private final ItemGrantsFeature feature;

    ItemGrantsCommand(ItemGrantsFeature feature) { this.feature = feature; }

    void execute(CommandContext context) {
        // Raw logical arguments keep namespaced IDs and regex: prefixes intact.
        var args = context.rawArgs();
        try {
            switch (arg(args, 0, "help")) {
                case "help" -> help(context);
                case "list" -> list(context);
                case "global" -> {
                    feature.settings().set("enabled", bool(required(args, 1, "on|off")));
                    save(context, "Updated the item grants master switch.");
                }
                default -> edit(context, args);
            }
        } catch (IllegalArgumentException | DateTimeException exception) {
            context.returnError(exception.getMessage());
        }
    }

    private void edit(CommandContext context, List<String> args) {
        String action = args.getFirst(), id = required(args, 1, "grant ID");
        ItemGrantsFeature.checkId(id);
        ConfigSection rules = feature.settings().getSection("grants", action.equals("create"));
        ConfigSection section = rules == null ? null : rules.getSection(id, false);
        if (action.equals("create")) {
            if (section != null) throw new IllegalArgumentException("That grant already exists.");
            String world = required(args, 2, "world or pattern");
            var reward = ItemGrantsFeature.Reward.of(required(args, 3, "item ID"), arg(args, 4, "1"));
            ConfigSection created = rules.createSection(id);
            created.set("enabled", false);
            created.set("worlds", List.of(world));
            created.set("items", List.of(reward.config()));
            try {
                ItemGrantsFeature.readGrant(id, created);
            } catch (IllegalArgumentException | DateTimeException exception) {
                rules.remove(id);
                throw exception;
            }
            save(context, "Created disabled grant " + id + ".");
            return;
        }
        if (section == null) throw new IllegalArgumentException("Unknown grant: " + id);
        switch (action) {
            case "info" -> info(context, id, section);
            case "preview", "reset" -> playerAction(context, args, id, section, action.equals("reset"));
            case "enable", "disable" -> change(context, id, section, "enabled", action.equals("enable"));
            case "delete" -> {
                if (!arg(args, 2, "").equals("confirm")) {
                    throw new IllegalArgumentException("Confirm with /itemgrants delete " + id + " confirm.");
                }
                rules.remove(id);
                save(context, "Deleted grant " + id + ". Existing player receipts were kept.");
            }
            case "set", "unset" -> {
                String field = required(args, 2, "field");
                boolean unset = action.equals("unset");
                Object value = switch (field) {
                    case "starts", "ends" -> unset ? null : required(args, 3, "YYYY-MM-DD");
                    case "if-missing", "enabled" -> bool(required(args, 3, "true|false"));
                    case "frequency", "selection" -> required(args, 3, "value");
                    case "worlds", "triggers" -> {
                        required(args, 3, "one or more space-separated values");
                        yield List.copyOf(args.subList(3, args.size()));
                    }
                    default -> throw new IllegalArgumentException("Unknown field. Use /itemgrants help.");
                };
                if (unset && !field.equals("starts") && !field.equals("ends")) {
                    throw new IllegalArgumentException("Only starts and ends can be unset.");
                }
                change(context, id, section, field, value);
            }
            case "add-item", "set-item", "remove-item" -> {
                List<Object> rewards = new ArrayList<>(section.getList("items"));
                if (action.equals("add-item")) {
                    rewards.add(ItemGrantsFeature.Reward.of(required(args, 2, "item ID"), arg(args, 3, "1")).config());
                } else {
                    int index = index(required(args, 2, "item number"), rewards.size());
                    if (action.equals("remove-item")) rewards.remove(index);
                    else rewards.set(index, ItemGrantsFeature.Reward.of(required(args, 3, "item ID"),
                        arg(args, 4, "1")).config());
                }
                change(context, id, section, "items", rewards);
            }
            default -> throw new IllegalArgumentException("Unknown action. Use /itemgrants help.");
        }
    }

    private void change(CommandContext context, String id, ConfigSection section, String field, Object value) {
        Object previous = section.get(field);
        section.set(field, value);
        try {
            ItemGrantsFeature.readGrant(id, section);
        } catch (IllegalArgumentException | DateTimeException exception) {
            // A broken YAML entry can always be disabled without fixing it first.
            if (!field.equals("enabled") || !Boolean.FALSE.equals(value)) {
                section.set(field, previous);
                throw exception;
            }
        }
        save(context, "Updated " + id + ": " + field + ".");
    }

    private void save(CommandContext context, String message) {
        feature.settings().save();
        feature.readGrants();
        context.success(message);
    }

    private void list(CommandContext context) {
        ConfigSection root = feature.settings();
        ConfigSection grants = root.getSection("grants", false);
        context.info("Item grants are " + (root.getBoolean("enabled", true) ? "on" : "off") + ".");
        if (grants == null || grants.getKeys().isEmpty()) {
            context.info("No item grants configured.");
            return;
        }
        for (String id : grants.getKeys()) {
            ConfigSection grant = grants.getSection(id, false);
            if (grant != null) context.info(id + (grant.getBoolean("enabled", false) ? " [enabled]" : " [disabled]"));
        }
    }

    private void info(CommandContext context, String id, ConfigSection section) {
        var grant = ItemGrantsFeature.readGrant(id, section);
        context.info(id + " [" + (section.getBoolean("enabled", false) ? "enabled" : "disabled") + "]");
        context.info("Worlds: " + section.getStringList("worlds") + " | Triggers: " + grant.triggers());
        context.info("Frequency: " + grant.frequency() + " | Selection: " + grant.selection()
            + " | If missing: " + grant.ifMissing());
        context.info("Dates: " + (grant.starts() == null ? "open" : grant.starts()) + " to "
            + (grant.ends() == null ? "open" : grant.ends()) + " (" + java.time.ZoneId.systemDefault() + ")");
        for (int i = 0; i < grant.items().size(); i++) {
            var reward = grant.items().get(i);
            context.info((i + 1) + ". " + reward.id() + " × " + reward.config().get("quantity"));
        }
    }

    private void playerAction(CommandContext context, List<String> args, String id, ConfigSection section, boolean reset) {
        var target = Bukkit.getPlayerExact(required(args, 2, "online player"));
        if (target == null) throw new IllegalArgumentException("That player is not online.");
        var grant = ItemGrantsFeature.readGrant(id, section);
        var data = target.getPersistentDataContainer();
        if (reset) {
            data.remove(grant.key());
            context.success("Cleared " + id + " receipt for " + target.getName() + ".");
            return;
        }
        var trigger = ItemGrantsFeature.Trigger.valueOf(ItemGrantsFeature.enumValue(arg(args, 3, "login")));
        var date = feature.today();
        var receipt = grant.receipt(date);
        if (!feature.settings().getBoolean("enabled", true) || !section.getBoolean("enabled", false)) {
            context.info("This grant is disabled.");
        } else if (!grant.applies(target.getWorld().getName(), trigger, date)) {
            context.info("This grant doesn't match the current world, date, or selected trigger.");
        } else if (receipt != null && receipt.equals(data.get(grant.key(), PersistentDataType.STRING))) {
            context.info(target.getName() + " already used this grant for the current period.");
        } else {
            context.info(target.getName() + " is eligible. The reward may still be skipped due to quantity, inventory space or if-missing.");
        }
    }

    private static void help(CommandContext context) {
        context.info("/itemgrants list | info <id> | global <on|off>");
        context.info("/itemgrants create <id> <world> <item> [quantity] | delete <id> confirm");
        context.info("/itemgrants enable <id> | disable <id> | unset <id> <starts|ends>");
        context.info("/itemgrants set <id> <worlds|triggers|frequency|selection|if-missing|enabled|starts|ends> <value...>");
        context.info("/itemgrants add-item <id> <item> [quantity] | set-item <id> <number> <item> [quantity]");
        context.info("/itemgrants remove-item <id> <number> | preview <id> <player> [trigger] | reset <id> <player>");
    }

    private static String arg(List<String> args, int index, String fallback) {
        return index < args.size() ? args.get(index) : fallback;
    }
    private static String required(List<String> args, int index, String label) {
        String value = arg(args, index, "");
        if (value.isBlank()) throw new IllegalArgumentException("Missing " + label + ". Use /itemgrants help.");
        return value;
    }
    private static boolean bool(String value) {
        return switch (value) {
            case "true", "on" -> true;
            case "false", "off" -> false;
            default -> throw new IllegalArgumentException("Use true/false or on/off.");
        };
    }
    private static int index(String value, int size) {
        try {
            int result = Integer.parseInt(value) - 1;
            if (result >= 0 && result < size) return result;
        } catch (NumberFormatException ignored) { }
        throw new IllegalArgumentException("Use an item number from /itemgrants info.");
    }
}

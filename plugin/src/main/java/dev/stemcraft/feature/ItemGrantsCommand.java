package dev.stemcraft.feature;

import dev.stemcraft.api.command.CommandContext;
import dev.stemcraft.api.config.ConfigSection;
import dev.stemcraft.api.util.chatmenu.ChatMenuUtil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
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
                case "list" -> list(context, args);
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
            case "info" -> info(context, id, section, args);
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
                if (unset && !List.of("starts", "ends", "game-modes").contains(field)) {
                    throw new IllegalArgumentException("Only starts, ends, and game-modes can be unset.");
                }
                Object value = switch (field) {
                    case "starts", "ends" -> unset ? null : required(args, 3, "YYYY-MM-DD");
                    case "if-missing", "enabled" -> bool(required(args, 3, "true|false"));
                    case "frequency", "selection" -> required(args, 3, "value");
                    case "worlds", "triggers", "game-modes" -> {
                        if (unset) yield null;
                        required(args, 3, "one or more space-separated values");
                        yield List.copyOf(args.subList(3, args.size()));
                    }
                    default -> throw new IllegalArgumentException("Unknown field. Use /itemgrants help.");
                };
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

    private void list(CommandContext context, List<String> args) {
        ConfigSection root = feature.settings();
        boolean enabled = root.getBoolean("enabled", true);
        ConfigSection grants = root.getSection("grants", false);
        var ids = grantIds(grants);
        if (!context.isPlayer()) {
            context.info("Item grants are " + (enabled ? "on" : "off") + ".");
            if (ids.isEmpty()) context.info("No item grants configured.");
            ids.forEach(id -> context.info(id + state(grants.getSection(id, false))));
            return;
        }
        var lines = new ArrayList<Component>();
        lines.add(Component.text("Grants are " + (enabled ? "on " : "off "))
            .append(action(enabled ? "Turn off" : "Turn on", "global " + (enabled ? "off" : "on"), false))
            .appendSpace().append(action("Create", "create ", true))
            .appendSpace().append(action("Help", "help", false)));
        if (ids.isEmpty()) lines.add(Component.text("No item grants configured.", NamedTextColor.GRAY));
        for (String id : ids) {
            ConfigSection grant = grants.getSection(id, false);
            lines.add(Component.text(id + state(grant)).appendSpace().append(action("View", "info " + id, false)));
        }
        render(context, args, 1, "Item grants", "list", lines);
    }

    static List<String> grantIds(ConfigSection grants) {
        return grants == null ? List.of() : grants.getKeys().stream()
            .filter(id -> id.matches("[a-z0-9_-]{1,48}") && grants.getSection(id, false) != null)
            .sorted().toList();
    }

    private static String state(ConfigSection grant) {
        return grant.getBoolean("enabled", true) ? " [enabled]" : " [disabled]";
    }

    private static Component action(String label, String command, boolean suggest) {
        String fullCommand = "/itemgrants " + command;
        return Component.text("[" + label + "]", NamedTextColor.AQUA)
            .clickEvent(suggest ? ClickEvent.suggestCommand(fullCommand) : ClickEvent.runCommand(fullCommand))
            .hoverEvent(HoverEvent.showText(Component.text(fullCommand.stripTrailing())));
    }

    private static void render(CommandContext context, List<String> args, int pageArg, String title, String command,
                               List<Component> lines) {
        int page = ChatMenuUtil.getPageFromArgs(args, pageArg, 1);
        ChatMenuUtil.render(context.getSender(), title, "itemgrants " + command, page, lines.size(),
            (start, count, interactive) -> lines.subList(start, start + count), "Nothing to show.");
    }

    private void info(CommandContext context, String id, ConfigSection section, List<String> args) {
        boolean player = context.isPlayer();
        var lines = new ArrayList<Component>();
        if (player) {
            boolean enabled = section.getBoolean("enabled", true);
            lines.add(Component.text(id + state(section)).appendSpace()
                .append(action(enabled ? "Disable" : "Enable", (enabled ? "disable " : "enable ") + id, false))
                .appendSpace().append(action("Back", "list", false)));
        } else {
            context.info(id + state(section));
        }
        ItemGrantsFeature.Grant grant;
        try {
            grant = ItemGrantsFeature.readGrant(id, section);
        } catch (IllegalArgumentException | DateTimeException exception) {
            if (!player) throw exception;
            lines.add(Component.text("Invalid grant: " + exception.getMessage(), NamedTextColor.RED));
            render(context, args, 2, "Grant details", "info " + id, lines);
            return;
        }
        detail(context, player, lines, "Worlds: " + section.getStringList("worlds") + " | Triggers: " + grant.triggers(),
            action("Worlds", "set " + id + " worlds ", true), action("Triggers", "set " + id + " triggers ", true));
        detail(context, player, lines, "Game modes: " + (grant.gameModes().isEmpty() ? "any" : grant.gameModes().stream()
            .map(mode -> mode.name().toLowerCase(java.util.Locale.ROOT)).sorted().toList()),
            action("Game modes", "set " + id + " game-modes ", true));
        detail(context, player, lines, "Frequency: " + grant.frequency() + " | Selection: " + grant.selection()
            + " | If missing: " + grant.ifMissing(), action("Frequency", "set " + id + " frequency ", true),
            action("Selection", "set " + id + " selection ", true), action("If missing", "set " + id + " if-missing ", true));
        detail(context, player, lines, "Dates: " + (grant.starts() == null ? "open" : grant.starts()) + " to "
            + (grant.ends() == null ? "open" : grant.ends()) + " (" + java.time.ZoneId.systemDefault() + ")",
            action("Start", "set " + id + " starts ", true), action("End", "set " + id + " ends ", true),
            action("Clear date", "unset " + id + " ", true));
        if (player) {
            lines.add(action("Add item", "add-item " + id + " ", true)
                .appendSpace().append(action("Preview", "preview " + id + " ", true))
                .appendSpace().append(action("Reset receipt", "reset " + id + " ", true))
                .appendSpace().append(action("Delete", "delete " + id + " ", true)));
        }
        for (int i = 0; i < grant.items().size(); i++) {
            var reward = grant.items().get(i);
            int number = i + 1;
            if (player) {
                var line = Component.text(number + ". " + reward.id() + " × " + reward.config().get("quantity"))
                    .appendSpace().append(action("Edit", "set-item " + id + " " + number + " ", true));
                if (grant.items().size() > 1) line = line.appendSpace()
                    .append(action("Remove", "remove-item " + id + " " + number, true));
                lines.add(line);
            } else {
                context.info(number + ". " + reward.id() + " × " + reward.config().get("quantity"));
            }
        }
        if (player) render(context, args, 2, "Grant details", "info " + id, lines);
    }

    private static void detail(CommandContext context, boolean player, List<Component> lines, String message,
                               Component... actions) {
        if (!player) {
            context.info(message);
            return;
        }
        var row = Component.text(message).append(Component.newline());
        for (Component action : actions) row = row.append(action).appendSpace();
        lines.add(row);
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
        if (!feature.settings().getBoolean("enabled", true) || !section.getBoolean("enabled", true)) {
            context.info("This grant is disabled.");
        } else if (!grant.applies(target.getWorld().getName(), trigger, date, target.getGameMode())) {
            context.info("This grant doesn't match the current world, game mode, date, or selected trigger.");
        } else if (receipt != null && receipt.equals(data.get(grant.key(), PersistentDataType.STRING))) {
            context.info(target.getName() + " already used this grant for the current period.");
        } else {
            context.info(target.getName() + " is eligible. The reward may still be skipped due to quantity, inventory space or if-missing.");
        }
    }

    private static void help(CommandContext context) {
        context.info("/itemgrants list [page] | info <id> [page] | global <on|off>");
        context.info("/itemgrants create <id> <world> <item> [quantity] | delete <id> confirm");
        context.info("/itemgrants enable <id> | disable <id> | unset <id> <starts|ends|game-modes>");
        context.info("/itemgrants set <id> <worlds|triggers|game-modes|frequency|selection|if-missing|enabled|starts|ends> <value...>");
        context.info("/itemgrants add-item <id> <item> [quantity] | set-item <id> <number> <item> [quantity]");
        context.info("/itemgrants remove-item <id> <number> | preview <id> <player> [trigger] | reset <id> <player>");
        if (context.isPlayer()) context.getSender().sendMessage(action("Open grants", "list", false));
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

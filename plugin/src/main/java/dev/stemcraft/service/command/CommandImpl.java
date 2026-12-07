/*
 * STEMCraft - Minecraft Plugin
 * Copyright (C) 2026 James Collins
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 *
 * @author STEMMechanics
 * @link https://github.com/STEMMechanics/STEMCraft
 */

package dev.stemcraft.service.command;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.command.*;
import dev.stemcraft.capability.HasMessagesImpl;
import lombok.Getter;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.*;

/**
 * Implementation of the Command interface.
 */
public class CommandImpl extends HasMessagesImpl implements Command, TabCompleter {

    private java.util.function.BiPredicate<CommandSender, List<String>> access = (sender, args) -> true;

    public void setAccess(java.util.function.BiPredicate<CommandSender, List<String>> access) {
        this.access = java.util.Objects.requireNonNull(access);
    }

    public boolean canAccess(CommandSender sender, List<String> args) {
        return (permission == null || permission.isEmpty() || sender.hasPermission(permission)) && access.test(sender, args);
    }

    @Getter
    private final String label;

    @Getter
    private String description;

    @Getter
    private String usage;

    @Getter
    private final List<String> aliases = new ArrayList<>();

    @Getter
    private String permission;

    @Getter
    private final CommandExecutor executor;

    @Getter
    private final List<String[]> tabCompletions = new ArrayList<>();
    private final Set<Integer> ignoredArgs = new HashSet<>();

    /**
     * The underlying Bukkit command instance after registration.
     * Null until register(...) is called.
     */
    private PluginCommand pluginCommand;

    /**
     * Constructor for CommandBuilderImpl.
     *
     * @param api The STEMCraft API instance.
     * @param label The command label.
     * @param description The command description.
     * @param usage The command usage string.
     * @param aliases The command aliases.
     * @param permission The permission required to run the command.
     * @param executor The command executor.
     * @param tabCompletions The tab completion patterns.
     */
    public CommandImpl(STEMCraftAPI api, String label, String description, String usage, List<String> aliases,
                       String permission, CommandExecutor executor, List<String[]> tabCompletions,
                       Set<Integer> ignoredArgs) {
        this.label = label;
        this.description = description;
        this.usage = usage;
        this.aliases.addAll(aliases);
        this.permission = permission;
        this.executor = executor;
        this.tabCompletions.addAll(tabCompletions);
        this.ignoredArgs.addAll(ignoredArgs);
    }

    @Override
    public boolean isIgnoredArg(int position) {
        return ignoredArgs.contains(position);
    }

    /**
     * Register the command on the server.
     *
     * @param plugin The plugin registering the command.
     */
    public void register(JavaPlugin plugin) {
        unregister();
        if (this.pluginCommand != null) {
            throw new IllegalStateException("Previous registration could not be removed: " + label);
        }
        PluginCommand pluginCommand = null;

        try {
            Constructor<PluginCommand> c = PluginCommand.class.getDeclaredConstructor(String.class, Plugin.class);
            c.setAccessible(true);

            pluginCommand = c.newInstance(label, plugin);
            this.pluginCommand = pluginCommand;
        } catch (Exception e) {
            STEMCraftAPI.api().messages().error("STEMCRAFT_ERROR_PLUGIN_CLASS", e, "error", e.getMessage());
        }

        if (pluginCommand != null) {
            pluginCommand.setTabCompleter(this);
            applyToBukkitCommand(pluginCommand);

            pluginCommand.setExecutor((sender, command, label, args) -> {
                CommandContext context = new CommandContextImpl(this, sender, label, new ArrayList<>(Arrays.asList(args)));

                if (!canAccess(sender, context.args())) {
                    STEMCraftAPI.api().messages().error(sender, "COMMAND_NO_PERMISSION");
                    return true;
                }

                try {
                    if (executor != null) {
                        executor.execute(STEMCraftAPI.api(), this, context);
                    }
                } catch(CommandException ex) {
                    String msg = ex.getMessage();
                    if(msg != null && !msg.isEmpty()) {
                        STEMCraftAPI.api().messages().error(sender, ex.getMessage());
                    }
                }

                return true;
            });

            getCommandMap().register(label, "stemcraft", pluginCommand);
        }
    }

    /**
     * Returns the registered Bukkit command instance, if this command has been registered.
     *
     * @return the registered Bukkit command instance or null.
     */
    public org.bukkit.command.Command getRegisteredBukkitCommand() {
        return pluginCommand;
    }

    @Override
    public void unregister() {
        if (this.pluginCommand == null) {
            return;
        }

        PluginCommand registeredCommand = this.pluginCommand;

        try {
            CommandMap commandMap = getCommandMap();
            removeKnownCommands(commandMap, registeredCommand);
            registeredCommand.unregister(commandMap);
            this.pluginCommand = null;
        } catch (RuntimeException ex) {
            STEMCraftAPI.api().messages().warn("COMMAND_FAIL_UNREGISTER", "label", label);
            registeredCommand.getPlugin().getLogger().log(java.util.logging.Level.WARNING,
                "Command cleanup failed for " + label, ex);
        }
    }

    /**
     * Apply the current in-memory metadata to the Bukkit command instance.
     *
     * @param cmd The Bukkit PluginCommand to update.
     */
    private void applyToBukkitCommand(@NotNull PluginCommand cmd) {
        cmd.setAliases(this.aliases);

        if (this.description != null) {
            cmd.setDescription(this.description);
        }
        if (this.usage != null) {
            cmd.setUsage(this.usage);
        }

        // Permission (empty string effectively means "no permission")
        if (this.permission == null || this.permission.isEmpty()) {
            cmd.setPermission(null);
        } else {
            cmd.setPermission(this.permission);
        }
    }

    /**
     * Update the permission required to run this command. Use empty string to clear.
     *
     * @param permission The permission node.
     */
    public void setPermission(@NotNull String permission) {
        this.permission = permission;
        if (this.pluginCommand != null) {
            applyToBukkitCommand(this.pluginCommand);
        }
    }

    /**
     * Replace aliases.
     *
     * @param aliases The new aliases.
     */
    public void setAliases(@NotNull String... aliases) {
        this.aliases.clear();
        this.aliases.addAll(Arrays.asList(aliases));
        if (this.pluginCommand != null) {
            applyToBukkitCommand(this.pluginCommand);
        }
    }

    /**
     * Update the usage string.
     *
     * @param usage The usage string.
     */
    public void setUsage(@NotNull String usage) {
        this.usage = usage;
        if (this.pluginCommand != null) {
            applyToBukkitCommand(this.pluginCommand);
        }
    }

    /**
     * Update the description.
     *
     * @param description The description.
     */
    public void setDescription(@NotNull String description) {
        this.description = description;
        if (this.pluginCommand != null) {
            applyToBukkitCommand(this.pluginCommand);
        }
    }

    /**
     * Add a tab completion pattern (your existing format: String[] items).
     *
     * @param completions The tab completion pattern.
     */
    public void addTabCompletion(@NotNull String... completions) {
        this.tabCompletions.add(completions);
    }

    /**
     * Remove a tab completion pattern.
     *
     * @param completions The tab completion pattern to remove.
     */
    public void removeTabCompletion(@NotNull String... completions) {
        this.tabCompletions.removeIf(existing -> Arrays.equals(existing, completions));
    }

    /**
     * Clear all tab completion patterns.
     */
    public void clearTabCompletions() {
        this.tabCompletions.clear();
    }

    /**
     * Get the server CommandMap.
     *
     * @return The CommandMap.
     */
    private CommandMap getCommandMap() {
        // Paper has Bukkit.getCommandMap()
        try {
            return Bukkit.getCommandMap();
        } catch (NoSuchMethodError ignored) { }

        // Spigot: reflect CraftServer.commandMap
        try {
            Field f = Bukkit.getServer().getClass().getDeclaredField("commandMap");
            f.setAccessible(true);
            return (CommandMap) f.get(Bukkit.getServer());
        } catch (Exception e) {
            throw new IllegalStateException("Cannot get CommandMap", e);
        }
    }

    static void removeKnownCommands(@NotNull CommandMap commandMap, @NotNull org.bukkit.command.Command command) {
        Map<String, org.bukkit.command.Command> knownCommands = commandMap.getKnownCommands();
        // Paper's entry iterator cannot remove entries. Use the map API so removal
        // also updates Brigadier, including aliases and namespaced registrations.
        List<String> labels = knownCommands.entrySet().stream()
            .filter(entry -> entry.getValue() == command)
            .map(Map.Entry::getKey)
            .toList();
        for (String registeredLabel : labels) {
            if (knownCommands.get(registeredLabel) == command) {
                knownCommands.remove(registeredLabel);
            }
        }
    }

        /**
         * Helper class representing a value option in tab completion.
         */
        private record TabCompleteValueOption(String option, String value) {
    }

    /**
     * Helper class representing a tab completion item with optional permission gating.
     */
    private record TabCompleteTrackItem(String permission, String value) {
        private static @NotNull TabCompleteTrackItem parse(String raw) {
            if (raw == null) {
                return new TabCompleteTrackItem(null, null);
            }

            int separator = raw.indexOf('^');
            if (separator > 0) {
                String permission = raw.substring(0, separator);
                String value = raw.substring(separator + 1);
                return new TabCompleteTrackItem(permission, value);
            }

            return new TabCompleteTrackItem(null, raw);
        }

        private boolean permitted(@NotNull CommandSender sender) {
            return permission == null || permission.isBlank() || sender.hasPermission(permission);
        }
    }

    /**
     * Helper class for parsing command arguments for tab completion.
     */
    private static class TabCompleteArgParser {
        final List<String> optionArgsAvailable = new ArrayList<>();
        final Map<String, List<String>> valueOptionArgsAvailable = new HashMap<>();
        Integer argIndex = 0;
        final String[] args;
        final Player player;

        final Set<Integer> ignoredArgs;

        public TabCompleteArgParser(String[] args, Player player, Set<Integer> ignoredArgs) {
            this.args = args;
            this.player = player;
            this.ignoredArgs = ignoredArgs;
        }

        public static String getStringAsOption(String arg) {
            if (arg.startsWith("-")) {
                return arg.toLowerCase();
            }

            return null;
        }

        public void addOption(String option) {
            optionArgsAvailable.add(option);
        }

        public static TabCompleteValueOption getStringAsValueOption(String arg) {
            if (arg.matches("^[a-zA-Z0-9_-]+[:=].*")) {
                int colonIndex = arg.indexOf(':');
                int equalsIndex = arg.indexOf('=');
                int separatorIndex = colonIndex < 0 ? equalsIndex
                    : equalsIndex < 0 ? colonIndex : Math.min(colonIndex, equalsIndex);
                String option = arg.substring(0, separatorIndex).toLowerCase();
                String value = arg.substring(separatorIndex + 1);

                return new TabCompleteValueOption(option, value);
            }

            return null;
        }

        public void addValueOption(TabCompleteValueOption option) {
            valueOptionArgsAvailable.put(option.option, parseValue(option.value, player, args));
        }

        private static String[] resolvePlaceholderArgs(String[] placeholderArgs, String[] commandArgs) {
            String[] resolved = new String[placeholderArgs.length];

            for (int i = 0; i < placeholderArgs.length; i++) {
                String arg = placeholderArgs[i];
                if (arg.startsWith("$")) {
                    try {
                        int index = Integer.parseInt(arg.substring(1));
                        resolved[i] = (index >= 0 && index < commandArgs.length) ? commandArgs[index] : "";
                    } catch (NumberFormatException ignored) {
                        resolved[i] = arg;
                    }
                } else {
                    resolved[i] = arg;
                }
            }

            return resolved;
        }

        public static List<String> parseValue(String value, Player player, String[] commandArgs) {
            return parseValue(value, player, commandArgs, "");
        }

        public static List<String> parseValue(String value, Player player, String[] commandArgs, String currentArgument) {
            List<String> list = new ArrayList<>();

            if (value.isEmpty()) {
                return list;
            }

            if (value.startsWith("{") && value.endsWith("}")) {
                String inner = value.substring(1, value.length() - 1); // remove { }
                String[] parts = inner.split(":");

                String placeholder = parts[0];
                String[] args = new String[Math.max(0, parts.length - 1)];

                if (parts.length > 1) {
                    System.arraycopy(parts, 1, args, 0, parts.length - 1);
                }

                args = resolvePlaceholderArgs(args, commandArgs);

                List<String> placeholderList = STEMCraftAPI.api()
                        .tabComplete()
                        .getCompletionList(placeholder, player, args, currentArgument);

                list.addAll(placeholderList);
            } else {
                list.add(value);
            }

            return list;
        }


        public boolean hasRemainingArgs() {
            return argIndex < args.length - 1;
        }

        private enum MatchResult {
            MATCHED,
            NOT_MATCHED,
            EXHAUSTED
        }

        public void next() {
            nextMatches(null);
        }

        public MatchResult nextMatches(String tabCompletionItem) {
            for (; argIndex < args.length; argIndex++) {
                String arg = args[argIndex];

                if (!ignoredArgs.contains(argIndex)) {
                    String option = getStringAsOption(arg);
                    if (option != null) {
                        optionArgsAvailable.remove(option);
                        continue;
                    }

                    TabCompleteValueOption valueOption = getStringAsValueOption(arg);
                    if (valueOption != null) {
                        valueOptionArgsAvailable.remove(valueOption.option);
                        continue;
                    }
                }

                if (tabCompletionItem == null) {
                    argIndex++;
                    return MatchResult.MATCHED;
                }

                if (tabCompletionItem.isEmpty()) {
                    argIndex++;
                    return MatchResult.MATCHED;
                }

                List<String> values = parseValue(tabCompletionItem, player, args);
                if (isPlayerList(tabCompletionItem) && matchesPlayerList(arg, values)
                        || values.contains(arg)) {
                    argIndex++;
                    return MatchResult.MATCHED;
                }

                return MatchResult.NOT_MATCHED;
            }

            // To get here we are out of args to parse
            return MatchResult.EXHAUSTED;
        }

        private static boolean isPlayerList(String value) {
            return "{players}".equals(value);
        }

        private static boolean matchesPlayerList(String value, List<String> completions) {
            for (String raw : value.split(",", -1)) {
                String item = raw.trim();
                if (item.isEmpty()) return false;
                if (item.equals("*") || item.startsWith("-")) {
                    if (item.startsWith("-") && item.length() == 1) return false;
                    if (item.startsWith("-") && !completions.contains(item.substring(1))) return false;
                    continue;
                }
                if (!completions.contains(item)) return false;
            }
            return true;
        }

        public void processRemainingArgs() {
            while (hasRemainingArgs()) {
                next();
            }
        }
    }

    /**
     * Handle tab completion for the command.
     *
     * @param sender The command sender.
     * @param cmd The command.
     * @param label The command label.
     * @param args The command arguments.
     * @return A list of tab completion results.
     */
    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull org.bukkit.command.Command cmd, @NotNull String label, String[] args) {
        args = CommandArgumentTokenizer.tokenize(Arrays.asList(args)).toArray(String[]::new);
        Player player = (sender instanceof Player p) ? p : null;
        List<String> tabCompletionResults = new ArrayList<>();
        List<String> optionArgsAvailable = new ArrayList<>();
        Map<String, List<String>> valueOptionArgsAvailable = new HashMap<>();
        if (args.length == 0) args = new String[]{""};
        String[] fullArgs = new String[args.length - 1];
        String currentArgument = args[args.length - 1];

        System.arraycopy(args, 0, fullArgs, 0, args.length - 1);

        // iterate each tab completion list
        tabCompletions.forEach(list -> {
            boolean matches = true;
            int listIndex;

            // Copy the elements except the last one
            TabCompleteArgParser argParser = new TabCompleteArgParser(fullArgs, player, ignoredArgs);

            // iterate each tab completion list item
            for (listIndex = 0; listIndex < list.length; listIndex++) {
                TabCompleteTrackItem trackItem = TabCompleteTrackItem.parse(list[listIndex]);
                String listItem = trackItem.value();

                if (!trackItem.permitted(sender)) {
                    if (listItem != null) {
                        String option = TabCompleteArgParser.getStringAsOption(listItem);
                        TabCompleteValueOption valueOption = option == null ? TabCompleteArgParser.getStringAsValueOption(listItem) : null;
                        if (option != null || valueOption != null) {
                            continue;
                        }
                    }

                    matches = false;
                    break;
                }

                if(listItem != null) {
                    // list item is an option
                    String option = TabCompleteArgParser.getStringAsOption(listItem);
                    if (option != null) {
                        argParser.addOption(option);
                        continue;
                    }

                    // list item is a value option
                    TabCompleteValueOption valueOption = TabCompleteArgParser.getStringAsValueOption(listItem);
                    if (valueOption != null) {
                        argParser.addValueOption(valueOption);
                        continue;
                    }
                }

                // list item is a string or placeholder
                TabCompleteArgParser.MatchResult nextMatches = argParser.nextMatches(listItem);
                if (nextMatches == TabCompleteArgParser.MatchResult.EXHAUSTED) {
                    if(listItem != null && !listItem.isEmpty()) {
                            tabCompletionResults.addAll(TabCompleteArgParser.parseValue(
                                listItem,
                                player,
                                fullArgs,
                                currentArgument
                            ));
                        }

                    break;
                } else if (nextMatches == TabCompleteArgParser.MatchResult.NOT_MATCHED) {
                    matches = false;
                    break;
                }
            }

            if (matches) {
                // parse remaining arg items
                argParser.processRemainingArgs();

                optionArgsAvailable.addAll(argParser.optionArgsAvailable);
                valueOptionArgsAvailable.putAll(argParser.valueOptionArgsAvailable);
            }
        });

        // Comma-separated player lists use the already-entered prefix as part of
        // every suggestion: "*,-k" becomes "*,-kira", for example.
        if (!args[args.length - 1].isEmpty()) {
            String arg = args[args.length - 1];

            if (arg.contains(",") && tabCompletions.stream().anyMatch(track ->
                    Arrays.asList(track).contains("{players}"))) {
                int separator = arg.lastIndexOf(',');
                String prefix = arg.substring(0, separator + 1);
                String partial = arg.substring(separator + 1);
                if (partial.startsWith("-")) {
                    prefix += "-";
                    partial = partial.substring(1);
                }
                List<String> listResults = new ArrayList<>();
                for (String item : tabCompletionResults) {
                    if (item.regionMatches(true, 0, partial, 0, partial.length())) {
                        listResults.add(prefix + item);
                    }
                }
                tabCompletionResults.clear();
                tabCompletionResults.addAll(listResults);
                arg = partial;
            }

            // if the player has only a dash in the arg, only show dash arguments
            if (arg.equals("-")) {
                return optionArgsAvailable;
            }

            // if the player has written the start of an option arg
            if (arg.contains(":")) {
                // if the option arg is available
                String key = arg.substring(0, arg.indexOf(":"));
                if (valueOptionArgsAvailable.containsKey(key)) {
                    tabCompletionResults.clear();
                    String prefix = key + ":";
                    for (String item : valueOptionArgsAvailable.get(key)) {
                        tabCompletionResults.add(prefix + item);
                    }
                }
            }

            // remove items in tabCompletionResults that do not contain the current arg text

            String filterArg = arg;
            tabCompletionResults.removeIf(item -> !item.contains(filterArg));
        }

        tabCompletionResults.removeIf(candidate -> {
            List<String> completed = new ArrayList<>(Arrays.asList(fullArgs));
            completed.add(candidate);
            return !canAccess(sender, completed);
        });
        return tabCompletionResults.stream().distinct().toList();
    }

}

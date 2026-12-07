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

package dev.stemcraft.api.util.chatmenu;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.util.FontUtil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;

/**
 * Utility for rendering chat menus with pagination.
 */
public final class ChatMenuUtil {
    private static final int ITEMS_PER_PAGE = 8;

    private ChatMenuUtil() { }

    /** Creates text using a semantic chat-menu style. */
    public static Component text(String value, ChatMenuStyle style) {
        return Component.text(value, style.color());
    }

    /** Creates a consistently styled chat-menu action button. */
    public static Component actionButton(String label, ChatMenuStyle style, ClickEvent<?> clickEvent, String hoverText) {
        return text(label, style)
            .clickEvent(clickEvent)
            .hoverEvent(HoverEvent.showText(Component.text(hoverText)));
    }

    /**
     * Render a chat menu for the player.
     *
     * @param sender The command sender (player or console).
     * @param title The title of the menu.
     * @param command The base command for pagination links.
     * @param page The current page number.
     * @param count The total number of items.
     * @param rendererFunc The function to render the menu items.
     * @param noneText The text to display if there are no items.
     */
    public static void render(CommandSender sender, String title, String command, int page, int count, ChatMenuRenderer rendererFunc, String noneText) {
        render(sender, text(title, ChatMenuStyle.TITLE), command, page, count, rendererFunc, noneText);
    }

    /**
     * Render a chat menu for the player.
     *
     * @param sender The command sender (player or console).
     * @param title The title component of the menu.
     * @param command The base command for pagination links.
     * @param page The current page number.
     * @param count The total number of items.
     * @param rendererFunc The function to render the menu items.
     * @param noneText The text to display if there are no items.
     */
    public static void render(CommandSender sender, Component title, String command, int page, int count, ChatMenuRenderer rendererFunc, String noneText) {
        if (count <= 0) {
            // Keep the heading visible so title actions such as [Create] remain available.
            sender.sendMessage(createSeparatorString(title));
            STEMCraftAPI.api().messages().error(sender, noneText);
            return;
        }

        int maxPages = (int)Math.ceil((double) count / ITEMS_PER_PAGE);
        page = Math.clamp(page, 1, maxPages);
        int start = (page - 1) * ITEMS_PER_PAGE;
        boolean isPlayer = sender instanceof Player;
        int renderCount = Math.min(ITEMS_PER_PAGE, count - start);
        List<Component> lines = rendererFunc.render(start, renderCount, isPlayer);

        if (lines.isEmpty()) {
            STEMCraftAPI.api().messages().error(sender, noneText);
            return;
        }

        sender.sendMessage(createSeparatorString(title));

        // Display the content for the current page.
        for (Component line : lines) {
            sender.sendMessage(line);
        }

        // Pagination.
        Component prev = text("<<< ", page <= 1 ? ChatMenuStyle.DISABLED : ChatMenuStyle.ACTION_NAVIGATION);
        if (page > 1) {
            prev = prev.clickEvent(ClickEvent.runCommand("/" + command + " " + (page - 1)))
                    .hoverEvent(HoverEvent.showText(Component.text("Previous page")));
        }

        Component pageInfo = text("Page ", ChatMenuStyle.KEY)
                .append(text(Integer.toString(page), ChatMenuStyle.ACTION_NAVIGATION)
                        .append(text(" of " + maxPages, ChatMenuStyle.KEY)));

        Component next = text(" >>>", page >= maxPages ? ChatMenuStyle.DISABLED : ChatMenuStyle.ACTION_NAVIGATION);
        if (page < maxPages) {
            next = next.clickEvent(ClickEvent.runCommand("/" + command + " " + (page + 1)))
                    .hoverEvent(HoverEvent.showText(Component.text("Next page")));
        }

        if (isPlayer) {
            sender.sendMessage(createSeparatorString(prev.append(pageInfo).append(next)));
        } else {
            sender.sendMessage(createSeparatorString(pageInfo));
        }
    }

    /**
     * Generates the dash line texts with text centered ie ------ TITLE --------.
     *
     * @param title The title component to center.
     * @return The formatted separator component.
     */
    private static Component createSeparatorString(Component title) {
        // Separator character and max chat width.
        String separator = "-";
        int maxWidth = 320; // Pixels (default chat width in Minecraft).

        // Calculate title width in pixels.
        int titleWidth = FontUtil.calculatePixelWidth(title);

        // Calculate separator width.
        int separatorWidth = FontUtil.calculatePixelWidth(separator);
        int paddingWidth = (maxWidth - titleWidth - 8) / 2; // Account for 4 pixels padding on each side.

        // Calculate how many separators fit.
        int separatorCount = paddingWidth / separatorWidth;
        String separatorStr = separator.repeat(separatorCount);

        // Build and return the component.
        return text(separatorStr + " ", ChatMenuStyle.TITLE)
                .append(title)
                .append(text(" " + separatorStr, ChatMenuStyle.TITLE));
    }

    /**
     * Get the page number requested from command args.
     *
     * @param args The command arguments.
     * @param index The index to check for page number.
     * @param defaultPage The default page if none found.
     * @return The page number.
     */
    public static int getPageFromArgs(List<String> args, int index, int defaultPage) {
        if (args != null && !args.isEmpty()) {
            if (index < 0 || index >= args.size()) {
                index = args.size() - 1;
            }

            try {
                int p = Integer.parseInt(args.get(index));
                if (p >= 1) {
                    return p;
                }
            } catch (NumberFormatException e) {
                // empty.
            }
        }

        return defaultPage;
    }

    /**
     * Get the page number requested from command args.
     *
     * @param args The command arguments.
     * @return The page number.
     */
    public static int getPageFromArgs(List<String> args) {
        return getPageFromArgs(args, -1, 1);
    }
}

/*
 * STEMCraft - Minecraft Plugin
 * Copyright (C) 2026 James Collins
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 or (at your option) any later version.
 */

package dev.stemcraft.command;

import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.command.Command;
import dev.stemcraft.api.command.CommandContext;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Show the two identifiers carried by an item without changing it. */
public final class ItemIdCommand extends BaseCommand {
    public ItemIdCommand(STEMCraft plugin, STEMCraftAPI api) {
        super(plugin, api);
    }

    @Override public void onLoad() {
        setLabel("itemid");
        setDescription("Show the IDs of the item in your hand");
        setUsage("/itemid");
        register(plugin);
    }

    @Override public void onExecute(Command command, CommandContext ctx) {
        Player player = ctx.asPlayer();
        if (player == null) {
            ctx.returnError("This command is for players.");
            return;
        }
        ItemStack item = player.getInventory().getItemInMainHand();
        if (item.getType().isAir()) {
            ctx.returnError("Hold an item in your main hand first.");
            return;
        }
        String custom = api.items().getCustomItemId(item);
        ctx.info("Minecraft ID: " + item.getType().getKey());
        ctx.returnInfo("STEMCraft ID: " + (custom == null ? "None (not a STEMCraft item)" : custom));
    }
}

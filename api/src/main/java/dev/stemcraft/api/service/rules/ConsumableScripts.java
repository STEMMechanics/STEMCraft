/*
 * STEMCraft - Minecraft Plugin
 * Copyright (C) 2026 James Collins
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package dev.stemcraft.api.service.rules;

import dev.stemcraft.api.service.editor.WebViewField;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockDropItemEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/** Consume-triggered ScriptBlocks adapter for item persistence and Minecraft gameplay events. */
public interface ConsumableScripts extends RuleProfile<ConsumableScripts.Source, Player> {
    String ID = "consumables";
    String HEALING_AURA = "healing-aura";
    String MINERS_LUCK = "double-ore-drops";
    /** A stable identity, when supplied, identifies the configured item action across compilations. */
    record Source(@NotNull String action, @NotNull Map<?, ?> data, @Nullable String identity) {
        public Source(@NotNull String action, @NotNull Map<?, ?> data) {
            this(action, data, null);
        }
    }

    default @NotNull WebViewField editor(@Nullable Object abilities, @NotNull String consumeLabel) { return editor(abilities); }
    @NotNull String duration(@Nullable Object abilities);
    void save(@NotNull Map<String, Object> item, @Nullable Object blocks, @Nullable Object duration);
    void applyStarter(@NotNull Map<String, Object> item, @NotNull String starter);
    boolean supports(@NotNull String action);
    default boolean tracksBlockBreak(@NotNull Player player) { return false; }

    /** Dispatch a successful break for which no drop event was delivered; Items is empty. */
    default void blockBrokenWithoutDrops(@NotNull Player player, @NotNull Material block, @NotNull Material tool) { }

    default void blockBrokenWithoutDrops(@NotNull Player player,@NotNull Material block,@NotNull Material tool,
                                         @Nullable org.bukkit.Location location,@Nullable org.bukkit.inventory.ItemStack stack) {
        blockBrokenWithoutDrops(player,block,tool);
    }

    default int blockDrops(@NotNull BlockDropItemEvent event,@NotNull Material tool,@Nullable org.bukkit.inventory.ItemStack stack) {
        return blockDrops(event,tool);
    }

    /** Handle one real drop event with the tool captured before wear. Returns the legacy bulk drop multiplier, or zero if the script cleared all drops. */
    default int blockDrops(@NotNull BlockDropItemEvent event, @NotNull Material tool) {
        return blockDropMultiplier(event.getPlayer(),event.getBlockState().getType(),tool);
    }

    int blockDropMultiplier(@NotNull Player player, @NotNull Material block, @NotNull Material tool);
}

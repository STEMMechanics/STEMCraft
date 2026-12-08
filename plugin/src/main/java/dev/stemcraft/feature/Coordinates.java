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

package dev.stemcraft.feature;

import dev.stemcraft.STEMCraft;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.coordinatebar.CoordinateBarSection;
import dev.stemcraft.api.util.DirectionUtil;
import dev.stemcraft.api.util.WorldTimeUtil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.HashMap;
import java.util.Map;

/**
 * Feature that adds player coordinates to boss bar or action bar.
 */
public class Coordinates extends BaseFeature {
    /**
     * This class represents the player coordinate data.
     */
    public static class CoordData {
        public BossBar bossBar;
        public Boolean actionBar;
        private Component lastBossBarTitle;

        // Constructor
        public CoordData() {
            this.bossBar = null;
            this.actionBar = false;
        }

        // Constructor
        public CoordData(BossBar bossBar, Boolean actionBar) {
            this.bossBar = bossBar;
            this.actionBar = actionBar;
        }
    }

    /**
     * A list of CoordData per player (if enabled).
     */
    private static final Map<Player, CoordData> coordBars = new HashMap<>();
    private final Map<String, Component> staticSectionComponents = new HashMap<>();

    private NamespacedKey bossBarEnabledKey;
    private NamespacedKey actionBarEnabledKey;
    private final Map<java.util.UUID, dev.stemcraft.api.event.guide.GuideActionRequestEvent> guideRequests = new HashMap<>();
    private org.bukkit.event.Listener guideListener;
    private boolean defaultBossBarEnabled;
    private boolean defaultActionBarEnabled;

    /**
     * Constructor for Coordinates feature.
     *
     * @param api The STEMCraft API instance.
     */
    public Coordinates(STEMCraftAPI api) {
        super(api);
    }

    /**
     * Called when the feature is requested to be enabled.
     */
    @Override public boolean supportsLiveSettings() { return true; }

    @Override
    public void onEnable() {
        bossBarEnabledKey = new NamespacedKey(STEMCraft.getPlugin(), "coordinate-boss-bar-enabled");
        actionBarEnabledKey = new NamespacedKey(STEMCraft.getPlugin(), "coordinate-action-bar-enabled");
        defaultBossBarEnabled = getConfigSection().getBoolean("defaults.boss-bar", false);
        defaultActionBarEnabled = getConfigSection().getBoolean("defaults.action-bar", false);
        staticSectionComponents.clear();

        api.events().register(PlayerJoinEvent.class, event -> restoreCoordBars(event.getPlayer()));
        api.events().register(PlayerQuitEvent.class, event -> removeCoordBars(event.getPlayer()));

        Bukkit.getOnlinePlayers().forEach(this::restoreCoordBars);
        guideListener = api.events().register(dev.stemcraft.api.event.guide.GuideActionRequestEvent.class, request -> {
            if (!request.action().equals("stemcraft:coordbar") || !request.player().hasPermission("stemcraft.command.coordbar")) return;
            var id = request.player().getUniqueId();
            if (!request.claim(() -> guideRequests.remove(id, request))) return;
            var previous = guideRequests.put(id, request);
            if (previous != null) previous.cancel();
            if (coordBars.containsKey(request.player()) && coordBars.get(request.player()).bossBar != null)
                request.complete(true);
        });

        api.commands().create("coord")
            .usage("/coord")
            .description("Toggle coordinate action bar.")
            .permission("stemcraft.command.coord")
            .executor((unused, cmd, ctx) -> {
                ctx.checkNotConsole();
                toggleActionBar(ctx.asPlayer());
            }).register(STEMCraft.getPlugin());

        api.commands().create("coordbar")
            .usage("/coordbar")
            .description("Toggle coordinate boss bar.")
            .permission("stemcraft.command.coordbar")
            .executor((unused, cmd, ctx) -> {
                ctx.checkNotConsole();
                toggleBossBar(ctx.asPlayer());
            }).register(STEMCraft.getPlugin());

        api.tasks().repeating(5, () -> {
            for (Map.Entry<Player, CoordData> entry : coordBars.entrySet()) {
                Player player = entry.getKey();
                if (!player.isOnline()) {
                    removeCoordBars(player);
                    continue;
                }

                CoordData coordData = entry.getValue();
                if (coordData.bossBar == null && coordData.actionBar == false) {
                    continue;
                }

                String world = api.worlds().getDisplayName(player.getWorld());
                String time = WorldTimeUtil.toClockQuarter(player.getLocation().getWorld());
                String direction = DirectionUtil.getCompassDirection(player.getLocation().getYaw());

                if (coordData.bossBar != null) {
                    Component title = amendedSection(player, CoordinateBarSection.WORLD, ":world: " + world)
                        .append(Component.space())
                        .append(amendedSection(player, CoordinateBarSection.TIME, ":mc_clock_00: " + time))
                        .append(Component.space())
                        .append(amendedSection(player, CoordinateBarSection.DIRECTION, ":mc_compass_00: " + direction));
                    for (Component addition : api.coordinateBar().render(player)) {
                        title = title.append(Component.text("  ", NamedTextColor.DARK_GRAY)).append(addition);
                    }
                    if (!title.equals(coordData.lastBossBarTitle)) {
                        coordData.bossBar.name(title);
                        coordData.lastBossBarTitle = title;
                    }
                }

                if (coordData.actionBar == true) {
                    Location l = player.getLocation();

                    Component component = Component.text()
                            .append(Component.text("XYZ: ", NamedTextColor.GOLD))
                            .append(Component.text(
                                    l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ(),
                                    NamedTextColor.WHITE
                            ))
                            .append(Component.space())
                            .append(Component.text(direction, NamedTextColor.GOLD))
                            .append(Component.space())
                            .append(Component.text(time, NamedTextColor.WHITE))
                            .build();

                    player.sendActionBar(component);
                }
            }
        });
    }

    private Component amendedSection(Player player, CoordinateBarSection section, String content) {
        Component result = staticSectionComponents.computeIfAbsent(content,
            value -> Component.text(api.messages().tokens().apply(api.locales().resolve(value))));
        for (Component amendment : api.coordinateBar().renderAmendments(section, player)) result = result.append(amendment);
        return result;
    }

    /**
     * Add a boss bar to a player.
     *
     * @param player The player to add the bar.
     */
    private void addBossBar(Player player) {
        if (!coordBars.containsKey(player)) {
            coordBars.put(player, new CoordData(null, false));
        }

        if (coordBars.get(player).bossBar == null) {
            BossBar bossBar = BossBar.bossBar(Component.empty(), 0F, BossBar.Color.WHITE, BossBar.Overlay.PROGRESS);
            player.showBossBar(bossBar);
            coordBars.get(player).bossBar = bossBar;
        }
    }

    /**
     * Add an action bar to a player.
     *
     * @param player The player to add the bar.
     */
    private void addActionBar(Player player) {
        if (!coordBars.containsKey(player)) {
            coordBars.put(player, new CoordData(null, true));
        } else {
            coordBars.get(player).actionBar = true;
        }
    }

    /**
     * Remove a boss bar from a player.
     *
     * @param player The player to remove the bar.
     */
    private void removeBossBar(Player player) {
        if (coordBars.containsKey(player)) {
            CoordData bars = coordBars.get(player);

            if (bars.bossBar != null) {
                player.hideBossBar(bars.bossBar);
                bars.bossBar = null;
                bars.lastBossBarTitle = null;
            }
        }
    }

    /**
     * Remove an action bar from a player.
     *
     * @param player The player to remove the bar.
     */
    private void removeActionBar(Player player) {
        if (coordBars.containsKey(player)) {
            coordBars.get(player).actionBar = false;
        }
    }

    /**
     * Toggle the boss bar of a player.
     *
     * @param player The player to toggle the bar.
     */
    private void toggleBossBar(Player player) {
        if (coordBars.containsKey(player)) {
            if (coordBars.get(player).bossBar != null) {
                removeBossBar(player);
                setPreference(player, bossBarEnabledKey, false);
                return;
            }
        }

        addBossBar(player);
        setPreference(player, bossBarEnabledKey, true);
        var request = guideRequests.get(player.getUniqueId());
        if (request != null) request.complete(true);
    }

    /**
     * Toggle the action bar of a player.
     *
     * @param player The player to toggle the bar.
     */
    private void toggleActionBar(Player player) {
        if (coordBars.containsKey(player)) {
            if (coordBars.get(player).actionBar == true) {
                removeActionBar(player);
                setPreference(player, actionBarEnabledKey, false);
                return;
            }
        }

        addActionBar(player);
        setPreference(player, actionBarEnabledKey, true);
    }

    /** Restore the player's saved coordinate display preferences. */
    private void restoreCoordBars(Player player) {
        if (getPreference(player, bossBarEnabledKey, defaultBossBarEnabled)) {
            addBossBar(player);
        }
        if (getPreference(player, actionBarEnabledKey, defaultActionBarEnabled)) {
            addActionBar(player);
        }
    }

    private boolean getPreference(Player player, NamespacedKey key, boolean defaultValue) {
        Byte value = player.getPersistentDataContainer().get(key, PersistentDataType.BYTE);
        return value == null ? defaultValue : value != 0;
    }

    private void setPreference(Player player, NamespacedKey key, boolean enabled) {
        PersistentDataContainer data = player.getPersistentDataContainer();
        data.set(key, PersistentDataType.BYTE, enabled ? (byte) 1 : (byte) 0);
    }

    /**
     * Remove all coords bars from the player.
     *
     * @param player The player to remove.
     */
    private static void removeCoordBars(Player player) {
        if (coordBars.containsKey(player)) {
            CoordData bars = coordBars.get(player);

            if (bars.bossBar != null) {
                player.hideBossBar(bars.bossBar);
                bars.bossBar = null;
            }

            bars.actionBar = false;
            coordBars.remove(player);
        }
    }
    /** Release optional guide callbacks and visible bars on feature shutdown. */
    @Override public void onDisable() {
        if (guideListener != null) org.bukkit.event.HandlerList.unregisterAll(guideListener);
        for (var request : java.util.List.copyOf(guideRequests.values())) request.complete(false);
        guideRequests.clear();
        for (Player player : java.util.List.copyOf(coordBars.keySet())) removeCoordBars(player);
        staticSectionComponents.clear();
    }

    @Override public void onReload() {
        super.onReload();
        boolean previousBossBar = defaultBossBarEnabled;
        boolean previousActionBar = defaultActionBarEnabled;
        defaultBossBarEnabled = getConfigSection().getBoolean("defaults.boss-bar", false);
        defaultActionBarEnabled = getConfigSection().getBoolean("defaults.action-bar", false);
        staticSectionComponents.clear();
        for (CoordData data : coordBars.values()) data.lastBossBarTitle = null;
        if (previousBossBar != defaultBossBarEnabled || previousActionBar != defaultActionBarEnabled) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                removeCoordBars(player);
                restoreCoordBars(player);
            }
        }
    }

}

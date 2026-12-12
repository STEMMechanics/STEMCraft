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

package dev.stemcraft.minigame;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.config.ConfigSection;
import dev.stemcraft.api.config.ConfigFile;
import org.jetbrains.annotations.Nullable;
import java.io.File;
import dev.stemcraft.api.minigame.ArenaValidationResult;
import dev.stemcraft.api.minigame.MiniGameArena;
import org.bukkit.Location;

import java.util.List;

import dev.stemcraft.exception.MiniGameInvalidArenaConfigException;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.jetbrains.annotations.NotNull;

public final class MiniGameConfigSupport {
    public static final int DEFAULT_START_DELAY_SECONDS = 15;
    private MiniGameConfigSupport() {
    }

    /**
     * A legacy file keeps ownership until the operator deliberately moves it with the
     * server stopped. New games/installations use the dedicated minigames folder.
     */
    public static @Nullable ConfigFile loadFile(STEMCraftAPI api, String game, boolean create) {
        if (!game.matches("[a-z0-9_-]+")) throw new IllegalArgumentException("Invalid minigame id.");
        return api.config().load(configPath(api.getDataFolder(), game), create);
    }

    static File configPath(File dataFolder, String game) {
        File legacy = new File(dataFolder, game + ".yml");
        if (legacy.isFile()) return legacy;
        return new File(new File(dataFolder, "minigames"), game + ".yml");
    }

    /** Upgrade the original ten-second default to the standard thirty-second countdown. */
    public static int timedRoundCountdown(ConfigSection section) {
        int seconds = section.getInt("countdown", 30);
        if (section.getInt("timing-version", 0) < 1) {
            if (seconds == 10) {
                seconds = 30;
                section.set("countdown", seconds);
            }
            section.set("timing-version", 1);
            section.save();
        }
        return seconds;
    }

    /** Preparation time on the playing floor, after the lobby countdown. */
    public static int startDelaySeconds(ConfigSection section) {
        if (!section.contains("start-delay-seconds")) {
            section.set("start-delay-seconds", DEFAULT_START_DELAY_SECONDS);
            section.save();
        }
        return section.getInt("start-delay-seconds", DEFAULT_START_DELAY_SECONDS);
    }

    public static @NotNull World requireWorld(@NotNull STEMCraftAPI api, @NotNull String arenaId, @NotNull String worldName) {
        World world = Bukkit.getWorld(worldName);
        if (world != null) {
            return world;
        }

        world = api.worlds().loadWorld(worldName);
        if (world != null) {
            return world;
        }

        if (api.worlds().worldExists(worldName)) {
            throw new MiniGameInvalidArenaConfigException("World '" + worldName + "' for arena '" + arenaId + "' exists but could not be loaded.");
        }

        throw new MiniGameInvalidArenaConfigException("World '" + worldName + "' for arena '" + arenaId + "' does not exist.");
    }

    /**
     * Validate common arena geometry and spawn capacity; games validate their own additional rules.
     */
    public static void validateArenaSpawns(
            @NotNull STEMCraftAPI api,
            @NotNull MiniGameArena arena,
            @NotNull List<Location> spawns,
            int maximumSupportedPlayers,
            @NotNull ArenaValidationResult result
    ) {
        validateArenaSpawns(api, arena, spawns, maximumSupportedPlayers, false, result);
    }

    /** Allow an empty spawn list for games that generate their own starting positions. */
    public static void validateArenaSpawns(
            @NotNull STEMCraftAPI api,
            @NotNull MiniGameArena arena,
            @NotNull List<Location> spawns,
            int maximumSupportedPlayers,
            boolean allowEmptySpawns,
            @NotNull ArenaValidationResult result
    ) {
        if (arena.getRegion() == null || !arena.world().equals(arena.getRegion().getWorld())) {
            result.addError("Select the full arena region in its world.", "arena");
        }
        if (arena.getRegion() != null) {
            for (var game : api.minigames().list()) {
                for (MiniGameArena other : game.arenas()) {
                    if (other != arena && other.getRegion() != null && arena.world().equals(other.world())
                            && arena.getRegion().intersects(other.getRegion())) {
                        result.addError("Arena overlaps " + other.namespace() + ":" + other.id() + ". Use separate play areas.", "arena");
                    }
                }
            }
        }
        if (arena.getLobbySpawn() == null || !arena.world().equals(arena.getLobbySpawn().getWorld())) {
            result.addError("Set a lobby in the arena world.", "lobby");
        }
        if (arena.getSpectatorSpawn() == null || !arena.world().equals(arena.getSpectatorSpawn().getWorld())) {
            result.addError("Set a spectator spawn in the arena world.", "spectator");
        }
        if (arena.getMinPlayers() < 1 || arena.getMaxPlayers() < arena.getMinPlayers() || arena.getMaxPlayers() > maximumSupportedPlayers) {
            result.addError("Require 1 <= minplayers <= maxplayers <= " + maximumSupportedPlayers + ".", "players");
        }
        if ((!allowEmptySpawns || !spawns.isEmpty()) && spawns.size() < arena.getMaxPlayers()) {
            result.addError("Add at least maxplayers starting spawns.", "spawns");
        }
        for (Location spawn : spawns) {
            if (arena.getRegion() == null || !arena.getRegion().contains(spawn)) {
                result.addError("Every player spawn must be inside the arena.", "spawns");
            }
        }
    }
}

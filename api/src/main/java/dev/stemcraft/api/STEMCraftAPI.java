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

package dev.stemcraft.api;

import dev.stemcraft.api.service.command.CommandService;
import dev.stemcraft.api.service.comet.CometService;
import dev.stemcraft.api.service.coordinatebar.CoordinateBarService;
import dev.stemcraft.api.service.audit.AuditService;
import dev.stemcraft.api.internal.InstanceHolder;
import dev.stemcraft.api.service.database.DatabaseService;
import dev.stemcraft.api.service.debug.DebugService;
import dev.stemcraft.api.service.dialog.DialogService;
import dev.stemcraft.api.service.event.EventService;
import dev.stemcraft.api.service.config.ConfigService;
import dev.stemcraft.api.service.hologram.HologramService;
import dev.stemcraft.api.service.gift.GiftService;
import dev.stemcraft.api.service.item.ItemService;
import dev.stemcraft.api.service.imagemap.ImageMapService;
import dev.stemcraft.api.service.locale.LocaleService;
import dev.stemcraft.api.service.mailbox.MailboxService;
import dev.stemcraft.api.service.message.MessageService;
import dev.stemcraft.api.service.minigame.MiniGameService;
import dev.stemcraft.api.service.motd.MotdService;
import dev.stemcraft.api.service.player.PlayerService;
import dev.stemcraft.api.service.playerprofile.PlayerProfileService;
import dev.stemcraft.api.service.playerstats.PlayerStatsService;
import dev.stemcraft.api.service.playerreset.PlayerResetService;
import dev.stemcraft.api.service.placeholder.PlaceholderService;
import dev.stemcraft.api.service.placedobject.PlacedObjectService;
import dev.stemcraft.api.service.protection.ProtectionService;
import dev.stemcraft.api.service.profanity.ProfanityFilterService;
import dev.stemcraft.api.service.recipe.RecipeService;
import dev.stemcraft.api.service.region.RegionService;
import dev.stemcraft.api.service.resourcepack.ResourcePackService;
import dev.stemcraft.api.service.selection.SelectionService;
import dev.stemcraft.api.service.save.SaveService;
import dev.stemcraft.api.service.task.TaskService;
import dev.stemcraft.api.service.punishment.PunishmentService;
import dev.stemcraft.api.service.tabcomplete.TabCompleteService;
import dev.stemcraft.api.service.web.WebService;
import dev.stemcraft.api.service.world.WorldService;
import dev.stemcraft.api.service.workshop.WorkshopService;
import dev.stemcraft.api.service.contentpack.ContentPackService;
import dev.stemcraft.api.service.condition.ConditionService;
import dev.stemcraft.api.service.distance.DistanceDifficultyService;
import dev.stemcraft.api.service.loot.LootService;
import dev.stemcraft.api.service.ability.ItemAbilityService;
import dev.stemcraft.api.service.rules.RulesService;
import dev.stemcraft.api.service.itemeditor.ItemEditorService;
import dev.stemcraft.api.service.editor.EditorWebService;

import java.io.File;

public interface STEMCraftAPI {

    /**
     * Get the current version of STEMCraft.
     */
    String getVersion();

    /**
     * Get the data folder for STEMCraft.
     */
    File getDataFolder();

    /**
     * Check if the server is in maintenance mode.
     */
    boolean isMaintenanceMode();

    /**
     * Register a new command.
     */
    CommandService commands();

    /** Get the shared feature and service debug-test registry. */
    default DebugService debug() { return DebugService.UNAVAILABLE; }

    /** Access the optional private STEMBot guide. */
    default dev.stemcraft.api.service.stembot.StemBotService stemBot() {
        return dev.stemcraft.api.service.stembot.StemBotService.UNAVAILABLE;
    }

    /** Get the coordinate boss-bar extension service. */
    CoordinateBarService coordinateBar();

    /** Get the comet event service. */
    CometService comets();

    /** Convenience access to the existing world generator service. */
    default dev.stemcraft.api.service.world.WorldGeneration worldGeneration() { return worlds().generator(); }

    /** Get the STEMCraft configuration file. */
    ConfigService config();

    /**
     * Get the audit service.
     */
    AuditService audit();

    /**
     * Get the database service.
     */
    DatabaseService database();

    /**
     * Get the cross-platform dialog service.
     */
    DialogService dialogs();

    /**
     * Get the event service.
     */
    EventService events();

    /**
     * Get the hologram service.
     */
    HologramService holograms();

    /** Get the portable gift service. */
    GiftService gifts();

    /**
     * Get the item service.
     */
    ItemService items();

    /** Get the image-map display service. */
    ImageMapService imageMaps();

    /**
     * Get the locale service.
     */
    LocaleService locales();

    /**
     * Get the mailbox delivery service.
     */
    MailboxService mailboxes();

    /**
     * Get the messenger service.
     */
    MessageService messages();

    /**
     * Get the minigame service.
     */
    MiniGameService minigames();

    /**
     * Get the MOTD service.
     */
    MotdService motd();

    /**
     * Get the placed object service.
     */
    PlacedObjectService placedObjects();

    /**
     * Get the player log service.
     */
    PlayerService players();

    /**
     * Get the placeholder service.
     */
    PlaceholderService placeholders();

    /**
     * Get the protection service.
     */
    ProtectionService protections();

    /**
     * Get the profanity filter service.
     */
    ProfanityFilterService profanityFilter();

    /**
     * Get the punishment service.
     */
    PunishmentService punishments();

    /**
     * Get the player stats service.
     */
    PlayerStatsService playerStats();

    /**
     * Get the aggregate player profile service.
     */
    default PlayerProfileService playerProfiles() {
        return PlayerProfileService.UNAVAILABLE;
    }

    /** Coordinates safe, previewed resets of player-owned data. */
    PlayerResetService playerResets();

    /**
     * Get the resource pack service.
     */
    ResourcePackService resourcePacks();

    /**
     * Get the recipe service.
     */
    RecipeService recipes();

    /**
     * Get the selection/highlight service.
     */
    SelectionService selections();

    /** Get the STEMCraft and extension save coordinator. */
    SaveService saves();

    /**
     * Get the region service.
     */
    RegionService regions();

    /**
     * Get the tab complete service.
     */
    TabCompleteService tabComplete();

    /**
     * Get the task service.
     */
    TaskService tasks();

    /**
     * Get the web service.
     */
    WebService web();

    /** Get the shared private web-editor hub. */
    default EditorWebService editorWeb() { return EditorWebService.UNAVAILABLE; }

    /**
     * Get the world service.
     */
    WorldService worlds();

    /** Get the optional STEMMechanics workshop catalogue service. */
    default WorkshopService workshops() { return WorkshopService.UNAVAILABLE; }

    /** Get the central STEMCraft content-pack lifecycle service. */
    default ContentPackService contentPacks() { return ContentPackService.UNAVAILABLE; }

    /** Get the shared condition provider registry. */
    default ConditionService conditions() { return ConditionService.UNAVAILABLE; }

    /** Get distance-tier and stored multiplier information. */
    default DistanceDifficultyService distanceDifficulty() { return DistanceDifficultyService.UNAVAILABLE; }

    /** Get reusable loot-table evaluation and simulation. */
    default LootService loot() { return LootService.UNAVAILABLE; }

    /** Runtime triggers and actions for configuration-backed item abilities. */
    default ItemAbilityService itemAbilities() { return ItemAbilityService.UNAVAILABLE; }

    /** Declarative rule profiles and their compiled gameplay programs. */
    default RulesService rules() { return RulesService.UNAVAILABLE; }

    /** Per-player item drafts and immediate preview updates. */
    default ItemEditorService itemEditor() { return ItemEditorService.UNAVAILABLE; }

    /**
     * Static access to the STEMCraft API instance.
     *
     * <p>The instance becomes available after STEMCraft has enabled. Plugins should
     * declare STEMCraft as a dependency or soft dependency before accessing it.</p>
     *
     * @return the active API instance, or {@code null} before STEMCraft enables
     * <p>Example:</p>
     * <pre>{@code
     * STEMCraftAPI api = STEMCraftAPI.api();
     * }</pre>
     */
    static STEMCraftAPI api() {
        return InstanceHolder.api();
    }
}

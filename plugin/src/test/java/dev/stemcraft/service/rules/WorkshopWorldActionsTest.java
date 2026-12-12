package dev.stemcraft.service.rules;

import com.google.gson.Gson;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.plugin.PluginManager;
import org.bukkit.util.BoundingBox;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class WorkshopWorldActionsTest {
    private static final Map<String,Object> AHEAD = Map.of("kind","in-front","player","owner","steps",5);

    @BeforeEach
    void startServer() {
        MockBukkit.mock();
    }

    @AfterEach
    void stopServer() {
        MockBukkit.unmock();
    }

    @Test
    void survivalPlacementReplacesOrdinaryBlocksUnlessProtectionVetoes() {
        var player = mock(Player.class);
        when(player.isOnline()).thenReturn(true);
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        var world = mock(World.class);
        var target = mock(Block.class);
        var border = mock(WorldBorder.class);
        var before = mock(BlockState.class);
        var originalData = mock(BlockData.class);
        var newData = mock(BlockData.class);
        var plugins = mock(PluginManager.class);
        when(world.getWorldBorder()).thenReturn(border);
        when(world.getNearbyEntities(any(BoundingBox.class),any())).thenReturn(List.of());
        when(target.getLocation()).thenReturn(new Location(world,6,65,10));
        when(target.getY()).thenReturn(65);
        when(target.getWorld()).thenReturn(world);
        when(target.getState()).thenReturn(before);
        when(target.getRelative(BlockFace.DOWN)).thenReturn(mock(Block.class));
        when(target.getBlockData()).thenReturn(originalData);
        when(target.canPlace(newData)).thenReturn(true);
        when(before.getType()).thenReturn(Material.DIRT);
        when(before.getBlockData()).thenReturn(originalData);
        when(border.isInside(any(Location.class))).thenReturn(true);
        try (var bukkit = mockStatic(Bukkit.class,CALLS_REAL_METHODS)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(plugins);
            bukkit.when(Bukkit::getWorlds).thenReturn(List.of());
            bukkit.when(Bukkit::getCurrentTick).thenReturn(100);
            bukkit.when(() -> Bukkit.createBlockData(Material.STONE)).thenReturn(newData);
            var veto = new java.util.concurrent.atomic.AtomicBoolean(true);
            doAnswer(call -> {
                BlockPlaceEvent event = call.getArgument(0);
                assertTrue(RuleWorldActions.isReplacementCheck(event));
                event.setCancelled(veto.get());
                return null;
            }).when(plugins).callEvent(any(BlockPlaceEvent.class));

            RuleWorldActions.place(player,target,Material.STONE);
            verify(target,never()).setType(Material.STONE,true);
            veto.set(false);
            RuleWorldActions.place(player,target,Material.STONE);
            verify(target).setType(Material.STONE,true);
        }
    }

    @Test
    void safeWorldActionsAndForwardLocationsRoundTripThroughTheItemEditor() {
        var place = Map.of("type","place-workshop-block","material","blue_wool",
            "position",Map.of("kind","offset","base",AHEAD,"x",0,"y",-1,"z",0));
        var flash = Map.of("type","flash-lamp","position",AHEAD);
        var trail = Map.of("type","leave-flame","position",AHEAD,"seconds",2);
        var stage = Map.of("type","switch-stage-lamp-on","position",Map.of("kind","coordinates","x",10,"y",65,"z",25));
        var bounce = Map.of("type","bounce-player","who","owner","height",2);
        var spawn = Map.of("type","spawn-mob","mob","frog","result","frog","position",AHEAD);
        var scale = Map.of("type","scale-mob","subject","spawn:frog","scale",1.75);
        var root = List.of(Map.of("type","item-events","children",List.of(
            Map.of("type","item-use","children",List.of(spawn,scale,place,flash,trail,stage,bounce)))));
        var compiled = ItemUseScriptEditor.toNative(root);
        var visual = ItemUseScriptEditor.editor(compiled,null);
        assertEquals("rule-list",visual.type());
        assertEquals(compiled,ItemUseScriptEditor.toNative(new Gson().fromJson(visual.value(),List.class)));
    }

    @Test
    void guardedDropAndDynamicOffsetsRoundTripThroughTheItemEditor() {
        var offset = Map.of("kind","offset","base",Map.of("kind","owner"),
            "x",Map.of("reporter","variable","name","dx"),"y",4,
            "z",Map.of("reporter","random-integer","left",-4,"right",4));
        var guard = Map.of("type","if-expression","test",Map.of("op","drop-location-clear","position",offset),
            "children",List.of(Map.of("type","drop-item-at","material","stemcraft:apple_pie","amount",1,"position",offset)));
        var root = List.of(Map.of("type","item-events","children",List.of(Map.of("type","item-use","children",List.of(guard)))));
        var compiled = ItemUseScriptEditor.toNative(root);
        var visual = ItemUseScriptEditor.editor(compiled,null);
        assertEquals(compiled,ItemUseScriptEditor.toNative(new Gson().fromJson(visual.value(),List.class)));
    }

    @Test
    void offsetReadsNumericSocketsRetainsWorldAndRejectsOutOfBoundsResults() {
        var origin = new RulePositions.Point(10,64,20,java.util.UUID.randomUUID());
        var offset = RulePositions.normalize(Map.of("kind","offset","base",Map.of("kind","owner"),
            "x",Map.of("reporter","variable","name","dx"),"y",4,"z",-2));
        assertEquals(new RulePositions.Point(13,68,18,origin.world()),RulePositions.locate(
            offset,ignored -> origin,(actor,steps) -> null,raw -> raw instanceof Number n ? n.doubleValue() : 3));
        org.junit.jupiter.api.Assertions.assertNull(RulePositions.locate(
            offset,ignored -> origin,(actor,steps) -> null,raw -> raw instanceof Number n ? n.doubleValue() : 65));
    }

    @Test
    void suppliedHeadingUsesTheNamedPlayersCardinalDirectionAndIgnoresPitch() {
        var at = new Location(null,1,65,2,90,45);
        assertEquals(new RulePositions.Point(-4,65,2,null),RulePositions.inFront(at,5));
        assertEquals(new RulePositions.Point(5,65,2,null),RulePositions.inFront(at,-4));
    }

    @Test
    void textSocketsPreserveDynamicSignalsAndPlacementInBothScriptFormats() {
        var named = Map.of("text-op","join","text","blue_","other","wool");
        var material = Map.of("type","place-workshop-block","material",named,"position",AHEAD);
        var sound = Map.of("type","play-sound","sound",
            Map.of("text-op","join","text","be","other","ll"),"position",AHEAD);
        var particles = Map.of("type","show-particles","particle",
            Map.of("text-op","lowercase","text","CLOUD"),"position",AHEAD);
        var root = List.of(Map.of("type","item-events","children",List.of(
            Map.of("type","item-use","children",List.of(material,sound,particles)))));
        var compiled = ItemUseScriptEditor.toNative(root);
        var visual = ItemUseScriptEditor.editor(compiled,null);
        assertEquals("rule-list",visual.type());
        assertEquals(compiled,ItemUseScriptEditor.toNative(new Gson().fromJson(visual.value(),List.class)));

        var sharedMaterial = RuleWorldActions.validate("place-workshop-block",material,false).get("material");
        assertEquals("blue_wool",RuleWorldActions.placementMaterial(RuleExpressions.textValue(sharedMaterial,(a,b)->null)));
        var sharedSound = RuleSignals.validate("play-sound",sound,false).get("sound");
        assertEquals("bell",RuleSignals.id(RuleExpressions.textValue(sharedSound,(a,b)->null),true));
        var sharedParticle = RuleSignals.validate("show-particles",particles,false).get("particle");
        assertEquals("cloud",RuleSignals.id(RuleExpressions.textValue(sharedParticle,(a,b)->null),false));
        assertEquals("bell",RuleSignals.id("minecraft:block.note_block.bell",true));
        assertEquals("happy",RuleSignals.id("minecraft:happy_villager",false));
        assertEquals("blue_wool",RuleWorldActions.placementMaterial("minecraft:blue_wool"));
        assertEquals("stone_bricks",RuleWorldActions.placementMaterial("minecraft:stone_bricks"));
        org.junit.jupiter.api.Assertions.assertNull(RuleWorldActions.placementMaterial("apple"));
        org.junit.jupiter.api.Assertions.assertNull(RuleWorldActions.placementMaterial("tnt"));
        org.junit.jupiter.api.Assertions.assertNull(RuleSignals.id("minecraft:entity.ender_dragon.death",true));
        org.junit.jupiter.api.Assertions.assertNull(RuleSignals.id("dust",false));
    }

    @Test
    void validationRejectsHazardsAndExcessiveValues() {
        assertThrows(IllegalArgumentException.class,() -> RuleWorldActions.validate("place-workshop-block",
            Map.of("position",AHEAD,"material","tnt"),true));
        assertThrows(IllegalArgumentException.class,() -> RuleWorldActions.validate("bounce-player",
            Map.of("who","owner","height",400),true));
        assertThrows(IllegalArgumentException.class,() -> RuleMobActions.validate("scale-mob",
            Map.of("subject","mob","scale",5),false));
    }
}

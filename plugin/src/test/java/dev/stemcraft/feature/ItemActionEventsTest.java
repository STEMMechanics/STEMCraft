package dev.stemcraft.feature;

import com.google.gson.Gson;
import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.service.item.ItemService;
import dev.stemcraft.api.service.message.MessageService;
import dev.stemcraft.service.rules.ItemUseScriptEditor;
import dev.stemcraft.service.rules.RulePositions;
import dev.stemcraft.service.rules.RuleRoundScore;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ItemActionEventsTest {
    private static ItemScriptProgram compiled(List<?> source,ItemScriptProgram.Trigger trigger) {
        var field=ItemUseScriptEditor.editor(source,null);
        assertEquals("rule-list",field.type());
        var output=ItemUseScriptEditor.toNative(new Gson().fromJson(field.value(),List.class));
        return ItemScriptProgram.compileEvents(output,"workshop/items").get(trigger).program();
    }

    @Test void itemEditorRoundTripsCustomMineAndSettledDropActions() {
        MockBukkit.mock();
        try {
            var location=Map.of("kind","location");
            var trigger=ItemScriptProgram.Trigger.BLOCK_DROPS;
            Map<String,Object> condition=Map.of("op","text-equals","relation","eq",
                "left",Map.of("property","material-of","kind","block"),"right","minecraft:gravel");
            var replacement=Map.of("replace-drops",Map.of("material","minecraft:clay_ball","amount",3));
            var mine=compiled(List.of(Map.of("event",trigger.id,
                "do",List.of(Map.of("if",Map.of("text-equals",condition),"then",List.of(replacement))))),trigger);
            var ctx=mock(ItemScriptProgram.Context.class);
            when(ctx.eventBlockMaterial()).thenReturn(Material.GRAVEL);
            mine.run(ctx);
            verify(ctx).writeDrop(Material.CLAY_BALL,3,true);
            when(ctx.eventBlockMaterial()).thenReturn(Material.STONE);
            mine.run(ctx);
            verify(ctx,times(1)).writeDrop(any(),anyInt(),anyBoolean());

            var lands=ItemScriptProgram.Trigger.DROPPED_SETTLED;
            var move=compiled(List.of(Map.of("event",lands.id,"do",List.of(
                Map.of("move-dropped-item",Map.of("position",Map.of("kind","offset","base",location,"x",2,"y",0,"z",0)))))),lands);
            when(ctx.eventLocation()).thenReturn(new Location(null,6,63,10));
            move.run(ctx);
            verify(ctx).moveDropped(new RulePositions.Point(8,63,10,null));
        } finally { MockBukkit.unmock(); }
    }

    @Test void trackedCustomPearlOnlyPullsOnFirstImpactAndReplacesItsOwnTeleport(@TempDir Path root) throws Exception {
        MockBukkit.mock();
        try {
            var pack=Files.createDirectory(root.resolve("grapple")).resolve("config.yml");
            Files.writeString(pack,"""
                enabled: true
                custom-items:
                  workshop/grapple:
                    material: ENDER_PEARL
                    scriptblocks:
                      - event: item-projectile-impact
                        do:
                          - pull-player: {position: {kind: location}, speed: 1}
                """);
            var api=mock(STEMCraftAPI.class);
            var items=mock(ItemService.class);
            when(api.items()).thenReturn(items);
            when(api.messages()).thenReturn(mock(MessageService.class));
            var feature=new ItemScriptBlocksFeature(api,()->1000L);
            feature.reloadPacks(root);

            var custom=mock(ItemStack.class);
            when(custom.clone()).thenReturn(custom);
            var normal=mock(ItemStack.class);
            when(items.getCustomItemId(custom)).thenReturn("workshop/grapple");
            var world=mock(World.class);
            when(world.getName()).thenReturn("world");
            when(world.getUID()).thenReturn(UUID.randomUUID());
            when(world.isChunkLoaded(0,0)).thenReturn(true);
            var player=mock(Player.class);
            when(player.getUniqueId()).thenReturn(UUID.randomUUID());
            when(player.isOnline()).thenReturn(true);
            when(player.getWorld()).thenReturn(world);
            when(player.getEyeLocation()).thenReturn(new Location(world,0,64,0));
            var projectile=mock(EnderPearl.class);
            when(projectile.getUniqueId()).thenReturn(UUID.randomUUID());
            when(projectile.getShooter()).thenReturn(player);
            when(projectile.getWorld()).thenReturn(world);
            var impact=new Location(world,4,64,0);
            when(projectile.getLocation()).thenReturn(impact);
            var event=mock(ProjectileHitEvent.class);
            when(event.getEntity()).thenReturn(projectile);

            feature.launch(player,projectile,normal);
            feature.impact(event);
            verify(player,never()).setVelocity(any());
            feature.launch(player,projectile,custom);
            feature.impact(event);
            feature.impact(event);
            verify(player,times(1)).setVelocity(new Vector(1,0,0));
            var teleport=mock(PlayerTeleportEvent.class);
            when(teleport.getCause()).thenReturn(PlayerTeleportEvent.TeleportCause.ENDER_PEARL);
            when(teleport.getTo()).thenReturn(impact);
            when(teleport.getPlayer()).thenReturn(player);
            feature.replacePearlTeleport(teleport);
            feature.replacePearlTeleport(teleport);
            verify(teleport,times(1)).setCancelled(true);

            when(world.rayTraceBlocks(any(Location.class),any(Vector.class),anyDouble(),eq(FluidCollisionMode.NEVER),eq(true)))
                .thenReturn(new RayTraceResult(new Vector(.5,64,0)));
            feature.launch(player,projectile,custom);
            feature.impact(event);
            verify(player,times(1)).setVelocity(any());
        } finally { MockBukkit.unmock(); }
    }

    @Test void galleryScoreSurvivesEditorSaveAndOnlyRunsOnTrackedCustomImpact(@TempDir Path root) throws Exception {
        MockBukkit.mock();
        try (var scoring = mockStatic(RuleRoundScore.class, CALLS_REAL_METHODS)) {
            var trigger = ItemScriptProgram.Trigger.PROJECTILE_IMPACT;
            var score = Map.of("type",RuleRoundScore.ACTION,"round","gallery:round","amount",3);
            var workspace = List.of(Map.of("type","item-events","children",List.of(Map.of("type",trigger.id,"children",List.of(score)))));
            var saved = new java.util.LinkedHashMap<String,Object>();
            ItemUseScriptEditor.save(saved,workspace,"workshop/gallery_arrow");
            var editor = ItemUseScriptEditor.editor(saved.get("scriptblocks"),null);
            assertEquals("rule-list",editor.type());
            var expected = new Gson().toJsonTree(ItemUseScriptEditor.toNative(workspace));
            var actual = new Gson().toJsonTree(ItemUseScriptEditor.toNative(new Gson().fromJson(editor.value(),List.class)));
            assertEquals(expected,actual);

            var falseHat = List.of(Map.of("type","item-events","children",List.of(
                Map.of("type",ItemScriptProgram.Trigger.WHILE_HELD.id,"children",List.of(score)))));
            assertThrows(IllegalArgumentException.class, () -> ItemUseScriptEditor.toNative(falseHat));

            Files.writeString(Files.createDirectory(root.resolve("gallery")).resolve("config.yml"),"""
                enabled: true
                custom-items:
                  workshop/gallery_arrow:
                    material: ARROW
                    scriptblocks:
                      - event: item-projectile-impact
                        do:
                          - if:
                              text-equals:
                                op: text-equals
                                relation: eq
                                left: {property: material-of, kind: block}
                                right: minecraft:redstone_lamp
                            then:
                              - add-round-points: {round: "gallery:round", amount: 3}
                """);
            var api = mock(STEMCraftAPI.class);
            var items = mock(ItemService.class);
            when(api.items()).thenReturn(items);
            when(api.messages()).thenReturn(mock(MessageService.class));
            var feature = new ItemScriptBlocksFeature(api,() -> 1000L);
            feature.reloadPacks(root);
            var world = mock(World.class);
            when(world.getName()).thenReturn("world");
            var shooter = mock(Player.class);
            when(shooter.isOnline()).thenReturn(true);
            when(shooter.getUniqueId()).thenReturn(UUID.randomUUID());
            when(shooter.getWorld()).thenReturn(world);
            var arrow = mock(org.bukkit.entity.Arrow.class);
            when(arrow.getUniqueId()).thenReturn(UUID.randomUUID());
            when(arrow.getShooter()).thenReturn(shooter);
            when(arrow.getWorld()).thenReturn(world);
            var stack = mock(ItemStack.class);
            when(stack.clone()).thenReturn(stack);
            when(items.getCustomItemId(stack)).thenReturn("workshop/gallery_arrow");
            var hit = mock(ProjectileHitEvent.class);
            var target = mock(Block.class);
            when(hit.getEntity()).thenReturn(arrow);
            when(hit.getHitBlock()).thenReturn(target);
            scoring.when(() -> RuleRoundScore.award(shooter,"gallery:round",3)).thenAnswer(call -> null);

            when(target.getType()).thenReturn(Material.REDSTONE_LAMP);
            feature.launch(shooter,arrow,mock(ItemStack.class));
            feature.impact(hit); // Vanilla arrows do not score.
            scoring.verify(() -> RuleRoundScore.award(shooter,"gallery:round",3),never());

            when(target.getType()).thenReturn(Material.STONE);
            feature.launch(shooter,arrow,stack);
            feature.impact(hit); // Missed the lamp.
            scoring.verify(() -> RuleRoundScore.award(shooter,"gallery:round",3),never());

            when(target.getType()).thenReturn(Material.REDSTONE_LAMP);
            feature.launch(shooter,arrow,stack);
            feature.impact(hit);
            feature.impact(hit); // A single projectile cannot score twice.
            scoring.verify(() -> RuleRoundScore.award(shooter,"gallery:round",3),times(1));
        } finally { MockBukkit.unmock(); }
    }

    @Test void moveDroppedItemTeleportsTheOriginalAndRejectsDistantOrForeignDestinations() {
        var item=mock(Item.class);
        var world=mock(World.class);
        var border=mock(WorldBorder.class);
        var block=mock(Block.class);
        UUID worldId=UUID.randomUUID();
        when(item.isValid()).thenReturn(true);
        when(item.getWorld()).thenReturn(world);
        when(item.getLocation()).thenReturn(new Location(world,2,64,2));
        when(item.teleport(any(Location.class))).thenReturn(true);
        when(world.getUID()).thenReturn(worldId);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.isChunkLoaded(anyInt(),anyInt())).thenReturn(true);
        when(world.getWorldBorder()).thenReturn(border);
        when(border.isInside(any(Location.class))).thenReturn(true);
        when(world.getBlockAt(any(Location.class))).thenReturn(block);
        when(block.isPassable()).thenReturn(true);
        assertTrue(ItemScriptBlocksFeature.moveDroppedItem(item,new RulePositions.Point(5,64,2,worldId)));
        assertFalse(ItemScriptBlocksFeature.moveDroppedItem(item,new RulePositions.Point(5,64,2,UUID.randomUUID())));
        assertFalse(ItemScriptBlocksFeature.moveDroppedItem(item,new RulePositions.Point(40,64,2,worldId)));
        verify(item,times(1)).teleport(new Location(world,5,64,2));
    }
}

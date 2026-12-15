package dev.stemcraft.integration.worldedit;

import org.bukkit.DyeColor;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FaweSignSnapshotTest {
    public record LinCompoundTag(Map<String,?> value) {}
    public record LinListTag(List<?> value) {}
    public record LinStringTag(String value) {}
    public record LinByteTag(byte value) {}

    @Test void readsTypedNativePlainSignWithDefaultsAndTwoSides() throws Exception {
        var front=new LinListTag(List.of(new LinStringTag("first"),new LinCompoundTag(Map.of("text",new LinStringTag("second"))),
            new LinStringTag(""),new LinStringTag("")));
        var back=new LinListTag(List.of(new LinStringTag(""),new LinStringTag(""),new LinStringTag("back"),new LinStringTag("")));
        var snapshot=FaweSignSnapshot.readTree(new LinCompoundTag(Map.of("id",new LinStringTag("minecraft:sign"),
            "front_text",new LinCompoundTag(Map.of("messages",front,"color",new LinStringTag("blue"))),
            "back_text",new LinCompoundTag(Map.of("messages",back,"has_glowing_text",new LinByteTag((byte)1))),
            "is_waxed",new LinByteTag((byte)1),"components",new LinCompoundTag(Map.of()))));
        var state=WorldEditTileSnapshot.decode(snapshot);
        assertEquals(List.of(net.kyori.adventure.text.Component.text("first"),net.kyori.adventure.text.Component.text("second"),net.kyori.adventure.text.Component.empty(),net.kyori.adventure.text.Component.empty()),state.front().lines());
        assertEquals(DyeColor.BLUE,state.front().dye());
        assertFalse(state.front().glow());
        assertEquals(net.kyori.adventure.text.Component.text("back"),state.back().lines().get(2));
        assertEquals(DyeColor.BLACK,state.back().dye());
        assertTrue(state.back().glow());
        assertTrue(state.wax());
    }

    @Test void missingOriginalAndInteractiveOrFilteredTextsCannotBecomeReversible() {
        assertThrows(IllegalArgumentException.class, () -> FaweSignSnapshot.read(null));
        var plain=new LinListTag(List.of(new LinStringTag("a"),new LinStringTag(""),new LinStringTag(""),new LinStringTag("")));
        var interactive=new LinListTag(List.of(new LinCompoundTag(Map.of("text",new LinStringTag("a"),
            "click_event",new LinStringTag("unsafe"))),new LinStringTag(""),new LinStringTag(""),new LinStringTag("")));
        var filtered=new LinListTag(List.of(new LinStringTag("b"),new LinStringTag(""),new LinStringTag(""),new LinStringTag("")));
        var good=new LinCompoundTag(Map.of("messages",plain));
        assertThrows(IllegalArgumentException.class, () -> FaweSignSnapshot.readTree(new LinCompoundTag(Map.of(
            "front_text",good,"back_text",good,"components",new LinCompoundTag(Map.of("custom",new LinStringTag("x")))))));
        for (var bad:List.of(new LinCompoundTag(Map.of("messages",interactive)),
            new LinCompoundTag(Map.of("messages",plain,"filtered_messages",filtered)))) {
            var root=new LinCompoundTag(Map.of("front_text",bad,"back_text",good));
            assertThrows(IllegalArgumentException.class, () -> FaweSignSnapshot.readTree(root));
        }
    }
}

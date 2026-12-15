package dev.stemcraft.integration.worldedit;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FaweSkullSoundSnapshotTest {
    public record LinStringTag(String value) {}
    public record LinCompoundTag(Map<String,?> value) {}

    @Test void oneVanillaSoundOrUnsetRoundTripsAndUsesTypedSnapshot() throws Exception {
        var tag=new LinCompoundTag(Map.of("id",new LinStringTag("minecraft:skull"),
            "note_block_sound",new LinStringTag("minecraft:entity.zombie.ambient")));
        var sound=FaweSkullSoundSnapshot.readTree(tag);
        var unset=FaweSkullSoundSnapshot.readTree(new LinCompoundTag(Map.of()));
        assertNull(SkullSoundSnapshot.decode(unset));
        assertEquals("minecraft:entity.zombie.ambient",SkullSoundSnapshot.decode(sound).toString());
        assertTrue(WorldEditTileSnapshot.isTypedTile(sound));
        assertTrue(WorldEditTileSnapshot.sameSupportedTile("minecraft:player_head[rotation=0]",unset,sound));
        assertTrue(WorldEditTileSnapshot.sameSupportedTile("minecraft:zombie_head[rotation=0]",unset,sound));
        for (String head:java.util.List.of("skeleton_skull","wither_skeleton_skull","creeper_head","dragon_head","piglin_head")) {
            assertTrue(WorldEditTileSnapshot.sameSupportedTile("minecraft:"+head+"[rotation=0]",unset,sound));
            assertTrue(WorldEditTileSnapshot.sameSupportedTile("minecraft:"+head.replaceFirst("_(head|skull)$","_wall_$1")
                +"[facing=north]",unset,sound));
        }
        assertFalse(WorldEditTileSnapshot.sameSupportedTile("minecraft:custom_skull[rotation=0]",unset,sound));
    }

    @Test void profilesAndNonVanillaSoundsFailClosed() {
        assertThrows(IllegalArgumentException.class,() -> FaweSkullSoundSnapshot.readTree(
            new LinCompoundTag(Map.of("profile",new LinCompoundTag(Map.of())))));
        assertThrows(IllegalArgumentException.class,() -> FaweSkullSoundSnapshot.readTree(
            new LinCompoundTag(Map.of("note_block_sound",new LinStringTag("custom:my.sound")))));
        assertThrows(IllegalArgumentException.class,() -> FaweSkullSoundSnapshot.readTree(
            new LinCompoundTag(Map.of("custom_name",new LinStringTag("unsupported")))));
    }
}

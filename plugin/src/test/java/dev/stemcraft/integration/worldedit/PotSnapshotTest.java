package dev.stemcraft.integration.worldedit;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PotSnapshotTest {
    public record LinStringTag(String value) {}
    public record LinCompoundTag(Map<String,?> value) {}

    @Test void restoresTypedSidesInTheirNativeOrderIncludingImplicitBrick() throws Exception {
        var sherd=new LinCompoundTag(Map.of("id",new LinStringTag("minecraft:archer_pottery_sherd")));
        var bytes=PotSnapshot.readTree(new LinCompoundTag(Map.of("sherds",new LinCompoundTag(Map.of("right",sherd)))));
        assertEquals(List.of("minecraft:brick","minecraft:brick","minecraft:archer_pottery_sherd","minecraft:brick"),
            PotSnapshot.decode(bytes));
        assertTrue(WorldEditTileSnapshot.sameSupportedTile("minecraft:decorated_pot[facing=north]",bytes,bytes));
        assertFalse(WorldEditTileSnapshot.sameSupportedTile("minecraft:player_head[rotation=0]",bytes,bytes));
        assertFalse(PotSnapshot.isFormat(java.util.Arrays.copyOf(bytes,bytes.length+1)));
    }

    @Test void rejectsItemsLootUnknownSidesAndCustomData() {
        for (var key:List.of("item","LootTable","PublicBukkitValues","custom_name","components"))
            assertThrows(IllegalArgumentException.class,()->PotSnapshot.readTree(new LinCompoundTag(
                Map.of(key,new LinCompoundTag(Map.of("id",new LinStringTag("minecraft:emerald")))))));
        assertThrows(IllegalArgumentException.class,()->PotSnapshot.readTree(new LinCompoundTag(
            Map.of("sherds",new LinCompoundTag(Map.of("up",new LinStringTag("minecraft:brick")))))));
        assertThrows(IllegalArgumentException.class,()->PotSnapshot.encode(java.util.Collections.nCopies(4,"minecraft:fake_pottery_sherd")));
    }
}

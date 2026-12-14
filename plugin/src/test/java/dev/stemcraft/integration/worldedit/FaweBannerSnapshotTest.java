package dev.stemcraft.integration.worldedit;

import org.bukkit.DyeColor;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FaweBannerSnapshotTest {
    // Shape of the FAWE public LinTag values; no Bukkit registry is needed here.
    public record LinStringTag(String value) {}
    public record LinListTag(List<?> value) {}
    public record LinCompoundTag(Map<String,?> value) {}

    private static LinStringTag string(String text) { return new LinStringTag(text); }

    private static LinCompoundTag pattern(String type,String color) {
        return new LinCompoundTag(Map.of("pattern",string(type),"color",string(color)));
    }

    @Test void preservesOrderedVanillaPatternsAndDistinguishesTilesFromInventories() throws Exception {
        byte[] bytes=FaweBannerSnapshot.readTree(new LinCompoundTag(Map.of("id",string("minecraft:banner"),
            "patterns",new LinListTag(List.of(pattern("minecraft:stripe_center","blue"),pattern("creeper","black"))))));
        assertEquals(List.of(new BannerSnapshot.Layer("minecraft:stripe_center",DyeColor.BLUE),
            new BannerSnapshot.Layer("minecraft:creeper",DyeColor.BLACK)),BannerSnapshot.decode(bytes));
        assertTrue(WorldEditTileSnapshot.isTypedTile(bytes));
        assertTrue(WorldEditTileSnapshot.sameSupportedTile("minecraft:white_wall_banner[facing=north]",bytes,bytes));
        assertFalse(WorldEditTileSnapshot.sameSupportedTile("minecraft:oak_sign[rotation=0]",bytes,bytes));
        assertFalse(WorldEditTileSnapshot.sameSupportedTile("minecraft:chest[facing=north,type=single,waterlogged=false]",bytes,bytes));
        assertThrows(IllegalArgumentException.class,() -> BannerSnapshot.decode(Arrays.copyOf(bytes,bytes.length+1)));
    }

    @Test void emptyPatternsAreSupportedButUnknownOrUnboundedFieldsAreRejected() throws Exception {
        var id=string("minecraft:banner");
        assertEquals(List.of(),BannerSnapshot.decode(FaweBannerSnapshot.readTree(new LinCompoundTag(Map.of("id",id)))));
        assertThrows(IllegalArgumentException.class,() -> FaweBannerSnapshot.readTree(
            new LinCompoundTag(Map.of("id",id,"custom_name",string("unsafe")))));
        assertThrows(IllegalArgumentException.class,() -> FaweBannerSnapshot.readTree(
            new LinCompoundTag(Map.of("id",id,"patterns",new LinListTag(List.of(pattern("example:custom","red")))))));
        assertThrows(IllegalArgumentException.class,() -> FaweBannerSnapshot.readTree(
            new LinCompoundTag(Map.of("id",id,"patterns",new LinListTag(
                Collections.nCopies(BannerSnapshot.MAX_PATTERNS+1,pattern("cross","red")))))));
    }
}

package dev.stemcraft.integration.worldedit;

import org.bukkit.Material;
import org.bukkit.block.DecoratedPot;
import org.bukkit.block.DecoratedPot.Side;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Four ordered decorations only. Pot inventories and loot tables never enter the tile writer. */
final class PotSnapshot {
    private static final String PREFIX="STEMPOT1:";
    private static final List<Side> ORDER=List.of(Side.BACK,Side.LEFT,Side.RIGHT,Side.FRONT);
    private static final Set<String> SHERDS=Set.of("angler","archer","arms_up","blade","brewer","burn","danger",
        "explorer","flow","friend","guster","heart","heartbreak","howl","miner","mourner","plenty","prize",
        "scrape","sheaf","shelter","skull","snort");
    private static final Set<String> FIELDS=Set.of("id","x","y","z","sherds","components");

    private PotSnapshot() {}

    private static boolean supported(String id) {
        if ("minecraft:brick".equals(id)) return true;
        String suffix="_pottery_sherd";
        return id.startsWith("minecraft:") && id.endsWith(suffix)
            && SHERDS.contains(id.substring("minecraft:".length(),id.length()-suffix.length()));
    }

    static byte[] encode(List<String> keys) {
        if (keys.size()!=4 || !keys.stream().allMatch(PotSnapshot::supported))
            throw new IllegalArgumentException("Invalid decorated pot sides.");
        return (PREFIX+String.join(",",keys)).getBytes(StandardCharsets.US_ASCII);
    }

    static List<String> decode(byte[] data) {
        if (data==null || data.length>256) throw new IllegalArgumentException("Invalid decorated pot data.");
        String text=new String(data,StandardCharsets.US_ASCII);
        if (!text.startsWith(PREFIX)) throw new IllegalArgumentException("Unknown decorated pot format.");
        var keys=List.of(text.substring(PREFIX.length()).split(",",-1));
        if (!Arrays.equals(data,encode(keys))) throw new IllegalArgumentException("Invalid pot encoding.");
        return keys;
    }

    static boolean isFormat(byte[] data) {
        if (data==null || data.length>256 || data.length<PREFIX.length()) return false;
        try { decode(data); return true; }
        catch (IllegalArgumentException invalid) { return false; }
    }

    static byte[] read(Object tag) throws ReflectiveOperationException {
        return readTree(FaweSignSnapshot.linRoot(tag));
    }

    static byte[] readTree(Object tag) throws ReflectiveOperationException {
        var root=FaweSignSnapshot.compound(tag);
        if (!FIELDS.containsAll(root.keySet()) || root.containsKey("components")
            && !FaweSignSnapshot.compound(root.get("components")).isEmpty()
            || root.containsKey("id") && !"minecraft:decorated_pot".equals(FaweSignSnapshot.string(root.get("id"))))
            throw new IllegalArgumentException("Unsupported pot data.");
        if (!root.containsKey("sherds")) return encode(java.util.Collections.nCopies(4,"minecraft:brick"));
        var sides=FaweSignSnapshot.compound(root.get("sherds"));
        if (!Set.of("back","left","right","front").containsAll(sides.keySet()))
            throw new IllegalArgumentException("Unknown decorated pot side.");
        var keys=new java.util.ArrayList<String>();
        for (var side:ORDER) {
            var entry=sides.get(side.name().toLowerCase(java.util.Locale.ROOT));
            if (entry==null) keys.add("minecraft:brick");
            else {
                var decoration=FaweSignSnapshot.compound(entry);
                if (!decoration.keySet().equals(Set.of("id"))) throw new IllegalArgumentException("Custom pot decoration.");
                keys.add(FaweSignSnapshot.string(decoration.get("id")));
            }
        }
        return encode(keys);
    }

    static Optional<byte[]> capture(DecoratedPot pot) {
        if (!pot.getPersistentDataContainer().isEmpty() || pot.getLootTable()!=null || pot.getSeed()!=0
            || !pot.getSnapshotInventory().isEmpty() || !pot.getInventory().getViewers().isEmpty()) return Optional.empty();
        return Optional.of(encode(ORDER.stream().map(side->pot.getSherd(side).getKey().toString()).toList()));
    }

    static void restore(DecoratedPot pot,byte[] data) {
        if (capture(pot).isEmpty()) throw new IllegalStateException("Decorated pot is no longer empty.");
        var sides=decode(data).stream().map(Material::matchMaterial).toList();
        if (sides.contains(null)) throw new IllegalArgumentException("Unknown pot decoration.");
        for (int i=0;i<ORDER.size();i++) pot.setSherd(ORDER.get(i),sides.get(i));
        if (!pot.update(false,false)) throw new IllegalStateException("Could not apply pot decorations.");
    }
}

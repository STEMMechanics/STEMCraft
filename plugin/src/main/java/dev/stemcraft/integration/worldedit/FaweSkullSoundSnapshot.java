package dev.stemcraft.integration.worldedit;

import java.util.Set;

/** FAWE's typed sound field only; profiles, skin textures and arbitrary components are not copied. */
final class FaweSkullSoundSnapshot {
    private static final Set<String> FIELDS=Set.of("id","x","y","z","note_block_sound","components");

    private FaweSkullSoundSnapshot() {}

    static byte[] read(Object tag) throws ReflectiveOperationException {
        return readTree(FaweSignSnapshot.linRoot(tag));
    }

    static byte[] readTree(Object tag) throws ReflectiveOperationException {
        var root=FaweSignSnapshot.compound(tag);
        if (!FIELDS.containsAll(root.keySet()) || (root.containsKey("components")
            && !FaweSignSnapshot.compound(root.get("components")).isEmpty()))
            throw new IllegalArgumentException("Unsupported player head tile fields.");
        if (root.containsKey("id") && !"minecraft:skull".equals(FaweSignSnapshot.string(root.get("id"))))
            throw new IllegalArgumentException("Not a player head tag.");
        if (!root.containsKey("note_block_sound")) return SkullSoundSnapshot.encode(null);
        String key=FaweSignSnapshot.string(root.get("note_block_sound"));
        return SkullSoundSnapshot.encode(key.contains(":") ? key : "minecraft:"+key);
    }
}

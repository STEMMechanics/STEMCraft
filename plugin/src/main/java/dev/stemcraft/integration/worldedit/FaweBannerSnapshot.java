package dev.stemcraft.integration.worldedit;

import org.bukkit.DyeColor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Modern FAWE banner data, restricted to ordinary vanilla pattern layers. */
final class FaweBannerSnapshot {
    private static final Set<String> FIELDS=Set.of("id","x","y","z","patterns","components");
    private static final Set<String> LAYER=Set.of("pattern","color");

    private FaweBannerSnapshot() {}

    static byte[] read(Object tag) throws ReflectiveOperationException {
        return readTree(FaweSignSnapshot.linRoot(tag));
    }

    static byte[] readTree(Object tag) throws ReflectiveOperationException {
        var root=FaweSignSnapshot.compound(tag);
        if (!FIELDS.containsAll(root.keySet()) || (root.containsKey("components")
            && !FaweSignSnapshot.compound(root.get("components")).isEmpty()))
            throw new IllegalArgumentException("Unsupported banner tile fields.");
        if (root.containsKey("id") && !"minecraft:banner".equals(FaweSignSnapshot.string(root.get("id"))))
            throw new IllegalArgumentException("Not a banner tag.");
        if (!root.containsKey("patterns")) return BannerSnapshot.encode(List.of());
        Object patternList=FaweSignSnapshot.value(root.get("patterns"),"LinListTag");
        if (!(patternList instanceof List<?> list) || list.size()>BannerSnapshot.MAX_PATTERNS)
            throw new IllegalArgumentException("Unsupported banner pattern list.");
        var layers=new ArrayList<BannerSnapshot.Layer>(list.size());
        for (Object entry:list) {
            var layer=FaweSignSnapshot.compound(entry);
            if (!layer.keySet().equals(LAYER)) throw new IllegalArgumentException("Unsupported banner pattern fields.");
            String pattern=FaweSignSnapshot.string(layer.get("pattern"));
            if (!pattern.contains(":")) pattern="minecraft:"+pattern;
            var dye=DyeColor.valueOf(FaweSignSnapshot.string(layer.get("color")).toUpperCase(Locale.ROOT));
            layers.add(new BannerSnapshot.Layer(pattern,dye));
        }
        return BannerSnapshot.encode(layers);
    }
}

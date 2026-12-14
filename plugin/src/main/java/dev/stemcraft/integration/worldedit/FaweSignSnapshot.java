package dev.stemcraft.integration.worldedit;

import org.bukkit.DyeColor;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Reads only verified plain modern sign fields from FAWE 26.3's immutable queued tags. */
final class FaweSignSnapshot {
    private static final Set<String> SIGN=Set.of("id","x","y","z","front_text","back_text","is_waxed","components");
    private static final Set<String> FACE=Set.of("messages","filtered_messages","color","has_glowing_text");

    private FaweSignSnapshot() {}

    static byte[] read(Object faweTag) throws ReflectiveOperationException {
        if (faweTag==null) throw new IllegalArgumentException("A copied sign tag is missing.");
        // Concrete tag implementations are package-private in FAWE; invoke through the public API.
        Class<?> api=Class.forName("com.fastasyncworldedit.core.nbt.FaweCompoundTag",false,faweTag.getClass().getClassLoader());
        if (!api.isInstance(faweTag)) throw new IllegalArgumentException("Not a FAWE tag.");
        Object root=api.getMethod("linTag").invoke(faweTag);
        return readTree(root);
    }

    static byte[] readTree(Object root) throws ReflectiveOperationException {
        var entries=compound(root);
        if (!SIGN.containsAll(entries.keySet())) throw new IllegalArgumentException("Unsupported sign tile fields.");
        if (entries.containsKey("components") && !compound(entries.get("components")).isEmpty())
            throw new IllegalArgumentException("Custom block entity components are not supported.");
        Object id=entries.get("id");
        if (id!=null) {
            String actual=string(id);
            if (!actual.equals("minecraft:sign") && !actual.equals("minecraft:hanging_sign"))
                throw new IllegalArgumentException("Not a sign tag.");
        }
        return WorldEditTileSnapshot.encode(new WorldEditTileSnapshot.SignData(
            face(entries.get("front_text")),face(entries.get("back_text")),flag(entries.get("is_waxed"))));
    }

    private static WorldEditTileSnapshot.Face face(Object root) throws ReflectiveOperationException {
        var values=compound(root);
        if (!FACE.containsAll(values.keySet())) throw new IllegalArgumentException("Unsupported sign face fields.");
        List<String> lines=lines(values.get("messages"));
        if (values.containsKey("filtered_messages") && !lines.equals(lines(values.get("filtered_messages"))))
            throw new IllegalArgumentException("Filtered sign text differs from the original.");
        DyeColor dye=values.containsKey("color") ? DyeColor.valueOf(string(values.get("color")).toUpperCase(Locale.ROOT))
            : DyeColor.BLACK;
        return new WorldEditTileSnapshot.Face(lines,dye,flag(values.get("has_glowing_text")));
    }

    private static boolean flag(Object tag) throws ReflectiveOperationException {
        if (tag==null) return false;
        Object v=value(tag,"LinByteTag");
        if (!(v instanceof Byte b) || (b!=0 && b!=1)) throw new IllegalArgumentException("Invalid sign flag.");
        return b==1;
    }

    private static List<String> lines(Object tag) throws ReflectiveOperationException {
        if (!(value(tag,"LinListTag") instanceof List<?> list) || list.size()!=4)
            throw new IllegalArgumentException("Sign must have exactly four lines per side.");
        var result=new java.util.ArrayList<String>(4);
        for (Object part:list) {
            // Modern signs use native NBT components. Accept only a string or literal text-only object.
            if (part.getClass().getSimpleName().equals("LinStringTag")) result.add(string(part));
            else {
                var literal=compound(part);
                if (!literal.keySet().equals(Set.of("text")))
                    throw new IllegalArgumentException("Styled or computed text cannot be restored exactly.");
                result.add(string(literal.get("text")));
            }
        }
        return List.copyOf(result);
    }

    private static String string(Object tag) throws ReflectiveOperationException {
        if (!(value(tag,"LinStringTag") instanceof String text) || text.length()>384)
            throw new IllegalArgumentException("Invalid or oversized sign text.");
        return text;
    }

    @SuppressWarnings("unchecked")
    private static Map<String,?> compound(Object tag) throws ReflectiveOperationException {
        if (!(value(tag,"LinCompoundTag") instanceof Map<?,?> data) || data.size()>10)
            throw new IllegalArgumentException("Unsupported sign tag.");
        return (Map<String,?>) data;
    }

    private static Object value(Object tag,String expected) throws ReflectiveOperationException {
        if (tag==null || !tag.getClass().getSimpleName().equals(expected))
            throw new IllegalArgumentException("Unsupported FAWE sign field type.");
        return tag.getClass().getMethod("value").invoke(tag);
    }
}

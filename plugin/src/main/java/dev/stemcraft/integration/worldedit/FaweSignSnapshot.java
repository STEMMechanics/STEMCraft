package dev.stemcraft.integration.worldedit;

import org.bukkit.DyeColor;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Reads only allowlisted modern sign fields from FAWE 26.3's immutable queued tags. */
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
        List<Component> lines=lines(values.get("messages"));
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

    private static List<Component> lines(Object tag) throws ReflectiveOperationException {
        if (!(value(tag,"LinListTag") instanceof List<?> list) || list.size()!=4)
            throw new IllegalArgumentException("Sign must have exactly four lines per side.");
        var result=new java.util.ArrayList<Component>(4);
        for (Object part:list) result.add(literal(part,0,new int[]{0}));
        return List.copyOf(result);
    }

    private static Component literal(Object tag,int depth,int[] work) throws ReflectiveOperationException {
        if (tag==null || depth>WorldEditTileSnapshot.MAX_DEPTH || ++work[0]>128)
            throw new IllegalArgumentException("Unbounded sign component.");
        if (tag.getClass().getSimpleName().equals("LinStringTag")) return Component.text(string(tag));
        var fields=compound(tag);
        // Minecraft's mixed NBT list wraps literal string members in a singleton empty-key compound.
        if (fields.keySet().equals(Set.of(""))) return Component.text(string(fields.get("")));
        if (!fields.containsKey("text")) throw new IllegalArgumentException("Sign component is not literal text.");
        var result=Component.text().content(string(fields.get("text")));
        for (var field:fields.entrySet()) {
            Object v=field.getValue();
            switch (field.getKey()) {
                case "text" -> {}
                case "color" -> {
                    String color=string(v);
                    TextColor decoded=color.matches("#[a-fA-F0-9]{6}") ? TextColor.fromHexString(color)
                        : NamedTextColor.NAMES.value(color);
                    if (decoded==null) throw new IllegalArgumentException("Unrecognized sign color.");
                    result.color(decoded);
                }
                case "bold" -> result.decoration(TextDecoration.BOLD,flag(v));
                case "italic" -> result.decoration(TextDecoration.ITALIC,flag(v));
                case "underlined" -> result.decoration(TextDecoration.UNDERLINED,flag(v));
                case "strikethrough" -> result.decoration(TextDecoration.STRIKETHROUGH,flag(v));
                case "obfuscated" -> result.decoration(TextDecoration.OBFUSCATED,flag(v));
                case "extra" -> {
                    if (!(value(v,"LinListTag") instanceof List<?> children) || children.size()>WorldEditTileSnapshot.MAX_CHILDREN)
                        throw new IllegalArgumentException("Too many nested sign components.");
                    for (Object child : children) result.append(literal(child,depth+1,work));
                }
                default -> throw new IllegalArgumentException("Unsupported interactive or custom sign component.");
            }
        }
        return result.build();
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

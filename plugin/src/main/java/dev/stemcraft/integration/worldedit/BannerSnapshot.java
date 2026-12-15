package dev.stemcraft.integration.worldedit;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.DyeColor;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Banner;
import org.bukkit.block.banner.Pattern;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Bounded, ordered vanilla banner patterns; no arbitrary block entity NBT. */
final class BannerSnapshot {
    private static final long FORMAT=0x5354454D424E5201L;
    static final int MAX_PATTERNS=20;
    private static final int MAX_BYTES=4096;

    private BannerSnapshot() {}

    record Layer(String pattern,DyeColor dye) {
        Layer {
            if (pattern==null || !pattern.matches("minecraft:[a-z0-9_]{1,80}") || dye==null)
                throw new IllegalArgumentException("Unsupported banner pattern.");
        }
    }

    static boolean isFormat(byte[] data) {
        return data!=null && data.length>=9 && data.length<=MAX_BYTES && ByteBuffer.wrap(data).getLong()==FORMAT;
    }

    static byte[] encode(List<Layer> layers) {
        if (layers.size()>MAX_PATTERNS) throw new IllegalArgumentException("Too many banner patterns.");
        try (var bytes=new ByteArrayOutputStream(); var out=new DataOutputStream(bytes)) {
            out.writeLong(FORMAT);
            out.writeByte(layers.size());
            for (var layer:layers) {
                out.writeUTF(layer.pattern());
                out.writeUTF(layer.dye().name());
            }
            return bytes.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalArgumentException("Could not encode banner patterns.",impossible);
        }
    }

    static List<Layer> decode(byte[] data) {
        if (!isFormat(data)) throw new IllegalArgumentException("Unknown banner snapshot format.");
        try (var in=new DataInputStream(new ByteArrayInputStream(data))) {
            in.readLong();
            int size=in.readUnsignedByte();
            if (size>MAX_PATTERNS) throw new IllegalArgumentException("Too many banner patterns.");
            var layers=new ArrayList<Layer>(size);
            for (int i=0;i<size;i++) layers.add(new Layer(in.readUTF(),DyeColor.valueOf(in.readUTF())));
            if (in.read()!=-1) throw new IllegalArgumentException("Unexpected trailing banner data.");
            return List.copyOf(layers);
        } catch (IOException error) {
            throw new IllegalArgumentException("Invalid banner pattern snapshot.",error);
        }
    }

    static Optional<byte[]> capture(Banner banner) {
        if (banner.customName()!=null || !banner.getPersistentDataContainer().isEmpty()) return Optional.empty();
        try {
            var registry=RegistryAccess.registryAccess().getRegistry(RegistryKey.BANNER_PATTERN);
            return Optional.of(encode(banner.getPatterns().stream().map(pattern -> new Layer(
                registry.getKeyOrThrow(pattern.getPattern()).toString(),pattern.getColor())).toList()));
        } catch (IllegalArgumentException | IllegalStateException unsupported) {
            return Optional.empty();
        }
    }

    static void restore(Banner banner,byte[] data) {
        if (capture(banner).isEmpty()) throw new IllegalStateException("The banner has unsupported data.");
        var registry=RegistryAccess.registryAccess().getRegistry(RegistryKey.BANNER_PATTERN);
        var patterns=decode(data).stream().map(layer -> new Pattern(layer.dye(),
            registry.getOrThrow(NamespacedKey.fromString(layer.pattern())))).toList();
        banner.setPatterns(patterns);
        if (!banner.update(false,false)) throw new IllegalStateException("Could not apply the banner snapshot.");
    }
}

package dev.stemcraft.integration.worldedit;

import org.bukkit.NamespacedKey;
import org.bukkit.block.Skull;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/** A single vanilla sound on an otherwise uncustomized, ownerless player head. */
final class SkullSoundSnapshot {
    private static final long FORMAT=0x5354454D534B4C01L;
    private static final int MAX_KEY=160;

    private SkullSoundSnapshot() {}

    static boolean isFormat(byte[] data) {
        return data!=null && data.length>=8 && data.length<=8+MAX_KEY && ByteBuffer.wrap(data).getLong()==FORMAT;
    }

    static byte[] encode(String sound) {
        if (sound==null) return ByteBuffer.allocate(8).putLong(FORMAT).array();
        if (sound.length()>MAX_KEY || !sound.matches("minecraft:[a-z0-9_.-]+"))
            throw new IllegalArgumentException("Unsupported head sound key.");
        byte[] key=sound.getBytes(StandardCharsets.US_ASCII);
        return ByteBuffer.allocate(8+key.length).putLong(FORMAT).put(key).array();
    }

    static NamespacedKey decode(byte[] data) {
        if (!isFormat(data)) throw new IllegalArgumentException("Unknown head snapshot format.");
        if (data.length==8) return null;
        String value=new String(data,8,data.length-8,StandardCharsets.US_ASCII);
        encode(value); // Apply the same strict format validation before any world write.
        return NamespacedKey.fromString(value);
    }

    static Optional<byte[]> capture(Skull skull) {
        if (skull.getProfile()!=null || skull.hasOwner() || skull.customName()!=null
            || !skull.getPersistentDataContainer().isEmpty()) return Optional.empty();
        try {
            var key=skull.getNoteBlockSound();
            return Optional.of(encode(key==null ? null : key.toString()));
        } catch (IllegalArgumentException unsupported) {
            return Optional.empty();
        }
    }

    static void restore(Skull skull,byte[] data) {
        if (capture(skull).isEmpty()) throw new IllegalStateException("The player head has unsupported data.");
        skull.setNoteBlockSound(decode(data));
        if (!skull.update(false,false)) throw new IllegalStateException("Could not apply the head sound snapshot.");
    }
}

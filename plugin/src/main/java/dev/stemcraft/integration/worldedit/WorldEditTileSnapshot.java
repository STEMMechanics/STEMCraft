package dev.stemcraft.integration.worldedit;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.Sign;
import org.bukkit.block.TileState;
import org.bukkit.block.sign.Side;
import org.bukkit.inventory.ItemStack;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Supported Bukkit tile state only; raw WorldEdit NBT is never persisted or applied. */
public final class WorldEditTileSnapshot {
    private static final long SIGN_V1=0x5354454D53474E01L;
    private static final int MAX_LINE=384;
    private static final int MAX_SIGN_BYTES=16_384;
    private static final int MAX_CHEST_BYTES=128*1024;

    private WorldEditTileSnapshot() {}

    public record Sample(String block,byte[] metadata) {}
    record Face(List<String> lines,DyeColor dye,boolean glow) {
        Face {
            lines=List.copyOf(lines);
            if (lines.size()!=4 || lines.stream().anyMatch(line -> line.length()>MAX_LINE))
                throw new IllegalArgumentException("Unsupported sign text.");
            Objects.requireNonNull(dye);
        }
    }
    record SignData(Face front,Face back,boolean wax) {}

    static Optional<Sample> at(UUID worldId,int x,int y,int z) {
        var world=Bukkit.getWorld(worldId);
        if (world==null || y<world.getMinHeight() || y>=world.getMaxHeight()
            || !world.isChunkLoaded(x>>4,z>>4)) return Optional.empty();
        return capture(world.getBlockAt(x,y,z).getState());
    }

    /** Main-thread proof that the queued final sign actually reached the block. */
    public static Optional<String> verifyFaweSign(UUID world,WorldEditJournalBridge.Cell cell) {
        if (!Bukkit.isPrimaryThread() || !cell.before().equals(cell.after()) || !isSign(cell.beforeMetadata())
            || !isSign(cell.afterMetadata())) return Optional.empty();
        try {
            var actual=at(world,cell.x(),cell.y(),cell.z()).orElse(null);
            if (actual==null || !Arrays.equals(actual.metadata(),cell.afterMetadata())
                || !Bukkit.createBlockData(actual.block()).equals(Bukkit.createBlockData(cell.after())))
                return Optional.empty();
            return Optional.of(actual.block());
        } catch (RuntimeException | LinkageError error) {
            return Optional.empty();
        }
    }

    private static Optional<Sample> capture(BlockState state) {
        String block=state.getBlockData().getAsString();
        if (!(state instanceof TileState tile)) return Optional.of(new Sample(block,null));
        if (!tile.getPersistentDataContainer().isEmpty()) return Optional.empty();
        if (tile instanceof Sign sign)
            return signState(sign).map(bytes -> new Sample(block,bytes));
        if (tile instanceof Chest chest
            && chest.getBlockData() instanceof org.bukkit.block.data.type.Chest shape
            && shape.getType()==org.bukkit.block.data.type.Chest.Type.SINGLE
            && chest.getLootTable()==null && !chest.isLocked() && chest.customName()==null
            && chest.getInventory().getViewers().isEmpty()) {
            byte[] items=ItemStack.serializeItemsAsBytes(chest.getSnapshotInventory().getContents());
            if (items.length<=MAX_CHEST_BYTES) return Optional.of(new Sample(block,items));
        }
        return Optional.empty();
    }

    static boolean candidate(String block) {
        String material=block.split("\\[",2)[0].toLowerCase(Locale.ROOT);
        return material.endsWith("_sign") || material.equals("minecraft:chest") || material.equals("minecraft:trapped_chest");
    }

    public static Optional<byte[]> signState(Sign sign) {
        if (!sign.getPersistentDataContainer().isEmpty() || sign.getAllowedEditorUniqueId()!=null) return Optional.empty();
        try {
            return Optional.of(encode(new SignData(readFace(sign,Side.FRONT),readFace(sign,Side.BACK),sign.isWaxed())));
        } catch (IllegalArgumentException | NullPointerException unsupported) {
            return Optional.empty();
        }
    }

    private static Face readFace(Sign sign,Side side) {
        var data=sign.getSide(side);
        var lines=new ArrayList<String>(4);
        for (Component component:data.lines()) {
            // Do not flatten formatting or rebuild arbitrary click/hover-bearing components.
            if (!(component instanceof TextComponent literal) || !literal.style().isEmpty() || !literal.children().isEmpty())
                throw new IllegalArgumentException("Only exact plain sign text is supported.");
            lines.add(literal.content());
        }
        return new Face(lines,data.getColor(),data.isGlowingText());
    }

    static byte[] encode(SignData sign) {
        try (var bytes=new ByteArrayOutputStream(); var out=new DataOutputStream(bytes)) {
            out.writeLong(SIGN_V1);
            for (Face face:List.of(sign.front(),sign.back())) {
                out.writeUTF(face.dye().name());
                out.writeBoolean(face.glow());
                for (String line:face.lines()) out.writeUTF(line);
            }
            out.writeBoolean(sign.wax());
            return bytes.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalArgumentException("Could not encode sign state.",impossible);
        }
    }

    public static boolean isSign(byte[] data) {
        if (data==null || data.length<8 || data.length>MAX_SIGN_BYTES) return false;
        return java.nio.ByteBuffer.wrap(data).getLong()==SIGN_V1;
    }

    static SignData decode(byte[] data) {
        if (!isSign(data)) throw new IllegalArgumentException("Unknown sign snapshot format.");
        try (var in=new DataInputStream(new ByteArrayInputStream(data))) {
            in.readLong();
            var front=readFace(in);
            var back=readFace(in);
            boolean wax=in.readBoolean();
            if (in.read()!=-1) throw new IllegalArgumentException("Unexpected trailing sign state.");
            return new SignData(front,back,wax);
        } catch (IOException failure) {
            throw new IllegalArgumentException("Invalid sign snapshot.",failure);
        }
    }

    private static Face readFace(DataInputStream in) throws IOException {
        var dye=DyeColor.valueOf(in.readUTF());
        boolean glow=in.readBoolean();
        return new Face(List.of(in.readUTF(),in.readUTF(),in.readUTF(),in.readUTF()),dye,glow);
    }

    public static void restoreSign(Sign state,byte[] data) {
        if (signState(state).isEmpty()) throw new IllegalStateException("The sign is being edited or has unsupported data.");
        var sign=decode(data);
        setFace(state,Side.FRONT,sign.front());
        setFace(state,Side.BACK,sign.back());
        state.setWaxed(sign.wax());
        if (!state.update(false,false)) throw new IllegalStateException("Could not apply the sign snapshot.");
    }

    private static void setFace(Sign state,Side side,Face face) {
        var target=state.getSide(side);
        target.setColor(face.dye());
        target.setGlowingText(face.glow());
        for (int line=0;line<4;line++) target.line(line,Component.text(face.lines().get(line)));
    }
}

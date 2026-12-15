package dev.stemcraft.integration.worldedit;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.block.BlockState;
import org.bukkit.block.Banner;
import org.bukkit.block.Chest;
import org.bukkit.block.DecoratedPot;
import org.bukkit.block.Sign;
import org.bukkit.block.Skull;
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
    private static final long SIGN_V2=0x5354454D53474E02L;
    static final int MAX_LINE=384;
    static final int MAX_DEPTH=6;
    static final int MAX_CHILDREN=12;
    private static final TextDecoration[] DECORATIONS={TextDecoration.OBFUSCATED,TextDecoration.BOLD,
        TextDecoration.STRIKETHROUGH,TextDecoration.UNDERLINED,TextDecoration.ITALIC};
    private static final int MAX_SIGN_BYTES=16_384;
    private static final int MAX_CHEST_BYTES=128*1024;

    private WorldEditTileSnapshot() {}

    public record Sample(String block,byte[] metadata) {}
    record Face(List<Component> lines,DyeColor dye,boolean glow) {
        Face {
            lines=List.copyOf(lines);
            if (lines.size()!=4)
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

    /** Main-thread proof that the queued final tile actually reached the block. */
    public static Optional<String> verifyFaweTile(UUID world,WorldEditJournalBridge.Cell cell) {
        if (!Bukkit.isPrimaryThread() || !cell.before().equals(cell.after()) || !sameSupportedTile(cell.before(),cell.beforeMetadata(),cell.afterMetadata())) return Optional.empty();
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
        if (tile instanceof DecoratedPot pot) return PotSnapshot.capture(pot).map(bytes -> new Sample(block,bytes));
        if (tile instanceof Sign sign)
            return signState(sign).map(bytes -> new Sample(block,bytes));
        if (tile instanceof Banner banner)
            return BannerSnapshot.capture(banner).map(bytes -> new Sample(block,bytes));
        if (tile instanceof Skull skull && soundHead(block))
            return SkullSoundSnapshot.capture(skull).map(bytes -> new Sample(block,bytes));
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
        return supportsSameBlockEdit(block) || material.equals("minecraft:chest") || material.equals("minecraft:trapped_chest");
    }

    static boolean supportsSameBlockEdit(String block) {
        String material=block.split("\\[",2)[0];
        return material.startsWith("minecraft:") && (material.endsWith("_sign") || material.endsWith("_banner") || soundHead(block)
            || material.equals("minecraft:decorated_pot"));
    }

    private static boolean soundHead(String block) {
        String material=block.split("\\[",2)[0];
        return switch (material) {
            case "minecraft:player_head","minecraft:player_wall_head","minecraft:zombie_head","minecraft:zombie_wall_head",
                "minecraft:skeleton_skull","minecraft:skeleton_wall_skull","minecraft:wither_skeleton_skull",
                "minecraft:wither_skeleton_wall_skull","minecraft:creeper_head","minecraft:creeper_wall_head",
                "minecraft:piglin_head","minecraft:piglin_wall_head","minecraft:dragon_head","minecraft:dragon_wall_head" -> true;
            default -> false;
        };
    }

    public static boolean isTypedTile(byte[] data) {
        return isSign(data) || BannerSnapshot.isFormat(data) || SkullSoundSnapshot.isFormat(data) || PotSnapshot.isFormat(data);
    }

    public static boolean sameSupportedTile(String block,byte[] before,byte[] after) {
        if (!supportsSameBlockEdit(block)) return false;
        String material=block.split("\\[",2)[0];
        if (material.equals("minecraft:decorated_pot")) return PotSnapshot.isFormat(before) && PotSnapshot.isFormat(after);
        if (soundHead(block)) return SkullSoundSnapshot.isFormat(before) && SkullSoundSnapshot.isFormat(after);
        return material.endsWith("_banner") ? BannerSnapshot.isFormat(before) && BannerSnapshot.isFormat(after)
            : isSign(before) && isSign(after);
    }

    static byte[] readFaweTile(String block,Object tag) throws ReflectiveOperationException {
        if (block.split("\\[",2)[0].equals("minecraft:decorated_pot")) return PotSnapshot.read(tag);
        if (soundHead(block)) return FaweSkullSoundSnapshot.read(tag);
        return block.split("\\[",2)[0].endsWith("_banner") ? FaweBannerSnapshot.read(tag) : FaweSignSnapshot.read(tag);
    }

    public static Optional<byte[]> typedTileState(BlockState state) {
        if (state instanceof DecoratedPot pot) return PotSnapshot.capture(pot);
        if (state instanceof Sign sign) return signState(sign);
        if (state instanceof Banner banner) return BannerSnapshot.capture(banner);
        if (state instanceof Skull skull && soundHead(state.getBlockData().getAsString())) return SkullSoundSnapshot.capture(skull);
        return Optional.empty();
    }

    public static void restoreTypedTile(BlockState state,byte[] data) {
        if (state instanceof Sign sign && isSign(data)) restoreSign(sign,data);
        else if (state instanceof DecoratedPot pot && PotSnapshot.isFormat(data)) PotSnapshot.restore(pot,data);
        else if (state instanceof Banner banner && BannerSnapshot.isFormat(data)) BannerSnapshot.restore(banner,data);
        else if (state instanceof Skull skull && soundHead(state.getBlockData().getAsString())
            && SkullSoundSnapshot.isFormat(data)) SkullSoundSnapshot.restore(skull,data);
        else throw new IllegalStateException("Tile no longer matches the journal snapshot.");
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
        return new Face(data.lines(),data.getColor(),data.isGlowingText());
    }

    /** Only styles we can reconstruct and then compare exactly are accepted. */
    private static TextComponent checked(Component component,int depth) {
        if (depth>MAX_DEPTH || !(component instanceof TextComponent literal)
            || literal.content().length()>MAX_LINE || literal.children().size()>MAX_CHILDREN)
            throw new IllegalArgumentException("Unsupported sign component.");
        var style=Style.style().color(literal.color());
        for (var decoration:DECORATIONS) style.decoration(decoration,literal.decoration(decoration));
        if (!style.build().equals(literal.style()))
            throw new IllegalArgumentException("Unsupported interactive or custom sign style.");
        return literal;
    }

    private static void writeRich(DataOutputStream out,Component input,int depth) throws IOException {
        if (out.size()>MAX_SIGN_BYTES) throw new IllegalArgumentException("Oversized sign snapshot.");
        var literal=checked(input,depth);
        out.writeUTF(literal.content());
        out.writeInt(literal.color()==null ? -1 : literal.color().value());
        for (var decoration:DECORATIONS) {
            out.writeByte(switch(literal.decoration(decoration)) { case NOT_SET -> 0; case FALSE -> 1; case TRUE -> 2; });
        }
        out.writeByte(literal.children().size());
        for (var child:literal.children()) writeRich(out,child,depth+1);
    }

    private static Component readRich(DataInputStream in,int depth) throws IOException {
        if (depth>MAX_DEPTH) throw new IllegalArgumentException("Sign component nesting exceeded.");
        var literal=Component.text().content(in.readUTF());
        int color=in.readInt();
        if (color < -1 || color>0xFFFFFF) throw new IllegalArgumentException("Invalid sign color.");
        if (color!=-1) literal.color(TextColor.color(color));
        for (var decoration:DECORATIONS) literal.decoration(decoration,switch(in.readUnsignedByte()) {
            case 0 -> TextDecoration.State.NOT_SET; case 1 -> TextDecoration.State.FALSE; case 2 -> TextDecoration.State.TRUE;
            default -> throw new IllegalArgumentException("Invalid sign decoration.");
        });
        int count=in.readUnsignedByte();
        if (count>MAX_CHILDREN) throw new IllegalArgumentException("Too many sign components.");
        for (int i=0;i<count;i++) literal.append(readRich(in,depth+1));
        return checked(literal.build(),depth);
    }

    static byte[] encode(SignData sign) {
        try (var bytes=new ByteArrayOutputStream(); var out=new DataOutputStream(bytes)) {
            boolean rich=java.util.stream.Stream.concat(sign.front().lines().stream(),sign.back().lines().stream())
                .map(line -> checked(line,0)).anyMatch(line -> !line.style().isEmpty() || !line.children().isEmpty());
            out.writeLong(rich ? SIGN_V2 : SIGN_V1);
            for (Face face:List.of(sign.front(),sign.back())) {
                out.writeUTF(face.dye().name());
                out.writeBoolean(face.glow());
                for (Component line:face.lines()) {
                    if (rich) writeRich(out,line,0);
                    else out.writeUTF(checked(line,0).content());
                }
            }
            out.writeBoolean(sign.wax());
            if (out.size()>MAX_SIGN_BYTES) throw new IllegalArgumentException("Oversized sign snapshot.");
            return bytes.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalArgumentException("Could not encode sign state.",impossible);
        }
    }

    public static boolean isSign(byte[] data) {
        if (data==null || data.length<8 || data.length>MAX_SIGN_BYTES) return false;
        long version=java.nio.ByteBuffer.wrap(data).getLong();
        return version==SIGN_V1 || version==SIGN_V2;
    }

    static SignData decode(byte[] data) {
        if (!isSign(data)) throw new IllegalArgumentException("Unknown sign snapshot format.");
        try (var in=new DataInputStream(new ByteArrayInputStream(data))) {
            boolean rich=in.readLong()==SIGN_V2;
            var front=readFace(in,rich);
            var back=readFace(in,rich);
            boolean wax=in.readBoolean();
            if (in.read()!=-1) throw new IllegalArgumentException("Unexpected trailing sign state.");
            return new SignData(front,back,wax);
        } catch (IOException failure) {
            throw new IllegalArgumentException("Invalid sign snapshot.",failure);
        }
    }

    private static Face readFace(DataInputStream in,boolean rich) throws IOException {
        var dye=DyeColor.valueOf(in.readUTF());
        boolean glow=in.readBoolean();
        var lines=new ArrayList<Component>(4);
        for (int i=0;i<4;i++) lines.add(rich ? readRich(in,0) : checked(Component.text(in.readUTF()),0));
        return new Face(lines,dye,glow);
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
        for (int line=0;line<4;line++) target.line(line,face.lines().get(line));
    }
}

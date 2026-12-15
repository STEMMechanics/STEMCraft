package dev.stemcraft.integration.worldedit;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.DyeColor;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorldEditTileSnapshotTest {
    private static final List<String> FRONT=List.of("Welcome","Two","Three","Four");
    private static final List<String> BACK=List.of("","Back","汉字","");

    @Test void plainSignRoundTripRetainsBothFacesDyeGlowAndWax() {
        var data=new WorldEditTileSnapshot.SignData(new WorldEditTileSnapshot.Face(FRONT.stream().<Component>map(Component::text).toList(),DyeColor.BLUE,true),
            new WorldEditTileSnapshot.Face(BACK.stream().<Component>map(Component::text).toList(),DyeColor.ORANGE,false),true);
        var bytes=WorldEditTileSnapshot.encode(data);
        assertTrue(WorldEditTileSnapshot.isSign(bytes));
        assertEquals(data,WorldEditTileSnapshot.decode(bytes));
        assertThrows(IllegalArgumentException.class, () -> WorldEditTileSnapshot.decode(Arrays.copyOf(bytes,bytes.length+1)));
        assertFalse(WorldEditTileSnapshot.isSign(new byte[24]));
    }

    @Test void exactPlainSignRestorationUsesSnapshotNoPhysics() {
        var sign=plainSign();
        var before=WorldEditTileSnapshot.signState(sign).orElseThrow();
        var front=sign.getSide(Side.FRONT);
        when(front.lines()).thenReturn(List.of(Component.text("changed"),Component.empty(),Component.empty(),Component.empty()));
        assertFalse(Arrays.equals(before,WorldEditTileSnapshot.signState(sign).orElseThrow()));
        WorldEditTileSnapshot.restoreSign(sign,before);
        verify(front).line(0,Component.text(FRONT.getFirst()));
        verify(front).setColor(DyeColor.BLUE);
        verify(front).setGlowingText(true);
        verify(sign.getSide(Side.BACK)).line(2,Component.text("汉字"));
        verify(sign).setWaxed(true);
        verify(sign).update(false,false);
    }

    @Test void activeEditorsAndInteractiveTextFailClosedInsteadOfFlattening() {
        var sign=plainSign();
        var before=WorldEditTileSnapshot.signState(sign).orElseThrow();
        when(sign.getAllowedEditorUniqueId()).thenReturn(UUID.randomUUID());
        assertTrue(WorldEditTileSnapshot.signState(sign).isEmpty());
        assertThrows(IllegalStateException.class, () -> WorldEditTileSnapshot.restoreSign(sign,before));
        when(sign.getAllowedEditorUniqueId()).thenReturn(null);
        when(sign.getSide(Side.FRONT).lines()).thenReturn(List.of(Component.text("click",NamedTextColor.RED).clickEvent(net.kyori.adventure.text.event.ClickEvent.runCommand("/unsupported")),
            Component.empty(),Component.empty(),Component.empty()));
        assertTrue(WorldEditTileSnapshot.signState(sign).isEmpty());
        verify(sign,never()).update(anyBoolean(),anyBoolean());
    }

    @Test void styledLiteralRetainsChildrenColorAndExplicitDecorations() {
        var sign=plainSign();
        Component styled=Component.text("parent",NamedTextColor.RED)
            .append(Component.text("child",net.kyori.adventure.text.format.TextColor.color(0x123456))
                .decoration(net.kyori.adventure.text.format.TextDecoration.BOLD,false));
        when(sign.getSide(Side.FRONT).lines()).thenReturn(List.of(styled,Component.empty(),Component.empty(),Component.empty()));
        byte[] snapshot=WorldEditTileSnapshot.signState(sign).orElseThrow();
        assertEquals(styled,WorldEditTileSnapshot.decode(snapshot).front().lines().getFirst());
        assertEquals((byte)2,snapshot[7]);
        WorldEditTileSnapshot.restoreSign(sign,snapshot);
        verify(sign.getSide(Side.FRONT)).line(0,styled);
    }

    private static Sign plainSign() {
        var sign=mock(Sign.class);
        var pdc=mock(PersistentDataContainer.class);
        var front=mock(SignSide.class);
        var back=mock(SignSide.class);
        when(sign.getPersistentDataContainer()).thenReturn(pdc);
        when(pdc.isEmpty()).thenReturn(true);
        when(sign.getSide(Side.FRONT)).thenReturn(front);
        when(sign.getSide(Side.BACK)).thenReturn(back);
        when(front.lines()).thenReturn(FRONT.stream().map(line -> (Component)Component.text(line)).toList());
        when(back.lines()).thenReturn(BACK.stream().map(line -> (Component)Component.text(line)).toList());
        when(front.getColor()).thenReturn(DyeColor.BLUE);
        when(back.getColor()).thenReturn(DyeColor.ORANGE);
        when(front.isGlowingText()).thenReturn(true);
        when(sign.isWaxed()).thenReturn(true);
        when(sign.update(false,false)).thenReturn(true);
        return sign;
    }
}

package dev.stemcraft.service.world.journal;

import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalPlayerTransfer.Side;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Cell;

/**
 * A sequence of observed slot movements, never a capability to debit an inventory.
 * Paper does not report every in-place mutation between two separately witnessed events.
 */
final class JournalPickupTrail {
    static final String ACTION="pickup-slot-transfer";
    private record Position(UUID world,UUID player,Cell chest) {}
    record Trace(UUID origin,int slot,String contents,long until,long previous) {}
    private final Map<Position,Trace> traces=new HashMap<>();

    void received(Player player,UUID origin,int slot,long now) {
        var pos=new Position(player.getWorld().getUID(),player.getUniqueId(),null);
        traces.remove(pos);
        traces.values().removeIf(t->t.until()<now);
        if (slot<0 || slot>=36 || traces.size()>=64) return;
        try {
            traces.put(pos,new Trace(origin,slot,JournalPlayerTransfer.encode(player.getInventory().getStorageContents()),now+120_000,0));
        } catch (IllegalArgumentException oversized) {
            // The pickup itself can still be audited.
        }
    }

    // Consume the prior observation at click time. A failed or superseded transfer breaks the chain.
    Trace take(JournalPlayerTransfer.Pending start) {
        var cell=start.cell();
        var person=traces.remove(new Position(cell.world(),start.session().getUniqueId(),null));
        var chest=traces.remove(new Position(cell.world(),null,cell));
        if (start.companion()!=null) touched(start.companion().cell());
        return switch (start.source()) {
            case PLAYER -> person;
            case CHEST -> chest;
            default -> null;
        };
    }

    void slotChanged(Player player) {
        var key=new Position(player.getWorld().getUID(),player.getUniqueId(),null);
        var trace=traces.get(key);
        if (trace==null) return;
        try {
            if (!trace.contents().equals(JournalPlayerTransfer.encode(player.getInventory().getStorageContents())))
                traces.remove(key);
        } catch (IllegalArgumentException oversized) { traces.remove(key); }
    }

    void touched(Cell cell) { traces.remove(new Position(cell.world(),null,cell)); }

    JournalEntityAudit.Entry transfer(Trace trace,Player player,long operation,JournalPlayerTransfer.Transfer move,long now) {
        var cell=move.cell();
        var person=new Position(cell.world(),move.player(),null);
        var chest=new Position(cell.world(),null,cell);
        boolean deposit=move.source()==Side.PLAYER;
        var to=deposit?chest:person;

        if (trace==null || traces.containsKey(to) || traces.size()>=64 || !deposit && move.source()!=Side.CHEST || trace.until()<now
            || trace.slot()!=move.sourceSlot() || !move.player().equals(player.getUniqueId())
            || !trace.contents().equals(deposit?move.before().playerStorage():move.before().chestStorage())) return null;
        int sourceSize=deposit?36:27, targetSize=deposit?27:36;
        var source=JournalPlayerTransfer.decode(trace.contents(),sourceSize)[trace.slot()];
        var leftover=JournalPlayerTransfer.decode(deposit?move.after().playerStorage():move.after().chestStorage(),sourceSize)[trace.slot()];
        if (source==null || source.getType().isAir() || leftover!=null && !leftover.getType().isAir()) return null;
        var before=deposit?move.before().chestStorage():move.before().playerStorage();
        var after=deposit?move.after().chestStorage():move.after().playerStorage();
        int target=destination(JournalPlayerTransfer.decode(before,targetSize),JournalPlayerTransfer.decode(after,targetSize));
        if (target<0) return null;
        traces.put(to,new Trace(trace.origin(),target,after,trace.until(),operation));
        String detail="Transfer #"+operation+" "+(deposit?"player":"chest")+" slot "+trace.slot()+" to "
            +(deposit?"chest":"player")+" slot "+target+" ("+source.getAmount()+" "+source.getType().getKey()+")"
            +(trace.previous()==0?" after pickup":" after #"+trace.previous())+". Slot history only. Ownership unproved.";
        return new JournalEntityAudit.Entry(0,cell.world(),now,cell.x(),cell.y(),cell.z(),trace.origin(),
            "minecraft:item",ACTION,detail,player.getName(),move.player(),player.getGameMode().name());
    }

    // Called only after the paired transaction has proved conservation and the item family.
    static int destination(ItemStack[] before,ItemStack[] after) {
        if (before.length!=after.length) return -1;
        int slot=-1;
        for (int i=0;i<before.length;i++) {
            if (Objects.equals(before[i],after[i])) continue;
            if (slot!=-1) return -1;
            slot=i;
        }
        return slot;
    }

    void quit(UUID id) { traces.keySet().removeIf(k->id.equals(k.player())); }
    void clearWorld(UUID world) { traces.keySet().removeIf(k->world.equals(k.world())); }
    void clear() { traces.clear(); }
}

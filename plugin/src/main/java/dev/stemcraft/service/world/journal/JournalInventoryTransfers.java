package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.InventoryView;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Cell;

final class JournalInventoryTransfers {
    private static final int MAX_CANDIDATES=64;
    private static final long LIFETIME_MS=300_000;
    private final STEMCraftAPI api;
    private final JournalStore store;
    private static final long CURSOR_CLOSE_WINDOW=5_000;
    private final Map<UUID,JournalPlayerTransfer.Pending> pending=new HashMap<>();
    private final Map<UUID,CursorWitness> cursor=new HashMap<>();
    private final Map<Long,Verified> verified=new HashMap<>();

    record CursorWitness(JournalPlayerTransfer.Pending start,InventoryView view,long expires,
                         BooleanSupplier healthy,Runnable flush,boolean closing,JournalPlayerTransfer.DragProof dragProof) {
        CursorWitness(JournalPlayerTransfer.Pending start,InventoryView view,long expires,
                      BooleanSupplier healthy,Runnable flush,boolean closing) {
            this(start,view,expires,healthy,flush,closing,null);
        }
    }

    record Verified(long operation,long expires,Player session,JournalPlayerTransfer.Transfer material) {}

    JournalInventoryTransfers(STEMCraftAPI api,JournalStore store) {
        this.api=api;
        this.store=store;
    }

    /** Preserve only the proven witness for this one immediately following stock collection click. */
    CursorWitness beforeCollection(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || event.isCancelled()
            || event.getAction()!=InventoryAction.COLLECT_TO_CURSOR || event.getClick()!=ClickType.DOUBLE_CLICK
            || event.getRawSlot()<0 || event.getRawSlot()>=27
            || event.getClickedInventory()!=event.getView().getTopInventory()) return null;
        var witness=cursor.get(player.getUniqueId());
        if (witness==null || witness.start().source()!=JournalPlayerTransfer.Side.CURSOR_CLOSE
            || witness.closing() || witness.view()!=event.getView() || witness.expires()<System.currentTimeMillis()
            || !witness.healthy().getAsBoolean()) return null;
        try {
            return JournalPlayerTransfer.verifyCursorAtClose(witness.start()) ? witness : null;
        } catch (RuntimeException unsafe) { return null; }
    }

    void click(InventoryClickEvent event,boolean isolated,BooleanSupplier healthy,Runnable flush,CursorWitness collection) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        playerChanged(player.getUniqueId());
        cursor.values().removeIf(witness -> witness.expires()<System.currentTimeMillis());
        if (collection!=null && healthy.getAsBoolean() && pending.size()+cursor.size()<MAX_CANDIDATES) {
            cursor.put(player.getUniqueId(),new CursorWitness(JournalPlayerTransfer.collecting(collection.start()),
                collection.view(),collection.expires(),healthy,flush,false));
            return;
        }
        if (!isolated || !healthy.getAsBoolean() || pending.size()+cursor.size()>=MAX_CANDIDATES) return;
        try {
            JournalPlayerTransfer.begin(event).ifPresent(start -> {
                if (start.source()==JournalPlayerTransfer.Side.CURSOR_CLOSE || start.source()==JournalPlayerTransfer.Side.DRAG_DEPOSIT)
                    cursor.put(player.getUniqueId(),new CursorWitness(start,event.getView(),
                        System.currentTimeMillis()+CURSOR_CLOSE_WINDOW,healthy,flush,false));
                else stage(start,healthy,flush);
            });
        } catch (IllegalArgumentException ignored) {
            // Oversize inventory stays in ordinary audit history without an apply capability.
        }
    }

    private void stage(JournalPlayerTransfer.Pending start,BooleanSupplier healthy,Runnable flush) {
        var key=start.session().getUniqueId();
        pending.put(key,start);
        api.tasks().runLater(1,() -> {
            if (pending.get(key)!=start) return;
            pending.remove(key);
            if (!healthy.getAsBoolean()) return;
            flush.run();
            if (!healthy.getAsBoolean()) return;
            try {
                JournalPlayerTransfer.finish(start).ifPresent(transfer -> accept(start.session(),transfer));
            } catch (RuntimeException error) {
                api.messages().warn("Inventory transfer could not be verified; no rollback capability was issued.",error);
            }
        });
    }

    CursorWitness beforeDrag(InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || event.isCancelled()) return null;
        var open=cursor.get(player.getUniqueId());
        if (open==null || open.start().source()!=JournalPlayerTransfer.Side.DRAG_DEPOSIT
            || open.dragProof()!=null || open.closing() || event.getView()!=open.view()
            || open.expires()<System.currentTimeMillis() || !open.healthy().getAsBoolean()) return null;
        try {
            return JournalPlayerTransfer.planDrag(open.start(),event)
                .map(proof -> new CursorWitness(open.start(),open.view(),open.expires(),open.healthy(),open.flush(),false,proof))
                .orElse(null);
        } catch (RuntimeException unsafe) { return null; }
    }

    void retainDrag(Player player,CursorWitness proof) {
        if (proof!=null && proof.healthy().getAsBoolean() && pending.size()+cursor.size()<MAX_CANDIDATES)
            cursor.put(player.getUniqueId(),proof);
    }

    void close(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        var id=player.getUniqueId();
        var open=cursor.remove(id);
        if (open==null || open.closing() || open.expires()<System.currentTimeMillis()
            || event.getReason()!=InventoryCloseEvent.Reason.PLAYER
            || open.view()!=event.getView() || !open.healthy().getAsBoolean()) return;
        try {
            boolean verified=open.start().source()==JournalPlayerTransfer.Side.DRAG_DEPOSIT
                ? JournalPlayerTransfer.verifyDragAtClose(open.start(),open.dragProof())
                : JournalPlayerTransfer.verifyCursorAtClose(open.start());
            if (!verified) return;
            var closing=new CursorWitness(open.start(),open.view(),open.expires(),open.healthy(),open.flush(),true,open.dragProof());
            cursor.put(id,closing);
            api.tasks().runLater(1,() -> {
                if (cursor.get(id)!=closing) return;
                cursor.remove(id);
                if (!closing.healthy().getAsBoolean()) return;
                closing.flush().run();
                if (!closing.healthy().getAsBoolean()) return;
                try {
                    settledCursor(closing).ifPresent(transfer -> accept(player,transfer));
                } catch (RuntimeException error) {
                    api.messages().warn("Closed-cursor transfer could not be verified; no rollback capability was issued.",error);
                }
            });
        } catch (RuntimeException error) {
            api.messages().warn("Cursor close was not verified; no rollback capability was issued.",error);
        }
    }

    private static java.util.Optional<JournalPlayerTransfer.Transfer> settledCursor(CursorWitness closing) {
        var finalTransfer=JournalPlayerTransfer.finishCursor(closing.start());
        return closing.dragProof()==null ? finalTransfer
            : finalTransfer.filter(move -> move.after().chestStorage().equals(closing.dragProof().chestStorage()));
    }

    // Keep the live witness in this JVM only; the persistent row is lookup data after restart.
    long accept(Player session,JournalPlayerTransfer.Transfer material) {
        long now=System.currentTimeMillis();
        long operation=store.appendPlayerTransfer(now,session.getName(),session.getGameMode().name(),material);
        verified.values().removeIf(e -> e.expires()<now);
        if (verified.size()<MAX_CANDIDATES) verified.put(operation,new Verified(operation,now+LIFETIME_MS,session,material));
        return operation;
    }

    void playerChanged(UUID id) {
        pending.remove(id);
        cursor.remove(id);
        verified.values().removeIf(e -> e.material().player().equals(id));
    }

    void slotChanged(Player player) {
        // The original click's slot notification may be delayed. Only its exact final storage
        // is acceptable. A new click/drop/etc revokes immediately, even if contents return to the same value.
        try {
            var id=player.getUniqueId();
            var witness=cursor.get(id);
            if (witness!=null) {
                boolean unchanged=witness.closing() ? settledCursor(witness).isPresent()
                    : witness.start().source()==JournalPlayerTransfer.Side.DRAG_DEPOSIT
                        ? JournalPlayerTransfer.dragPickedStorageMatches(witness.start())
                        : JournalPlayerTransfer.cursorStorageUnchanged(witness.start());
                if (!unchanged) cursor.remove(id);
            }
            verified.values().removeIf(e -> e.material().player().equals(id)
                && !JournalPlayerTransfer.playerStorageMatches(e.material(),player));
        } catch (RuntimeException unsafe) {
            playerChanged(player.getUniqueId());
        }
    }

    void blockTouched(Cell cell) {
        pending.values().removeIf(e -> e.touches(cell));
        cursor.values().removeIf(e -> e.start().touches(cell));
        verified.values().removeIf(e -> e.material().touches(cell));
    }

    void clear(World world) {
        pending.values().removeIf(e -> e.cell().world().equals(world.getUID()));
        cursor.values().removeIf(e -> e.start().cell().world().equals(world.getUID()));
        verified.values().removeIf(e -> e.material().cell().world().equals(world.getUID()));
    }

    void clear() { pending.clear(); cursor.clear(); verified.clear(); }

    Verified verify(World world,long id) {
        Verified link=verified.get(id);
        if (link==null || link.expires()<System.currentTimeMillis()
            || !link.material().cell().world().equals(world.getUID())
            || !link.material().equals(store.playerTransfer(world.getUID(),id))
            || !JournalPlayerTransfer.matchesLive(link.material(),link.session()))
            throw new IllegalArgumentException("That transfer is not current. Keep the same player online, close their chest, and use a recent verified operation.");
        for (var half:link.material().physicalChests()) {
            var cell=half.cell();
            if (!store.find(new JournalStore.Filter(cell.world(),null,null,null,null,cell.x(),cell.y(),cell.z()),id,1).isEmpty())
                throw new IllegalArgumentException("The chest has newer audit activity. This transfer cannot be safely reversed.");
        }
        return link;
    }

    void apply(World world,Verified checked,String operator,UUID operatorId,String operatorMode) {
        if (!checked.equals(verify(world,checked.operation()))
            || api.worlds().changes(world).isRecording())
            throw new IllegalArgumentException("The journal changed or a legacy world recording is active.");
        verified.remove(checked.operation());
        var move=checked.material();
        try {
            JournalPlayerTransfer.apply(move,checked.session(),new JournalPlayerSettlement(api,store,world,checked.session(),operator,
                operatorId,operatorMode,(connection,intent,transfer)->{
                store.append(connection,world.getUID(),System.currentTimeMillis(),operator,operatorId,operatorMode,
                    "player-container-rollback",JournalStore.playerTransferChanges(transfer,true));
            }));
        } finally {
            playerChanged(move.player());
            move.physicalChests().forEach(half -> blockTouched(half.cell()));
        }
    }
}

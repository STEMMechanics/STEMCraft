package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.World;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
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
    private static final long REJOIN_WINDOW=60_000;
    private static final NamespacedKey HANDOFF_KEY=new NamespacedKey("stemcraft","journal_inventory_handoff");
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
    private record Suspended(long operation,long expires,JournalPlayerTransfer.Transfer material) {}
    private final JournalPlayerHandoffs<Suspended> handoffs=new JournalPlayerHandoffs<>(MAX_CANDIDATES);

    private final JournalPickupTrail trail;
    private final JournalEntityAudit audit;

    JournalInventoryTransfers(STEMCraftAPI api,JournalStore store,JournalPickupTrail trail,JournalEntityAudit audit) {
        this.trail=trail;
        this.audit=audit;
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

    void click(InventoryClickEvent event,boolean isolated,BooleanSupplier healthy,Runnable flush,CursorWitness collection,CursorWitness placement) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        playerChanged(player.getUniqueId());
        cursor.values().removeIf(witness -> witness.expires()<System.currentTimeMillis());
        if (placement!=null && healthy.getAsBoolean() && pending.size()+cursor.size()<MAX_CANDIDATES) {
            cursor.put(player.getUniqueId(),placement);
            return;
        }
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
        var trace=trail.take(start);
        pending.put(key,start);
        api.tasks().runLater(1,() -> {
            if (pending.get(key)!=start) return;
            pending.remove(key);
            if (!healthy.getAsBoolean()) return;
            flush.run();
            if (!healthy.getAsBoolean()) return;
            try {
                JournalPlayerTransfer.finish(start).ifPresent(transfer -> {
                    long operation=accept(start.session(),transfer);
                    if (trace!=null) audit.enqueue(trail.transfer(trace,start.session(),operation,transfer,System.currentTimeMillis()));
                });
            } catch (RuntimeException error) {
                api.messages().warn("Inventory transfer could not be verified; no rollback capability was issued.",error);
            }
        });
    }

    CursorWitness beforePlacement(Player player,InventoryClickEvent event) {
        var open=cursor.get(player.getUniqueId());
        if (open==null || open.start().source()!=JournalPlayerTransfer.Side.DRAG_DEPOSIT
            || open.dragProof()!=null || open.closing() || event.getView()!=open.view()
            || open.expires()<System.currentTimeMillis() || !open.healthy().getAsBoolean()) return null;
        try {
            return JournalPlayerTransfer.planPlacement(open.start(),event)
                .map(proof -> new CursorWitness(open.start(),open.view(),open.expires(),open.healthy(),open.flush(),false,proof))
                .orElse(null);
        } catch (RuntimeException unsafe) { return null; }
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

    void quit(Player player,boolean eligible) {
        var account=player.getUniqueId();
        Verified exact=null;
        try {
            if (eligible && Bukkit.getOnlineMode() && Bukkit.isPrimaryThread()
                && !pending.containsKey(account) && !cursor.containsKey(account)) {
                var active=verified.values().stream().filter(link -> link.session()==player).toList();
                if (active.size()==1) exact=verify(player.getWorld(),active.getFirst().operation());
            }
        } catch (RuntimeException unavailable) {
            // Preserve ordinary quit semantics, without attempting to reconstruct custody.
        } finally {
            playerChanged(account);
        }
        if (exact==null) return;
        long now=System.currentTimeMillis(),expires=Math.min(exact.expires(),now+REJOIN_WINDOW);
        var permit=new Suspended(exact.operation(),expires,exact.material());
        UUID nonce=handoffs.offer(account,permit,now,expires);
        if (nonce==null) return;
        try {
            // Write only plugin data to an online player, through Paper's own native player save.
            // An older file with identical items lacks this fresh marker and is not usable.
            player.getPersistentDataContainer().set(HANDOFF_KEY,PersistentDataType.STRING,nonce.toString());
            player.saveData();
            if (JournalPlayerTransfer.matchesLive(permit.material(),player)) return;
        } catch (RuntimeException unavailable) {
            // Missing or interrupted save cannot produce valid rejoin evidence.
        }
        handoffs.revoke(account);
        player.getPersistentDataContainer().remove(HANDOFF_KEY);
    }

    void preLogin(AsyncPlayerPreLoginEvent event) {
        UUID account=event.getUniqueId();
        boolean allowed=false;
        try {
            // The mutable event profile is not an authentication fact. Paper retains the
            // connection's own authenticated profile separately from that presented profile.
            var connection=event.getConnection();
            var authenticated=connection==null ? null : connection.getAuthenticatedProfile();
            allowed=authenticated!=null && account.equals(authenticated.getId()) && connection.isConnected()
                && !event.isTransferred() && event.getLoginResult()==AsyncPlayerPreLoginEvent.Result.ALLOWED;
        } catch (RuntimeException unavailable) {
            // Missing native connection authentication cannot resume custody.
        }
        handoffs.preLogin(account,allowed,System.currentTimeMillis());
    }

    void join(Player player,boolean healthy) {
        var account=player.getUniqueId();
        var data=player.getPersistentDataContainer();
        String nonce=null;
        try {
            nonce=data.get(HANDOFF_KEY,PersistentDataType.STRING);
        } catch (IllegalArgumentException malformed) {
            handoffs.revoke(account);
        } finally {
            data.remove(HANDOFF_KEY);
        }
        long now=System.currentTimeMillis();
        var suspended=handoffs.join(account,nonce,now);
        if (suspended==null || !healthy || !Bukkit.getOnlineMode() || !Bukkit.isPrimaryThread()) return;
        try {
            var material=suspended.material();
            if (!material.cell().world().equals(player.getWorld().getUID())
                || !material.equals(store.playerTransfer(player.getWorld().getUID(),suspended.operation()))
                || !JournalPlayerTransfer.matchesLive(material,player) || newerChestActivity(material,suspended.operation())) return;
            verified.values().removeIf(entry -> entry.expires()<now);
            if (verified.size()<MAX_CANDIDATES)
                verified.put(suspended.operation(),new Verified(suspended.operation(),suspended.expires(),player,material));
        } catch (RuntimeException unavailable) {
            // No exact online loaded proof: keep only the original lookup entry.
        }
    }

    void playerChanged(UUID id) {
        handoffs.revoke(id);
        pending.remove(id);
        cursor.remove(id);
        verified.values().removeIf(e -> e.material().player().equals(id));
    }

    void slotChanged(Player player) {
        trail.slotChanged(player);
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
        trail.touched(cell);
        inventoryClicked(cell);
    }

    void inventoryClicked(Cell cell) {
        handoffs.revokeIf(e -> e.material().touches(cell));
        pending.values().removeIf(e -> e.touches(cell));
        cursor.values().removeIf(e -> e.start().touches(cell));
        verified.values().removeIf(e -> e.material().touches(cell));
    }

    void clear(World world) {
        handoffs.revokeIf(e -> e.material().cell().world().equals(world.getUID()));
        pending.values().removeIf(e -> e.cell().world().equals(world.getUID()));
        cursor.values().removeIf(e -> e.start().cell().world().equals(world.getUID()));
        verified.values().removeIf(e -> e.material().cell().world().equals(world.getUID()));
    }

    void clear() { pending.clear(); cursor.clear(); verified.clear(); handoffs.clear(); }

    Verified verify(World world,long id) {
        Verified link=verified.get(id);
        if (link==null || link.expires()<System.currentTimeMillis()
            || !link.material().cell().world().equals(world.getUID())
            || !link.material().equals(store.playerTransfer(world.getUID(),id))
            || !JournalPlayerTransfer.matchesLive(link.material(),link.session()))
            throw new IllegalArgumentException("That transfer is not current. Keep the same player online, close the container, and use a recent verified operation.");
        if (newerChestActivity(link.material(),id))
            throw new IllegalArgumentException("The container has newer audit activity. This transfer cannot be safely reversed.");
        return link;
    }

    private boolean newerChestActivity(JournalPlayerTransfer.Transfer material,long operation) {
        for (var half:material.physicalChests()) {
            var cell=half.cell();
            if (!store.find(new JournalStore.Filter(cell.world(),null,null,null,null,cell.x(),cell.y(),cell.z()),operation,1).isEmpty())
                return true;
        }
        return false;
    }

    void apply(World world,Verified checked,String operator,UUID operatorId,String operatorMode) {
        var current=verify(world,checked.operation());
        if (checked.session()!=current.session() || !checked.equals(current)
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

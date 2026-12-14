package dev.stemcraft.service.world.journal;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.Cell;

/** A player endpoint is separate from the block position; never invent a world cell for a player. */
final class JournalPlayerTransfer {
    private static final int MAX_SNAPSHOT = 128*1024;

    enum Side { PLAYER, CHEST, HOTBAR_SWAP }

    /** Storage only; never writes cursor, equipment, offhand, or the full player file. */
    record Snapshot(String playerStorage, String chestStorage) {}

    record Pending(Player session, Cell cell, String chestData, Side source, int sourceSlot, Snapshot before) {}

    record Transfer(UUID player, Cell cell, String chestData, Side source, int sourceSlot, Snapshot before, Snapshot after) {}

    interface DurableIntent {
        /** Persist BOTH endpoints and exact expected/replacement snapshots; reject unresolved world intents. */
        void prepare(UUID intent, Transfer transfer);
        void finish(UUID intent, Transfer transfer);
    }

    private JournalPlayerTransfer() {}

    static Optional<Pending> begin(InventoryClickEvent event) {
        boolean shift=event.getAction()==InventoryAction.MOVE_TO_OTHER_INVENTORY && event.isShiftClick();
        boolean swap=event.getAction()==InventoryAction.HOTBAR_SWAP && event.getClick()==ClickType.NUMBER_KEY;
        if (!Bukkit.isPrimaryThread() || event.isCancelled() || (!shift && !swap)
            || !(event.getWhoClicked() instanceof Player player)
            || player.getGameMode()!=GameMode.SURVIVAL || !empty(event.getCursor())
            || !(event.getView().getTopInventory().getHolder() instanceof Chest holder)) return Optional.empty();
        var block=holder.getBlock();
        if (block.getWorld()!=player.getWorld() || !(block.getState() instanceof Chest chest)
            || !JournalEmptyChest.ordinary(chest) || !onlyViewer(chest,player)) return Optional.empty();
        Side source;
        int index=event.getSlot();
        if (swap) {
            int hotbar=event.getHotbarButton();
            if (event.getClickedInventory()!=event.getView().getTopInventory() || index<0 || index>=27
                || hotbar<0 || hotbar>=9 || empty(player.getInventory().getItem(hotbar))
                || empty(event.getCurrentItem())) return Optional.empty();
            source=Side.HOTBAR_SWAP;
            // Both slots are encoded into the existing typed operation's slot field.
            index=index*9+hotbar;
        } else {
            source=event.getClickedInventory() instanceof PlayerInventory ? Side.PLAYER
                : event.getClickedInventory()==event.getView().getTopInventory() ? Side.CHEST : null;
            if (source==null || index<0 || index>=(source==Side.PLAYER ? 36 : 27) || empty(event.getCurrentItem())) return Optional.empty();
        }
        var pos=new Cell(block.getWorld().getUID(),block.getX(),block.getY(),block.getZ());
        return Optional.of(new Pending(player,pos,block.getBlockData().getAsString(),source,index,snapshot(player,chest)));
    }

    /** Close of the same server tick: the caller must reject overlapping observations at either endpoint. */
    static Optional<Transfer> finish(Pending pending) {
        if (!Bukkit.isPrimaryThread() || !sameSession(pending.session())) return Optional.empty();
        var chest=chest(pending.session().getWorld(),pending.cell(),pending.chestData());
        if (chest==null || !onlyViewer(chest,pending.session()) || !empty(pending.session().getItemOnCursor())) return Optional.empty();
        var after=snapshot(pending.session(),chest);
        if (!validMovement(pending.before(),after,pending.source(),pending.sourceSlot())) return Optional.empty();
        return Optional.of(new Transfer(pending.session().getUniqueId(),pending.cell(),pending.chestData(),
            pending.source(),pending.sourceSlot(),pending.before(),after));
    }

    /** The caller must additionally prove this is the latest known edit at BOTH endpoints. */
    static boolean matchesLive(Transfer transfer,Player originalSession) {
        if (!Bukkit.isPrimaryThread() || !sameSession(originalSession)
            || !transfer.player().equals(originalSession.getUniqueId())
            || originalSession.getGameMode()!=GameMode.SURVIVAL || !empty(originalSession.getItemOnCursor())) return false;
        Chest chest=chest(originalSession.getWorld(),transfer.cell(),transfer.chestData());
        return chest!=null && chest.getInventory().getViewers().isEmpty()
            && originalSession.getOpenInventory().getTopInventory().getType()==org.bukkit.event.inventory.InventoryType.CRAFTING
            && transfer.after().equals(snapshot(originalSession,chest))
            && validMovement(transfer.before(),transfer.after(),transfer.source(),transfer.sourceSlot());
    }

    static void apply(Transfer transfer,Player originalSession,DurableIntent durable) {
        if (Bukkit.isTickingWorlds() || !matchesLive(transfer,originalSession))
            throw new IllegalStateException("The player, chest or inventory contents changed.");
        var id=UUID.randomUUID();
        durable.prepare(id,transfer);
        try {
            if (!matchesLive(transfer,originalSession)) throw new IllegalStateException("Transfer changed before write.");
            Chest chest=Objects.requireNonNull(chest(originalSession.getWorld(),transfer.cell(),transfer.chestData()));
            if (transfer.source()==Side.HOTBAR_SWAP) {
                restoreSwap(transfer,originalSession,chest);
                durable.finish(id,transfer);
                return;
            }
            Side debit=transfer.source()==Side.PLAYER ? Side.CHEST : Side.PLAYER;
            write(debit,transfer.before(),originalSession,chest);
            Snapshot afterDebit=debit==Side.PLAYER
                ? new Snapshot(transfer.before().playerStorage(),transfer.after().chestStorage())
                : new Snapshot(transfer.after().playerStorage(),transfer.before().chestStorage());
            if (!afterDebit.equals(snapshot(originalSession,chest)))
                throw new IllegalStateException("Transfer debit did not settle.");
            write(transfer.source(),transfer.before(),originalSession,chest);
            if (!transfer.before().equals(snapshot(originalSession,chest)))
                throw new IllegalStateException("Transfer did not settle.");
            durable.finish(id,transfer);
        } catch (RuntimeException failure) {
            throw new JournalRollbackExecutor.InterruptedRollback(id,failure);
        }
    }

    private static void restoreSwap(Transfer transfer,Player player,Chest chest) {
        int hotbar=transfer.sourceSlot()%9,container=transfer.sourceSlot()/9;
        ItemStack[] p=decode(transfer.after().playerStorage(),36);
        ItemStack[] c=decode(transfer.after().chestStorage(),27);
        // Do not give one of the items back until BOTH currently present copies are gone.
        p[hotbar]=null;
        player.getInventory().setItem(hotbar,null);
        requireSwapStage(player,chest,p,c);
        c[container]=null;
        chest.getBlockInventory().setItem(container,null);
        requireSwapStage(player,chest,p,c);
        p[hotbar]=decode(transfer.before().playerStorage(),36)[hotbar];
        player.getInventory().setItem(hotbar,p[hotbar]);
        requireSwapStage(player,chest,p,c);
        c[container]=decode(transfer.before().chestStorage(),27)[container];
        chest.getBlockInventory().setItem(container,c[container]);
        requireSwapStage(player,chest,p,c);
    }

    private static void requireSwapStage(Player player,Chest chest,ItemStack[] p,ItemStack[] c) {
        if (!new Snapshot(encode(p),encode(c)).equals(snapshot(player,chest)))
            throw new IllegalStateException("The expected hotbar swap state did not settle.");
    }

    private static void write(Side side,Snapshot state,Player player,Chest chest) {
        if (side==Side.PLAYER) player.getInventory().setStorageContents(decode(state.playerStorage(),36));
        else chest.getBlockInventory().setContents(decode(state.chestStorage(),27));
    }

    private static boolean onlyViewer(Chest chest,Player player) {
        return chest.getInventory().getViewers().equals(List.of(player));
    }

    private static boolean sameSession(Player player) {
        return player!=null && player.isOnline() && Bukkit.getPlayer(player.getUniqueId())==player;
    }

    private static Chest chest(World world,Cell cell,String blockData) {
        if (!world.getUID().equals(cell.world()) || cell.y()<world.getMinHeight() || cell.y()>=world.getMaxHeight()
            || !world.isChunkLoaded(cell.x()>>4,cell.z()>>4)) return null;
        Block block=world.getBlockAt(cell.x(),cell.y(),cell.z());
        if (!block.getBlockData().getAsString().equals(blockData) || !(block.getState() instanceof Chest chest)
            || !JournalEmptyChest.ordinary(chest)) return null;
        return chest;
    }

    static boolean playerStorageMatches(Transfer transfer,Player player) {
        return sameSession(player) && transfer.player().equals(player.getUniqueId())
            && transfer.after().playerStorage().equals(encode(player.getInventory().getStorageContents()));
    }

    private static Snapshot snapshot(Player player,Chest chest) {
        return new Snapshot(encode(player.getInventory().getStorageContents()),encode(chest.getBlockInventory().getContents()));
    }

    static boolean validMovement(Snapshot before,Snapshot after,Side source,int slot) {
        if (source==Side.HOTBAR_SWAP)
            return exactSwap(decode(before.playerStorage(),36),decode(after.playerStorage(),36),
                decode(before.chestStorage(),27),decode(after.chestStorage(),27),slot,JournalPlayerTransfer::amount);
        var beforeSource=decode(source==Side.PLAYER ? before.playerStorage() : before.chestStorage(),source==Side.PLAYER ? 36 : 27);
        var afterSource=decode(source==Side.PLAYER ? after.playerStorage() : after.chestStorage(),beforeSource.length);
        var beforeTarget=decode(source==Side.PLAYER ? before.chestStorage() : before.playerStorage(),source==Side.PLAYER ? 27 : 36);
        var afterTarget=decode(source==Side.PLAYER ? after.chestStorage() : after.playerStorage(),beforeTarget.length);
        return movement(beforeSource,afterSource,beforeTarget,afterTarget,slot,
            ItemStack::isSimilar,JournalPlayerTransfer::amount);
    }

    @FunctionalInterface interface Similar<T> { boolean test(T a,T b); }
    @FunctionalInterface interface Amount<T> { int of(T value); }

    static <T> boolean exactSwap(T[] player,T[] afterPlayer,T[] chest,T[] afterChest,int slot,Amount<T> amount) {
        if (slot<0 || slot>=27*9 || player.length!=36 || afterPlayer.length!=36 || chest.length!=27 || afterChest.length!=27)
            return false;
        int hotbar=slot%9,container=slot/9;
        var originalPlayer=player[hotbar];
        var originalChest=chest[container];
        if (amount.of(originalPlayer)<=0 || amount.of(originalChest)<=0 || Objects.equals(originalPlayer,originalChest)
            || !Objects.equals(originalPlayer,afterChest[container]) || !Objects.equals(originalChest,afterPlayer[hotbar]))
            return false;
        for (int i=0;i<player.length;i++) if (i!=hotbar && !Objects.equals(player[i],afterPlayer[i])) return false;
        for (int i=0;i<chest.length;i++) if (i!=container && !Objects.equals(chest[i],afterChest[i])) return false;
        return true;
    }

    /** Exactly one clicked slot may lose items; recipient slots only gain identical items. */
    static <T> boolean movement(T[] src,T[] afterSrc,T[] dst,T[] afterDst,int slot,Similar<T> like,Amount<T> size) {
        if (src.length!=afterSrc.length || dst.length!=afterDst.length || slot<0 || slot>=src.length) return false;
        var family=src[slot];
        int moved=size.of(family)-size.of(afterSrc[slot]);
        if (moved<=0 || (size.of(afterSrc[slot])>0 && !like.test(family,afterSrc[slot]))) return false;
        for (int i=0;i<src.length;i++) if (i!=slot && !Objects.equals(src[i],afterSrc[i])) return false;
        int received=0;
        for (int i=0;i<dst.length;i++) {
            if (Objects.equals(dst[i],afterDst[i])) continue;
            int gain=size.of(afterDst[i])-size.of(dst[i]);
            if (gain<=0 || !like.test(family,afterDst[i]) || (size.of(dst[i])>0 && !like.test(dst[i],afterDst[i]))) return false;
            received=Math.addExact(received,gain);
        }
        return received==moved;
    }

    private static boolean empty(ItemStack item) { return item==null || item.getType().isAir() || item.getAmount()<=0; }
    private static int amount(ItemStack item) { return empty(item) ? 0 : item.getAmount(); }

    private static String encode(ItemStack[] items) {
        var bytes=ItemStack.serializeItemsAsBytes(items);
        if (bytes.length>MAX_SNAPSHOT) throw new IllegalArgumentException("Player transfer inventory is too large to journal safely.");
        return java.util.Base64.getEncoder().encodeToString(bytes);
    }

    private static ItemStack[] decode(String encoded,int slots) {
        if (encoded.length()>MAX_SNAPSHOT*4/3+4) throw new IllegalArgumentException("Invalid player transfer snapshot.");
        byte[] bytes=java.util.Base64.getDecoder().decode(encoded);
        ItemStack[] items=ItemStack.deserializeItemsFromBytes(bytes);
        if (bytes.length>MAX_SNAPSHOT || items.length!=slots) throw new IllegalArgumentException("Invalid player transfer snapshot.");
        return items;
    }
}

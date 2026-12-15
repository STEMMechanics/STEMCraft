package dev.stemcraft.service.world.journal;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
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
    private static final String OFFHAND_SNAPSHOT = "v2:";

    enum Side { PLAYER, CHEST, HOTBAR_SWAP, OFFHAND_SWAP, CURSOR_CLOSE, COLLECT_CLOSE, DOUBLE_PLAYER, DOUBLE_CHEST, DRAG_DEPOSIT }

    /** Storage only; never writes cursor, equipment, offhand, or the full player file. */
    record Snapshot(String playerStorage, String chestStorage) {}
    record DragProof(String chestStorage,String cursorStorage) {}

    record ChestHalf(Cell cell,String blockData) {}
    record PhysicalChest(Cell cell,String blockData,String before,String after) {}

    record Pending(Player session, Cell cell, String chestData, Side source, int sourceSlot, Snapshot before,ChestHalf companion) {
        Pending(Player session,Cell cell,String chestData,Side source,int sourceSlot,Snapshot before) {
            this(session,cell,chestData,source,sourceSlot,before,null);
        }
        boolean touches(Cell position) { return cell.equals(position) || companion!=null && companion.cell().equals(position); }
    }

    record Transfer(UUID player, Cell cell, String chestData, Side source, int sourceSlot, Snapshot before, Snapshot after,
                    ChestHalf companion) {
        Transfer(UUID player,Cell cell,String chestData,Side source,int sourceSlot,Snapshot before,Snapshot after) {
            this(player,cell,chestData,source,sourceSlot,before,after,null);
        }
        boolean touches(Cell position) { return cell.equals(position) || companion!=null && companion.cell().equals(position); }
        java.util.List<PhysicalChest> physicalChests() {
            if (companion==null) return java.util.List.of(new PhysicalChest(cell,chestData,before.chestStorage(),after.chestStorage()));
            String[] old=JournalDoubleChest.split(before.chestStorage()), next=JournalDoubleChest.split(after.chestStorage());
            return java.util.List.of(new PhysicalChest(cell,chestData,old[0],next[0]),
                new PhysicalChest(companion.cell(),companion.blockData(),old[1],next[1]));
        }
    }

    interface DurableIntent {
        /** Persist BOTH endpoints and exact expected/replacement snapshots; reject unresolved world intents. */
        void prepare(UUID intent, Transfer transfer);
        void finish(UUID intent, Transfer transfer);
    }

    private JournalPlayerTransfer() {}

    static Optional<Pending> begin(InventoryClickEvent event) {
        boolean shift=event.getAction()==InventoryAction.MOVE_TO_OTHER_INVENTORY && event.isShiftClick();
        boolean swap=event.getAction()==InventoryAction.HOTBAR_SWAP && event.getClick()==ClickType.NUMBER_KEY;
        boolean offhand=event.getAction()==InventoryAction.HOTBAR_SWAP && event.getClick()==ClickType.SWAP_OFFHAND;
        boolean cursorPick=event.getAction()==InventoryAction.PICKUP_ALL && event.getClick()==ClickType.LEFT;
        if (!Bukkit.isPrimaryThread() || event.isCancelled() || (!shift && !swap && !offhand && !cursorPick)
            || !(event.getWhoClicked() instanceof Player player)
            || player.getGameMode()!=GameMode.SURVIVAL || !empty(event.getCursor())) return Optional.empty();
        var top=event.getView().getTopInventory();
        if (shift && top.getHolder() instanceof org.bukkit.block.DoubleChest) return beginDouble(event,player);
        if (!(top.getHolder() instanceof Container holder)) return Optional.empty();
        var block=holder.getBlock();
        if (block.getWorld()!=player.getWorld() || !(block.getState() instanceof Container chest)
            || !ordinaryStorage(chest) || !onlyViewer(chest,player)) return Optional.empty();
        Side source;
        int index=event.getSlot();
        if (swap || offhand) {
            int hotbar=event.getHotbarButton();
            if (event.getClickedInventory()!=event.getView().getTopInventory() || index<0 || index>=27
                || swap && (hotbar<0 || hotbar>=9)) return Optional.empty();
            ItemStack held=offhand ? player.getInventory().getItemInOffHand() : player.getInventory().getItem(hotbar);
            if (empty(held) && empty(event.getCurrentItem())) return Optional.empty();
            source=offhand ? Side.OFFHAND_SWAP : Side.HOTBAR_SWAP;
            // Number-key swaps encode both slots into the existing operation's slot field.
            if (swap) index=index*9+hotbar;
        } else if (cursorPick) {
            var clicked=event.getCurrentItem();
            boolean fromPlayer=event.getClickedInventory() instanceof PlayerInventory;
            if ((!fromPlayer && event.getClickedInventory()!=event.getView().getTopInventory())
                || index<0 || index>=(fromPlayer ? 36 : 27) || empty(clicked) || clicked.getAmount()>clicked.getMaxStackSize())
                return Optional.empty();
            source=fromPlayer ? Side.DRAG_DEPOSIT : Side.CURSOR_CLOSE;
        } else {
            source=event.getClickedInventory() instanceof PlayerInventory ? Side.PLAYER
                : event.getClickedInventory()==event.getView().getTopInventory() ? Side.CHEST : null;
            if (source==null || index<0 || index>=(source==Side.PLAYER ? 36 : 27) || empty(event.getCurrentItem())) return Optional.empty();
        }
        var pos=new Cell(block.getWorld().getUID(),block.getX(),block.getY(),block.getZ());
        return Optional.of(new Pending(player,pos,closedData(chest),source,index,snapshot(player,chest,source)));
    }

    private static Optional<Pending> beginDouble(InventoryClickEvent event,Player player) {
        var top=event.getView().getTopInventory();
        var pair=JournalDoubleChest.from(top);
        if (pair==null || !pair.first().getWorld().equals(player.getWorld())
            || !pair.viewersAre(java.util.Set.of(player))
            || !new java.util.HashSet<>(top.getViewers()).equals(java.util.Set.of(player))
            || empty(event.getCurrentItem())) return Optional.empty();
        Side side=event.getClickedInventory() instanceof PlayerInventory ? Side.DOUBLE_PLAYER
            : event.getClickedInventory()==top ? Side.DOUBLE_CHEST : null;
        int slot=event.getSlot();
        if (side==null || slot<0 || slot>=(side==Side.DOUBLE_PLAYER ? 36 : 54)) return Optional.empty();
        return Optional.of(new Pending(player,JournalDoubleChest.cell(pair.first()),pair.first().getBlockData().getAsString(),
            side,slot,doubleSnapshot(player,pair),pair.companion()));
    }

    static boolean doubleSource(Side side) { return side==Side.DOUBLE_PLAYER || side==Side.DOUBLE_CHEST; }

    private static Snapshot doubleSnapshot(Player player,JournalDoubleChest.Pair pair) {
        return new Snapshot(encodePlayer(player,false),pair.storage());
    }

    /** Close of the same server tick: the caller must reject overlapping observations at either endpoint. */
    static Optional<Transfer> finish(Pending pending) {
        if (cursorSource(pending.source()) || !Bukkit.isPrimaryThread() || !sameSession(pending.session()))
            return Optional.empty();
        if (doubleSource(pending.source())) {
            var player=pending.session();
            var pair=JournalDoubleChest.find(player.getWorld(),pending.cell(),pending.chestData(),pending.companion());
            var open=JournalDoubleChest.from(player.getOpenInventory().getTopInventory());
            if (pair==null || open==null || !JournalDoubleChest.cell(open.first()).equals(pending.cell())
                || !open.companion().equals(pending.companion()) || !pair.viewersAre(java.util.Set.of(player))
                || !empty(player.getItemOnCursor())) return Optional.empty();
            var after=doubleSnapshot(player,pair);
            if (!validMovement(pending.before(),after,pending.source(),pending.sourceSlot())) return Optional.empty();
            return Optional.of(new Transfer(player.getUniqueId(),pending.cell(),pending.chestData(),
                pending.source(),pending.sourceSlot(),pending.before(),after,pending.companion()));
        }
        var chest=chest(pending.session().getWorld(),pending.cell(),pending.chestData());
        if (chest==null || !onlyViewer(chest,pending.session()) || !empty(pending.session().getItemOnCursor())) return Optional.empty();
        var after=snapshot(pending.session(),chest,pending.source());
        if (!validMovement(pending.before(),after,pending.source(),pending.sourceSlot())) return Optional.empty();
        return Optional.of(new Transfer(pending.session().getUniqueId(),pending.cell(),pending.chestData(),
            pending.source(),pending.sourceSlot(),pending.before(),after));
    }

    static boolean cursorStorageUnchanged(Pending pending) {
        return sameSession(pending.session()) && pending.before().playerStorage().equals(encodePlayer(pending.session(),false));
    }

    private static boolean cursorSource(Side side) {
        return side==Side.CURSOR_CLOSE || side==Side.COLLECT_CLOSE || side==Side.DRAG_DEPOSIT;
    }

    static Pending collecting(Pending pending) {
        return new Pending(pending.session(),pending.cell(),pending.chestData(),Side.COLLECT_CLOSE,pending.sourceSlot(),pending.before());
    }

    static boolean dragPickedStorageMatches(Pending pending) {
        if (pending.source()!=Side.DRAG_DEPOSIT || !sameSession(pending.session())) return false;
        var prior=decodePlayer(pending.before().playerStorage(),false);
        prior[pending.sourceSlot()]=null;
        return encodePlayer(prior,false).equals(encodePlayer(pending.session(),false));
    }

    static Optional<DragProof> planDrag(Pending pending,InventoryDragEvent event) {
        var player=pending.session();
        if (!dragPickedStorageMatches(pending) || player.getGameMode()!=GameMode.SURVIVAL
            || event.isCancelled() || event.getRawSlots().size()<2 || event.getRawSlots().size()>27
            || !event.getRawSlots().equals(event.getNewItems().keySet())
            || event.getRawSlots().stream().anyMatch(slot -> slot<0 || slot>=27)) return Optional.empty();
        var tile=chest(player.getWorld(),pending.cell(),pending.chestData());
        var start=decodePlayer(pending.before().playerStorage(),false)[pending.sourceSlot()];
        if (tile==null || !onlyViewer(tile,player) || empty(start)
            || !Objects.equals(start,event.getOldCursor())
            || !pending.before().chestStorage().equals(encode(tile.getInventory().getContents())))
            return Optional.empty();
        var before=decode(pending.before().chestStorage(),27);
        var expected=before.clone();
        event.getNewItems().forEach((slot,item) -> expected[slot]=item == null ? null : item.clone());
        var carried=event.getCursor();
        int credit=dragCredit(start,before,expected,ItemStack::isSimilar,JournalPlayerTransfer::amount);
        if (credit<=0 || amount(start)-credit!=amount(carried) || !empty(carried) && !start.isSimilar(carried)) return Optional.empty();
        // Paper publishes old cursor custody separately and installs the proposed remainder
        // before firing InventoryDragEvent, but writes its destination slots afterwards.
        String remainder=encode(new ItemStack[]{carried});
        if (!remainder.equals(encode(new ItemStack[]{player.getItemOnCursor()}))) return Optional.empty();
        return Optional.of(new DragProof(encode(expected),remainder));
    }

    /** One ordinary click deposits a known quantity into exactly one slot from the proven carried stack. */
    static Optional<DragProof> planPlacement(Pending pending,InventoryClickEvent event) {
        int slot=event.getRawSlot();
        if (event.isCancelled() || slot<0 || slot>=27 || event.getSlot()!=slot
            || event.getClickedInventory()!=event.getView().getTopInventory()
            || !dragPickedStorageMatches(pending) || pending.session().getGameMode()!=GameMode.SURVIVAL)
            return Optional.empty();
        var player=pending.session();
        var tile=chest(player.getWorld(),pending.cell(),pending.chestData());
        var original=decodePlayer(pending.before().playerStorage(),false)[pending.sourceSlot()];
        if (tile==null || !onlyViewer(tile,player) || empty(original) || !original.equals(event.getCursor())
            || !original.equals(player.getItemOnCursor())
            || !pending.before().chestStorage().equals(encode(tile.getInventory().getContents()))) return Optional.empty();
        var expected=decode(pending.before().chestStorage(),27);
        var target=expected[slot];
        var report=event.getCurrentItem();
        if (!(empty(target) && empty(report)) && !Objects.equals(target,report)) return Optional.empty();
        if (!empty(target) && !original.isSimilar(target)) return Optional.empty();
        int space=Math.min(original.getMaxStackSize(),tile.getInventory().getMaxStackSize())-amount(target);
        int moved=placementCredit(event.getAction(),event.getClick(),amount(original),space);
        if (moved<=0) return Optional.empty();
        expected[slot]=original.asQuantity(amount(target)+moved);
        int remaining=amount(original)-moved;
        return Optional.of(new DragProof(encode(expected),encode(new ItemStack[]{remaining==0 ? null : original.asQuantity(remaining)})));
    }

    static int placementCredit(InventoryAction action,ClickType click,int source,int space) {
        if (source<=0 || space<=0) return 0;
        if (action==InventoryAction.PLACE_ONE && click==ClickType.RIGHT) return 1;
        if (click!=ClickType.LEFT) return 0;
        if (action==InventoryAction.PLACE_ALL && source<=space) return source;
        if (action==InventoryAction.PLACE_SOME && source>space) return space;
        return 0;
    }

    static boolean verifyDragAtClose(Pending pending,DragProof proof) {
        if (proof==null || !dragPickedStorageMatches(pending) || pending.session().getGameMode()!=GameMode.SURVIVAL)
            return false;
        var tile=chest(pending.session().getWorld(),pending.cell(),pending.chestData());
        return tile!=null && onlyViewer(tile,pending.session())
            && proof.chestStorage().equals(encode(tile.getInventory().getContents()))
            && proof.cursorStorage().equals(encode(new ItemStack[]{pending.session().getItemOnCursor()}));
    }

    /** Snapshot where the stock client close event still has custody of the carried stack. */
    static boolean verifyCursorAtClose(Pending pending) {
        var player=pending.session();
        if (!cursorSource(pending.source()) || pending.source()==Side.DRAG_DEPOSIT
            || !sameSession(player) || player.getGameMode()!=GameMode.SURVIVAL
            || !cursorStorageUnchanged(pending)) return false;
        var chest=chest(player.getWorld(),pending.cell(),pending.chestData());
        var original=decode(pending.before().chestStorage(),27);
        int slot=pending.sourceSlot();
        if (chest==null || slot<0 || slot>=27 || !onlyViewer(chest,player) || empty(original[slot])) return false;
        if (pending.source()==Side.COLLECT_CLOSE) {
            var carried=player.getItemOnCursor();
            if (empty(carried) || carried.getAmount()>carried.getMaxStackSize() || !original[slot].isSimilar(carried)) return false;
            return collectedAmount(original,decode(encode(chest.getInventory().getContents()),27),slot,ItemStack::isSimilar,
                JournalPlayerTransfer::amount)==carried.getAmount();
        }
        if (!Objects.equals(original[slot],player.getItemOnCursor())) return false;
        original[slot]=null;
        return encode(original).equals(encode(chest.getInventory().getContents()));
    }

    /** Following the same close, record only the exact proved chest debit received by main storage. */
    static Optional<Transfer> finishCursor(Pending pending) {
        var player=pending.session();
        if (!cursorSource(pending.source()) || !Bukkit.isPrimaryThread() || !sameSession(player)
            || player.getGameMode()!=GameMode.SURVIVAL || !empty(player.getItemOnCursor())
            || player.getOpenInventory().getTopInventory().getType()!=org.bukkit.event.inventory.InventoryType.CRAFTING)
            return Optional.empty();
        var chest=chest(player.getWorld(),pending.cell(),pending.chestData());
        if (chest==null || !chest.getInventory().getViewers().isEmpty()) return Optional.empty();
        var after=snapshot(player,chest,Side.CURSOR_CLOSE);
        if (!validMovement(pending.before(),after,pending.source(),pending.sourceSlot())) return Optional.empty();
        return Optional.of(new Transfer(player.getUniqueId(),pending.cell(),pending.chestData(),
            pending.source(),pending.sourceSlot(),pending.before(),after));
    }

    /** The caller must additionally prove this is the latest known edit at BOTH endpoints. */
    static boolean matchesLive(Transfer transfer,Player originalSession) {
        if (!Bukkit.isPrimaryThread() || !sameSession(originalSession)
            || !transfer.player().equals(originalSession.getUniqueId())
            || originalSession.getGameMode()!=GameMode.SURVIVAL || !empty(originalSession.getItemOnCursor())) return false;
        if (doubleSource(transfer.source())) {
            var pair=JournalDoubleChest.find(originalSession.getWorld(),transfer.cell(),transfer.chestData(),transfer.companion());
            return pair!=null && pair.viewersAre(java.util.Set.of())
                && originalSession.getOpenInventory().getTopInventory().getType()==org.bukkit.event.inventory.InventoryType.CRAFTING
                && transfer.after().equals(doubleSnapshot(originalSession,pair))
                && validMovement(transfer.before(),transfer.after(),transfer.source(),transfer.sourceSlot());
        }
        Container chest=chest(originalSession.getWorld(),transfer.cell(),transfer.chestData());
        return chest!=null && chest.getInventory().getViewers().isEmpty()
            && originalSession.getOpenInventory().getTopInventory().getType()==org.bukkit.event.inventory.InventoryType.CRAFTING
            && transfer.after().equals(snapshot(originalSession,chest,transfer.source()))
            && validMovement(transfer.before(),transfer.after(),transfer.source(),transfer.sourceSlot());
    }

    static void apply(Transfer transfer,Player originalSession,DurableIntent durable) {
        if (Bukkit.isTickingWorlds() || !matchesLive(transfer,originalSession))
            throw new IllegalStateException("The player, container or inventory contents changed.");
        var id=UUID.randomUUID();
        durable.prepare(id,transfer);
        try {
            if (!matchesLive(transfer,originalSession)) throw new IllegalStateException("Transfer changed before write.");
            if (doubleSource(transfer.source())) {
                restoreDouble(transfer,originalSession);
                durable.finish(id,transfer);
                return;
            }
            Container chest=Objects.requireNonNull(chest(originalSession.getWorld(),transfer.cell(),transfer.chestData()));
            if (transfer.source()==Side.HOTBAR_SWAP || transfer.source()==Side.OFFHAND_SWAP) {
                restoreSwap(transfer,originalSession,chest);
                durable.finish(id,transfer);
                return;
            }
            boolean playerOriginallyDebited=transfer.source()==Side.PLAYER || transfer.source()==Side.DRAG_DEPOSIT;
            Side debit=playerOriginallyDebited ? Side.CHEST : Side.PLAYER;
            write(debit,transfer.before(),originalSession,chest);
            Snapshot afterDebit=debit==Side.PLAYER
                ? new Snapshot(transfer.before().playerStorage(),transfer.after().chestStorage())
                : new Snapshot(transfer.after().playerStorage(),transfer.before().chestStorage());
            if (!afterDebit.equals(snapshot(originalSession,chest,transfer.source())))
                throw new IllegalStateException("Transfer debit did not settle.");
            write(playerOriginallyDebited ? Side.PLAYER : Side.CHEST,transfer.before(),originalSession,chest);
            if (!transfer.before().equals(snapshot(originalSession,chest,transfer.source())))
                throw new IllegalStateException("Transfer did not settle.");
            durable.finish(id,transfer);
        } catch (RuntimeException failure) {
            throw new JournalRollbackExecutor.InterruptedRollback(id,failure);
        }
    }

    private static void restoreDouble(Transfer move,Player player) {
        var pair=Objects.requireNonNull(JournalDoubleChest.find(player.getWorld(),move.cell(),move.chestData(),move.companion()));
        String[] old=JournalDoubleChest.split(move.before().chestStorage()), after=JournalDoubleChest.split(move.after().chestStorage());
        boolean debitPlayer=move.source()==Side.DOUBLE_CHEST;
        String expectedPlayer=debitPlayer ? move.before().playerStorage() : move.after().playerStorage();
        if (debitPlayer) {
            player.getInventory().setStorageContents(decodePlayer(expectedPlayer,false));
            verifyDoubleStage(move,player,expectedPlayer,after[0],after[1]);
        }
        if (!old[0].equals(after[0])) pair.firstSlots().setContents(decode(old[0],27));
        verifyDoubleStage(move,player,expectedPlayer,old[0],after[1]);
        if (!old[1].equals(after[1])) pair.secondSlots().setContents(decode(old[1],27));
        verifyDoubleStage(move,player,expectedPlayer,old[0],old[1]);
        if (!debitPlayer) {
            player.getInventory().setStorageContents(decodePlayer(move.before().playerStorage(),false));
            verifyDoubleStage(move,player,move.before().playerStorage(),old[0],old[1]);
        }
    }

    private static void verifyDoubleStage(Transfer move,Player player,String storage,String first,String second) {
        var pair=JournalDoubleChest.find(player.getWorld(),move.cell(),move.chestData(),move.companion());
        if (pair==null || !pair.viewersAre(java.util.Set.of()) || !sameSession(player)
            || !new Snapshot(storage,JournalDoubleChest.join(first,second)).equals(doubleSnapshot(player,pair)))
            throw new IllegalStateException("The expected paired-chest transfer state did not settle.");
    }

    private static void restoreSwap(Transfer transfer,Player player,Container chest) {
        boolean offhand=transfer.source()==Side.OFFHAND_SWAP;
        int playerSlot=offhand ? 36 : transfer.sourceSlot()%9;
        int container=offhand ? transfer.sourceSlot() : transfer.sourceSlot()/9;
        ItemStack[] p=decodePlayer(transfer.after().playerStorage(),offhand);
        ItemStack[] c=decode(transfer.after().chestStorage(),27);
        // Do not give one of the items back until BOTH currently present copies are gone.
        p[playerSlot]=null;
        setPlayerSwapSlot(player,playerSlot,null,offhand);
        requireSwapStage(player,chest,p,c,transfer.source());
        c[container]=null;
        chest.getInventory().setItem(container,null);
        requireSwapStage(player,chest,p,c,transfer.source());
        p[playerSlot]=decodePlayer(transfer.before().playerStorage(),offhand)[playerSlot];
        setPlayerSwapSlot(player,playerSlot,p[playerSlot],offhand);
        requireSwapStage(player,chest,p,c,transfer.source());
        c[container]=decode(transfer.before().chestStorage(),27)[container];
        chest.getInventory().setItem(container,c[container]);
        requireSwapStage(player,chest,p,c,transfer.source());
    }

    private static void setPlayerSwapSlot(Player player,int slot,ItemStack stack,boolean offhand) {
        if (offhand) player.getInventory().setItemInOffHand(stack);
        else player.getInventory().setItem(slot,stack);
    }

    private static void requireSwapStage(Player player,Container chest,ItemStack[] p,ItemStack[] c,Side source) {
        if (!new Snapshot(encodePlayer(p,source==Side.OFFHAND_SWAP),encode(c)).equals(snapshot(player,chest,source)))
            throw new IllegalStateException("The expected inventory swap state did not settle.");
    }

    private static void write(Side side,Snapshot state,Player player,Container chest) {
        if (side==Side.PLAYER) player.getInventory().setStorageContents(decode(state.playerStorage(),36));
        else chest.getInventory().setContents(decode(state.chestStorage(),27));
    }

    private static boolean onlyViewer(Container chest,Player player) {
        return chest.getInventory().getViewers().equals(List.of(player));
    }

    private static boolean sameSession(Player player) {
        return player!=null && player.isOnline() && Bukkit.getPlayer(player.getUniqueId())==player;
    }

    static boolean ordinaryStorage(Container state) {
        return JournalEmptyChest.ordinary(state) || state instanceof org.bukkit.block.Barrel barrel
            && state.getType()==org.bukkit.Material.BARREL
            && state.getBlockData() instanceof org.bukkit.block.data.Openable
            && !barrel.isLocked() && barrel.customName()==null && !barrel.hasLootTable()
            && barrel.getPersistentDataContainer().isEmpty() && barrel.getSnapshotInventory().getSize()==27;
    }

    // The barrel lid can stay up after the menu closes. Compare facing and contents,
    // check actual viewers independently and never write the cosmetic lid property.
    static String closedData(Container state) {
        var data=state.getBlockData().clone();
        if (state instanceof org.bukkit.block.Barrel && data instanceof org.bukkit.block.data.Openable lid)
            lid.setOpen(false);
        return data.getAsString();
    }

    private static Container chest(World world,Cell cell,String blockData) {
        if (!world.getUID().equals(cell.world()) || cell.y()<world.getMinHeight() || cell.y()>=world.getMaxHeight()
            || !world.isChunkLoaded(cell.x()>>4,cell.z()>>4)) return null;
        Block block=world.getBlockAt(cell.x(),cell.y(),cell.z());
        if (!(block.getState() instanceof Container chest) || !ordinaryStorage(chest)
            || !closedData(chest).equals(blockData)) return null;
        return chest;
    }

    static boolean playerStorageMatches(Transfer transfer,Player player) {
        return sameSession(player) && transfer.player().equals(player.getUniqueId())
            && transfer.after().playerStorage().equals(encodePlayer(player,transfer.source()==Side.OFFHAND_SWAP));
    }

    static boolean storageEquals(Player player,String expected) {
        return sameSession(player) && player.getGameMode()==GameMode.SURVIVAL && empty(player.getItemOnCursor())
            && player.getOpenInventory().getTopInventory().getType()==org.bukkit.event.inventory.InventoryType.CRAFTING
            && expected.equals(encodePlayer(player,expected.startsWith(OFFHAND_SNAPSHOT)));
    }

    private static Snapshot snapshot(Player player,Container chest,Side source) {
        return new Snapshot(encodePlayer(player,source==Side.OFFHAND_SWAP),encode(chest.getInventory().getContents()));
    }

    private static String encodePlayer(Player player,boolean offhand) {
        var storage=player.getInventory().getStorageContents();
        if (offhand) {
            storage=java.util.Arrays.copyOf(storage,37);
            storage[36]=player.getInventory().getItemInOffHand();
        }
        return encodePlayer(storage,offhand);
    }

    private static String encodePlayer(ItemStack[] items,boolean offhand) {
        return (offhand ? OFFHAND_SNAPSHOT : "") + encode(items);
    }

    private static ItemStack[] decodePlayer(String contents,boolean offhand) {
        return decode(checkedPlayerPayload(contents,offhand),offhand ? 37 : 36);
    }

    static String checkedPlayerPayload(String contents,boolean offhand) {
        if (contents.startsWith(OFFHAND_SNAPSHOT)!=offhand)
            throw new IllegalArgumentException("Unexpected player inventory snapshot version.");
        return offhand ? contents.substring(OFFHAND_SNAPSHOT.length()) : contents;
    }

    static boolean validMovement(Snapshot before,Snapshot after,Side source,int slot) {
        if (doubleSource(source)) {
            ItemStack[] p=decodePlayer(before.playerStorage(),false),q=decodePlayer(after.playerStorage(),false);
            ItemStack[] c=JournalDoubleChest.stacks(before.chestStorage()),d=JournalDoubleChest.stacks(after.chestStorage());
            return source==Side.DOUBLE_PLAYER ? movement(p,q,c,d,slot,ItemStack::isSimilar,JournalPlayerTransfer::amount)
                : movement(c,d,p,q,slot,ItemStack::isSimilar,JournalPlayerTransfer::amount);
        }
        if (source==Side.DRAG_DEPOSIT)
            return exactDragDeposit(decodePlayer(before.playerStorage(),false),decodePlayer(after.playerStorage(),false),
                decode(before.chestStorage(),27),decode(after.chestStorage(),27),slot,
                ItemStack::isSimilar,JournalPlayerTransfer::amount);
        if (source==Side.COLLECT_CLOSE)
            return exactCollectedTransfer(decode(before.chestStorage(),27),decode(after.chestStorage(),27),
                decodePlayer(before.playerStorage(),false),decodePlayer(after.playerStorage(),false),
                slot,ItemStack::isSimilar,JournalPlayerTransfer::amount);
        if (source==Side.CURSOR_CLOSE)
            return exactCursorClose(decode(before.chestStorage(),27),decode(after.chestStorage(),27),
                decodePlayer(before.playerStorage(),false),decodePlayer(after.playerStorage(),false),
                slot,ItemStack::isSimilar,JournalPlayerTransfer::amount);
        if (source==Side.OFFHAND_SWAP)
            return exactOffhandSwap(decodePlayer(before.playerStorage(),true),decodePlayer(after.playerStorage(),true),
                decode(before.chestStorage(),27),decode(after.chestStorage(),27),slot,JournalPlayerTransfer::amount);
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
        return exactSlotSwap(player,afterPlayer,chest,afterChest,slot%9,slot/9,amount);
    }

    static <T> boolean exactOffhandSwap(T[] player,T[] afterPlayer,T[] chest,T[] afterChest,int slot,Amount<T> amount) {
        if (slot<0 || slot>=27 || player.length!=37 || afterPlayer.length!=37 || chest.length!=27 || afterChest.length!=27)
            return false;
        return exactSlotSwap(player,afterPlayer,chest,afterChest,36,slot,amount);
    }

    private static <T> boolean exactSlotSwap(T[] player,T[] afterPlayer,T[] chest,T[] afterChest,
                                              int playerSlot,int container,Amount<T> amount) {
        var originalPlayer=player[playerSlot];
        var originalChest=chest[container];
        if ((amount.of(originalPlayer)<=0 && amount.of(originalChest)<=0) || Objects.equals(originalPlayer,originalChest)
            || !Objects.equals(originalPlayer,afterChest[container]) || !Objects.equals(originalChest,afterPlayer[playerSlot]))
            return false;
        for (int i=0;i<player.length;i++) if (i!=playerSlot && !Objects.equals(player[i],afterPlayer[i])) return false;
        for (int i=0;i<chest.length;i++) if (i!=container && !Objects.equals(chest[i],afterChest[i])) return false;
        return true;
    }

    static <T> int dragCredit(T family,T[] chest,T[] afterChest,Similar<T> similar,Amount<T> amount) {
        return depositCredit(family,chest,afterChest,similar,amount,2);
    }

    private static <T> int depositCredit(T family,T[] chest,T[] afterChest,Similar<T> similar,Amount<T> amount,int minimumSlots) {
        if (chest.length!=27 || afterChest.length!=27 || amount.of(family)<=0) return -1;
        int count=0,slots=0;
        for (int i=0;i<chest.length;i++) {
            if (Objects.equals(chest[i],afterChest[i])) continue;
            int old=amount.of(chest[i]),now=amount.of(afterChest[i]);
            if (now<=old || !similar.test(family,afterChest[i])
                || old>0 && !similar.test(chest[i],afterChest[i])) return -1;
            count=Math.addExact(count,now-old);
            slots++;
        }
        return slots>=minimumSlots && count<=amount.of(family) ? count : -1;
    }

    static <T> boolean exactDragDeposit(T[] player,T[] afterPlayer,T[] chest,T[] afterChest,int source,
                                         Similar<T> similar,Amount<T> amount) {
        if (player.length!=36 || afterPlayer.length!=36 || source<0 || source>=36) return false;
        var family=player[source];
        // Admission has already verified either a single click or a multi-slot drag and its exact post-close chest.
        int credit=depositCredit(family,chest,afterChest,similar,amount,1);
        if (credit<=0) return false;
        int remainder=amount.of(family)-credit,returned=0;
        for (int i=0;i<player.length;i++) {
            T next=afterPlayer[i];
            if (i==source) {
                if (amount.of(next)>0) {
                    if (amount.of(next)!=remainder || !similar.test(family,next)) return false;
                    returned++;
                }
                continue;
            }
            if (Objects.equals(player[i],next)) continue;
            if (amount.of(player[i])!=0 || amount.of(next)<=0 || amount.of(next)!=remainder || !similar.test(family,next)) return false;
            returned++;
        }
        return returned==(remainder>0 ? 1 : 0);
    }

    /** At least two chest slots lose only the clicked stack's exact family. */
    static <T> int collectedAmount(T[] chest,T[] afterChest,int slot,Similar<T> similar,Amount<T> amount) {
        if (slot<0 || slot>=27 || chest.length!=27 || afterChest.length!=27
            || amount.of(chest[slot])<=0 || amount.of(afterChest[slot])!=0) return -1;
        T family=chest[slot];
        int count=0,slots=0;
        for (int i=0;i<chest.length;i++) {
            if (Objects.equals(chest[i],afterChest[i])) continue;
            int prior=amount.of(chest[i]),next=amount.of(afterChest[i]);
            if (prior<=next || !similar.test(family,chest[i])
                || next>0 && !similar.test(chest[i],afterChest[i])) return -1;
            count=Math.addExact(count,prior-next);
            slots++;
        }
        return slots>=2 ? count : -1;
    }

    static <T> boolean exactCollectedTransfer(T[] chest,T[] afterChest,T[] player,T[] afterPlayer,int slot,
                                               Similar<T> similar,Amount<T> amount) {
        if (player.length!=36 || afterPlayer.length!=36) return false;
        int collected=collectedAmount(chest,afterChest,slot,similar,amount);
        if (collected<=0) return false;
        int received=0;
        for (int i=0;i<player.length;i++) {
            if (Objects.equals(player[i],afterPlayer[i])) continue;
            int prior=amount.of(player[i]),next=amount.of(afterPlayer[i]);
            if (next<=prior || !similar.test(chest[slot],afterPlayer[i])
                || prior>0 && !similar.test(player[i],afterPlayer[i])) return false;
            received=Math.addExact(received,next-prior);
        }
        return received==collected;
    }

    static <T> boolean exactCursorClose(T[] chest,T[] afterChest,T[] player,T[] afterPlayer,int slot,
                                       Similar<T> like,Amount<T> amount) {
        if (slot<0 || slot>=27 || chest.length!=27 || afterChest.length!=27
            || player.length!=36 || afterPlayer.length!=36) return false;
        var item=chest[slot];
        int moved=amount.of(item);
        if (moved<=0 || amount.of(afterChest[slot])!=0) return false;
        for (int i=0;i<chest.length;i++) if (i!=slot && !Objects.equals(chest[i],afterChest[i])) return false;
        int insertion=-1;
        for (int i=0;i<player.length;i++) {
            var before=player[i];
            var after=afterPlayer[i];
            if (Objects.equals(before,after)) continue;
            if (insertion!=-1 || amount.of(after)-amount.of(before)!=moved
                || !like.test(item,after) || amount.of(before)>0 && !like.test(item,before)) return false;
            insertion=i;
        }
        return insertion!=-1;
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

    static String encode(ItemStack[] items) {
        var bytes=ItemStack.serializeItemsAsBytes(items);
        if (bytes.length>MAX_SNAPSHOT) throw new IllegalArgumentException("Player transfer inventory is too large to journal safely.");
        return java.util.Base64.getEncoder().encodeToString(bytes);
    }

    static ItemStack[] decode(String encoded,int slots) {
        if (encoded.length()>MAX_SNAPSHOT*4/3+4) throw new IllegalArgumentException("Invalid player transfer snapshot.");
        byte[] bytes=java.util.Base64.getDecoder().decode(encoded);
        ItemStack[] items=ItemStack.deserializeItemsFromBytes(bytes);
        if (bytes.length>MAX_SNAPSHOT || items.length!=slots) throw new IllegalArgumentException("Invalid player transfer snapshot.");
        return items;
    }
}

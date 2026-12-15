package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Return only a complete, witnessed set of original ground entities to their own empty slots. */
final class JournalPlayerDeath {
    private static final NamespacedKey KEY=new NamespacedKey("stemcraft","journal_death_drop");
    private static final int LIMIT=64;
    static final String OBSERVED="player-death-observed";
    static final String ACTION="player-death-inventory";
    record Ground(int slot,UUID entity) {}
    record Proof(JournalEntityAudit.Entry row,Player player,String inventory,String before,String after,List<Ground> drops,int tick) {}
    private record Marker(UUID player,int slot,int tick,ItemStack original) {}
    private static final class Death {
        final Player player;
        final String inventory;
        final int tick;
        final UUID world;
        final Map<String,Integer> slots;
        final List<Ground> drops=new ArrayList<>();
        JournalEntityAudit.Entry row;
        Death(Player player,String inventory,int tick,Map<String,Integer> slots) {
            this.player=player; this.inventory=inventory; this.tick=tick; this.slots=slots;
            world=player.getWorld().getUID();
        }
    }
    private final Map<UUID,Death> deaths=new HashMap<>();
    private final Map<String,Marker> pending=new HashMap<>();

    private static boolean eligible(PlayerDeathEvent e) {
        return !e.isCancelled() && !e.getKeepInventory() && e.getItemsToKeep().isEmpty()
            && e.getEntity().getGameMode()==GameMode.SURVIVAL && e.getEntity().getItemOnCursor().getType().isAir();
    }

    void mark(PlayerDeathEvent event,int tick) {
        Player player=event.getEntity();
        UUID account=player.getUniqueId();
        forget(account);
        pending.values().removeIf(m -> m.tick()!=tick);
        deaths.values().removeIf(d -> expired(d.tick,tick));
        if (!eligible(event) || deaths.size()>=LIMIT || pending.size()+event.getDrops().size()>LIMIT*41 || event.getDrops().isEmpty()) return;
        var contents=player.getInventory().getContents();
        if (contents.length!=41 && contents.length!=43) return;
        var slots=new HashMap<String,Integer>();
        var tagged=new ArrayList<ItemStack>();
        var available=new ArrayList<Integer>();
        for (int i=0;i<contents.length;i++) {
            var item=contents[i];
            if (item==null || item.getType().isAir()) continue;
            if (i>40 || item.getAmount()<1 || item.getAmount()>item.getMaxStackSize()
                || item.getPersistentDataContainer().has(KEY)) return;
            available.add(i);
        }
        if (available.size()!=event.getDrops().size()) return;
        String encoded;
        try { encoded=JournalPlayerTransfer.encode(contents); }
        catch (IllegalArgumentException oversized) { return; }
        for (var drop:event.getDrops()) {
            var slot=available.stream().filter(i->drop.equals(contents[i])).findFirst().orElse(null);
            if (slot==null) return;
            available.remove(slot);
            String token=UUID.randomUUID().toString();
            var copy=drop.clone();
            if (!copy.editPersistentDataContainer(p->p.set(KEY,PersistentDataType.STRING,token))) return;
            slots.put(token,slot);
            tagged.add(copy);
        }
        var death=new Death(player,encoded,tick,slots);
        deaths.put(account,death);
        slots.forEach((token,slot)->pending.put(token,new Marker(account,slot,tick,contents[slot].clone())));
        for (int i=0;i<tagged.size();i++) event.getDrops().set(i,tagged.get(i));
    }

    JournalEntityAudit.Entry finish(PlayerDeathEvent event,int tick) {
        var player=event.getEntity();
        var id=player.getUniqueId();
        var death=deaths.get(id);
        if (event.isCancelled()) {
            forget(id);
            return null;
        }
        var contents=player.getInventory().getContents();
        JournalEntityAudit.DeathInventory inventory=null;
        if (contents.length==41 || contents.length==43) {
            try {
                inventory=new JournalEntityAudit.DeathInventory(contents.length,JournalPlayerTransfer.encode(contents));
            } catch (IllegalArgumentException oversized) {
                // Retain the event summary without a usable inventory.
            }
        }
        boolean tracked=death!=null && death.tick==tick && death.player==player && eligible(event)
            && death.world.equals(player.getWorld().getUID()) && inventory!=null
            && death.inventory.equals(inventory.contents()) && event.getDrops().size()==death.slots.size()
            && event.getDrops().stream().allMatch(i->i.getPersistentDataContainer().has(KEY,PersistentDataType.STRING))
            && event.getDrops().stream().map(i->i.getPersistentDataContainer().get(KEY,PersistentDataType.STRING))
                .collect(java.util.stream.Collectors.toSet()).equals(death.slots.keySet());
        var at=player.getLocation();
        String cause=event.getDrops().size()+" dropped stacks ("+UUID.randomUUID()+")";
        if (!tracked) cause+=event.getKeepInventory() ? " kept inventory" : " observation only";
        var row=new JournalEntityAudit.Entry(0,player.getWorld().getUID(),System.currentTimeMillis(),
            at.getBlockX(),at.getBlockY(),at.getBlockZ(),id,"minecraft:player",tracked?ACTION:OBSERVED,cause,
            player.getName(),id,player.getGameMode().name(),inventory);
        if (tracked) death.row=row;
        else forget(id);
        return row;
    }

    static String describe(JournalEntityAudit.DeathInventory inventory) {
        var items=JournalPlayerTransfer.decode(inventory.contents(),inventory.slots());
        var slots=new ArrayList<String>();
        for (int i=0;i<items.length;i++) {
            var stack=items[i];
            if (stack!=null && !stack.getType().isAir())
                slots.add("slot "+i+" "+stack.getAmount()+" "+stack.getType().getKey());
        }
        return slots.isEmpty() ? "Empty inventory" : String.join(", ",slots);
    }

    JournalSurvivalPickupAudit.Origin spawning(ItemSpawnEvent event,int tick) {
        var entity=event.getEntity();
        var item=entity.getItemStack();
        if (!item.getPersistentDataContainer().has(KEY,PersistentDataType.STRING)) return null;
        String token=item.getPersistentDataContainer().get(KEY,PersistentDataType.STRING);
        if (token==null || !pending.containsKey(token)) return null;
        var clean=item.clone();
        if (!clean.editPersistentDataContainer(p->p.remove(KEY))) return null;
        entity.setItemStack(clean);
        var marker=pending.remove(token);
        if (marker==null) return null;
        var d=deaths.get(marker.player());
        if (d==null || !d.slots.containsKey(token)) return null;
        if (event.isCancelled() || marker.tick()!=tick || d.row==null || !d.world.equals(entity.getWorld().getUID())
            || !clean.equals(marker.original())) {
            forget(marker.player());
            return null;
        }
        d.drops.add(new Ground(marker.slot(),entity.getUniqueId()));
        return new JournalSurvivalPickupAudit.Origin(d.world,entity.getUniqueId(),
            java.util.Base64.getEncoder().encodeToString(clean.serializeAsBytes()),JournalSurvivalPickupAudit.DEATH_ACTION,
            "player death "+marker.player()+" slot "+marker.slot()+" "+d.row.cause(),tick);
    }

    private static boolean expired(int start,int now) { return Integer.toUnsignedLong(now-start)>2400; }
    void forget(UUID account) {
        // Keep issued tokens until spawn to strip them even when the operation became ineligible.
        deaths.remove(account);
    }
    void invalidate(UUID entity) {
        deaths.values().removeIf(d->d.drops.stream().anyMatch(drop->drop.entity().equals(entity)));
    }
    void clearWorld(UUID world) { deaths.values().removeIf(d->world.equals(d.world)); }
    void clear() { deaths.clear(); pending.clear(); }

    static boolean available(Player player,World world) {
        return player.isOnline() && !player.isDead() && Bukkit.getPlayer(player.getUniqueId())==player
            && player.getWorld().equals(world) && player.getGameMode()==GameMode.SURVIVAL
            && player.getOpenInventory().getTopInventory().getType()==InventoryType.CRAFTING
            && player.getItemOnCursor().getType().isAir();
    }

    private static Item live(World world,Ground ground,ItemStack original) {
        if (!(Bukkit.getEntity(ground.entity()) instanceof Item item) || !item.isValid() || item.isDead()
            || !world.equals(item.getWorld()) || !item.getPersistentDataContainer().isEmpty()
            || !Arrays.equals(original.serializeAsBytes(),item.getItemStack().serializeAsBytes()))
            throw new IllegalArgumentException("An original death drop is missing or changed.");
        return item;
    }

    Proof preview(World world,JournalEntityAudit.Entry row,int tick) {
        var d=deaths.get(row.player());
        if (d==null || d.row==null || !ACTION.equals(row.action()) || !d.row.cause().equals(row.cause())
            || !world.getUID().equals(d.world) || expired(d.tick,tick) || !available(d.player,world)
            || d.drops.size()!=d.slots.size() || d.drops.stream().map(Ground::entity).distinct().count()!=d.slots.size())
            throw new IllegalArgumentException("Need the original death drops and the same respawned player with all menus closed.");
        if (!d.drops.stream().map(Ground::slot).collect(java.util.stream.Collectors.toSet())
            .equals(new java.util.HashSet<>(d.slots.values()))) throw new IllegalArgumentException("Incomplete death slots.");
        var current=d.player.getInventory().getContents();
        var before=JournalPlayerTransfer.encode(current);
        var items=JournalPlayerTransfer.decode(d.inventory,current.length);
        for (var ground:d.drops) {
            int slot=ground.slot();
            live(world,ground,items[slot]);
            if (current[slot]!=null && !current[slot].getType().isAir())
                throw new IllegalArgumentException("Original slot "+slot+" is occupied. Nothing returned.");
            current[slot]=items[slot];
        }
        return new Proof(row,d.player,d.inventory,before,JournalPlayerTransfer.encode(current),List.copyOf(d.drops),d.tick);
    }

    void restore(STEMCraftAPI api,JournalStore store,World world,Proof proof,String actor,UUID admin,String mode) {
        var row=proof.row();
        var player=proof.player();
        var id=UUID.randomUUID();
        var plan=new JournalRollbackPlanner.Plan(List.of(),List.of(),Map.of());
        var inventory=player.getInventory();
        var items=JournalPlayerTransfer.decode(proof.inventory(),inventory.getContents().length);
        var drops=proof.drops().stream().map(g -> {
            var at=live(world,g,items[g.slot()]).getLocation();
            return new JournalRollbackIntents.Drop(g.entity(),at.getBlockX(),at.getBlockY(),at.getBlockZ(),
                items[g.slot()].serializeAsBytes());
        }).toList();
        var saved=new JournalDeathSettlement.Receipt[1];
        var durable=new JournalRollbackIntents(api,world.getUID(),
            (c,ignored)->JournalDeathSettlement.complete(c,store,saved[0]),drops,(c,ignored)->{
            try (var ddl=c.createStatement()) {
                ddl.execute("CREATE TABLE IF NOT EXISTS world_journal_recovery_players("
                    +"intent TEXT PRIMARY KEY,player TEXT NOT NULL UNIQUE,expected TEXT NOT NULL,replacement TEXT NOT NULL)");
            }
            try (var q=c.prepareStatement("INSERT INTO world_journal_recovery_players(intent,player,expected,replacement) VALUES(?,?,?,?)")) {
                q.setString(1,id.toString()); q.setString(2,row.player().toString());
                q.setString(3,proof.before()); q.setString(4,proof.after());
                q.executeUpdate();
            }
        });
        if (!proof.equals(preview(world,row,Bukkit.getCurrentTick()))) throw new IllegalArgumentException("Death preview changed.");
        durable.prepare(id,plan);
        forget(row.player());
        try {
            for (var ground:proof.drops()) {
                var item=live(world,ground,items[ground.slot()]);
                item.remove();
                if (item.isValid() || Bukkit.getEntity(item.getUniqueId())!=null) throw new IllegalStateException("Drop removal failed.");
            }
            world.save(true);
            if (!available(player,world) || !proof.before().equals(JournalPlayerTransfer.encode(inventory.getContents()))
                || drops.stream().anyMatch(d->Bukkit.getEntity(d.entity())!=null))
                throw new IllegalStateException("Death return endpoints changed.");
            for (var ground:proof.drops()) {
                int slot=ground.slot();
                var current=inventory.getItem(slot);
                if (current!=null && !current.getType().isAir()) throw new IllegalStateException("A death slot became occupied.");
                inventory.setItem(slot,items[slot]);
            }
            if (!proof.after().equals(JournalPlayerTransfer.encode(inventory.getContents())))
                throw new IllegalStateException("The returned inventory did not match the preview.");
            player.saveData();
            if (!available(player,world) || !proof.after().equals(JournalPlayerTransfer.encode(inventory.getContents()))
                || drops.stream().anyMatch(d->Bukkit.getEntity(d.entity())!=null))
                throw new IllegalStateException("Death inventory changed during save.");
            saved[0]=JournalDeathSettlement.attest(api,id,row,proof.before(),proof.after(),drops,actor,admin,mode);
            durable.finish(id,plan);
        } catch (RuntimeException failure) {
            throw new JournalRollbackExecutor.InterruptedRollback(id,failure);
        }
    }
}

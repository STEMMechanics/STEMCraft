package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.Bukkit;
import org.bukkit.World;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/** Finalise a saved death return. No method here moves items or writes player/world data. */
final class JournalDeathSettlement {
    private static final String TABLE="world_journal_recovery_death_receipt";
    private static final String UNPROVED="No matching saved death return. Both locks stay in place.";
    private JournalDeathSettlement() {}

    record Drop(UUID entity,int x,int y,int z,String bytes) {
        JournalRollbackIntents.Drop original() {
            return new JournalRollbackIntents.Drop(entity,x,y,z,Base64.getDecoder().decode(bytes));
        }
    }
    record Receipt(UUID id,UUID world,UUID subject,long operation,int x,int y,int z,long time,
                   String actor,UUID admin,String mode,String original,String before,String inventory,List<Drop> drops) {
        Receipt {
            drops=drops.stream().sorted(Comparator.comparing(Drop::entity)).toList();
        }
        // Bind the saved outcome to the original inventory, exact entity identities and removal locations.
        String digest() {
            try {
                var hash=MessageDigest.getInstance("SHA-256");
                hash.update((id+"|"+world+"|"+subject+"|"+operation+"|"+x+","+y+","+z+"|"+original+"|"+before+"|"+inventory)
                    .getBytes(StandardCharsets.UTF_8));
                for (var d:drops)
                    hash.update(("|"+d.entity()+":"+d.x()+","+d.y()+","+d.z()+":"+d.bytes()).getBytes(StandardCharsets.US_ASCII));
                return HexFormat.of().formatHex(hash.digest());
            } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        }
    }

    static Receipt attest(STEMCraftAPI api,UUID id,JournalEntityAudit.Entry row,String before,String inventory,
                          List<JournalRollbackIntents.Drop> removed,String actor,UUID admin,String mode) {
        var receipt=new Receipt(id,row.world(),row.player(),row.operation(),row.x(),row.y(),row.z(),
            System.currentTimeMillis(),actor,admin,mode,row.inventory().contents(),before,inventory,removed.stream().map(drop->new Drop(
                drop.entity(),drop.sourceX(),drop.sourceY(),drop.sourceZ(),Base64.getEncoder().encodeToString(drop.item()))).toList());
        if (!api.database().transaction(c->{
            try (var ddl=c.createStatement()) {
                ddl.execute("CREATE TABLE IF NOT EXISTS "+TABLE+"(intent TEXT PRIMARY KEY,operation INTEGER NOT NULL,"
                    +"stamp INTEGER NOT NULL,actor TEXT,admin TEXT,mode TEXT,digest TEXT NOT NULL)");
            }
            try (var q=c.prepareStatement("INSERT INTO "+TABLE+"(intent,operation,stamp,actor,admin,mode,digest) VALUES(?,?,?,?,?,?,?)")) {
                q.setString(1,id.toString()); q.setLong(2,row.operation()); q.setLong(3,receipt.time());
                q.setString(4,actor); q.setString(5,admin==null?null:admin.toString()); q.setString(6,mode);
                q.setString(7,receipt.digest()); q.executeUpdate();
            }
            if (!receipt.equals(read(c,id,row.world()))) throw new SQLException(UNPROVED);
        })) throw new IllegalStateException(UNPROVED);
        return receipt;
    }

    private static Receipt read(Connection c,UUID id,UUID world) throws SQLException {
        if (!JournalStore.hasTable(c,TABLE)) return null;
        var drops=new ArrayList<Drop>();
        try (var q=c.prepareStatement("SELECT entity,x,y,z,item FROM world_journal_recovery_drops WHERE intent=? LIMIT 42")) {
            q.setString(1,id.toString());
            try (var rows=q.executeQuery()) {
                while (rows.next()) drops.add(new Drop(UUID.fromString(rows.getString(1)),rows.getInt(2),
                    rows.getInt(3),rows.getInt(4),Base64.getEncoder().encodeToString(rows.getBytes(5))));
            }
        }
        if (drops.isEmpty() || drops.size()>41) return null;
        try (var q=c.prepareStatement("SELECT p.player,p.replacement,s.operation,e.x,e.y,e.z,s.stamp,s.actor,s.admin,s.mode,s.digest,d.contents,p.expected "
            +"FROM "+TABLE+" s JOIN world_journal_recovery r ON s.intent=r.id "
            +"JOIN world_journal_recovery_players p ON p.intent=r.id "
            +"JOIN world_journal_operations o ON o.id=s.operation AND o.world=r.world AND o.actor_uuid=p.player "
            +"JOIN world_journal_entities e ON e.op=o.id AND e.entity=p.player AND e.kind='minecraft:player' "
            +"JOIN world_journal_death_inventory d ON d.op=o.id WHERE r.id=? AND r.world=? AND o.action=?")) {
            q.setString(1,id.toString()); q.setString(2,world.toString()); q.setString(3,JournalPlayerDeath.ACTION);
            try (var row=q.executeQuery()) {
                if (!row.next()) return null;
                var admin=row.getString(9);
                var result=new Receipt(id,world,UUID.fromString(row.getString(1)),row.getLong(3),row.getInt(4),
                    row.getInt(5),row.getInt(6),row.getLong(7),row.getString(8),admin==null?null:UUID.fromString(admin),
                    row.getString(10),Base64.getEncoder().encodeToString(row.getBytes(12)),row.getString(13),row.getString(2),drops);
                return result.digest().equals(row.getString(11)) ? result : null;
            }
        }
    }

    static Receipt preview(STEMCraftAPI api,JournalStore store,World world) {
        var lock=store.recovery(world.getUID());
        if (lock==null || lock.player()==null || lock.drops()==0 || !lock.cells().isEmpty())
            throw new IllegalArgumentException(UNPROVED);
        var saved=new Receipt[1];
        if (!api.database().transaction(c->saved[0]=read(c,lock.id(),world.getUID())))
            throw new IllegalStateException(UNPROVED);
        var receipt=saved[0];
        if (receipt==null || !lock.player().equals(receipt.subject()) || receipt.drops().size()!=lock.drops())
            throw new IllegalArgumentException(UNPROVED);
        var player=Bukkit.getPlayer(receipt.subject());
        if (player==null || !JournalPlayerDeath.available(player,world)
            || !receipt.inventory().equals(JournalPlayerTransfer.encode(player.getInventory().getContents())))
            throw new IllegalArgumentException("The original player must be online with the exact saved inventory and menus closed.");
        for (var d:receipt.drops()) {
            int x=d.x()>>4,z=d.z()>>4;
            if (!world.isChunkLoaded(x,z) || !world.getChunkAt(x,z).isEntitiesLoaded() || Bukkit.getEntity(d.entity())!=null)
                throw new IllegalArgumentException("Load the removal chunks and verify that the original drops are absent.");
        }
        return receipt;
    }

    static void complete(Connection c,JournalStore store,Receipt r) throws SQLException {
        if (!r.equals(read(c,r.id(),r.world()))) throw new SQLException(UNPROVED);
        store.appendEntities(c,List.of(new JournalEntityAudit.Entry(0,r.world(),r.time(),r.x(),r.y(),r.z(),
            r.subject(),"minecraft:player","player-death-return","death #"+r.operation(),r.actor(),r.admin(),r.mode())));
        try (var receipt=c.prepareStatement("DELETE FROM "+TABLE+" WHERE intent=?");
             var account=c.prepareStatement("DELETE FROM world_journal_recovery_players WHERE intent=? AND player=?")) {
            receipt.setString(1,r.id().toString());
            account.setString(1,r.id().toString()); account.setString(2,r.subject().toString());
            if (receipt.executeUpdate()!=1 || account.executeUpdate()!=1) throw new SQLException(UNPROVED);
        }
    }

    static void reconcile(STEMCraftAPI api,JournalStore store,World world,Receipt expected,String actor,UUID admin,String mode) {
        if (!Bukkit.isPrimaryThread() || Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording()
            || !expected.equals(preview(api,store,world))) throw new IllegalArgumentException("The saved death return changed.");
        new JournalRollbackIntents(api,world.getUID(),(c,plan)->{
            complete(c,store,expected);
            store.append(c,world.getUID(),System.currentTimeMillis(),actor,admin,mode,"journal-death-reconciled",List.of());
        },expected.drops().stream().map(Drop::original).toList()).finish(expected.id(),
            new JournalRollbackPlanner.Plan(List.of(),List.of(),java.util.Map.of()));
    }
}

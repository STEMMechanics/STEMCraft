package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.database.DatabaseTransaction;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Locale;
import java.util.UUID;

final class JournalStore {
    record Change(int x, int y, int z, String before, String after, byte[] beforeItems, byte[] afterItems, boolean reversible) {}
    record Entry(long id, long operation, UUID world, long time, String actor, String mode, String action, Change change,
                 UUID incidentId) {
        Entry(long id,long operation,UUID world,long time,String actor,String mode,String action,Change change) {
            this(id,operation,world,time,actor,mode,action,change,null);
        }
    }
    /** Immutable block-coordinate origin captured before a preview is first built. */
    record Radius(int x,int y,int z,int blocks) {
        Radius {
            if (blocks<1 || blocks>128) throw new IllegalArgumentException("Radius must be 1–128 blocks.");
        }
    }
    record Filter(UUID world, Long from, Long until, String player, String mode, Integer x, Integer y, Integer z,
                  String action, Long operation, UUID incidentId, Radius radius) {
        Filter(UUID world, Long from, Long until, String player, String mode, Integer x, Integer y, Integer z,
               String action, Long operation, UUID incidentId) {
            this(world,from,until,player,mode,x,y,z,action,operation,incidentId,null);
        }
        Filter withRadius(Radius value) {
            return new Filter(world,from,until,player,mode,x,y,z,action,operation,incidentId,value);
        }
        Filter(UUID world, Long from, Long until, String player, String mode, Integer x, Integer y, Integer z,
               String action, Long operation) {
            this(world,from,until,player,mode,x,y,z,action,operation,null);
        }
        Filter(UUID world, Long from, Long until, String player, String mode, Integer x, Integer y, Integer z) {
            this(world,from,until,player,mode,x,y,z,null,null);
        }
    }
    final STEMCraftAPI api;

    JournalStore(STEMCraftAPI api) { this.api = api; }

    void start() {
        transaction(c -> {
            try (var s = c.createStatement()) {
                s.execute("CREATE TABLE IF NOT EXISTS world_journal_operations(id INTEGER PRIMARY KEY AUTOINCREMENT, world TEXT NOT NULL, stamp INTEGER NOT NULL, actor TEXT, actor_uuid TEXT, mode TEXT, action TEXT NOT NULL)");
                s.execute("CREATE TABLE IF NOT EXISTS world_journal_changes(id INTEGER PRIMARY KEY AUTOINCREMENT, op INTEGER NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL, before_data TEXT NOT NULL, after_data TEXT NOT NULL, before_items BLOB, after_items BLOB, reversible INTEGER NOT NULL)");
                s.execute("CREATE INDEX IF NOT EXISTS world_journal_world_time ON world_journal_operations(world,stamp,id)");
                // Keep the original table name so early journal installs retain their water links.
                // The same operation-to-cause index also stores explicitly linked fire and vine incidents.
                s.execute("CREATE TABLE IF NOT EXISTS world_journal_water_causes(op INTEGER PRIMARY KEY, cause TEXT NOT NULL)");
                s.execute("CREATE INDEX IF NOT EXISTS world_journal_water_chain ON world_journal_water_causes(cause,op)");
                s.execute("CREATE INDEX IF NOT EXISTS world_journal_op ON world_journal_changes(op)");
                s.execute("CREATE INDEX IF NOT EXISTS world_journal_position ON world_journal_changes(x,y,z,op)");
                s.execute("CREATE TABLE IF NOT EXISTS world_journal_player_transfers(op INTEGER PRIMARY KEY, player TEXT NOT NULL,"
                    +" source TEXT NOT NULL, slot INTEGER NOT NULL, player_before TEXT NOT NULL, player_after TEXT NOT NULL)");
                s.execute("CREATE TRIGGER IF NOT EXISTS world_journal_player_transfer_retention AFTER DELETE ON world_journal_operations"
                    +" BEGIN DELETE FROM world_journal_player_transfers WHERE op=OLD.id; END");
                s.execute("CREATE TABLE IF NOT EXISTS world_journal_entities(op INTEGER PRIMARY KEY, entity TEXT NOT NULL,"
                    +" kind TEXT NOT NULL, cause TEXT NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL)");
                s.execute("CREATE TRIGGER IF NOT EXISTS world_journal_entity_retention AFTER DELETE ON world_journal_operations"
                    +" BEGIN DELETE FROM world_journal_entities WHERE op=OLD.id; END");
                s.execute("CREATE TABLE IF NOT EXISTS world_journal_death_inventory("
                    +"op INTEGER PRIMARY KEY,slots INTEGER NOT NULL,contents BLOB NOT NULL)");
                s.execute("CREATE TRIGGER IF NOT EXISTS world_journal_death_retention AFTER DELETE ON world_journal_operations"
                    +" BEGIN DELETE FROM world_journal_death_inventory WHERE op=OLD.id; END");
                s.execute("CREATE TABLE IF NOT EXISTS world_journal_recovery(id TEXT PRIMARY KEY, world TEXT NOT NULL UNIQUE, stamp INTEGER NOT NULL)");
                s.execute("CREATE TABLE IF NOT EXISTS world_journal_world_overrides(world TEXT NOT NULL PRIMARY KEY COLLATE BINARY, enabled INTEGER NOT NULL CHECK(enabled IN (0,1)))");
                s.execute("CREATE TABLE IF NOT EXISTS world_journal_checkpoints(world TEXT NOT NULL, name TEXT NOT NULL, op INTEGER NOT NULL, stamp INTEGER NOT NULL, PRIMARY KEY(world,name))");
            }
        });
    }

    record PendingOperation(UUID world,long time,String actor,UUID actorId,String mode,String action,List<Change> changes,
                            UUID incidentId) {
        PendingOperation(UUID world,long time,String actor,UUID actorId,String mode,String action,List<Change> changes) {
            this(world,time,actor,actorId,mode,action,changes,null);
        }
    }
    void appendBatch(List<PendingOperation> operations) {
        if (operations.isEmpty()) return;
        transaction(c -> {
            for (var operation: operations) append(c,operation.world(),operation.time(),operation.actor(),
                operation.actorId(),operation.mode(),operation.action(),operation.changes(),operation.incidentId());
        });
    }
    long append(java.sql.Connection c, UUID world,long time,String actor,UUID actorId,String mode,String action,List<Change> changes) throws SQLException {
        return append(c,world,time,actor,actorId,mode,action,changes,null);
    }

    private long append(java.sql.Connection c, UUID world,long time,String actor,UUID actorId,String mode,String action,
                        List<Change> changes,UUID incidentId) throws SQLException {
            try (var s = c.prepareStatement("INSERT INTO world_journal_operations(world,stamp,actor,actor_uuid,mode,action) VALUES(?,?,?,?,?,?)")) {
                s.setString(1, world.toString());
                s.setLong(2, time);
                s.setString(3, actor);
                s.setString(4, actorId == null ? null : actorId.toString());
                s.setString(5, mode);
                s.setString(6, action);
                s.executeUpdate();
            }
            long operation;
            try (var s = c.createStatement(); var r = s.executeQuery("SELECT last_insert_rowid()")) {
                if (!r.next()) throw new SQLException("Missing journal operation ID");
                operation = r.getLong(1);
            }
            if (incidentId!=null) {
                try (var s=c.prepareStatement("INSERT INTO world_journal_water_causes(op,cause) VALUES(?,?)")) {
                    s.setLong(1,operation);
                    s.setString(2,incidentId.toString());
                    s.executeUpdate();
                }
            }
            try (var s = c.prepareStatement("INSERT INTO world_journal_changes(op,x,y,z,before_data,after_data,before_items,after_items,reversible) VALUES(?,?,?,?,?,?,?,?,?)")) {
                for (var change : changes) {
                    s.setLong(1, operation);
                    s.setInt(2, change.x());
                    s.setInt(3, change.y());
                    s.setInt(4, change.z());
                    s.setString(5, change.before());
                    s.setString(6, change.after());
                    s.setBytes(7, change.beforeItems());
                    s.setBytes(8, change.afterItems());
                    s.setBoolean(9, change.reversible());
                    s.addBatch();
                }
                s.executeBatch();
            }
            return operation;
    }

    long appendPlayerTransfer(long stamp,String actor,String mode,JournalPlayerTransfer.Transfer move) {
        long[] id=new long[1];
        transaction(c -> {
            id[0]=append(c,move.cell().world(),stamp,actor,move.player(),mode,"player-container-transfer",
                playerTransferChanges(move,false));
            try (var row=c.prepareStatement("INSERT INTO world_journal_player_transfers(op,player,source,slot,player_before,player_after) VALUES(?,?,?,?,?,?)")) {
                row.setLong(1,id[0]);
                row.setString(2,move.player().toString());
                row.setString(3,move.source().name());
                row.setInt(4,move.sourceSlot());
                row.setString(5,move.before().playerStorage());
                row.setString(6,move.after().playerStorage());
                row.executeUpdate();
            }
        });
        return id[0];
    }

    JournalPlayerTransfer.Transfer playerTransfer(UUID world,long operation) {
        var moves=new ArrayList<JournalPlayerTransfer.Transfer>();
        transaction(c -> {
            try (var q=c.prepareStatement("SELECT t.player,t.source,t.slot,t.player_before,t.player_after,b.x,b.y,b.z,"
                +"b.before_data,b.before_items,b.after_items FROM world_journal_player_transfers t "
                +"JOIN world_journal_operations o ON o.id=t.op JOIN world_journal_changes b ON b.op=t.op "
                +"WHERE o.world=? AND o.id=? AND o.action='player-container-transfer' ORDER BY b.id LIMIT 3")) {
                q.setString(1,world.toString());
                q.setLong(2,operation);
                try (var r=q.executeQuery()) {
                    while (r.next()) {
                        var cell=new JournalRollbackPlanner.Cell(world,r.getInt(6),r.getInt(7),r.getInt(8));
                        var before=new JournalPlayerTransfer.Snapshot(r.getString(4),encodeStorage(r.getBytes(10)));
                        var after=new JournalPlayerTransfer.Snapshot(r.getString(5),encodeStorage(r.getBytes(11)));
                        moves.add(new JournalPlayerTransfer.Transfer(UUID.fromString(r.getString(1)),cell,r.getString(9),
                            JournalPlayerTransfer.Side.valueOf(r.getString(2)),r.getInt(3),before,after));
                    }
                }
            }
        });
        if (moves.isEmpty()) return null;
        var first=moves.getFirst();
        if (!JournalPlayerTransfer.doubleSource(first.source())) return moves.size()==1 ? first : null;
        if (moves.size()!=2) return null;
        var second=moves.get(1);
        if (first.cell().equals(second.cell())) return null;
        return new JournalPlayerTransfer.Transfer(first.player(),first.cell(),first.chestData(),first.source(),first.sourceSlot(),
            new JournalPlayerTransfer.Snapshot(first.before().playerStorage(),
                JournalDoubleChest.join(first.before().chestStorage(),second.before().chestStorage())),
            new JournalPlayerTransfer.Snapshot(first.after().playerStorage(),
                JournalDoubleChest.join(first.after().chestStorage(),second.after().chestStorage())),
            new JournalPlayerTransfer.ChestHalf(second.cell(),second.chestData()));
    }

    static List<Change> playerTransferChanges(JournalPlayerTransfer.Transfer move,boolean rollback) {
        return move.physicalChests().stream().map(half -> {
            var p=half.cell();
            return new Change(p.x(),p.y(),p.z(),half.blockData(),half.blockData(),
                decodeStorage(rollback ? half.after() : half.before()),decodeStorage(rollback ? half.before() : half.after()),false);
        }).toList();
    }

    void appendEntities(List<JournalEntityAudit.Entry> entities) {
        if (entities.isEmpty()) return;
        transaction(c -> appendEntities(c,entities));
    }

    void appendEntities(Connection c,List<JournalEntityAudit.Entry> entities) throws SQLException {
        try (var row=c.prepareStatement(
                "INSERT INTO world_journal_entities(op,entity,kind,cause,x,y,z) VALUES(?,?,?,?,?,?,?)")) {
            for (var entry:entities) {
                long id=append(c,entry.world(),entry.time(),entry.actor(),entry.player(),entry.mode(),
                    entry.action(),List.of());
                row.setLong(1,id);
                row.setString(2,entry.entity().toString()); row.setString(3,entry.kind()); row.setString(4,entry.cause());
                row.setInt(5,entry.x()); row.setInt(6,entry.y()); row.setInt(7,entry.z());
                if (row.executeUpdate()!=1) throw new SQLException("Could not record the observed entity event.");
                if (entry.inventory()!=null) try (var q=c.prepareStatement(
                        "INSERT INTO world_journal_death_inventory(op,slots,contents) VALUES(?,?,?)")) {
                    q.setLong(1,id);
                    q.setInt(2,entry.inventory().slots());
                    q.setBytes(3,decodeStorage(entry.inventory().contents()));
                    if (q.executeUpdate()!=1) throw new SQLException("Could not record the death inventory.");
                }
            }
        }
    }

    List<JournalEntityAudit.Entry> entities(UUID world,String player,String kind,Long since,Long operation,int limit) {
        var result=new ArrayList<JournalEntityAudit.Entry>();
        var args=new ArrayList<Object>();
        args.add(world.toString());
        var sql=new StringBuilder("SELECT o.id,o.stamp,e.x,e.y,e.z,e.entity,e.kind,o.action,e.cause,"
            +"o.actor,o.actor_uuid,o.mode"+(operation==null ? "" : ",d.slots,d.contents")
            +" FROM world_journal_operations o JOIN world_journal_entities e ON e.op=o.id"
            +(operation==null ? "" : " LEFT JOIN world_journal_death_inventory d ON d.op=o.id")+" WHERE o.world=?");
        add(sql,args,"o.id=?",operation); add(sql,args,"o.stamp>=?",since);
        add(sql,args,"lower(o.actor)=?",player==null?null:player.toLowerCase(Locale.ROOT));
        add(sql,args,"e.kind=?",kind);
        args.add(limit);
        transaction(c -> {
            try (var q=c.prepareStatement(sql+" ORDER BY o.id DESC LIMIT ?")) {
                bind(q,args);
                try (var rows=q.executeQuery()) {
                    while (rows.next()) {
                        String raw=rows.getString(11);
                        var data=operation==null ? null : rows.getBytes(14);
                        var inventory=data==null ? null : new JournalEntityAudit.DeathInventory(rows.getInt(13),encodeStorage(data));
                        result.add(new JournalEntityAudit.Entry(rows.getLong(1),world,rows.getLong(2),rows.getInt(3),
                            rows.getInt(4),rows.getInt(5),UUID.fromString(rows.getString(6)),rows.getString(7),
                            rows.getString(8),rows.getString(9),rows.getString(10),raw==null?null:UUID.fromString(raw),
                            rows.getString(12),inventory));
                    }
                }
            }
        });
        return List.copyOf(result);
    }

    private static byte[] decodeStorage(String contents) { return java.util.Base64.getDecoder().decode(contents); }
    private static String encodeStorage(byte[] bytes) { return java.util.Base64.getEncoder().encodeToString(bytes); }

    private static final String COLUMNS="SELECT b.id,o.id,o.world,o.stamp,o.actor,o.mode,o.action,b.x,b.y,b.z,"
        +"b.before_data,b.after_data,b.before_items,b.after_items,b.reversible,w.cause FROM ";
    private static final String ENTRIES="world_journal_changes b JOIN world_journal_operations o ON b.op=o.id "
        +"LEFT JOIN world_journal_water_causes w ON w.op=o.id WHERE o.world=?";

    /** Expand complete selected operations (even outside a radius), then check every later
     * edit on their cells, regardless of the actor, timestamp or action filter. */
    List<Entry> findRollbackHistory(UUID world,List<Entry> selected,int limit) {
        if (selected.isEmpty()) return List.of();
        List<Object> args=new ArrayList<>(selected.stream().map(Entry::operation).distinct().toList());
        String ids=String.join(",",java.util.Collections.nCopies(args.size(),"?"));
        String cells="WITH affected AS (SELECT x,y,z,MIN(op) first_op FROM world_journal_changes "
            +"WHERE op IN ("+ids+") GROUP BY x,y,z) ";
        args.add(world.toString());
        // Drive SQLite from the small cell set into the position index, even without ANALYZE.
        return entries(cells+COLUMNS+"affected a CROSS JOIN "+ENTRIES
            +" AND b.x=a.x AND b.y=a.y AND b.z=a.z AND b.op>=a.first_op",args,limit);
    }

    List<Entry> find(Filter f, long after, int limit) {
        var sql = new StringBuilder(COLUMNS+ENTRIES+" AND o.id>?");
        List<Object> args = new ArrayList<>(List.of(f.world().toString(), after));
        add(sql, args, "o.stamp>=?", f.from());
        add(sql, args, "o.stamp<=?", f.until());
        add(sql, args, "(lower(o.actor)=? OR o.actor_uuid=?)", f.player() == null ? null : f.player().toLowerCase(Locale.ROOT));
        if (f.player() != null) args.add(f.player().toLowerCase(Locale.ROOT));
        add(sql, args, "o.mode=?", f.mode());
        add(sql, args, "o.action=?", f.action());
        add(sql, args, "o.id=?", f.operation());
        add(sql, args, "w.cause=?", f.incidentId()==null ? null : f.incidentId().toString());
        add(sql, args, "b.x=?", f.x()); add(sql, args, "b.y=?", f.y()); add(sql, args, "b.z=?", f.z());
        if (f.radius()!=null) addRadius(sql,args,"b",f.radius());
        return entries(sql.toString(),args,limit);
    }

    private List<Entry> entries(String sql,List<Object> args,int limit) {
        List<Entry> entries=new ArrayList<>();
        args.add(limit);
        transaction(c -> {
            try (var s = c.prepareStatement(sql + " ORDER BY b.id DESC LIMIT ?")) {
                bind(s, args);
                try (var r = s.executeQuery()) {
                    while (r.next()) {
                        String incidentId=r.getString(16);
                        entries.add(new Entry(r.getLong(1),r.getLong(2),UUID.fromString(r.getString(3)),
                        r.getLong(4),r.getString(5),r.getString(6),r.getString(7),new Change(r.getInt(8),r.getInt(9),r.getInt(10),
                        r.getString(11),r.getString(12),r.getBytes(13),r.getBytes(14),r.getBoolean(15)),incidentId==null ? null : UUID.fromString(incidentId)));
                    }
                }
            }
        });
        return List.copyOf(entries);
    }

    // Clean shutdown markers are consumed once. A crash or failed flush cannot
    // accidentally inherit continuity from an older successful shutdown.
    record Boundary(long operation,long time) {}
    Map<UUID,Boundary> beginHistory() {
        var floors=new LinkedHashMap<UUID,Boundary>();
        transaction(c -> {
            try (var s=c.createStatement()) {
                s.execute("CREATE TABLE IF NOT EXISTS world_journal_history(world TEXT PRIMARY KEY, after_op INTEGER NOT NULL, started INTEGER NOT NULL)");
                try (var rows=s.executeQuery("SELECT world,after_op,started FROM world_journal_history")) {
                    while (rows.next()) floors.put(UUID.fromString(rows.getString(1)),new Boundary(rows.getLong(2),rows.getLong(3)));
                }
                s.executeUpdate("DELETE FROM world_journal_history");
            }
        });
        return floors;
    }

    void endHistory(Map<UUID,Boundary> floors) {
        transaction(c -> {
            try (var s=c.prepareStatement("INSERT INTO world_journal_history(world,after_op,started) VALUES(?,?,?)")) {
                for (var entry:floors.entrySet()) {
                    bind(s,List.of(entry.getKey().toString(),entry.getValue().operation(),entry.getValue().time()));
                    s.addBatch();
                }
                s.executeBatch();
            }
        });
    }

    void interruptHistory() {
        transaction(c -> {
            try (var s=c.createStatement()) {
                if (hasTable(c,"world_journal_history")) s.executeUpdate("DELETE FROM world_journal_history");
            }
        });
    }

    long lastOperation() {
        long[] last={0};
        transaction(c -> {
            try (var s=c.createStatement(); var row=s.executeQuery("SELECT seq FROM sqlite_sequence WHERE name='world_journal_operations'")) {
                if (row.next()) last[0]=row.getLong(1);
            }
        });
        return last[0];
    }

    /** Runtime overrides are deliberately separate from event retention and preserve exact world names. */
    Map<String,Boolean> worldOverrides() {
        Map<String,Boolean> overrides=new LinkedHashMap<>();
        transaction(c -> {
            try (var query=c.prepareStatement("SELECT world,enabled FROM world_journal_world_overrides");
                 var rows=query.executeQuery()) {
                while (rows.next()) overrides.put(rows.getString(1),rows.getBoolean(2));
            }
        });
        return Map.copyOf(overrides);
    }

    void setWorldOverride(String world,boolean enabled) {
        validateWorldName(world);
        transaction(c -> setWorldOverride(c,world,enabled));
    }

    private static void validateWorldName(String name) {
        if (name==null || name.isBlank() || name.length()>256 || name.indexOf(0)>=0)
            throw new IllegalArgumentException("Invalid world name.");
    }

    private static void setWorldOverride(java.sql.Connection c,String world,boolean enabled) throws SQLException {
        try (var query=c.prepareStatement("INSERT INTO world_journal_world_overrides(world,enabled) VALUES(?,?) ON CONFLICT(world) DO UPDATE SET enabled=excluded.enabled")) {
            query.setString(1,world);
            query.setBoolean(2,enabled);
            query.executeUpdate();
        }
    }

    record PurgePlan(UUID world,Long before,long maxOperation,long operations,long rows,List<Checkpoint> invalidatedCheckpoints) {
        PurgePlan { invalidatedCheckpoints=List.copyOf(invalidatedCheckpoints); }
        int checkpoints() { return invalidatedCheckpoints.size(); }
    }

    PurgePlan previewPurge(UUID world,Long before) {
        PurgePlan[] result={null};
        transaction(c -> {
            if (!hasRecovery(c,world)) result[0]=describePurge(c,world,before);
        });
        if (result[0]==null) throw new IllegalStateException("Resolve this world's unfinished rollback before purging.");
        return result[0];
    }

    void purge(UUID world,PurgePlan plan,String disableWorld) {
        if (!world.equals(plan.world())) throw new IllegalArgumentException("The purge preview belongs to another world.");
        if (disableWorld!=null) validateWorldName(disableWorld);
        String[] blocked={null};
        transaction(c -> {
            if (hasRecovery(c,world)) {
                blocked[0]="Resolve this world's unfinished rollback before purging.";
                return;
            }
            var current=describePurge(c,world,plan.before());
            if (!plan.equals(current)) {
                blocked[0]="The records or checkpoints changed. Preview the purge again.";
                return;
            }
            if (current.operations()>0) {
                String scope="SELECT id FROM world_journal_operations WHERE world=? AND id<=?"
                    + (plan.before()==null ? "" : " AND stamp<?");
                List<Object> arguments=new ArrayList<>(List.of(world.toString(),plan.maxOperation()));
                if (plan.before()!=null) arguments.add(plan.before());
                executeDelete(c,"DELETE FROM world_journal_water_causes WHERE op IN ("+scope+")",arguments);
                long changes=executeDelete(c,"DELETE FROM world_journal_changes WHERE op IN ("+scope+")",arguments);
                long operations=executeDelete(c,"DELETE FROM world_journal_operations WHERE id IN ("+scope+")",arguments);
                if (changes!=plan.rows() || operations!=plan.operations())
                    throw new SQLException("Purge did not delete the exact previewed records.");
            }
            if (plan.checkpoints()>0) {
                long checkpoints=plan.before()==null
                    ? executeDelete(c,"DELETE FROM world_journal_checkpoints WHERE world=?",List.of(world.toString()))
                    : executeDelete(c,"DELETE FROM world_journal_checkpoints WHERE world=? AND op<?",
                        List.of(world.toString(),plan.maxOperation()));
                if (checkpoints!=plan.checkpoints()) throw new SQLException("Purge did not delete the exact previewed checkpoints.");
            }
            if (disableWorld!=null) setWorldOverride(c,disableWorld,false);
        });
        if (blocked[0]!=null) throw new IllegalStateException(blocked[0]);
    }

    record RecoveryCell(int x,int y,int z,String expected,String replacement) {}
    record Recovery(UUID id,long time,List<RecoveryCell> cells,int drops,UUID player,Long plainAfterOperation) {}

    /** Read interruption evidence without adopting a disk state or modifying the recovery lock. */
    Recovery recovery(UUID world) {
        var result=new Recovery[1];
        transaction(c -> {
            UUID id;
            long stamp;
            try (var q=c.prepareStatement("SELECT id,stamp FROM world_journal_recovery WHERE world=?")) {
                q.setString(1,world.toString());
                try (var rows=q.executeQuery()) {
                    if (!rows.next()) return;
                    id=UUID.fromString(rows.getString(1));
                    stamp=rows.getLong(2);
                }
            }
            var cells=new ArrayList<RecoveryCell>();
            boolean hasCells=hasTable(c,"world_journal_recovery_cells");
            if (hasCells) try (var q=c.prepareStatement(
                "SELECT x,y,z,expected,replacement FROM world_journal_recovery_cells WHERE intent=? ORDER BY x,y,z LIMIT 257")) {
                q.setString(1,id.toString());
                try (var rows=q.executeQuery()) {
                    while (rows.next()) cells.add(new RecoveryCell(rows.getInt(1),rows.getInt(2),rows.getInt(3),
                        rows.getString(4),rows.getString(5)));
                }
            }
            int drops=0;
            if (hasTable(c,"world_journal_recovery_drops")) try (var q=c.prepareStatement(
                "SELECT count(*) FROM world_journal_recovery_drops WHERE intent=?")) {
                q.setString(1,id.toString());
                try (var rows=q.executeQuery()) { if (rows.next()) drops=rows.getInt(1); }
            }
            UUID player=null;
            if (hasTable(c,"world_journal_recovery_players")) try (var q=c.prepareStatement(
                "SELECT player FROM world_journal_recovery_players WHERE intent=?")) {
                q.setString(1,id.toString());
                try (var rows=q.executeQuery()) { if (rows.next()) player=UUID.fromString(rows.getString(1)); }
            }
            Long plain=null;
            if (hasTable(c,"world_journal_recovery_plain")) try (var q=c.prepareStatement(
                "SELECT last_operation FROM world_journal_recovery_plain WHERE intent=?")) {
                q.setString(1,id.toString());
                try (var rows=q.executeQuery()) { if (rows.next()) plain=rows.getLong(1); }
            }
            result[0]=new Recovery(id,stamp,List.copyOf(cells),drops,player,plain);
        });
        return result[0];
    }

    record MobRecovery(UUID original,UUID replacement) {}
    MobRecovery mobRecovery(UUID id) {
        var result=new MobRecovery[1];
        transaction(c -> {
            if (!hasTable(c,"world_journal_recovery_mob")) return;
            try (var q=c.prepareStatement("SELECT original,replacement FROM world_journal_recovery_mob WHERE intent=?")) {
                q.setString(1,id.toString());
                try (var rows=q.executeQuery()) {
                    if (rows.next()) result[0]=new MobRecovery(UUID.fromString(rows.getString(1)),UUID.fromString(rows.getString(2)));
                }
            }
        });
        return result[0];
    }

    /** Completion and clearing the matching unfinished intent are committed together. */
    void resolvePlainRecovery(UUID world,Recovery recovery,String actor,UUID actorId,String mode,List<Change> evidence) {
        transaction(c -> {
            try (var q=c.prepareStatement("SELECT 1 FROM world_journal_recovery r "
                +"JOIN world_journal_recovery_plain p ON r.id=p.intent "
                +"WHERE r.id=? AND r.world=? AND p.last_operation=?")) {
                q.setString(1,recovery.id().toString()); q.setString(2,world.toString());
                q.setLong(3,recovery.plainAfterOperation());
                try (var rows=q.executeQuery()) { if (!rows.next()) throw new SQLException("Recovery witness changed."); }
            }
            append(c,world,System.currentTimeMillis(),actor,actorId,mode,"journal-recovery-cancel",evidence);
            JournalRollbackIntents.deletePlainMarker(c,recovery.id());
            try (var cells=c.prepareStatement("DELETE FROM world_journal_recovery_cells WHERE intent=?");
                 var header=c.prepareStatement("DELETE FROM world_journal_recovery WHERE id=? AND world=?")) {
                cells.setString(1,recovery.id().toString());
                if (cells.executeUpdate()!=recovery.cells().size()) throw new SQLException("Recovery cells changed.");
                header.setString(1,recovery.id().toString()); header.setString(2,world.toString());
                if (header.executeUpdate()!=1) throw new SQLException("Recovery lock changed.");
            }
        });
    }

    static boolean hasTable(java.sql.Connection c,String table) throws SQLException {
        try (var q=c.prepareStatement("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?")) {
            q.setString(1,table);
            try (var r=q.executeQuery()) { return r.next(); }
        }
    }

    private static boolean hasRecovery(java.sql.Connection c,UUID world) throws SQLException {
        try (var q=c.prepareStatement("SELECT 1 FROM world_journal_recovery WHERE world=?")) {
            q.setString(1,world.toString());
            try (var r=q.executeQuery()) { return r.next(); }
        }
    }

    private static PurgePlan describePurge(java.sql.Connection c,UUID world,Long before) throws SQLException {
        String scope="world=?" + (before==null ? "" : " AND stamp<?");
        List<Object> args=before==null ? List.of(world.toString()) : List.of(world.toString(),before);
        long maximum,operations,changes;
        try (var q=c.prepareStatement("SELECT COALESCE(MAX(id),0),COUNT(*) FROM world_journal_operations WHERE "+scope)) {
            bind(q,args);
            try (var r=q.executeQuery()) {
                if (!r.next()) throw new SQLException("Purge preview query returned no results.");
                maximum=r.getLong(1); operations=r.getLong(2);
            }
        }
        try (var q=c.prepareStatement("SELECT COUNT(*) FROM world_journal_changes WHERE op IN (SELECT id FROM world_journal_operations WHERE "+scope+")")) {
            bind(q,args);
            try (var r=q.executeQuery()) {
                if (!r.next()) throw new SQLException("Purge change count returned no results.");
                changes=r.getLong(1);
            }
        }
        var checkpoints=new ArrayList<Checkpoint>();
        String checkpointScope=before==null ? "world=?" : "world=? AND op<?";
        try (var q=c.prepareStatement("SELECT name,op,stamp FROM world_journal_checkpoints WHERE "+checkpointScope+" ORDER BY name")) {
            bind(q,before==null ? List.of(world.toString()) : List.of(world.toString(),maximum));
            try (var r=q.executeQuery()) {
                while (r.next()) checkpoints.add(new Checkpoint(r.getString(1),r.getLong(2),r.getLong(3)));
            }
        }
        return new PurgePlan(world,before,maximum,operations,changes,checkpoints);
    }

    private static long executeDelete(java.sql.Connection c,String sql,List<?> values) throws SQLException {
        try (var q=c.prepareStatement(sql)) {
            bind(q,values);
            return q.executeLargeUpdate();
        }
    }

    void checkpoint(UUID world, String name, long time) {
        transaction(c -> {
            try (var s = c.prepareStatement("INSERT INTO world_journal_checkpoints(world,name,op,stamp) SELECT ?,?,COALESCE((SELECT seq FROM sqlite_sequence WHERE name='world_journal_operations'),0),?")) {
                bind(s,List.of(world.toString(),name,time));
                s.executeUpdate();
            }
        });
    }

    record Checkpoint(String name, long operation, long time) {}
    List<Checkpoint> checkpoints(UUID world) {
        List<Checkpoint> found = new ArrayList<>();
        transaction(c -> {
            try (var s = c.prepareStatement("SELECT name,op,stamp FROM world_journal_checkpoints WHERE world=? ORDER BY name")) {
                s.setString(1,world.toString());
                try (var r = s.executeQuery()) {
                    while (r.next()) found.add(new Checkpoint(r.getString(1),r.getLong(2),r.getLong(3)));
                }
            }
        });
        return List.copyOf(found);
    }

    boolean release(UUID world, String name) {
        int[] count = {0};
        transaction(c -> {
            try (var s = c.prepareStatement("DELETE FROM world_journal_checkpoints WHERE world=? AND name=?")) {
                bind(s,List.of(world.toString(),name));
                count[0] = s.executeUpdate();
            }
        });
        return count[0] > 0;
    }

    void prune(long cutoff) {
        transaction(c -> {
            try (var s = c.createStatement()) {
                s.execute("CREATE TEMP TABLE IF NOT EXISTS journal_expired_ids(id INTEGER PRIMARY KEY)");
                s.executeUpdate("DELETE FROM journal_expired_ids");
                try (var p = c.prepareStatement("INSERT INTO journal_expired_ids SELECT o.id FROM world_journal_operations o WHERE o.stamp<? AND NOT EXISTS (SELECT 1 FROM world_journal_checkpoints k WHERE k.world=o.world AND k.op<o.id) ORDER BY o.id LIMIT 5000")) {
                    p.setLong(1,cutoff);
                    p.executeUpdate();
                }
                s.executeUpdate("DELETE FROM world_journal_water_causes WHERE op IN (SELECT id FROM journal_expired_ids)");
                s.executeUpdate("DELETE FROM world_journal_changes WHERE op IN (SELECT id FROM journal_expired_ids)");
                s.executeUpdate("DELETE FROM world_journal_operations WHERE id IN (SELECT id FROM journal_expired_ids)");
            }
        });
    }

    /** One bounded spatial batch; include unlinked flow and unrelated edits to any footprint position. */
    Map<JournalRollbackPlanner.Cell,List<Entry>> poolHistory(UUID world,long start,
                                                              java.util.Set<JournalRollbackPlanner.Cell> positions) {
        if (positions.isEmpty() || positions.size()>200 || positions.stream().anyMatch(p -> !p.world().equals(world)))
            throw new IllegalArgumentException("Basin history footprint exceeds its safe limit.");
        String values=String.join(",",java.util.Collections.nCopies(positions.size(),"(?,?,?)"));
        var result=new LinkedHashMap<JournalRollbackPlanner.Cell,List<Entry>>();
        var args=new ArrayList<Object>();
        for (var p:positions) { args.add(p.x()); args.add(p.y()); args.add(p.z()); }
        args.add(world.toString()); args.add(start);
        String sql="WITH scope(x,y,z) AS (VALUES "+values+") "
            +"SELECT b.id,o.id,o.stamp,o.actor,o.mode,o.action,b.x,b.y,b.z,b.before_data,b.after_data,"
            +"b.before_items,b.after_items,b.reversible,w.cause FROM scope "
            +"JOIN world_journal_changes b ON scope.x=b.x AND scope.y=b.y AND scope.z=b.z "
            +"JOIN world_journal_operations o ON b.op=o.id LEFT JOIN world_journal_water_causes w ON w.op=o.id "
            +"WHERE o.world=? AND o.stamp>=? ORDER BY b.id ASC LIMIT 4097";
        transaction(c -> {
            try (var statement=c.prepareStatement(sql)) {
                bind(statement,args);
                try (var rows=statement.executeQuery()) {
                    int count=0;
                    while (rows.next()) {
                        if (++count>4096) throw new IllegalArgumentException("Too much intervening basin history.");
                        var cell=new JournalRollbackPlanner.Cell(world,rows.getInt(7),rows.getInt(8),rows.getInt(9));
                        String cause=rows.getString(15);
                        var change=new Change(cell.x(),cell.y(),cell.z(),rows.getString(10),rows.getString(11),
                            rows.getBytes(12),rows.getBytes(13),rows.getBoolean(14));
                        result.computeIfAbsent(cell,ignored -> new ArrayList<>()).add(new Entry(rows.getLong(1),
                            rows.getLong(2),world,rows.getLong(3),rows.getString(4),rows.getString(5),rows.getString(6),
                            change,cause==null ? null : UUID.fromString(cause)));
                    }
                }
            }
        });
        return result;
    }

    private static void addRadius(StringBuilder sql,List<Object> args,String alias,Radius radius) {
        // Callers supply fixed SQL aliases only. Long arithmetic avoids wrapping an extreme origin's bounds.
        for (String axis:List.of("x","y","z")) {
            long center=switch (axis) { case "x" -> radius.x(); case "y" -> radius.y(); default -> radius.z(); };
            sql.append(" AND ").append(alias).append('.').append(axis).append(" BETWEEN ? AND ?");
            args.add(center-radius.blocks());
            args.add(center+radius.blocks());
        }
        sql.append(" AND ((").append(alias).append(".x-?)*(").append(alias).append(".x-?)+(")
            .append(alias).append(".y-?)*(").append(alias).append(".y-?)+(")
            .append(alias).append(".z-?)*(").append(alias).append(".z-?))<=?");
        args.addAll(List.of(radius.x(),radius.x(),radius.y(),radius.y(),radius.z(),radius.z(),radius.blocks()*radius.blocks()));
    }

    private static void add(StringBuilder sql,List<Object> args,String expression,Object value) {
        if (value == null) return;
        sql.append(" AND ").append(expression);
        args.add(value);
    }
    private static void bind(PreparedStatement s,List<?> args) throws SQLException {
        for (int i=0;i<args.size();i++) s.setObject(i+1,args.get(i));
    }
    private void transaction(DatabaseTransaction action) {
        if (!api.database().transaction(action)) throw new IllegalStateException("Journal database operation failed.");
    }
}

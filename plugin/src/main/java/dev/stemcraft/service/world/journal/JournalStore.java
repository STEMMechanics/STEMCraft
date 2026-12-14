package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.database.DatabaseTransaction;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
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
    void append(java.sql.Connection c, UUID world,long time,String actor,UUID actorId,String mode,String action,List<Change> changes) throws SQLException {
        append(c,world,time,actor,actorId,mode,action,changes,null);
    }

    private void append(java.sql.Connection c, UUID world,long time,String actor,UUID actorId,String mode,String action,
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
    }

    List<Entry> find(Filter f, long after, int limit) {
        return find(f,after,limit,false);
    }

    /** A rollback also needs out-of-range members of operations touching the scope. */
    List<Entry> findRollbackHistory(UUID world,long after,Radius radius,int limit) {
        return find(new Filter(world,null,null,null,null,null,null,null).withRadius(radius),after,limit,true);
    }

    private List<Entry> find(Filter f, long after, int limit, boolean expandOperations) {
        List<Entry> entries = new ArrayList<>();
        var sql = new StringBuilder("SELECT b.id,o.id,o.world,o.stamp,o.actor,o.mode,o.action,b.x,b.y,b.z,b.before_data,b.after_data,b.before_items,b.after_items,b.reversible,w.cause FROM world_journal_changes b JOIN world_journal_operations o ON b.op=o.id LEFT JOIN world_journal_water_causes w ON w.op=o.id WHERE o.world=? AND o.id>?");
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
        if (f.radius()!=null) {
            if (expandOperations) {
                sql.append(" AND EXISTS (SELECT 1 FROM world_journal_changes spatial WHERE spatial.op=o.id");
                addRadius(sql,args,"spatial",f.radius());
                sql.append(")");
            } else addRadius(sql,args,"b",f.radius());
        }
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

    void checkpoint(UUID world, String name, long time) {
        transaction(c -> {
            try (var s = c.prepareStatement("INSERT INTO world_journal_checkpoints(world,name,op,stamp) SELECT ?,?,COALESCE(MAX(id),0),? FROM world_journal_operations")) {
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

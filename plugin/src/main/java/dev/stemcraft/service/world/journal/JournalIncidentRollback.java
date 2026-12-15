package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.util.BoundingBox;

import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;

import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;

/** Undo whole, verified fire or vine incidents. Never regenerate items or run block physics. */
final class JournalIncidentRollback implements JournalRollbackExecutor.WorldAccess {
    private static final Pattern FIRE_AGE=Pattern.compile("\\bage=[0-9]+,?");
    private final World world;
    private final JournalIncidentOrigins.Kind kind;

    JournalIncidentRollback(World world,JournalIncidentOrigins.Kind kind) { this.world=world; this.kind=kind; }

    static boolean fire(String data) { return material(data,"fire") || material(data,"soul_fire"); }
    static boolean vine(String data) { return material(data,"vine"); }
    private static boolean material(String data,String name) {
        return data!=null && (data.equals("minecraft:"+name) || data.startsWith("minecraft:"+name+"["));
    }
    static boolean incidentAction(String action) {
        return action.startsWith("fire-") || action.startsWith("vine-");
    }

    // Match the complete captured state, including colour, slab half and log axis.
    private static boolean fireRestorable(String data) {
        if (JournalPlacementRollback.isPlain(data)) return true;
        if (!JournalBuildingBlocks.supported(data) || data.startsWith("minecraft:crimson_")
            || data.startsWith("minecraft:warped_")) return false;
        return data.endsWith("_wool") || data.endsWith("_planks") || data.contains("_log[")
            || data.contains("_wood[") || data.startsWith("minecraft:bamboo_")
            || data.startsWith("minecraft:stripped_bamboo_") || data.startsWith("minecraft:hay_block[")
            || data.equals("minecraft:bookshelf")
            || data.contains("_slab[") && JournalBuildingBlocks.supported(data.substring(0,data.indexOf("_slab["))+"_planks");
    }

    private static boolean validTransition(JournalIncidentOrigins.Kind kind,String action,String before,String after) {
        boolean empty=JournalWaterRollback.air(before);
        if (kind==JournalIncidentOrigins.Kind.VINES) {
            return switch (action) {
                case "vine-root" -> empty && vine(after);
                case "vine-spread" -> (empty || vine(before)) && vine(after);
                case "vine-grow" -> vine(before) && vine(after);
                default -> false;
            };
        }
        return switch (action) {
            case "fire-root" -> empty && fire(after);
            case "fire-spread" -> (empty || fire(before)) && fire(after);
            case "fire-burn" -> fireRestorable(before) && (fire(after) || JournalWaterRollback.air(after));
            case "fire-fade" -> fire(before) && JournalWaterRollback.air(after);
            default -> false;
        };
    }

    static Plan plan(JournalIncidentOrigins.Kind kind,UUID cause,Set<Cell> footprint,
                     List<JournalStore.Entry> chain,List<JournalStore.Entry> newer,Function<Cell,String> live) {
        var first=chain.stream().min(Comparator.comparingLong(JournalStore.Entry::id));
        if (footprint.isEmpty() || first.isEmpty() || !first.get().action().equals(kind.root)
            || chain.stream().filter(row -> row.action().equals(kind.root)).count()!=1)
            throw incomplete();
        var ids=new HashSet<Long>();
        var coverage=new HashSet<Cell>();
        for (var row:chain) {
            var c=row.change();
            if (!cause.equals(row.incidentId()) || !c.reversible() || c.beforeItems()!=null || c.afterItems()!=null
                || !validTransition(kind,row.action(),c.before(),c.after())) throw incomplete();
            ids.add(row.id());
            coverage.add(new Cell(row.world(),c.x(),c.y(),c.z()));
        }
        if (!footprint.equals(coverage) || footprint.size()>JournalIncidentOrigins.MAX_CELLS) throw incomplete();
        var raw=new HashMap<Cell,String>();
        var normalized=new HashMap<Cell,String>();
        for (var cell:footprint) {
            String state=live.apply(cell);
            if (state==null) throw incomplete();
            raw.put(cell,state);
            normalized.put(cell,normalize(state));
        }
        var history=newer.stream().map(row -> {
            var c=row.change();
            return new Edit(row.id(),row.operation(),new Cell(row.world(),c.x(),c.y(),c.z()),
                normalize(c.before()),normalize(c.after()),ids.contains(row.id()));
        }).toList();
        var plan=JournalRollbackPlanner.plan(history,ids,normalized);
        if (!plan.skippedOperations().isEmpty()) throw incomplete();
        var changes=new ArrayList<Change>();
        for (var change:plan.changes()) {
            if (!JournalWaterRollback.air(change.replacement()) && !(kind==JournalIncidentOrigins.Kind.FIRE
                && fireRestorable(change.replacement()))) throw incomplete();
            changes.add(new Change(change.cell(),raw.get(change.cell()),change.replacement()));
        }
        // Extinguish first, then restore solids. For vines, remove top before descendants.
        changes.sort(Comparator.<Change>comparingInt(c -> JournalWaterRollback.air(c.replacement()) ? 0 : 1)
            .thenComparing(Comparator.comparingInt((Change c) -> c.cell().y()).reversed()));
        return new Plan(changes,plan.appliedEditIds(),plan.skippedOperations());
    }

    static boolean samePreview(Plan saved,Plan current) {
        if (!saved.appliedEditIds().equals(current.appliedEditIds())
            || !saved.skippedOperations().equals(current.skippedOperations())
            || saved.changes().size()!=current.changes().size()) return false;
        for (int i=0;i<saved.changes().size();i++) {
            var before=saved.changes().get(i);
            var now=current.changes().get(i);
            if (!before.cell().equals(now.cell()) || !before.replacement().equals(now.replacement())
                || !normalize(before.expected()).equals(normalize(now.expected()))) return false;
        }
        return true;
    }

    private static String normalize(String data) {
        // Fire's random age increments do not change the incident. Other state must match.
        return fire(data) ? FIRE_AGE.matcher(data).replaceAll("").replace(",]","]") : data;
    }

    static boolean closedBoundary(JournalIncidentOrigins.Kind kind,Set<Cell> footprint,Function<Cell,String> state) {
        int vertical=kind==JournalIncidentOrigins.Kind.FIRE ? 4 : 1;
        var checked=new HashSet<Cell>();
        for (var cell:footprint) for (int x=-1;x<=1;x++) for (int y=-vertical;y<=vertical;y++) for (int z=-1;z<=1;z++) {
            var other=new Cell(cell.world(),cell.x()+x,cell.y()+y,cell.z()+z);
            if (footprint.contains(other) || !checked.add(other)) continue;
            String data=state.apply(other);
            if (data==null || (kind==JournalIncidentOrigins.Kind.VINES ? vine(data)
                : fire(data) || material(data,"lava"))) return false;
        }
        return true;
    }

    private static IllegalArgumentException incomplete() {
        return new IllegalArgumentException("The incident has incomplete history, an unsupported change, or a newer edit.");
    }

    private Block block(Cell cell) {
        if (!cell.world().equals(world.getUID()) || cell.y()<world.getMinHeight() || cell.y()>=world.getMaxHeight()
            || !world.isChunkLoaded(cell.x()>>4,cell.z()>>4)) return null;
        return world.getBlockAt(cell.x(),cell.y(),cell.z());
    }
    @Override public String read(Cell cell) {
        Block block=block(cell);
        return block==null || block.getState() instanceof TileState ? null : block.getBlockData().getAsString();
    }
    String boundaryState(Cell cell) {
        if (cell.y()<world.getMinHeight() || cell.y()>=world.getMaxHeight()) return "minecraft:void_air";
        Block block=block(cell);
        return block==null ? null : block.getBlockData().getAsString();
    }

    @Override public boolean canWrite(Change change) {
        var c=change.cell();
        if (block(c)==null) return false;
        if (JournalWaterRollback.air(change.replacement()))
            return kind==JournalIncidentOrigins.Kind.VINES ? vine(change.expected()) : fire(change.expected());
        return kind==JournalIncidentOrigins.Kind.FIRE && fireRestorable(change.replacement())
            && (fire(change.expected()) || JournalWaterRollback.air(change.expected()))
            && world.getNearbyEntities(new BoundingBox(c.x(),c.y(),c.z(),c.x()+1,c.y()+1,c.z()+1)).isEmpty();
    }
    @Override public void write(Cell cell,String replacement) {
        var block=block(cell);
        if (block==null || !(JournalWaterRollback.air(replacement) || kind==JournalIncidentOrigins.Kind.FIRE
            && fireRestorable(replacement))) throw incomplete();
        block.setBlockData(Bukkit.createBlockData(replacement),false);
    }
    void apply(STEMCraftAPI api,JournalStore store,Plan plan,Set<Cell> footprint,String actor,UUID player,String mode) {
        if (!Bukkit.isPrimaryThread() || Bukkit.isTickingWorlds() || api.worlds().changes(world).isRecording()
            || !closedBoundary(kind,footprint,this::boundaryState)) throw incomplete();
        var durable=new JournalEnvironmentSettlement(api,store,world,this,
            kind==JournalIncidentOrigins.Kind.FIRE ? JournalEnvironmentSettlement.Kind.FIRE : JournalEnvironmentSettlement.Kind.VINES,actor,player,mode,List.of());
        JournalRollbackExecutor.apply(UUID.randomUUID(),plan,this,durable,JournalIncidentOrigins.MAX_CELLS);
    }
}

package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static dev.stemcraft.service.world.journal.JournalRollbackPlanner.*;

class JournalWaterBasinTest {
    private static final UUID WORLD=UUID.randomUUID(), A=UUID.randomUUID(), B=UUID.randomUUID();
    private static final String AIR="minecraft:air";
    private static final List<Cell> CHANNEL=java.util.stream.IntStream.rangeClosed(4,8)
        .mapToObj(x -> new Cell(WORLD,x,60,1)).toList();

    @Test void removingOneSourceLeavesTheOtherSourcesNativeLevels() {
        var plan=JournalWaterBasin.prove(CHANNEL,root(4),root(8),c -> rows(c.x()),c -> water(level(c.x())));
        assertEquals(List.of(new Change(CHANNEL.get(0),water(0),water(4)),
            new Change(CHANNEL.get(1),water(1),water(3))),plan.changes());
        assertEquals(List.of(4L,5L,6L,7L,8L),plan.appliedEditIds());
        var inverse=JournalWaterBasin.prove(CHANNEL.reversed(),root(8),root(4),c -> rows(c.x()),c -> water(level(c.x())));
        assertEquals(List.of(new Change(CHANNEL.get(4),water(0),water(4)),
            new Change(CHANNEL.get(3),water(1),water(3))),inverse.changes());
    }

    @Test void rejectsGapsPreExistingWaterAndUnobservedSources() {
        assertThrows(IllegalArgumentException.class,() -> JournalWaterBasin.prove(CHANNEL,root(4),root(8),
            c -> c.x()==6 ? List.of() : rows(c.x()),c -> water(level(c.x()))));
        assertThrows(IllegalArgumentException.class,() -> JournalWaterBasin.prove(CHANNEL,root(4),root(8),
            c -> c.x()==6 ? List.of(row(6,water(3),water(2),"flow",null)) : rows(c.x()),c -> water(level(c.x()))));
        assertThrows(IllegalArgumentException.class,() -> JournalWaterBasin.prove(CHANNEL,root(4),root(8),
            c -> rows(c.x()),c -> c.x()==6 ? water(0) : water(level(c.x()))));
    }

    @Test void aBranchBeyondTheRemainingSourcesReachDriesWithoutChangingThatSource() {
        var cells=new java.util.LinkedHashSet<>(CHANNEL);
        var extra=new Cell(WORLD,9,60,1);
        cells.add(extra);
        for(int z=2;z<=5;z++) cells.add(new Cell(WORLD,5,60,z));
        var dry=new Cell(WORLD,5,60,5);
        var roots=List.of(root(4),root(9));
        var levels=new java.util.HashMap<Cell,Integer>();
        for(var cell:cells)
            levels.put(cell,Math.min((cell.x()-4)+(cell.z()-1),9-cell.x()+cell.z()-1));
        var result=JournalWaterBasin.provePool(cells,roots.getFirst(),roots,c -> {
            if(c.x()==4 && c.z()==1) return List.of(roots.getFirst());
            if(c.x()==9 && c.z()==1) return List.of(roots.getLast());
            long id=c.x()*100L+c.z();
            return List.of(new JournalStore.Entry(id,id,WORLD,id,"tester","SURVIVAL","flow",
                new JournalStore.Change(c.x(),c.y(),c.z(),AIR,water(levels.get(c)),null,null,true)));
        },c -> water(levels.get(c)));
        assertTrue(result.changes().contains(new Change(dry,water(5),AIR)));
        assertTrue(result.changes().stream().noneMatch(c -> c.cell().equals(extra)));
    }

    @Test void refusesLaterNonWaterOrBucketChangesEvenWhenTheVisibleStateMatches() {
        assertThrows(IllegalArgumentException.class,() -> JournalWaterBasin.prove(CHANNEL,root(4),root(8),
            c -> c.x()==5 ? List.of(row(5,AIR,water(1),"place",null)) : rows(c.x()),c -> water(level(c.x()))));
    }

    @Test void vanillaSourceConversionCanRefillTheSelectedCell() {
        var middle=CHANNEL.get(2);
        var horizontal=List.of(CHANNEL.get(1),CHANNEL.get(3));
        assertTrue(JournalWaterBasin.regenerates(middle,horizontal,true));
        assertTrue(JournalWaterBasin.regenerates(middle,horizontal,null));
        assertFalse(JournalWaterBasin.regenerates(middle,horizontal,false));
        assertFalse(JournalWaterBasin.regenerates(middle,List.of(horizontal.getFirst(),horizontal.getFirst()),true));
        assertFalse(JournalWaterBasin.regenerates(middle,List.of(horizontal.getFirst(),new Cell(WORLD,7,61,1)),true));
    }

    @Test void steppedChannelRequiresOneRecordedFallAndNoOtherOutlets() {
        var source=CHANNEL.getFirst();
        var upper=CHANNEL.subList(0,3);
        var bottom=new Cell(WORLD,6,59,1);
        var middle=new Cell(WORLD,7,59,1);
        var remaining=new Cell(WORLD,8,59,1);
        var pool=new java.util.LinkedHashSet<>(upper);
        pool.addAll(List.of(bottom,middle,remaining));
        var records=new java.util.HashMap<Cell,JournalStore.Entry>();
        for (var point:pool) {
            int level=point.y()==60?point.x()-4 : point.x()==6?8:8-point.x();
            long id=records.size()+1;
            records.put(point,new JournalStore.Entry(id,id,WORLD,id,"Test","SURVIVAL",
                level==0?"bucket-empty":"flow",new JournalStore.Change(point.x(),point.y(),1,AIR,water(level),null,null,true),
                level==0?(point.equals(source)?A:B):null));
        }
        var roots=List.of(records.get(source),records.get(remaining));
        java.util.function.Supplier<Plan> plan=()->JournalWaterBasin.provePool(pool,roots.getFirst(),roots,
            point->records.containsKey(point)?List.of(records.get(point)):List.of(),
            point->records.containsKey(point)?records.get(point).change().after():AIR);
        var result=plan.get();
        assertEquals(4,result.changes().size());
        assertTrue(result.changes().contains(new Change(bottom,water(8),water(2))));
        assertTrue(upper.stream().allMatch(point->result.changes().contains(
            new Change(point,records.get(point).change().after(),AIR))));
        var reverse=JournalWaterBasin.provePool(pool,roots.getLast(),roots,
            point->List.of(records.get(point)),point->records.get(point).change().after());
        assertEquals(List.of(new Change(remaining,water(0),water(2))),reverse.changes());
        var extra=new Cell(WORLD,5,59,1);
        pool.add(extra);
        assertThrows(IllegalArgumentException.class,plan::get);
        pool.remove(extra);
        records.remove(bottom);
        assertThrows(IllegalArgumentException.class,plan::get);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={2,3,4})
    void eachLevelMustHaveARecordedFallAndOneOutletPerRun(int depth) {
        var pool=new java.util.LinkedHashSet<Cell>();
        var rows=new java.util.HashMap<Cell,JournalStore.Entry>();
        int[] levels=new int[3*(depth+1)];
        for (int i=0;i<levels.length-1;i++) levels[i]=i>0 && i%3==0 ? 8 : i%3;
        for (int i=0;i<levels.length;i++) {
            int x=4+2*(i/3)+i%3, y=60-i/3;
            var point=new Cell(WORLD,x,y,1);
            pool.add(point);
            rows.put(point,new JournalStore.Entry(i+1,i+1,WORLD,i+1,"Test","SURVIVAL",
                levels[i]==0 ? "bucket-empty" : "flow",
                new JournalStore.Change(x,y,1,AIR,water(levels[i]),null,null,true),
                i==0 ? A : i==levels.length-1 ? B : null));
        }
        var cells=List.copyOf(pool);
        var roots=List.of(rows.get(cells.getFirst()),rows.get(cells.getLast()));
        java.util.function.IntFunction<Plan> remove=which->JournalWaterBasin.provePool(pool,roots.get(which),roots,
            c->rows.containsKey(c) ? List.of(rows.get(c)) : List.of(),
            c->rows.containsKey(c) ? rows.get(c).change().after() : AIR);
        var upper=remove.apply(0);
        assertEquals(levels.length-2,upper.changes().size());
        assertTrue(upper.changes().contains(new Change(cells.get(3),water(8),AIR)));
        assertTrue(upper.changes().contains(new Change(cells.get(3*depth),water(8),water(2))));
        assertEquals(List.of(new Change(cells.getLast(),water(0),water(2))),remove.apply(1).changes());
        var outlet=new Cell(WORLD,7,58,1);
        pool.add(outlet);
        assertThrows(IllegalArgumentException.class,()->remove.apply(0));
        pool.remove(outlet);
        rows.remove(cells.get(3));
        assertThrows(IllegalArgumentException.class,()->remove.apply(1));
    }

    private static int level(int x) { return Math.min(x-4,8-x); }
    private static String water(int level) { return "minecraft:water[level="+level+"]"; }
    private static List<JournalStore.Entry> rows(int x) {
        return List.of(x==4 || x==8 ? root(x) : row(x,AIR,water(level(x)),"flow",null));
    }
    private static JournalStore.Entry root(int x) { return row(x,AIR,water(0),"bucket-empty",x==4 ? A : B); }
    private static JournalStore.Entry row(int x,String before,String after,String action,UUID cause) {
        return new JournalStore.Entry(x,x,WORLD,x,"Tester","SURVIVAL",action,
            new JournalStore.Change(x,60,1,before,after,null,null,true),cause);
    }
}

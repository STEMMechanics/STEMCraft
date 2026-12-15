package dev.stemcraft.service.world.journal;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static dev.stemcraft.service.world.journal.JournalWaterOrigins.*;
import static org.junit.jupiter.api.Assertions.*;

class JournalWaterOriginsTest {
    private static final UUID WORLD=UUID.fromString("0607e339-bca4-4cdc-9bd6-d135e383f972");
    private static final Actor ALEX=new Actor(UUID.fromString("89b412ab-2181-48a6-bc0a-5679882cb013"),"Alex","SURVIVAL");
    private static final Actor EVE=new Actor(UUID.fromString("3e08c788-fbe7-4ed5-884d-8adf020ebc14"),"Eve","CREATIVE");

    @Test void followsOnlyObservedWaterOverMultipleBlocksWithoutExtendingTheClock() {
        var trace=new JournalWaterOrigins();
        trace.bucket(cell(1),ALEX,10);
        assertEquals(ALEX,trace.flow(cell(1),cell(2),500));
        assertEquals(ALEX,trace.flow(cell(2),cell(3),90_000));
        assertNull(trace.flow(cell(3),cell(4),120_011));
    }

    @Test void mixedSourcesNeverGetCreditedToEitherPlayer() {
        var trace=new JournalWaterOrigins();
        var first=trace.bucket(cell(1),ALEX,10);
        var second=trace.bucket(cell(3),EVE,11);
        assertEquals(ALEX,trace.flow(cell(1),cell(2),500));
        assertNull(trace.flow(cell(3),cell(2),501));
        assertNull(trace.flow(cell(1),cell(2),502));
        assertNull(trace.flow(cell(2),cell(4),503));
        assertFalse(trace.complete(first.chain()));
        assertFalse(trace.complete(second.chain()));
    }

    @Test void unobservedWaterCrossWorldChangesAndReplacementsClearOwnership() {
        var trace=new JournalWaterOrigins();
        var other=new Cell(UUID.randomUUID(),1,62,3);
        trace.bucket(cell(1),ALEX,10);
        assertNull(trace.flow(cell(1),other,100));
        trace.forget(cell(1));
        assertNull(trace.flow(cell(1),cell(2),110));
        assertNull(trace.flow(other,cell(3),120));
    }

    @Test void bucketAndLevelObservationsShareAnIdButReplacingWaterInvalidatesIt() {
        var trace=new JournalWaterOrigins();
        var source=trace.bucket(cell(1),ALEX,100);
        assertEquals(source.chain(),trace.flowOrigin(cell(1),cell(2),105).chain());
        assertEquals(source.chain(),trace.at(cell(2),106).chain());
        assertTrue(trace.complete(source.chain()));
        trace.forget(cell(2));
        assertFalse(trace.complete(source.chain()));
    }

    @Test void separateSourcesRemainEligibleButTouchingFlowPoisonsBoth() {
        var trace=new JournalWaterOrigins();
        var a=trace.bucket(cell(1),ALEX,10);
        var b=trace.bucket(cell(10),EVE,11);
        assertEquals(a,trace.flowOrigin(cell(1),cell(2),500));
        assertTrue(trace.provesWetNeighborhood(cell(2),a,java.util.List.of(cell(1)),true,500));
        assertTrue(trace.complete(a.chain()));
        assertTrue(trace.complete(b.chain()));
        assertFalse(trace.provesWetNeighborhood(cell(2),a,java.util.List.of(cell(1),cell(10)),true,501));
        assertFalse(trace.complete(a.chain()));
        assertFalse(trace.complete(b.chain()));
        assertNull(trace.flowOrigin(cell(1),cell(2),502));
    }

    @Test void staleAndUnloadedBoundariesAreNotEvidenceOfASeparateSpill() {
        var trace=new JournalWaterOrigins();
        var old=trace.bucket(cell(5),ALEX,10);
        var recent=trace.bucket(cell(6),EVE,121_000);
        trace.boundary(cell(5),cell(6),121_001);
        assertFalse(trace.complete(old.chain()));
        assertFalse(trace.complete(recent.chain()));
        var third=trace.bucket(cell(8),EVE,121_002);
        assertFalse(trace.provesWetNeighborhood(cell(7),third,java.util.List.of(cell(8)),false,121_003));
        assertFalse(trace.complete(third.chain()));
    }

    private static Cell cell(int x) { return new Cell(WORLD,x,62,3); }
}

package dev.stemcraft.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EditorSlugsTest {
    @Test
    void apostrophesDoNotSplitWordsInGeneratedItemIds() {
        assertEquals("miners-luck-potion", EditorSlugs.itemId("Miner's luck potion"));
        assertEquals("miners-luck-potion", EditorSlugs.itemId("Miner’s Luck Potion"));
        assertEquals("miners-luck-potion", EditorSlugs.itemId("‘Miner’s Luck Potion’"));
    }

    @Test
    void otherSeparatorsAndLengthRulesAreUnchanged() {
        assertEquals("miners-luck-2-potion", EditorSlugs.itemId("  Miner's / luck_2--potion!  "));
        assertEquals("x".repeat(59), EditorSlugs.itemId("x".repeat(59) + " / potion"));
        assertThrows(IllegalArgumentException.class, () -> EditorSlugs.itemId("'‘’!"));
        assertThrows(IllegalArgumentException.class, () -> EditorSlugs.packId("x".repeat(61)));
    }

    @Test
    void packSlugUsesTheSameApostropheRule() {
        assertEquals("miners-lab", EditorSlugs.packId("Miner’s Lab"));
    }
}

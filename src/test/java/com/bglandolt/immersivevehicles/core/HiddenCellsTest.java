package com.bglandolt.immersivevehicles.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Map;
import org.junit.Test;

/** PR #4's open problem 3: blocks from a removed mod survive a load and save of the structure. */
public class HiddenCellsTest {
    @Test
    public void unknownBlocksAreHiddenThenWrittenBack() {
        int[] saved = { 0, 1, 2, 3, 2, 1, 0, 3 };
        boolean[] known = { true, false, true }; // palette 2 is from a removed mod
        int[] cells = saved.clone();
        Map<Integer, Integer> hidden = HiddenCells.split(cells, known);
        assertArrayEquals("they read as empty", new int[] { 0, 1, 0, 3, 0, 1, 0, 3 }, cells);
        assertEquals(2, hidden.size());
        assertArrayEquals("the next save has them again", saved, HiddenCells.merge(cells, hidden));
    }

    @Test
    public void manySaveAndLoadRoundsKeepThem() {
        int[] saved = { 2, 2, 1, 0, 2 };
        boolean[] known = { true, false };
        int[] disk = saved;
        for (int round = 0; round < 5; round++) {
            int[] cells = disk.clone();
            Map<Integer, Integer> hidden = HiddenCells.split(cells, known);
            disk = HiddenCells.merge(cells, hidden);
        }
        assertArrayEquals(saved, disk);
    }

    @Test
    public void damagedNumbersAreDroppedNotKept() {
        int[] cells = { 1, 7, 0 };
        Map<Integer, Integer> hidden = HiddenCells.split(cells, new boolean[] { true });
        assertArrayEquals(new int[] { 1, 0, 0 }, cells);
        assertTrue(hidden.isEmpty());
    }

    @Test
    public void allKnownChangesNothing() {
        int[] cells = { 1, 2, 0 };
        Map<Integer, Integer> hidden = HiddenCells.split(cells, new boolean[] { true, true });
        assertTrue(hidden.isEmpty());
        assertSame(cells, HiddenCells.merge(cells, hidden));
    }

    @Test
    public void aCellFilledSinceIsNotOverwritten() {
        int[] cells = { 0, 0 };
        Map<Integer, Integer> hidden = HiddenCells.split(new int[] { 2, 0 }, new boolean[] { true, false });
        cells[0] = 1;
        assertArrayEquals(new int[] { 1, 0 }, HiddenCells.merge(cells, hidden));
    }
}

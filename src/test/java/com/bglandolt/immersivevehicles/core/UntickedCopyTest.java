package com.bglandolt.immersivevehicles.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.bglandolt.immersivevehicles.core.LedgerDriver.Area;
import com.bglandolt.immersivevehicles.core.LedgerRules.Entry;
import com.bglandolt.immersivevehicles.core.LedgerRules.OnLoad;
import com.bglandolt.immersivevehicles.core.LedgerRules.PlaceCheck;
import org.junit.Test;

/**
 * PR #4's open problem 1: after a restart, a structure whose copy sits in a loaded chunk that
 * never ticks (the edge of the loaded area) must not be rebuilt while that copy is there.
 */
public class UntickedCopyTest {
    /** One structure, its chunk loaded; the copy can be present without ticking. */
    static final class World implements LedgerDriver.Host {
        boolean copyPresent;
        int copyGen;
        long copyAge;
        int spawns, refusedSpawns;

        @Override public void saveLedger() {}
        @Override public void writeBackup(Entry e) {}
        @Override public void addEntry(Entry e) {}
        @Override public void dropEntry(Entry e) {}
        @Override public boolean spawn(Entry e, long tick) {
            if (copyPresent) { refusedSpawns++; return false; } // Minecraft refuses a second entity with the same id
            spawns++;
            copyPresent = true;
            copyGen = e.gen;
            copyAge = tick;
            return true;
        }
        @Override public void removeEntity(Entry e) { copyPresent = false; }
        @Override public void removeBlocks(Entry e, Area a) {}
        @Override public boolean placeBlocks(Entry e) { return true; }
        @Override public void undoPlace(Entry e) {}
        @Override public PlaceCheck checkPlace(Entry e) { return PlaceCheck.COMPLETE; }
        @Override public void fillPlace(Entry e) {}
        @Override public boolean loaded(Entry e, Area a) { return true; }
        @Override public boolean flush(Entry e, Area a) { return true; }
        @Override public Long loadedTick(Entry e) { return null; } // not ticked, not verified
        @Override public boolean copyLoaded(Entry e) { return copyPresent; }

        /** The copy's first tick: verified against the ledger, removed if out of date. */
        boolean tickCopy(Entry e) {
            if (LedgerRules.onEntityLoaded(e, copyGen, copyAge) == OnLoad.KEEP) {
                LedgerRules.seen(e, copyAge);
                return true;
            }
            copyPresent = false;
            return false;
        }
    }

    private static Entry restarted(int gen, long age) {
        Entry e = LedgerRules.adopted(gen, age);
        e.tickFloor = age;
        e = Entry.decode(e.encode());
        LedgerRules.afterRestart(e);
        return e;
    }

    @Test
    public void untickedCopyIsNotRebuilt() {
        Entry e = restarted(3, 500);
        World w = new World();
        w.copyPresent = true;
        w.copyGen = 3;
        w.copyAge = 500;
        for (int check = 0; check < 20; check++) LedgerDriver.repair(w, e); // 2000 ticks at the edge of the loaded area
        assertEquals("generation unchanged", 3, e.gen);
        assertEquals(0, w.spawns);
        assertEquals(0, w.refusedSpawns);
        assertTrue("the real copy runs once it ticks", w.tickCopy(e));
        LedgerDriver.repair(w, e);
        assertEquals(3, e.gen);
        assertEquals(0, w.spawns);
    }

    @Test
    public void staleUntickedCopyIsRebuiltAfterItTicks() {
        Entry e = restarted(3, 500);
        World w = new World();
        w.copyPresent = true;
        w.copyGen = 2; // saved before an earlier rebuild
        w.copyAge = 400;
        for (int check = 0; check < 5; check++) LedgerDriver.repair(w, e);
        assertEquals(0, w.spawns);
        assertFalse("removed as out of date when it ticks", w.tickCopy(e));
        LedgerDriver.repair(w, e); // first check with nothing there
        assertEquals(0, w.spawns);
        LedgerDriver.repair(w, e); // second: rebuilt
        assertEquals(1, w.spawns);
        assertEquals(4, e.gen);
        assertEquals(0, w.refusedSpawns);
    }

    @Test
    public void missingCopyIsStillRebuilt() {
        Entry e = restarted(0, 100);
        World w = new World();
        LedgerDriver.repair(w, e);
        assertEquals(0, w.spawns);
        LedgerDriver.repair(w, e);
        assertEquals(1, w.spawns);
        assertEquals(1, e.gen);
        assertTrue(w.copyAge > 100);
    }
}

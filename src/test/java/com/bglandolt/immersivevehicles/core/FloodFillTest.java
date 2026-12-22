package com.bglandolt.immersivevehicles.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;

import java.util.HashSet;
import java.util.Set;
import org.junit.Test;

public class FloodFillTest {
    /** Blocks given as a set; everything else is air (or ground in {@code ground}). */
    static FloodFill.Cells world(Set<Long> ship, Set<Long> ground, int loadedMaxX) {
        return new FloodFill.Cells() {
            public boolean loaded(int x, int y, int z) { return x <= loadedMaxX; }
            public boolean part(int x, int y, int z) {
                long k = FloodFill.pack(x, y, z);
                return ship.contains(k) && !ground.contains(k);
            }
        };
    }

    static Set<Long> box(int x0, int y0, int z0, int x1, int y1, int z1) {
        Set<Long> s = new HashSet<>();
        for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) s.add(FloodFill.pack(x, y, z));
        return s;
    }

    @Test
    public void packRoundTrips() {
        long p = FloodFill.pack(-30000000 / 2, 255, 29999);
        assertEquals(-15000000, FloodFill.unpackX(p));
        assertEquals(255, FloodFill.unpackY(p));
        assertEquals(29999, FloodFill.unpackZ(p));
    }

    @Test
    public void findsJoinedBlocksOnly() {
        Set<Long> ship = box(0, 64, 0, 4, 64, 6);       // a 5x7 deck
        ship.addAll(box(2, 65, 2, 2, 65, 2));           // the wheel on it
        ship.addAll(box(10, 64, 10, 11, 64, 11));       // a separate raft nearby, not joined
        FloodFill.Result r = FloodFill.fill(world(ship, new HashSet<>(), 1000), 2, 65, 2, 1000, 32);
        assertEquals(FloodFill.Outcome.OK, r.outcome);
        assertEquals(36, r.cells.size());
        assertFalse(r.cells.contains(FloodFill.pack(10, 64, 10)));
        assertEquals(0, r.minX);
        assertEquals(6, r.maxZ);
    }

    @Test
    public void groundIsLeftOut() {
        Set<Long> all = box(0, 63, 0, 9, 63, 9);        // the ground
        Set<Long> ground = new HashSet<>(all);
        all.addAll(box(2, 64, 2, 4, 64, 4));            // a small raft resting on it
        FloodFill.Result r = FloodFill.fill(world(all, ground, 1000), 3, 64, 3, 1000, 32);
        assertEquals(FloodFill.Outcome.OK, r.outcome);
        assertEquals(9, r.cells.size());
    }

    @Test
    public void refusesTooManyOrTooWide() {
        Set<Long> big = box(0, 64, 0, 40, 64, 0);
        assertEquals(FloodFill.Outcome.TOO_WIDE, FloodFill.fill(world(big, new HashSet<>(), 1000), 0, 64, 0, 1000, 32).outcome);
        Set<Long> many = box(0, 64, 0, 9, 73, 9);
        assertEquals(FloodFill.Outcome.TOO_MANY, FloodFill.fill(world(many, new HashSet<>(), 1000), 0, 64, 0, 500, 32).outcome);
    }

    @Test
    public void stopsAtUnloadedChunks() {
        Set<Long> ship = box(0, 64, 0, 20, 64, 0);
        assertEquals(FloodFill.Outcome.UNLOADED, FloodFill.fill(world(ship, new HashSet<>(), 15), 0, 64, 0, 1000, 32).outcome);
        assertTrue(FloodFill.fill(world(ship, new HashSet<>(), 100), 0, 64, 0, 1000, 32).outcome == FloodFill.Outcome.OK);
    }
}

package com.bglandolt.immersivevehicles.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;
import org.junit.Test;

/** Assembling a ship from its captain's wheel: which blocks come along. */
public class ShipFillTest {
    /** A little world: cells not listed are air; y below 0 is ground. */
    private static final class World implements ShipFill.Cells {
        final Map<Long, ShipFill.Kind> cells = new HashMap<>();
        int unloadedX = Integer.MAX_VALUE;

        World put(int x, int y, int z, ShipFill.Kind k) {
            cells.put(ShipFill.pack(x, y, z), k);
            return this;
        }

        World box(int x0, int y0, int z0, int x1, int y1, int z1, ShipFill.Kind k) {
            for (int x = x0; x <= x1; x++)
                for (int y = y0; y <= y1; y++)
                    for (int z = z0; z <= z1; z++) put(x, y, z, k);
            return this;
        }

        @Override
        public ShipFill.Kind at(int x, int y, int z) {
            if (x >= unloadedX) return ShipFill.Kind.UNKNOWN;
            if (y < 0) return ShipFill.Kind.STOP;
            ShipFill.Kind k = cells.get(ShipFill.pack(x, y, z));
            return k == null ? ShipFill.Kind.EMPTY : k;
        }
    }

    @Test
    public void takesTheHullJoinedToTheWheelAndNothingElse() {
        World w = new World().box(0, 0, 0, 4, 0, 2, ShipFill.Kind.SHIP) // hull
                .put(2, 1, 1, ShipFill.Kind.SHIP) // the wheel
                .box(10, 0, 0, 12, 0, 0, ShipFill.Kind.SHIP); // a separate jetty, not touching
        ShipFill.Result r = ShipFill.fill(w, 2, 1, 1, 32, 1000);
        assertEquals(ShipFill.Outcome.OK, r.outcome);
        assertEquals(16, r.cells.size());
        assertFalse(r.contains(10, 0, 0));
        assertEquals(0, r.minX);
        assertEquals(4, r.maxX);
        assertEquals(1, r.maxY);
    }

    @Test
    public void stopsAtGroundAndWater() {
        World w = new World().box(0, 0, 0, 2, 0, 2, ShipFill.Kind.SHIP).put(1, 1, 1, ShipFill.Kind.SHIP)
                .box(3, 0, 0, 8, 0, 2, ShipFill.Kind.STOP) // a beach next to it
                .box(0, -3, 0, 2, -1, 2, ShipFill.Kind.EMPTY); // water underneath reads as empty
        ShipFill.Result r = ShipFill.fill(w, 1, 1, 1, 32, 1000);
        assertEquals(ShipFill.Outcome.OK, r.outcome);
        assertEquals(10, r.cells.size());
        assertFalse(r.contains(3, 0, 0));
    }

    @Test
    public void refusesWhenTooWide() {
        World w = new World().box(0, 0, 0, 40, 0, 0, ShipFill.Kind.SHIP);
        assertEquals(ShipFill.Outcome.TOO_WIDE, ShipFill.fill(w, 0, 0, 0, 32, 10_000).outcome);
        assertEquals(ShipFill.Outcome.OK, ShipFill.fill(w, 0, 0, 0, 41, 10_000).outcome);
    }

    @Test
    public void refusesWhenTooMany() {
        World w = new World().box(0, 0, 0, 9, 9, 9, ShipFill.Kind.SHIP);
        ShipFill.Result r = ShipFill.fill(w, 0, 0, 0, 32, 999);
        assertEquals(ShipFill.Outcome.TOO_MANY, r.outcome);
        assertTrue(r.cells.isEmpty());
        assertEquals(ShipFill.Outcome.OK, ShipFill.fill(w, 0, 0, 0, 32, 1000).outcome);
    }

    @Test
    public void givesUpAtUnloadedLand() {
        World w = new World().box(0, 0, 0, 20, 0, 0, ShipFill.Kind.SHIP);
        w.unloadedX = 15;
        assertEquals(ShipFill.Outcome.UNLOADED, ShipFill.fill(w, 0, 0, 0, 32, 1000).outcome);
    }

    @Test
    public void negativeCoordinatesPackApart() {
        assertFalse(ShipFill.pack(-1, 5, -1) == ShipFill.pack(1, 5, 1));
        assertFalse(ShipFill.pack(-1, 5, 0) == ShipFill.pack(0, 5, -1));
        World w = new World().box(-3, 0, -3, -1, 0, -1, ShipFill.Kind.SHIP);
        assertEquals(9, ShipFill.fill(w, -2, 0, -2, 32, 100).cells.size());
    }
}

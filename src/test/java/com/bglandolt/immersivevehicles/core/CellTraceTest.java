package com.bglandolt.immersivevehicles.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/** What a click aboard lands on: the block looked at, not a small one whose cell the look passes through. */
public class CellTraceTest {
    private static final int WHEEL = 1, TORCH = 2, CARPET = 3, WALL = 4;
    private final BlockGrid ship = new BlockGrid(5, 4, 9);
    /** At the player's eye in the cell (2, 2, 4), looking down at the wheel in the cell (2, 1, 6). */
    private final Vec3 eye = new Vec3(2.5, 2.62, 4.5);
    private final Vec3 look = dir(new Vec3(2.5, 1.5, 6.5).sub(eye));

    private static Vec3 dir(Vec3 v) {
        double l = v.length();
        return new Vec3(v.x / l, v.y / l, v.z / l);
    }

    private Box shape(int x, int y, int z) {
        switch (ship.get(x, y, z)) {
            case TORCH: return new Box(x + 0.35, y + 0.2, z, x + 0.65, y + 0.8, z + 0.3); // on the mast behind the player
            case CARPET: return new Box(x, y, z, x + 1, y + 0.0625, z + 1);
            default: return null;
        }
    }

    private int[] clicked() {
        CellTrace.Hit h = CellTrace.first(ship, this::shape, eye, look, 4.5);
        return h == null ? null : new int[]{h.x, h.y, h.z};
    }

    @Test
    public void aTorchOrACarpetInTheWayLeavesTheWheelReachable() {
        ship.set(2, 1, 6, WHEEL);
        ship.set(2, 2, 4, TORCH);
        ship.set(2, 1, 5, CARPET);
        assertArrayEquals(new int[]{2, 1, 6}, clicked());
    }

    @Test
    public void aWallHidesIt() {
        ship.set(2, 1, 6, WHEEL);
        ship.set(2, 1, 5, WALL);
        assertArrayEquals(new int[]{2, 1, 5}, clicked());
    }

    @Test
    public void theTorchItselfCanBeLookedAt() {
        ship.set(2, 2, 6, TORCH);
        CellTrace.Hit h = CellTrace.first(ship, this::shape, eye, new Vec3(0, 0, 1), 4.5);
        assertNotNull(h);
        assertEquals(6, h.z);
        assertEquals(1.5, h.distance, 1e-9);
    }

    @Test
    public void outOfReachIsNothing() {
        ship.set(2, 2, 8, WALL);
        assertNull(CellTrace.first(ship, this::shape, eye, new Vec3(0, 0, 1), 3));
    }
}

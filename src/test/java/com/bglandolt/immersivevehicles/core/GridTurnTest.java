package com.bglandolt.immersivevehicles.core;

import org.junit.Test;

import java.util.Random;

import static org.junit.Assert.*;

/**
 * Stage 4: a structure turned a whole number of quarter turns, put back as blocks, lands each block
 * exactly where the turned structure showed it, with nothing lost or doubled.
 */
public class GridTurnTest {
    @Test
    public void turnedGridMatchesThePose() {
        Random rnd = new Random(9);
        for (int i = 0; i < 300; i++) {
            int sx = 1 + rnd.nextInt(9), sy = 1 + rnd.nextInt(3), sz = 1 + rnd.nextInt(9);
            BlockGrid g = new BlockGrid(sx, sy, sz);
            for (int k = 0; k < g.volume(); k++) if (rnd.nextInt(3) == 0) g.set(k % sx, k / (sx * sz), (k / sx) % sz, 1 + rnd.nextInt(5));
            int q = rnd.nextInt(4);
            Vec3 origin = new Vec3(rnd.nextInt(100), 64, rnd.nextInt(100));
            Pose pose = new Pose(origin, 90 * q, Pose.pivotFor(sx, sz));
            Box foot = pose.worldBounds(new Box(0, 0, 0, sx, sy, sz));
            BlockGrid t = g.turned(q);
            assertEquals(g.countFilled(), t.countFilled());
            for (int y = 0; y < sy; y++) for (int z = 0; z < sz; z++) for (int x = 0; x < sx; x++) {
                Box cell = pose.worldBounds(new Box(x, y, z, x + 1, y + 1, z + 1));
                int tx = (int) Math.round(cell.minX - foot.minX), tz = (int) Math.round(cell.minZ - foot.minZ);
                assertEquals(cell.minX - foot.minX, tx, 1e-9); // whole cells, no rounding
                assertEquals("q " + q + " cell " + x + "," + z, g.get(x, y, z), t.get(tx, y, tz));
                assertEquals(t.index(tx, y, tz), g.turnedIndex(q, g.index(x, y, z)));
            }
            // Four quarter turns give the grid back.
            BlockGrid back = g.turned(1).turned(1).turned(1).turned(1);
            assertArrayEquals(g.cells(), back.cells());
            BlockGrid undo = t.turned(4 - q);
            assertArrayEquals(g.cells(), undo.cells());
        }
    }
}

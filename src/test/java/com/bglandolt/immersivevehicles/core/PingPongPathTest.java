package com.bglandolt.immersivevehicles.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class PingPongPathTest {

    @Test
    public void endsAndPauses() {
        PingPongPath p = new PingPongPath(new Vec3(0, 0, 0), new Vec3(2, 0, 0), 10, 0.5, 4);
        assertEquals(0, p.travelled(0), 1e-12);
        assertEquals(0, p.travelled(4), 1e-12);
        assertEquals(5, p.travelled(14), 1e-12);
        assertEquals(10, p.travelled(24), 1e-12);
        assertEquals(10, p.travelled(28), 1e-12);
        assertEquals(5, p.travelled(38), 1e-12);
        assertEquals(0, p.travelled(48), 1e-12);
        assertEquals(p.travelled(3), p.travelled(3 + 48), 1e-12);
        assertEquals(1.0, p.positionAt(26).x / 10, 1e-12); // direction normalised
    }

    @Test
    public void neverExceedsSpeed() {
        PingPongPath p = new PingPongPath(new Vec3(5, 64, 5), new Vec3(1, 1, 0), 7.3, 0.3, 0);
        for (long t = 0; t < 10_000; t++) {
            double step = p.positionAt(t + 1).sub(p.positionAt(t)).length();
            assertTrue("tick " + t + " step " + step, step <= 0.3 + 1e-9);
        }
    }
}

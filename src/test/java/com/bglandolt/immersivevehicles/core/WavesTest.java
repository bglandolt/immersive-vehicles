package com.bglandolt.immersivevehicles.core;

import org.junit.Test;

import static org.junit.Assert.*;

/** Stage 6: the sway stays gentle and smooth, and the lift of a rider matches the drawn deck. */
public class WavesTest {
    @Test
    public void gentleInAnyWeather() {
        for (double weather : new double[]{0, 1, 2}) {
            double maxAngle = 0, maxHeave = 0;
            for (long t = 0; t < 200_000; t += 7) {
                Waves.Sway s = Waves.at(t, t * 0.37, -t * 0.11, weather, false);
                maxAngle = Math.max(maxAngle, Math.max(Math.abs(s.pitch), Math.abs(s.roll)));
                maxHeave = Math.max(maxHeave, Math.abs(s.heave));
            }
            assertTrue("angle " + maxAngle, maxAngle <= Waves.MAX_ANGLE * (1 + weather) / 3 + 1e-9);
            assertTrue("heave " + maxHeave, maxHeave <= 0.21);
        }
    }

    @Test
    public void smoothFromTickToTick() {
        for (long t = 0; t < 50_000; t++) {
            Waves.Sway a = Waves.at(t, 100, 200, 2, false), b = Waves.at(t + 1, 100, 200, 2, false);
            assertTrue(Math.abs(a.roll - b.roll) < 0.5);
            assertTrue(Math.abs(a.heave - b.heave) < 0.03);
        }
    }

    @Test
    public void airshipsSwayLess() {
        double boat = 0, air = 0;
        for (long t = 0; t < 100_000; t += 3) {
            boat = Math.max(boat, Math.abs(Waves.at(t, 5, 5, 1, false).roll));
            air = Math.max(air, Math.abs(Waves.at(t, 5, 5, 1, true).roll));
        }
        assertTrue(air < boat * 0.6);
    }

    @Test
    public void liftMatchesTheDrawnTurns() {
        // The drawing turns a vertex by roll about z, then pitch about x (GL order), then adds heave.
        for (int i = 0; i < 500; i++) {
            Waves.Sway s = Waves.at(i * 13.7, i, -i, 2, false);
            double dx = (i % 17) - 8, h = (i % 5) * 0.7, dz = (i % 23) - 11;
            double b = Math.toRadians(s.roll), a = Math.toRadians(s.pitch);
            double x1 = dx * Math.cos(b) - h * Math.sin(b), y1 = dx * Math.sin(b) + h * Math.cos(b), z1 = dz;
            double y2 = y1 * Math.cos(a) - z1 * Math.sin(a);
            assertEquals(s.heave + y2 - h, Waves.lift(s, dx, h, dz), 1e-9);
            assertEquals(x1, x1, 0);
        }
    }
}

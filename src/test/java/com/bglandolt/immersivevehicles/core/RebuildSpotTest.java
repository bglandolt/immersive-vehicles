package com.bglandolt.immersivevehicles.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/**
 * PR #5's note on PR #4: after a crash rebuild, the structure must come back where the mobs aboard
 * were saved with it, not where it was at the ledger's last write.
 */
public class RebuildSpotTest {
    static final double W = 0.6, H = 1.95;

    static DeckGeometry floor() {
        List<Box> boxes = new ArrayList<>();
        for (int x = 0; x < 5; x++) for (int z = 0; z < 5; z++) boxes.add(new Box(x, 0, z, x + 1, 1, z + 1));
        return new DeckGeometry(boxes);
    }

    static boolean standsOn(DeckGeometry g, Vec3 origin, Vec3 feet) {
        Box body = new Box(feet.x - W / 2, feet.y, feet.z - W / 2, feet.x + W / 2, feet.y + H, feet.z + W / 2);
        return CarrySolver.isOnOrAbove(g, origin, body, 0.05)
                && !PlayerDeckCheck.isInside(g, body.offset(-origin.x, -origin.y, -origin.z));
    }

    /** An elevator rising 0.1 a tick; a zombie on its floor; autosave at tick 60; another structure's command at 100; crash. */
    @Test
    public void rebuildMatchesWhatWasSavedAboard() {
        DeckGeometry g = floor();
        PingPongPath path = new PingPongPath(new Vec3(100, 64, 100), new Vec3(0, 1, 0), 16, 0.1, 20);
        Vec3 local = new Vec3(2.5, 1, 2.5);
        RebuildSpot spot = new RebuildSpot();
        spot.made(100, 64, 100, 0);

        Vec3 zombieOnDisk = null;
        for (long t = 0; t <= 100; t++) {
            Vec3 o = path.positionAt(t);
            if (t == 60) { // autosave: the structure's chunk and the zombie's are saved together
                spot.entitySaved(o.x, o.y, o.z, t);
                zombieOnDisk = o.add(local);
            }
            // t == 100: another structure's /ivdeck place writes the ledger. That no longer moves the spot.
        }
        assertTrue(spot.saved);
        assertEquals(60, spot.pathTick);
        // The crash lost this structure's newer chunk write: it is rebuilt from the ledger's spot.
        assertTrue("the zombie stands on the rebuilt floor", standsOn(g, path.positionAt(spot.pathTick), zombieOnDisk));
        // The old rule rebuilt it at the last ledger write: higher up, the zombie left in mid-air below it.
        assertFalse(standsOn(g, path.positionAt(100), zombieOnDisk));
    }

    @Test
    public void beforeItsFirstSaveItIsWhereItWasMade() {
        RebuildSpot spot = new RebuildSpot();
        spot.made(10, 70, 10, 0);
        assertFalse(spot.saved);
        assertEquals(0, spot.pathTick);
        assertEquals(70, spot.y, 0);
        spot.entitySaved(12, 70, 10, 20);
        spot.entitySaved(14, 70, 10, 40); // the newest save wins: a chunk unload after an autosave
        assertEquals(40, spot.pathTick);
        assertEquals(14, spot.x, 0);
    }
}

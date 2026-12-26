package com.bglandolt.immersivevehicles.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.Test;

/** A torch goes in after the wall it hangs on, whichever side of it it is on. */
public class PlaceOrderTest {
    private static final int LOG = 1, TORCH = 2;

    @Test
    public void torchesGoInAfterTheirMast() {
        BlockGrid g = new BlockGrid(3, 3, 3);
        for (int y = 0; y < 3; y++) g.set(1, y, 1, LOG);
        int[][] torches = {{0, 1, 1}, {2, 1, 1}, {1, 1, 0}, {1, 1, 2}};
        for (int[] t : torches) g.set(t[0], t[1], t[2], TORCH);

        int[] order = PlaceOrder.of(g, n -> n == TORCH);
        assertEquals("every block once", 7, order.length);
        Set<Integer> in = new HashSet<>();
        for (int cell : order) {
            int x = cell % 3, z = cell / 3 % 3, y = cell / 9;
            if (g.get(x, y, z) == TORCH) assertTrue("the mast before the torch at " + x + " " + y + " " + z, in.contains(g.index(1, y, 1)));
            else if (y > 0) assertTrue("bottom up", in.contains(g.index(x, y - 1, z)));
            assertTrue("twice", in.add(cell));
        }
    }
}

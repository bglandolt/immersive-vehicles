package com.bglandolt.immersivevehicles.core;

import java.util.function.IntPredicate;

/**
 * The order a structure's blocks go back into the world. Bottom up, and what hangs on other blocks
 * (torches, ladders, rails, carpets) only once every solid block is in: a torch looks for its wall
 * the moment it is set, and one set before its wall drops off as an item. Until this, a ship with a
 * torch on the west or north side of a mast could never be put back, and every try dropped a torch.
 */
public final class PlaceOrder {
    private PlaceOrder() {}

    /** The grid indexes of every filled cell, in the order to set them. {@code hangs} takes a palette number. */
    public static int[] of(BlockGrid grid, IntPredicate hangs) {
        int[] out = new int[grid.countFilled()];
        int n = 0;
        for (int pass = 0; pass < 2; pass++) {
            for (int y = 0; y < grid.sizeY; y++)
                for (int z = 0; z < grid.sizeZ; z++)
                    for (int x = 0; x < grid.sizeX; x++) {
                        int c = grid.get(x, y, z);
                        if (c != 0 && hangs.test(c) == (pass == 1)) out[n++] = grid.index(x, y, z);
                    }
        }
        return out;
    }
}

package com.bglandolt.immersivevehicles.core;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/**
 * Which blocks belong to a ship built around a captain's wheel: every block joined to the wheel face
 * to face, stopping at air, water and the ground. Pure logic, no Minecraft (tested headless); the
 * world side says what each cell is through {@link Cells}.
 *
 * The fill gives up, and nothing is assembled, when the ship would be wider than {@code maxSide} on
 * any axis or hold more than {@code maxBlocks} blocks: that almost always means the build touches
 * something it shouldn't take along (a wall, a pier, a tree), and the player is told which.
 */
public final class ShipFill {
    private ShipFill() {}

    /** What a cell of the world is, for the fill. */
    public enum Kind {
        /** Part of the ship if joined to it. */
        SHIP,
        /** Air, liquid or anything else the fill passes over without taking. */
        EMPTY,
        /** Ground, or a block that may never move: the fill stops at it and the ship is still fine. */
        STOP,
        /** Not loaded: the fill can't tell, so it gives up. */
        UNKNOWN
    }

    public interface Cells {
        Kind at(int x, int y, int z);
    }

    public enum Outcome { OK, TOO_WIDE, TOO_MANY, UNLOADED }

    public static final class Result {
        public final Outcome outcome;
        /** The ship's cells (packed with {@link #pack}); empty unless OK. */
        public final Set<Long> cells;
        public final int minX, minY, minZ, maxX, maxY, maxZ;

        Result(Outcome outcome, Set<Long> cells, int[] lo, int[] hi) {
            this.outcome = outcome;
            this.cells = cells;
            this.minX = lo[0];
            this.minY = lo[1];
            this.minZ = lo[2];
            this.maxX = hi[0];
            this.maxY = hi[1];
            this.maxZ = hi[2];
        }

        public boolean contains(int x, int y, int z) {
            return cells.contains(pack(x, y, z));
        }
    }

    private static final int[][] SIDES = { { 1, 0, 0 }, { -1, 0, 0 }, { 0, 1, 0 }, { 0, -1, 0 }, { 0, 0, 1 }, { 0, 0, -1 } };

    /**
     * Fills from the wheel at (x, y, z), which is always part of the ship. Each cell is asked about
     * at most once, so the cost is bounded by {@code maxBlocks} times six.
     */
    public static Result fill(Cells world, int x, int y, int z, int maxSide, int maxBlocks) {
        Set<Long> ship = new HashSet<>();
        Set<Long> seen = new HashSet<>();
        ArrayDeque<int[]> open = new ArrayDeque<>();
        int[] lo = { x, y, z }, hi = { x, y, z };
        ship.add(pack(x, y, z));
        seen.add(pack(x, y, z));
        open.add(new int[] { x, y, z });
        while (!open.isEmpty()) {
            int[] c = open.poll();
            for (int[] s : SIDES) {
                int nx = c[0] + s[0], ny = c[1] + s[1], nz = c[2] + s[2];
                long key = pack(nx, ny, nz);
                if (!seen.add(key)) continue;
                Kind k = world.at(nx, ny, nz);
                if (k == Kind.UNKNOWN) return fail(Outcome.UNLOADED, lo, hi);
                if (k != Kind.SHIP) continue;
                int[] p = { nx, ny, nz };
                for (int i = 0; i < 3; i++) {
                    lo[i] = Math.min(lo[i], p[i]);
                    hi[i] = Math.max(hi[i], p[i]);
                    if (hi[i] - lo[i] + 1 > maxSide) return fail(Outcome.TOO_WIDE, lo, hi);
                }
                ship.add(key);
                if (ship.size() > maxBlocks) return fail(Outcome.TOO_MANY, lo, hi);
                open.add(p);
            }
        }
        return new Result(Outcome.OK, ship, lo, hi);
    }

    private static Result fail(Outcome o, int[] lo, int[] hi) {
        return new Result(o, new HashSet<Long>(), lo, hi);
    }

    /** One long per cell: 26 bits each for x and z, 12 for y (world heights 0-4095). */
    public static long pack(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }
}

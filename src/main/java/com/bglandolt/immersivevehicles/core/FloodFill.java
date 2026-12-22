package com.bglandolt.immersivevehicles.core;

import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Finds a ship built in the world from its captain's wheel: every block joined to the wheel face to
 * face, leaving out what isn't part of it (air, water, the ground and plants it stands on). No
 * Minecraft classes, so it is tested headless (FloodFillTest); StructureFinder feeds it the world.
 */
public final class FloodFill {
    private FloodFill() {}

    /** What the fill asks of the world. */
    public interface Cells {
        /** Whether the block here is loaded at all. An unloaded neighbour stops the fill: part of the ship may be there. */
        boolean loaded(int x, int y, int z);
        /** Whether the block here belongs to a ship (a real, breakable block that isn't ground, a plant or a liquid). */
        boolean part(int x, int y, int z);
    }

    public enum Outcome { OK, TOO_MANY, TOO_WIDE, UNLOADED }

    public static final class Result {
        public final Outcome outcome;
        /** Packed positions (see {@link #pack}) of the blocks found; empty unless OK. */
        public final Set<Long> cells;
        public final int minX, minY, minZ, maxX, maxY, maxZ;

        Result(Outcome outcome, Set<Long> cells, int[] b) {
            this.outcome = outcome;
            this.cells = cells;
            minX = b[0]; minY = b[1]; minZ = b[2]; maxX = b[3]; maxY = b[4]; maxZ = b[5];
        }
    }

    private static final int[][] SIDES = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    /** Packs a position (x, z within ±2^25, y 0..4095) into one long. */
    public static long pack(int x, int y, int z) {
        return ((long) (x + (1 << 25)) << 38) | ((long) (z + (1 << 25)) << 12) | (y & 0xFFF);
    }

    public static int unpackX(long p) { return (int) (p >>> 38) - (1 << 25); }
    public static int unpackY(long p) { return (int) (p & 0xFFF); }
    public static int unpackZ(long p) { return (int) ((p >>> 12) & 0x3FFFFFFL) - (1 << 25); }

    /**
     * Fills out from (x, y, z), which counts as part whatever {@code part} says (it is the wheel).
     * Stops as soon as more than {@code maxBlocks} are found, or the blocks found would span more
     * than {@code maxSide} on any side: a ship touching the ground or a building would otherwise
     * take half the world with it.
     */
    public static Result fill(Cells c, int x, int y, int z, int maxBlocks, int maxSide) {
        Set<Long> seen = new LinkedHashSet<>();
        ArrayDeque<long[]> queue = new ArrayDeque<>();
        int[] b = {x, y, z, x, y, z};
        seen.add(pack(x, y, z));
        queue.add(new long[]{x, y, z});
        while (!queue.isEmpty()) {
            long[] p = queue.poll();
            for (int[] s : SIDES) {
                int nx = (int) p[0] + s[0], ny = (int) p[1] + s[1], nz = (int) p[2] + s[2];
                if (ny < 0 || ny > 4095) continue;
                long key = pack(nx, ny, nz);
                if (seen.contains(key)) continue;
                if (!c.loaded(nx, ny, nz)) return new Result(Outcome.UNLOADED, new LinkedHashSet<>(), b);
                if (!c.part(nx, ny, nz)) continue;
                seen.add(key);
                if (seen.size() > maxBlocks) return new Result(Outcome.TOO_MANY, new LinkedHashSet<>(), b);
                b[0] = Math.min(b[0], nx); b[1] = Math.min(b[1], ny); b[2] = Math.min(b[2], nz);
                b[3] = Math.max(b[3], nx); b[4] = Math.max(b[4], ny); b[5] = Math.max(b[5], nz);
                if (b[3] - b[0] >= maxSide || b[4] - b[1] >= maxSide || b[5] - b[2] >= maxSide) {
                    return new Result(Outcome.TOO_WIDE, new LinkedHashSet<>(), b);
                }
                queue.add(new long[]{nx, ny, nz});
            }
        }
        return new Result(Outcome.OK, seen, b);
    }
}

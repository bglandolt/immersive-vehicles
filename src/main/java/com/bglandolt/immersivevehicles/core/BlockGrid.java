package com.bglandolt.immersivevehicles.core;

import java.util.Arrays;

/**
 * A structure's block layout as a dense 3D grid of palette numbers, with no Minecraft classes:
 * 0 is empty (air), 1..n point into a palette the caller keeps (block + meta). Used for blocks
 * captured from the world (stage 2) and for .rcst files (stage 3).
 *
 * Index order is x fastest, then z, then y: {@code x + sizeX * (z + sizeZ * y)}.
 */
public final class BlockGrid {
    public final int sizeX, sizeY, sizeZ;
    private final int[] cells;

    public BlockGrid(int sizeX, int sizeY, int sizeZ) {
        if (sizeX < 1 || sizeY < 1 || sizeZ < 1) throw new IllegalArgumentException("empty grid");
        long volume = (long) sizeX * sizeY * sizeZ;
        if (volume > 16_777_216L) throw new IllegalArgumentException("grid too large: " + volume);
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.cells = new int[(int) volume];
    }

    public BlockGrid(int sizeX, int sizeY, int sizeZ, int[] cells) {
        this(sizeX, sizeY, sizeZ);
        if (cells.length != this.cells.length) throw new IllegalArgumentException("cell count " + cells.length);
        System.arraycopy(cells, 0, this.cells, 0, cells.length);
    }

    public int index(int x, int y, int z) { return x + sizeX * (z + sizeZ * y); }

    public boolean inside(int x, int y, int z) {
        return x >= 0 && y >= 0 && z >= 0 && x < sizeX && y < sizeY && z < sizeZ;
    }

    /** Palette number at (x, y, z), or 0 outside the grid. */
    public int get(int x, int y, int z) { return inside(x, y, z) ? cells[index(x, y, z)] : 0; }

    public void set(int x, int y, int z, int value) { cells[index(x, y, z)] = value; }

    public int volume() { return cells.length; }

    /** A copy of the raw cells, in index order. */
    public int[] cells() { return Arrays.copyOf(cells, cells.length); }

    public int countFilled() {
        int n = 0;
        for (int c : cells) if (c != 0) n++;
        return n;
    }

    /**
     * Where cell (x, z) goes when a grid of footprint sx by sz is turned by {@code quarters} quarter
     * turns the way {@link Pose} turns (90 degrees: +Z becomes -X), as {x', z'} in the turned grid,
     * whose footprint is sz by sx for an odd number of quarters. Height doesn't change.
     */
    public static int[] turnCell(int quarters, int sx, int sz, int x, int z) {
        switch (((quarters % 4) + 4) % 4) {
            case 1: return new int[]{sz - 1 - z, x};
            case 2: return new int[]{sx - 1 - x, sz - 1 - z};
            case 3: return new int[]{z, sx - 1 - x};
            default: return new int[]{x, z};
        }
    }

    /** This grid turned by whole quarter turns (stage 4: putting a turned structure back as blocks). */
    public BlockGrid turned(int quarters) {
        int q = ((quarters % 4) + 4) % 4;
        BlockGrid t = (q % 2 == 0) ? new BlockGrid(sizeX, sizeY, sizeZ) : new BlockGrid(sizeZ, sizeY, sizeX);
        for (int y = 0; y < sizeY; y++)
            for (int z = 0; z < sizeZ; z++)
                for (int x = 0; x < sizeX; x++) {
                    int[] c = turnCell(q, sizeX, sizeZ, x, z);
                    t.set(c[0], y, c[1], cells[index(x, y, z)]);
                }
        return t;
    }

    /** The index in {@link #turned}{@code (quarters)} of this grid's cell at {@code index}. */
    public int turnedIndex(int quarters, int index) {
        int x = index % sizeX, z = (index / sizeX) % sizeZ, y = index / (sizeX * sizeZ);
        int[] c = turnCell(quarters, sizeX, sizeZ, x, z);
        boolean odd = (((quarters % 4) + 4) % 4) % 2 == 1;
        int nsx = odd ? sizeZ : sizeX, nsz = odd ? sizeX : sizeZ;
        return c[0] + nsx * (c[1] + nsz * y);
    }

    public int largestSide() { return Math.max(sizeX, Math.max(sizeY, sizeZ)); }

    /**
     * The smallest grid holding every filled cell, or null if there are none. {@code offsetOut}
     * receives where the trimmed grid's (0,0,0) was in this one, so callers can keep positions.
     */
    public BlockGrid trimmed(int[] offsetOut) {
        int minX = sizeX, minY = sizeY, minZ = sizeZ, maxX = -1, maxY = -1, maxZ = -1;
        for (int y = 0; y < sizeY; y++)
            for (int z = 0; z < sizeZ; z++)
                for (int x = 0; x < sizeX; x++)
                    if (cells[index(x, y, z)] != 0) {
                        minX = Math.min(minX, x); maxX = Math.max(maxX, x);
                        minY = Math.min(minY, y); maxY = Math.max(maxY, y);
                        minZ = Math.min(minZ, z); maxZ = Math.max(maxZ, z);
                    }
        if (maxX < 0) return null;
        BlockGrid t = new BlockGrid(maxX - minX + 1, maxY - minY + 1, maxZ - minZ + 1);
        for (int y = minY; y <= maxY; y++)
            for (int z = minZ; z <= maxZ; z++)
                for (int x = minX; x <= maxX; x++)
                    t.set(x - minX, y - minY, z - minZ, cells[index(x, y, z)]);
        if (offsetOut != null) {
            offsetOut[0] = minX;
            offsetOut[1] = minY;
            offsetOut[2] = minZ;
        }
        return t;
    }
}

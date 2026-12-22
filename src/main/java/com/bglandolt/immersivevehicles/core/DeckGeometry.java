package com.bglandolt.immersivevehicles.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The solid shape of a moving structure, as boxes in deck-local space (origin = the structure's
 * position). Unturned, world boxes are local boxes offset by the origin, so they stay axis-aligned
 * and exact. A turned structure (stage 4, {@link Pose}) is worked with in its own frame: bodies
 * come into it ({@link Pose#localBody}) and collide with the local boxes there ({@link LocalMove});
 * only on a quarter turn are its boxes handed to the world as they are ({@link #collectWorldBoxes(Pose, Box, List)}).
 *
 * Any block layout works, including partial blocks such as slabs, stairs and fences (stage 2).
 * Boxes are indexed by the block column (x, z) they stand in, so finding the few boxes near an
 * entity costs the same for a 32x32x32 ship as for a 5x5 floor.
 */
public final class DeckGeometry {
    private final List<Box> localBoxes;
    private final Box localBounds;
    /** Column index: for each (x, z) block column inside the bounds, the boxes overlapping it. */
    private final int colMinX, colMinZ, colsX, colsZ;
    private final int[][] columns;
    /** Per box: first column it overlaps (x, z), used to report a multi-column box only once. */
    private final int[] boxColX, boxColZ;

    public DeckGeometry(List<Box> localBoxes) {
        if (localBoxes.isEmpty()) throw new IllegalArgumentException("A deck needs at least one solid box");
        this.localBoxes = Collections.unmodifiableList(new ArrayList<>(localBoxes));
        Box b = localBoxes.get(0);
        for (Box box : localBoxes) b = b.union(box);
        this.localBounds = b;

        colMinX = floor(b.minX);
        colMinZ = floor(b.minZ);
        colsX = lastCol(b.maxX) - colMinX + 1;
        colsZ = lastCol(b.maxZ) - colMinZ + 1;
        int n = this.localBoxes.size();
        boxColX = new int[n];
        boxColZ = new int[n];
        int[] counts = new int[colsX * colsZ];
        for (int i = 0; i < n; i++) {
            Box box = this.localBoxes.get(i);
            boxColX[i] = floor(box.minX);
            boxColZ[i] = floor(box.minZ);
            for (int cx = boxColX[i]; cx <= lastCol(box.maxX); cx++)
                for (int cz = boxColZ[i]; cz <= lastCol(box.maxZ); cz++)
                    counts[(cx - colMinX) * colsZ + (cz - colMinZ)]++;
        }
        columns = new int[colsX * colsZ][];
        for (int c = 0; c < columns.length; c++) columns[c] = new int[counts[c]];
        int[] fill = new int[columns.length];
        for (int i = 0; i < n; i++) {
            Box box = this.localBoxes.get(i);
            for (int cx = boxColX[i]; cx <= lastCol(box.maxX); cx++)
                for (int cz = boxColZ[i]; cz <= lastCol(box.maxZ); cz++) {
                    int c = (cx - colMinX) * colsZ + (cz - colMinZ);
                    columns[c][fill[c]++] = i;
                }
        }
    }

    private static int floor(double v) { return (int) Math.floor(v); }

    /** Last block column a box edge at {@code max} reaches (a box ending exactly at 3.0 is in column 2). */
    private static int lastCol(double max) { return (int) Math.ceil(max) - 1; }

    /** A flat rectangular floor of full blocks: sizeX by sizeZ, one block thick, min corner at the origin. */
    public static DeckGeometry flatFloor(int sizeX, int sizeZ) {
        List<Box> boxes = new ArrayList<>(sizeX * sizeZ);
        for (int x = 0; x < sizeX; x++) {
            for (int z = 0; z < sizeZ; z++) {
                boxes.add(new Box(x, 0, z, x + 1, 1, z + 1));
            }
        }
        return new DeckGeometry(boxes);
    }

    public List<Box> localBoxes() { return localBoxes; }

    public Box localBounds() { return localBounds; }

    public Box worldBounds(Vec3 origin) { return localBounds.offset(origin.x, origin.y, origin.z); }

    /** Bounds in the world of the structure at {@code pose}: square to the world, around the turned hull. */
    public Box worldBounds(Pose pose) { return pose.worldBounds(localBounds); }

    /** Adds every local box that intersects {@code q} (deck-local) to {@code out}. */
    public void collectLocalBoxes(Box q, List<Box> out) {
        if (!localBounds.intersects(q)) return;
        forEachInColumns(q, (i, local) -> {
            if (local.intersects(q)) out.add(local);
        });
    }

    /**
     * World boxes that intersect {@code query}, for a structure at {@code pose}. Only exact on a
     * quarter turn ({@link Pose#isSquare}), which is the only time they are handed to vanilla.
     */
    public void collectWorldBoxes(Pose pose, Box query, List<Box> out) {
        if (pose.isUnturned()) {
            collectWorldBoxes(pose.origin, query, out);
            return;
        }
        if (!worldBounds(pose).intersects(query)) return;
        Box q = pose.localBounds(query);
        forEachInColumns(q, (i, local) -> {
            if (!local.intersects(q)) return;
            Box w = pose.worldBounds(local);
            if (w.intersects(query)) out.add(w);
        });
    }

    /** Indexes of the boxes that can touch something when the structure turns; built on first use. */
    private int[] outline;

    /**
     * The boxes on the hull's outline: every box that isn't a whole block, and every whole block
     * with an open neighbour cell on any horizontal side (diagonals included). A turn swings the
     * hull's sides into whatever is beside it, and only the outline can touch it first.
     */
    public int[] outlineBoxes() {
        if (outline != null) return outline;
        java.util.Set<Integer> all = new java.util.LinkedHashSet<>();
        for (int sx = -1; sx <= 1; sx++)
            for (int sz = -1; sz <= 1; sz++)
                if (sx != 0 || sz != 0) for (int i : leadingBoxes(sx, 0, sz)) all.add(i);
        int[] out = new int[all.size()];
        int n = 0;
        for (int i : all) out[n++] = i;
        java.util.Arrays.sort(out);
        outline = out;
        return out;
    }

    /** Adds every world-space box that intersects {@code query} to {@code out}. Cheap bounds test first. */
    public void collectWorldBoxes(Vec3 origin, Box query, List<Box> out) {
        if (!worldBounds(origin).intersects(query)) return;
        Box q = query.offset(-origin.x, -origin.y, -origin.z);
        forEachInColumns(q, (i, local) -> {
            if (local.intersects(q)) out.add(local.offset(origin.x, origin.y, origin.z));
        });
    }

    /** World boxes whose column overlaps {@code entity} in X/Z. */
    public List<Box> boxesUnder(Vec3 origin, Box entity) {
        List<Box> out = new ArrayList<>();
        Box e = entity.offset(-origin.x, -origin.y, -origin.z);
        if (!localBounds.overlapsXZ(e)) return out;
        forEachInColumns(e, (i, local) -> {
            if (local.overlapsXZ(e)) out.add(local.offset(origin.x, origin.y, origin.z));
        });
        return out;
    }

    /** Indexes of the boxes on the leading side for a move direction, per sign combination; built on first use. */
    private final int[][] leadingCache = new int[27][];

    /**
     * The boxes that can be the first part of the structure to touch something when it moves in
     * the direction with signs (sx, sy, sz), each -1, 0 or 1: every box that isn't a whole block,
     * and every whole block with an open neighbour cell on that side (diagonals included). Whole
     * blocks buried behind other whole blocks can't touch anything new before the ones in front
     * of them do, so a collision check can skip them. For a ship moving forward that is its bow
     * and the edges, not the whole hull.
     */
    public int[] leadingBoxes(int sx, int sy, int sz) {
        int key = (Integer.signum(sx) + 1) * 9 + (Integer.signum(sy) + 1) * 3 + (Integer.signum(sz) + 1);
        int[] cached = leadingCache[key];
        if (cached != null) return cached;
        Set<Long> full = new HashSet<>();
        for (Box b : localBoxes) if (isWholeBlock(b)) full.add(cellKey(floor(b.minX), floor(b.minY), floor(b.minZ)));
        int[] ax = Integer.signum(sx) == 0 ? new int[]{0} : new int[]{0, Integer.signum(sx)};
        int[] ay = Integer.signum(sy) == 0 ? new int[]{0} : new int[]{0, Integer.signum(sy)};
        int[] az = Integer.signum(sz) == 0 ? new int[]{0} : new int[]{0, Integer.signum(sz)};
        int[] tmp = new int[localBoxes.size()];
        int n = 0;
        for (int i = 0; i < localBoxes.size(); i++) {
            Box b = localBoxes.get(i);
            boolean lead = !isWholeBlock(b);
            if (!lead) {
                int cx = floor(b.minX), cy = floor(b.minY), cz = floor(b.minZ);
                outer:
                for (int x : ax) for (int y : ay) for (int z : az) {
                    if (x == 0 && y == 0 && z == 0) continue;
                    if (!full.contains(cellKey(cx + x, cy + y, cz + z))) { lead = true; break outer; }
                }
            }
            if (lead) tmp[n++] = i;
        }
        int[] out = java.util.Arrays.copyOf(tmp, n);
        leadingCache[key] = out;
        return out;
    }

    private static boolean isWholeBlock(Box b) {
        return b.minX == Math.floor(b.minX) && b.minY == Math.floor(b.minY) && b.minZ == Math.floor(b.minZ)
                && b.maxX == b.minX + 1 && b.maxY == b.minY + 1 && b.maxZ == b.minZ + 1;
    }

    private static long cellKey(int x, int y, int z) {
        return ((long) (x & 0x1FFFFF) << 42) | ((long) (y & 0x1FFFFF) << 21) | (z & 0x1FFFFF);
    }

    private interface BoxVisitor { void visit(int index, Box local); }

    /** Visits each box in the columns {@code q} covers, each box once. {@code q} is deck-local. */
    private void forEachInColumns(Box q, BoxVisitor v) {
        int x0 = Math.max(colMinX, floor(q.minX)), x1 = Math.min(colMinX + colsX - 1, lastCol(q.maxX));
        int z0 = Math.max(colMinZ, floor(q.minZ)), z1 = Math.min(colMinZ + colsZ - 1, lastCol(q.maxZ));
        for (int cx = x0; cx <= x1; cx++) {
            for (int cz = z0; cz <= z1; cz++) {
                for (int i : columns[(cx - colMinX) * colsZ + (cz - colMinZ)]) {
                    // A box spanning several columns is reported from the first column both cover.
                    if (cx != Math.max(x0, boxColX[i]) || cz != Math.max(z0, boxColZ[i])) continue;
                    v.visit(i, localBoxes.get(i));
                }
            }
        }
    }
}

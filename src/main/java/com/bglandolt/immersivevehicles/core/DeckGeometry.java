package com.bglandolt.immersivevehicles.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The solid shape of a moving structure, as boxes in deck-local space (origin = the structure's
 * position). Translation only for now: world boxes are local boxes offset by the origin, so they
 * stay axis-aligned and exact. Rotation will need its own representation later; see AUDIT.md.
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

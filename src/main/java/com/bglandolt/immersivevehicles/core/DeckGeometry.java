package com.bglandolt.immersivevehicles.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The solid shape of a moving structure, as boxes in deck-local space (origin = the structure's
 * position). Translation only for now: world boxes are local boxes offset by the origin, so they
 * stay axis-aligned and exact. Rotation will need its own representation later; see AUDIT.md.
 *
 * Kept generic (a list of boxes, not "a 5x5 slab") so a later assembler can fill it from any
 * block layout, including partial blocks such as slabs and fences.
 */
public final class DeckGeometry {
    private final List<Box> localBoxes;
    private final Box localBounds;

    public DeckGeometry(List<Box> localBoxes) {
        if (localBoxes.isEmpty()) throw new IllegalArgumentException("A deck needs at least one solid box");
        this.localBoxes = Collections.unmodifiableList(new ArrayList<>(localBoxes));
        Box b = localBoxes.get(0);
        for (Box box : localBoxes) b = b.union(box);
        this.localBounds = b;
    }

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
        for (Box local : localBoxes) {
            if (local.intersects(q)) out.add(local.offset(origin.x, origin.y, origin.z));
        }
    }

    /** World boxes whose column overlaps {@code entity} in X/Z. */
    public List<Box> boxesUnder(Vec3 origin, Box entity) {
        List<Box> out = new ArrayList<>();
        Box e = entity.offset(-origin.x, -origin.y, -origin.z);
        if (!localBounds.overlapsXZ(e)) return out;
        for (Box local : localBoxes) {
            if (local.overlapsXZ(e)) out.add(local.offset(origin.x, origin.y, origin.z));
        }
        return out;
    }
}

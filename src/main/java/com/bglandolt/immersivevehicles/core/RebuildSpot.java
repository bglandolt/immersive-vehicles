package com.bglandolt.immersivevehicles.core;

/**
 * Where the ledger rebuilds a structure lost in a crash: the path tick (and position) it had when
 * its chunk was last saved with it, not when the ledger was last written.
 *
 * Mobs, followers and items aboard are saved with their own chunks, at the same autosave as the
 * structure. The ledger, though, is also written whenever any structure in the dimension changes
 * (a command, a repair). Rebuilding at the last ledger write put the structure where it was at
 * that moment, while what stood on it came back where it was at the autosave: mobs in mid-air or
 * inside the floor. Rebuilding where it was saved keeps the two together.
 */
public final class RebuildSpot {
    public double x, y, z;
    public long pathTick;
    /** Which way it faced (stage 4); a steered structure (stage 5) is rebuilt facing this way. */
    public double yaw;
    /** True once the structure was saved with its chunk at least once (else: where it was made). */
    public boolean saved;

    /** Where the structure was made or taken in, before any save. */
    public void made(double x, double y, double z, long pathTick) {
        set(x, y, z, pathTick);
        saved = false;
    }

    /** The structure was just written with its chunk (autosave, chunk unload, a command's chunk save). */
    public void entitySaved(double x, double y, double z, long pathTick) {
        set(x, y, z, pathTick);
        saved = true;
    }

    /** {@link #made} for a structure that faces {@code yaw}. */
    public void made(double x, double y, double z, double yaw, long pathTick) {
        made(x, y, z, pathTick);
        this.yaw = yaw;
    }

    /** {@link #entitySaved} for a structure that faces {@code yaw}. */
    public void entitySaved(double x, double y, double z, double yaw, long pathTick) {
        entitySaved(x, y, z, pathTick);
        this.yaw = yaw;
    }

    private void set(double x, double y, double z, long pathTick) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.pathTick = pathTick;
    }
}

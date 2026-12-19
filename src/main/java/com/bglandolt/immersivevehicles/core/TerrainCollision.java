package com.bglandolt.immersivevehicles.core;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Review item 4, first version: may the structure take its next step, from {@code from} to
 * {@code to}, without going into the terrain, into another moving structure, or carrying a rider
 * into the terrain?
 *
 * <ul>
 * <li>Only new contact counts: something the structure (or a rider) already overlaps doesn't stop
 * it, so a structure spawned touching a block isn't stuck for ever.</li>
 * <li>Only the leading boxes are tested ({@link DeckGeometry#leadingBoxes}), and nothing at all
 * while the structure is pausing, so the cost follows the size of the front, not the hull.</li>
 * <li>{@link Terrain} never loads a chunk. A step that would touch an unloaded chunk is
 * {@link Result#UNLOADED}: the server holds the structure until it loads; the client ignores it,
 * since the server decides and the client may simply not have that chunk.</li>
 * <li>Riders: each carried rider's box moved with the structure must not newly hit terrain or
 * another structure. Downward moves are not counted for riders: going down never drags a rider
 * into the floor, the rider just stays on it.</li>
 * <li>Other structures are tested where they are now. The ticker moves structures one at a time,
 * so each sees the others' latest positions and two can never step into each other.</li>
 * </ul>
 */
public final class TerrainCollision {
    private TerrainCollision() {}

    public enum Result { CLEAR, BLOCKED, UNLOADED }

    /** How far a rider's feet are raised for the check, so the floor it stands on never counts. */
    public static final double RIDER_FEET_MARGIN = 0.01;

    /** The world's blocks, as the check sees them. */
    public interface Terrain {
        /** Whether the chunk holding block column (x, z) is loaded. Must never load it. */
        boolean isLoaded(int x, int z);

        /** Adds the collision boxes of the block at (x, y, z) that touch {@code query}. Only asked for loaded columns. */
        void addBoxes(int x, int y, int z, Box query, List<Box> out);
    }

    /** Another moving structure, where it is now. */
    public static final class Other {
        public final DeckGeometry geometry;
        public final Vec3 origin;

        public Other(DeckGeometry geometry, Vec3 origin) {
            this.geometry = geometry;
            this.origin = origin;
        }
    }

    /**
     * @param riders world boxes of the entities the structure carries, where they are now
     * @param unloadedBlocks true on the server: an unloaded chunk in the way holds the structure
     */
    public static Result check(DeckGeometry deck, Vec3 from, Vec3 to, List<Box> riders, List<Other> others,
                               Terrain terrain, boolean unloadedBlocks) {
        double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
        if (dx == 0 && dy == 0 && dz == 0) return Result.CLEAR;
        int[] lead = deck.leadingBoxes(sign(dx), sign(dy), sign(dz));
        List<Box> local = deck.localBoxes();
        List<Box> found = new ArrayList<>();
        List<Box> tmp = new ArrayList<>();

        Box toBounds = deck.worldBounds(to);
        List<Other> near = new ArrayList<>();
        for (Other o : others) {
            Box ob = o.geometry.worldBounds(o.origin);
            if (ob.intersects(toBounds) || anyIntersects(riders, dx, dy, dz, ob)) near.add(o);
        }

        for (int i : lead) {
            Box b = local.get(i).offset(to.x, to.y, to.z);
            found.clear();
            Result r = terrainBoxes(terrain, b, found, unloadedBlocks);
            if (r != Result.CLEAR) return r;
            for (Box t : found) {
                if (t.intersects(b) && !deckTouches(deck, from, t, tmp)) return Result.BLOCKED;
            }
            for (Other o : near) {
                found.clear();
                o.geometry.collectWorldBoxes(o.origin, b, found);
                for (Box t : found) if (!deckTouches(deck, from, t, tmp)) return Result.BLOCKED;
            }
        }

        for (Box rider : riders) {
            Box now = feetRaised(rider);
            Box next = now.offset(dx, Math.max(0, dy), dz);
            found.clear();
            Result r = terrainBoxes(terrain, next, found, unloadedBlocks);
            if (r != Result.CLEAR) return r;
            for (Box t : found) if (t.intersects(next) && !t.intersects(now)) return Result.BLOCKED;
            for (Other o : near) {
                found.clear();
                o.geometry.collectWorldBoxes(o.origin, next, found);
                for (Box t : found) if (!t.intersects(now)) return Result.BLOCKED;
            }
        }
        return Result.CLEAR;
    }

    /**
     * Turns back when blocked, holds when blocked both ways. A blocked structure reverses at once
     * and moves on if the way back is clear; if not it waits, trying the other way once every
     * {@link #RETRY_TICKS} ticks, so a passage that clears again is used. An unloaded chunk only
     * holds it.
     */
    public static final class Gate {
        public static final int RETRY_TICKS = 20;
        private int blockedTicks;

        /** True when the structure may take its step this tick. {@code reverse} turns it round. */
        public boolean step(Supplier<Result> check, Runnable reverse) {
            Result r = check.get();
            if (r == Result.CLEAR) {
                blockedTicks = 0;
                return true;
            }
            if (r == Result.UNLOADED) return false;
            if (blockedTicks % RETRY_TICKS == 0) {
                reverse.run();
                if (check.get() == Result.CLEAR) {
                    blockedTicks = 0;
                    return true;
                }
            }
            blockedTicks++;
            return false;
        }

        public boolean isBlocked() { return blockedTicks > 0; }
    }

    private static Result terrainBoxes(Terrain terrain, Box b, List<Box> out, boolean unloadedBlocks) {
        int x0 = floor(b.minX), x1 = lastCell(b.maxX);
        int z0 = floor(b.minZ), z1 = lastCell(b.maxZ);
        // One cell lower than the box: fences and walls reach 0.5 above their own cell.
        int y0 = floor(b.minY) - 1, y1 = lastCell(b.maxY);
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                if (!terrain.isLoaded(x, z)) {
                    if (unloadedBlocks) return Result.UNLOADED;
                    continue;
                }
                for (int y = y0; y <= y1; y++) terrain.addBoxes(x, y, z, b, out);
            }
        }
        return Result.CLEAR;
    }

    /** Whether any box of the structure at {@code origin} overlaps {@code t}. */
    private static boolean deckTouches(DeckGeometry deck, Vec3 origin, Box t, List<Box> tmp) {
        tmp.clear();
        deck.collectWorldBoxes(origin, t, tmp);
        return !tmp.isEmpty();
    }

    private static boolean anyIntersects(List<Box> riders, double dx, double dy, double dz, Box b) {
        for (Box r : riders) if (r.offset(dx, Math.max(0, dy), dz).intersects(b)) return true;
        return false;
    }

    private static Box feetRaised(Box r) {
        return new Box(r.minX, Math.min(r.minY + RIDER_FEET_MARGIN, r.maxY), r.minZ, r.maxX, r.maxY, r.maxZ);
    }

    private static int sign(double v) { return v > 0 ? 1 : v < 0 ? -1 : 0; }

    private static int floor(double v) { return (int) Math.floor(v); }

    private static int lastCell(double max) { return (int) Math.ceil(max) - 1; }
}

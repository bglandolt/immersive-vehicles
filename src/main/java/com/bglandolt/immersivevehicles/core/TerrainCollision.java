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
        public final Pose pose;

        public Other(DeckGeometry geometry, Vec3 origin) {
            this(geometry, Pose.at(origin));
        }

        public Other(DeckGeometry geometry, Pose pose) {
            this.geometry = geometry;
            this.origin = pose.origin;
            this.pose = pose;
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
     * The same check for a structure that turns (stage 4) or is steered: from pose {@code from} to
     * pose {@code to}, against structures that may be turned too. Turned boxes are tested exactly,
     * not as world-square boxes around them: in the horizontal plane a turned box against another
     * box is two rectangles, tested on their four edge directions (separating axes), plus the
     * height overlap. A turn tests the hull's outline ({@link DeckGeometry#outlineBoxes}); a
     * straight move its leading boxes, as {@link #check} does. The same rules as {@link #check}:
     * only new contact counts, an unloaded chunk in the way is {@link Result#UNLOADED} on the
     * server, a rider carried into terrain or another structure blocks, a rider going down never
     * does.
     *
     * @param hitOut if not null and the result is BLOCKED, receives in [0] the box that was hit
     *               (terrain or another structure's box, as square-to-the-world bounds): where a crash
     *               happens. If it has room, [1] is left null when the hull itself hit terrain, and set
     *               when another structure or a carried rider was what blocked (no crash)
     */
    public static Result checkPose(DeckGeometry deck, Pose from, Pose to, List<Box> riders, List<Other> others,
                                   Terrain terrain, boolean unloadedBlocks, Box[] hitOut) {
        Vec3 d = to.origin.sub(from.origin);
        boolean turns = Pose.yawDelta(from.yaw, to.yaw) != 0;
        if (!turns && d.x == 0 && d.y == 0 && d.z == 0) return Result.CLEAR;
        int[] lead;
        if (turns) {
            lead = deck.outlineBoxes();
            int sy = sign(round9(d.y));
            if (sy != 0) {
                // Turning while rising or sinking: the top or bottom can meet something too.
                java.util.Set<Integer> both = new java.util.TreeSet<>();
                for (int i : lead) both.add(i);
                for (int i : deck.leadingBoxes(0, sy, 0)) both.add(i);
                lead = new int[both.size()];
                int n = 0;
                for (int i : both) lead[n++] = i;
            }
        } else {
            Vec3 l = to.localVec(d);
            lead = deck.leadingBoxes(sign(round9(l.x)), sign(round9(l.y)), sign(round9(l.z)));
            if (lead.length == 0) lead = deck.outlineBoxes();
        }
        List<Box> local = deck.localBoxes();
        List<Box> found = new ArrayList<>();

        Box toBounds = deck.worldBounds(to);
        List<Box> movedRiders = new ArrayList<>(riders.size());
        List<Box> nowRiders = new ArrayList<>(riders.size());
        for (Box rider : riders) {
            Box now = feetRaised(rider);
            Box moved = to.worldBody(from.localBody(now));
            if (moved.minY < now.minY) moved = moved.offset(0, now.minY - moved.minY, 0); // going down never counts
            nowRiders.add(now);
            movedRiders.add(moved);
        }
        List<Other> near = new ArrayList<>();
        for (Other o : others) {
            Box ob = o.geometry.worldBounds(o.pose);
            boolean close = ob.intersects(toBounds);
            for (Box m : movedRiders) close |= m.intersects(ob);
            if (close) near.add(o);
        }

        for (int i : lead) {
            Box lb = local.get(i);
            Flat f = Flat.of(lb, to);
            Box bounds = to.worldBounds(lb);
            found.clear();
            Result r = terrainBoxes(terrain, bounds, found, unloadedBlocks);
            if (r != Result.CLEAR) return r;
            for (Box t : found) {
                if (f.overlaps(Flat.of(t)) && !hullTouches(deck, from, Flat.of(t))) return blocked(hitOut, t);
            }
            for (Other o : near) {
                found.clear();
                o.geometry.collectLocalBoxes(o.pose.localBounds(bounds), found);
                for (Box ob : found) {
                    Flat of = Flat.of(ob, o.pose);
                    if (f.overlaps(of) && !hullTouches(deck, from, of)) return notHull(hitOut, o.pose.worldBounds(ob));
                }
            }
        }

        for (int k = 0; k < movedRiders.size(); k++) {
            Box now = nowRiders.get(k), next = movedRiders.get(k);
            found.clear();
            Result r = terrainBoxes(terrain, next, found, unloadedBlocks);
            if (r != Result.CLEAR) return r;
            for (Box t : found) if (t.intersects(next) && !t.intersects(now)) return notHull(hitOut, t);
            for (Other o : near) {
                found.clear();
                o.geometry.collectLocalBoxes(o.pose.localBounds(next), found);
                for (Box ob : found) {
                    Flat of = Flat.of(ob, o.pose);
                    if (of.overlaps(Flat.of(next)) && !of.overlaps(Flat.of(now))) return notHull(hitOut, o.pose.worldBounds(ob));
                }
            }
        }
        return Result.CLEAR;
    }

    private static Result blocked(Box[] hitOut, Box hit) {
        if (hitOut != null && hitOut.length > 0) hitOut[0] = hit;
        return Result.BLOCKED;
    }

    /** Blocked by something other than the hull meeting terrain: another structure, or a rider. */
    private static Result notHull(Box[] hitOut, Box hit) {
        if (hitOut != null && hitOut.length > 1) hitOut[1] = hit;
        return blocked(hitOut, hit);
    }

    /** Whether any box of the structure at {@code pose} overlaps {@code t}. */
    private static boolean hullTouches(DeckGeometry deck, Pose pose, Flat t) {
        List<Box> tmp = new ArrayList<>();
        deck.collectLocalBoxes(pose.localBounds(t.bounds()), tmp);
        for (Box b : tmp) if (Flat.of(b, pose).overlaps(t)) return true;
        return false;
    }

    private static double round9(double v) { return Math.abs(v) < 1.0E-9 ? 0 : v; }

    /**
     * A box that may be turned about the vertical: a rectangle in the horizontal plane (middle,
     * half sizes along its own two axes, the first axis's direction) plus a height range.
     */
    static final class Flat {
        final double cx, cz, hx, hz, ux, uz, minY, maxY;

        Flat(double cx, double cz, double hx, double hz, double ux, double uz, double minY, double maxY) {
            this.cx = cx;
            this.cz = cz;
            this.hx = hx;
            this.hz = hz;
            this.ux = ux;
            this.uz = uz;
            this.minY = minY;
            this.maxY = maxY;
        }

        /** A box square to the world. */
        static Flat of(Box b) {
            return new Flat((b.minX + b.maxX) / 2, (b.minZ + b.maxZ) / 2, (b.maxX - b.minX) / 2, (b.maxZ - b.minZ) / 2,
                    1, 0, b.minY, b.maxY);
        }

        /** A deck-local box placed at {@code pose}. */
        static Flat of(Box local, Pose pose) {
            if (pose.isSquare()) return of(pose.worldBounds(local));
            Vec3 c = pose.world(new Vec3((local.minX + local.maxX) / 2, local.minY, (local.minZ + local.maxZ) / 2));
            return new Flat(c.x, c.z, (local.maxX - local.minX) / 2, (local.maxZ - local.minZ) / 2,
                    pose.cos(), pose.sin(), c.y, c.y + (local.maxY - local.minY));
        }

        Box bounds() {
            double ex = hx * Math.abs(ux) + hz * Math.abs(uz), ez = hx * Math.abs(uz) + hz * Math.abs(ux);
            return new Box(cx - ex, minY, cz - ez, cx + ex, maxY, cz + ez);
        }

        /** Half of this rectangle's extent along direction (nx, nz). */
        private double radius(double nx, double nz) {
            // Own axes: u = (ux, uz), v = (-uz, ux).
            return hx * Math.abs(ux * nx + uz * nz) + hz * Math.abs(-uz * nx + ux * nz);
        }

        /** Strict overlap, as vanilla's box test: touching faces don't count. */
        boolean overlaps(Flat o) {
            if (!(minY < o.maxY && maxY > o.minY)) return false;
            double dx = o.cx - cx, dz = o.cz - cz;
            double[][] axes = {{ux, uz}, {-uz, ux}, {o.ux, o.uz}, {-o.uz, o.ux}};
            for (double[] n : axes) {
                double dist = Math.abs(dx * n[0] + dz * n[1]);
                if (dist >= radius(n[0], n[1]) + o.radius(n[0], n[1]) - 1.0E-12) return false;
            }
            return true;
        }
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

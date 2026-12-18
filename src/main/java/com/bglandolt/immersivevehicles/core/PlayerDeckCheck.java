package com.bglandolt.immersivevehicles.core;

import java.util.ArrayList;
import java.util.List;

/**
 * The server's own check of a player on or beside a moving structure, so the server no longer
 * simply trusts the client about deck collision (review item 2).
 *
 * In Minecraft 1.12 each client moves its own player and the server accepts the result. Vanilla
 * checks it against world blocks, but a moving structure isn't world blocks, so a modified client
 * could walk through a ship's hull or sink through its floor. This class decides, in the
 * structure's own frame, whether a player's move was possible, and where to put them back if not.
 *
 * Working in the structure's frame removes the network lag problem: the client tells the server
 * which path tick its copy of the structure was at, and the server takes the player's position it
 * already has (from vanilla's movement packet) minus the structure's position at that tick. The
 * client's own numbers are never used as the answer, only to pick the frame.
 *
 * Two checks, both with a small tolerance so honest players are never corrected:
 * <ul>
 * <li><b>Inside a block</b>: the player's box overlaps a solid box of the structure by more than
 * {@link #TOLERANCE} on every axis.</li>
 * <li><b>Passed through a block</b>: the straight move from the last checked position crossed the
 * inside of a solid box, even if it ended outside (a hull or a glass pane jumped through in one
 * tick). Steps up to {@link #STEP} blocks, and vanilla's move-up-first order, are allowed.</li>
 * </ul>
 * All positions are feet positions (bottom centre of the player box) in structure-local
 * coordinates. Pure maths, no Minecraft classes: tested headless (PlayerDeckCheckTest).
 */
public final class PlayerDeckCheck {
    /** Overlap allowed on every axis before a position counts as inside a block. */
    public static final double TOLERANCE = 0.06;
    /** Vanilla player step height, plus float slack. */
    public static final double STEP = 0.6 + 1.0E-4;
    /** How high a push-out may lift a player to free them. */
    public static final double MAX_PUSH_UP = 2.5;

    public enum Kind { OK, INSIDE, PASSED_THROUGH }

    public static final class Verdict {
        public static final Verdict OK = new Verdict(Kind.OK, null);
        public final Kind kind;
        /** Where to put the player (feet, structure-local), or null if no free spot was found. */
        public final Vec3 correctedFeet;

        Verdict(Kind kind, Vec3 correctedFeet) {
            this.kind = kind;
            this.correctedFeet = correctedFeet;
        }

        public boolean ok() { return kind == Kind.OK; }

        @Override
        public String toString() { return kind + (correctedFeet == null ? "" : " -> " + correctedFeet); }
    }

    private PlayerDeckCheck() {}

    /** The player's box for feet at {@code feet}. */
    public static Box body(Vec3 feet, double width, double height) {
        double h = width / 2;
        return new Box(feet.x - h, feet.y, feet.z - h, feet.x + h, feet.y + height, feet.z + h);
    }

    /**
     * @param prevFeet last position that passed this check, or null (first check, or after a reset)
     * @param feet     the position to check
     */
    public static Verdict check(DeckGeometry g, Vec3 prevFeet, Vec3 feet, double width, double height) {
        Box now = body(feet, width, height);
        if (prevFeet != null) {
            Box before = body(prevFeet, width, height);
            if (!isInside(g, before) && passesThrough(g, prevFeet, feet, width, height)) {
                return new Verdict(Kind.PASSED_THROUGH, prevFeet);
            }
        }
        if (isInside(g, now)) {
            Vec3 fix = pushOut(g, feet, width, height);
            if (fix == null && prevFeet != null && !isInside(g, body(prevFeet, width, height))) fix = prevFeet;
            return new Verdict(Kind.INSIDE, fix);
        }
        return Verdict.OK;
    }

    /** True if {@code body} overlaps some solid box by more than {@link #TOLERANCE} on every axis. */
    public static boolean isInside(DeckGeometry g, Box body) {
        return deepest(g, body) > TOLERANCE;
    }

    /**
     * The fallback check for a player whose client sent no usable report, so the server has to
     * guess which tick the client's copy of the structure was at. Only "inside a block", with the
     * tolerance widened by how far the structure can move in the guessed lag ({@code slack}).
     * Returns null if the position is acceptable, else where to put the player.
     */
    public static Verdict checkLoose(DeckGeometry g, Vec3 feet, double width, double height, double slack) {
        Box now = body(feet, width, height);
        if (deepest(g, now) <= TOLERANCE + slack) return Verdict.OK;
        return new Verdict(Kind.INSIDE, pushOut(g, feet, width, height));
    }

    /** The largest overlap depth (smallest of the three axis overlaps) with any solid box, or 0. */
    public static double deepest(DeckGeometry g, Box body) {
        List<Box> hits = new ArrayList<>();
        g.collectWorldBoxes(Vec3.ZERO, body, hits);
        double best = 0;
        for (Box b : hits) {
            double ox = Math.min(body.maxX, b.maxX) - Math.max(body.minX, b.minX);
            double oy = Math.min(body.maxY, b.maxY) - Math.max(body.minY, b.minY);
            double oz = Math.min(body.maxZ, b.maxZ) - Math.max(body.minZ, b.minZ);
            double d = Math.min(ox, Math.min(oy, oz));
            if (d > best) best = d;
        }
        return best;
    }

    /**
     * True if moving the feet from {@code a} to {@code b} must have gone through the inside of a
     * solid box. Tried three ways, and the move is fine if any is clear: the straight line,
     * vanilla's order (vertical first, then X, then Z), and vanilla's step-up (up a step, X, Z, down). A box the player could step onto
     * (top no higher than {@link #STEP} above the start, and the move ends on or above its top)
     * never counts.
     */
    static boolean passesThrough(DeckGeometry g, Vec3 a, Vec3 b, double width, double height) {
        Box sweep = body(a, width, height).union(body(b, width, height));
        List<Box> boxes = new ArrayList<>();
        g.collectWorldBoxes(Vec3.ZERO, sweep, boxes);
        if (boxes.isEmpty()) return false;
        Box startBody = body(a, width, height);
        List<Box> relevant = new ArrayList<>();
        for (Box s : boxes) {
            if (overlapDepth(startBody, s) > 0) continue; // was already touching or in it at the start
            boolean steppedOnto = s.maxY <= a.y + STEP && b.y >= s.maxY - TOLERANCE;
            if (steppedOnto) continue;
            relevant.add(s);
        }
        if (relevant.isEmpty()) return false;
        if (!segmentHitsAny(relevant, a, b, width, height)) return false;
        // Vanilla order: Y, then X, then Z.
        Vec3 p1 = new Vec3(a.x, b.y, a.z);
        Vec3 p2 = new Vec3(b.x, b.y, a.z);
        if (!segmentHitsAny(relevant, a, p1, width, height)
                && !segmentHitsAny(relevant, p1, p2, width, height)
                && !segmentHitsAny(relevant, p2, b, width, height)) return false;
        // Vanilla's step-up: up by the step height, X, Z, then down. A player can cut over the
        // corner of a stair or slab this way in one tick and land back on the floor.
        double top = Math.max(a.y, b.y) + STEP;
        Vec3 s1 = new Vec3(a.x, top, a.z), s2 = new Vec3(b.x, top, a.z), s3 = new Vec3(b.x, top, b.z);
        return segmentHitsAny(relevant, a, s1, width, height)
                || segmentHitsAny(relevant, s1, s2, width, height)
                || segmentHitsAny(relevant, s2, s3, width, height)
                || segmentHitsAny(relevant, s3, b, width, height);
    }

    private static double overlapDepth(Box a, Box b) {
        double ox = Math.min(a.maxX, b.maxX) - Math.max(a.minX, b.minX);
        double oy = Math.min(a.maxY, b.maxY) - Math.max(a.minY, b.minY);
        double oz = Math.min(a.maxZ, b.maxZ) - Math.max(a.minZ, b.minZ);
        return Math.min(ox, Math.min(oy, oz));
    }

    private static boolean segmentHitsAny(List<Box> solids, Vec3 a, Vec3 b, double width, double height) {
        double h = width / 2;
        for (Box s : solids) {
            // The feet point is inside the player-shaped grown box exactly when the player overlaps s.
            // Shrunk by the tolerance so touching or grazing never counts.
            double minX = s.minX - h + TOLERANCE, maxX = s.maxX + h - TOLERANCE;
            double minY = s.minY - height + TOLERANCE, maxY = s.maxY - TOLERANCE;
            double minZ = s.minZ - h + TOLERANCE, maxZ = s.maxZ + h - TOLERANCE;
            if (minX >= maxX || minY >= maxY || minZ >= maxZ) continue;
            if (segmentHitsBox(a, b, minX, minY, minZ, maxX, maxY, maxZ)) return true;
        }
        return false;
    }

    /** Slab test: does the segment a-b pass through the open box? */
    static boolean segmentHitsBox(Vec3 a, Vec3 b, double minX, double minY, double minZ,
                                  double maxX, double maxY, double maxZ) {
        double t0 = 0, t1 = 1;
        double[] p = {a.x, a.y, a.z};
        double[] d = {b.x - a.x, b.y - a.y, b.z - a.z};
        double[] lo = {minX, minY, minZ};
        double[] hi = {maxX, maxY, maxZ};
        for (int i = 0; i < 3; i++) {
            if (Math.abs(d[i]) < 1.0E-12) {
                if (p[i] <= lo[i] || p[i] >= hi[i]) return false;
            } else {
                double ta = (lo[i] - p[i]) / d[i], tb = (hi[i] - p[i]) / d[i];
                if (ta > tb) { double t = ta; ta = tb; tb = t; }
                t0 = Math.max(t0, ta);
                t1 = Math.min(t1, tb);
                if (t0 >= t1) return false;
            }
        }
        return true;
    }

    /**
     * Nearest free spot for a player stuck inside the structure: first straight up (onto the floor
     * they sank into), then a short way sideways. Null if nothing within reach is free.
     */
    static Vec3 pushOut(DeckGeometry g, Vec3 feet, double width, double height) {
        // Up: stand on the highest solid top the body overlaps, repeatedly (stacked blocks).
        Vec3 p = feet;
        for (int i = 0; i < 8; i++) {
            Box body = body(p, width, height);
            List<Box> hits = new ArrayList<>();
            g.collectWorldBoxes(Vec3.ZERO, body, hits);
            double top = Double.NEGATIVE_INFINITY;
            for (Box b : hits) if (overlapDepth(body, b) > TOLERANCE) top = Math.max(top, b.maxY);
            if (top == Double.NEGATIVE_INFINITY) return p; // free (every lift so far was within reach)
            if (top - feet.y > MAX_PUSH_UP) break;
            p = new Vec3(p.x, top, p.z);
        }
        return sideways(g, feet, width, height);
    }

    private static Vec3 sideways(DeckGeometry g, Vec3 feet, double width, double height) {
        double[] steps = {0.25, 0.5, 0.75, 1.0, 1.5};
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
        for (double s : steps) {
            for (int[] d : dirs) {
                Vec3 p = new Vec3(feet.x + d[0] * s, feet.y, feet.z + d[1] * s);
                if (!isInside(g, body(p, width, height))) return p;
            }
        }
        return null;
    }

    /**
     * Turns the 31-bit path tick a client reports into the server's full tick, or -1 if it is
     * more than {@code maxBehind} ticks behind the server or more than 2 ahead (a stale or forged
     * report). Clients run behind the server by about half their ping.
     */
    public static long resolveClientTick(long serverTick, int clientTick31, int maxBehind) {
        long mask = 0x7FFFFFFFL;
        long behind = ((serverTick & mask) - (clientTick31 & mask)) & mask; // 0..2^31-1, wraps
        if (behind > mask / 2) behind -= mask + 1; // negative: client ahead
        if (behind < -2 || behind > maxBehind) return -1;
        return serverTick - behind;
    }
}

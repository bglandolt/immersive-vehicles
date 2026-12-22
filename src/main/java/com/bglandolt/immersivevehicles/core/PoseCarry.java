package com.bglandolt.immersivevehicles.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Carrying through a turn (stage 4): how one body moves when a structure goes from pose {@code from}
 * to pose {@code to} this tick. The carry is a rigid move in the deck's frame: a body's place on
 * the deck doesn't change, so nobody slides or drifts, and a standing body turns with the deck.
 *
 * {@link CarrySolver}'s rules (grounded, airborne, sunk, pushed) stay exactly as they are. While
 * neither pose is turned this is {@link CarrySolver} itself, bit for bit. Otherwise the rules run in
 * the deck's frame, where the deck only moves up or down, and the body is then put back into the
 * world at the new pose. A body beside the hull that a turn swings into is pushed straight out,
 * the shallowest way, as a piston would.
 */
public final class PoseCarry {
    private PoseCarry() {}

    /** Largest sideways push out of a hull swinging into a body; the turn rate keeps it under this. */
    public static final double MAX_PUSH = 1.0;

    public static final class Result {
        public static final Result NONE = new Result(CarrySolver.Kind.NONE, 0, 0, 0, 0);
        public final CarrySolver.Kind kind;
        /** World-space offset to apply to the body. */
        public final double dx, dy, dz;
        /** Degrees to add to the body's facing (only for bodies that ride the deck). */
        public final double dyaw;

        Result(CarrySolver.Kind kind, double dx, double dy, double dz, double dyaw) {
            this.kind = kind;
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
            this.dyaw = dyaw;
        }

        public boolean moves() { return kind != CarrySolver.Kind.NONE; }

        public boolean attached() { return kind == CarrySolver.Kind.GROUNDED || kind == CarrySolver.Kind.AIRBORNE; }

        @Override
        public String toString() { return kind + String.format("(%.4f, %.4f, %.4f, yaw %.3f)", dx, dy, dz, dyaw); }
    }

    public static Result solve(DeckGeometry deck, Pose from, Pose to, Box entity, boolean wasAttached) {
        if (from.isUnturned() && to.isUnturned()) {
            CarrySolver.Result r = CarrySolver.solve(deck, from.origin, to.origin, entity, wasAttached);
            return r.moves() ? new Result(r.kind, r.dx, r.dy, r.dz, 0) : Result.NONE;
        }
        Box local = from.localBody(entity);
        double rise = to.origin.y - from.origin.y;
        CarrySolver.Result r = CarrySolver.solve(deck, Vec3.ZERO, new Vec3(0, rise, 0), local, wasAttached);
        double cx = (entity.minX + entity.maxX) / 2, cz = (entity.minZ + entity.maxZ) / 2;
        if (r.attached()) {
            Vec3 lc = new Vec3((local.minX + local.maxX) / 2, local.minY + r.dy - rise, (local.minZ + local.maxZ) / 2);
            Vec3 w = to.world(lc);
            return new Result(r.kind, w.x - cx, w.y - entity.minY, w.z - cz, Pose.yawDelta(from.yaw, to.yaw));
        }
        // Not riding: does the hull at its new pose swing into the body?
        Box now = to.localBody(entity);
        Vec3 push = pushOutSideways(deck, now);
        if (push == null || (push.x == 0 && push.z == 0)) return Result.NONE;
        Vec3 w = to.worldVec(push);
        return new Result(CarrySolver.Kind.PUSHED, w.x, 0, w.z, 0);
    }

    /**
     * The shortest sideways move (deck-local) taking {@code body} out of every deck box it overlaps
     * by more than rounding, at most {@link #MAX_PUSH}; zero if it overlaps none, null if no such
     * move clears it (left to the rider check and vanilla).
     */
    static Vec3 pushOutSideways(DeckGeometry deck, Box body) {
        List<Box> hits = new ArrayList<>();
        deck.collectLocalBoxes(body, hits);
        boolean any = false;
        for (Box b : hits) if (PlayerDeckCheck.overlapDepth(body, b) > CarrySolver.UNSTICK_MAX) { any = true; break; }
        if (!any) return Vec3.ZERO;
        Vec3 best = null;
        double bestLen = MAX_PUSH + 1;
        double[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (double[] d : dirs) {
            double need = 0;
            // Push along d far enough to clear every overlapping box, repeating for boxes the push reaches.
            for (int pass = 0; pass < 4; pass++) {
                Box moved = body.offset(d[0] * need, 0, d[1] * need);
                List<Box> h = new ArrayList<>();
                deck.collectLocalBoxes(moved, h);
                double more = 0;
                for (Box b : h) {
                    if (PlayerDeckCheck.overlapDepth(moved, b) <= CarrySolver.UNSTICK_MAX) continue;
                    double m = d[0] > 0 ? b.maxX - moved.minX : d[0] < 0 ? moved.maxX - b.minX
                            : d[1] > 0 ? b.maxZ - moved.minZ : moved.maxZ - b.minZ;
                    more = Math.max(more, m);
                }
                if (more <= 0) break;
                need += more + CarrySolver.UNSTICK_GAP;
                if (need > MAX_PUSH) break;
            }
            if (need <= MAX_PUSH && need < bestLen && clear(deck, body.offset(d[0] * need, 0, d[1] * need))) {
                bestLen = need;
                best = new Vec3(d[0] * need, 0, d[1] * need);
            }
        }
        return best;
    }

    private static boolean clear(DeckGeometry deck, Box b) {
        List<Box> h = new ArrayList<>();
        deck.collectLocalBoxes(b, h);
        for (Box x : h) if (PlayerDeckCheck.overlapDepth(b, x) > CarrySolver.UNSTICK_MAX) return false;
        return true;
    }

    /** {@link CarrySolver#isOnOrAbove} for a structure at any pose. */
    public static boolean isOnOrAbove(DeckGeometry deck, Pose pose, Box entity, double height) {
        if (pose.isUnturned()) return CarrySolver.isOnOrAbove(deck, pose.origin, entity, height);
        return CarrySolver.isOnOrAbove(deck, Vec3.ZERO, pose.localBody(entity), height);
    }

    /** {@link CarrySolver#isGrounded} for a structure at any pose. */
    public static boolean isGrounded(DeckGeometry deck, Pose pose, Box entity) {
        if (pose.isUnturned()) return CarrySolver.isGrounded(deck, pose.origin, entity);
        return CarrySolver.isGrounded(deck, Vec3.ZERO, pose.localBody(entity));
    }

    /** {@link CarrySolver#unstick} for a structure at any pose; the offset is in world space. */
    public static Vec3 unstick(DeckGeometry deck, Pose pose, Box entity, double maxDepth) {
        if (pose.isUnturned()) return CarrySolver.unstick(deck, pose.origin, entity, maxDepth);
        return pose.worldVec(CarrySolver.unstick(deck, Vec3.ZERO, pose.localBody(entity), maxDepth));
    }

    /** How fast the deck carries a point this tick (world space): for a body leaving it, to keep. */
    public static Vec3 velocityAt(Pose from, Pose to, Vec3 world) {
        if (from.isUnturned() && to.isUnturned()) return to.origin.sub(from.origin);
        return to.world(from.local(world)).sub(world);
    }
}

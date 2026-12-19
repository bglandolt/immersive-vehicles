package com.bglandolt.immersivevehicles.core;

import java.util.List;

/**
 * Decides how one entity moves when a deck moves from {@code oldOrigin} to {@code newOrigin} this tick.
 *
 * The rule set (all in the deck's frame, so nobody slides):
 * <ul>
 * <li><b>Grounded</b>: feet resting on a deck box (within a small tolerance). Moved by the full deck
 * delta and snapped exactly onto the box top, so float error can never build up into sinking or
 * hovering.</li>
 * <li><b>Airborne over the deck</b>: above a deck box but not touching it, up to
 * {@link #AIR_CARRY_HEIGHT}. Moved horizontally with the deck only, so a jump lands where it started
 * relative to the deck. Vertical motion stays the entity's own (gravity and jump arc).</li>
 * <li><b>Pushed</b>: not over the deck, but the deck's new position overlaps it. Moved horizontally
 * by the deck delta, like a piston push.</li>
 * </ul>
 * After a carry, any overlap with the deck's new boxes is resolved upward (up to {@link #MAX_LIFT}),
 * so a deck rising under an airborne entity catches it instead of swallowing it. An entity found
 * with its feet sunk into the floor (up to {@link #SINK_MAX_LIFT}) is put back on top and counts as
 * grounded. With the deck standing still (old and new origin the same) this is the hold step:
 * snap standing entities back onto the floor without moving anyone.
 *
 * Pure maths, no Minecraft classes: the same code runs in the game and in the headless tests.
 */
public final class CarrySolver {
    /** Feet may hover this far above a box top and still count as standing on it. */
    public static final double GROUND_TOL_UP = 0.05;
    /** Feet may be this far below a box top (float error, client resync) and still count as standing. */
    public static final double GROUND_TOL_DOWN = 0.25;
    /** Airborne entities up to this many blocks above the deck move with it horizontally. */
    public static final double AIR_CARRY_HEIGHT = 3.0;
    /**
     * Once an entity is riding the deck (grounded or carried while airborne), it stays carried while
     * airborne up to this height, so a deck that drops away under a jumping player does not leave
     * them behind. Cleared when the entity leaves the deck's column or lands elsewhere.
     */
    public static final double ATTACHED_MAX_HEIGHT = 32.0;
    /** Largest upward correction we apply to push an entity out of a deck box. */
    public static final double MAX_LIFT = 0.75;

    public enum Kind { NONE, GROUNDED, AIRBORNE, PUSHED }

    public static final class Result {
        public static final Result NONE = new Result(Kind.NONE, 0, 0, 0);
        public final Kind kind;
        public final double dx, dy, dz;

        Result(Kind kind, double dx, double dy, double dz) {
            this.kind = kind;
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
        }

        public boolean moves() { return kind != Kind.NONE; }

        /** True if the entity rides the deck after this tick (feeds {@code wasAttached} next tick). */
        public boolean attached() { return kind == Kind.GROUNDED || kind == Kind.AIRBORNE; }

        @Override
        public String toString() { return kind + String.format("(%.4f, %.4f, %.4f)", dx, dy, dz); }
    }

    private CarrySolver() {}

    public static Result solve(DeckGeometry deck, Vec3 oldOrigin, Vec3 newOrigin, Box entity) {
        return solve(deck, oldOrigin, newOrigin, entity, false);
    }

    /**
     * @param wasAttached whether {@link Result#attached()} was true for this entity on the previous tick
     */
    public static Result solve(DeckGeometry deck, Vec3 oldOrigin, Vec3 newOrigin, Box entity, boolean wasAttached) {
        Vec3 d = newOrigin.sub(oldOrigin);
        List<Box> under = deck.boxesUnder(oldOrigin, entity);

        if (!under.isEmpty()) {
            Double support = supportTop(under, entity);
            if (support != null) {
                double dy = support + d.y - entity.minY;
                return new Result(Kind.GROUNDED, d.x, dy, d.z);
            }
            if (isAboveWithin(under, entity, wasAttached ? ATTACHED_MAX_HEIGHT : AIR_CARRY_HEIGHT)) {
                double lift = liftOut(deck, newOrigin, entity.offset(d.x, 0, d.z), Math.abs(d.y));
                return new Result(Kind.AIRBORNE, d.x, lift, d.z);
            }
            // Feet sunk into the floor deeper than the standing tolerance: something put it there
            // (a mob that ticked before the structure was back in the world after a chunk load, or
            // another mod setting it down at a whole-block height on a structure that isn't at
            // one). Vanilla collision ignores a box an entity already overlaps, so left alone it
            // would fall through the floor. Put it back on top, if there's room there.
            Double sunk = sunkTop(under, entity);
            if (sunk != null) {
                double dy = sunk + d.y - entity.minY;
                if (!overlapsDeeply(deck, newOrigin, entity.offset(d.x, dy, d.z))) {
                    return new Result(Kind.GROUNDED, d.x, dy, d.z);
                }
            }
            // Below or level with the deck but not standing on it: deck passing overhead or beside.
        }

        // Not over the deck. Pushed if the deck's new position overlaps the entity.
        Box newBounds = deck.worldBounds(newOrigin);
        if (!newBounds.intersects(entity)) return Result.NONE;
        List<Box> hits = new java.util.ArrayList<>();
        deck.collectWorldBoxes(newOrigin, entity, hits);
        if (hits.isEmpty()) return Result.NONE;
        if (Math.abs(d.x) < 1.0E-9 && Math.abs(d.z) < 1.0E-9) {
            // Pure vertical deck motion overlapping an entity that is not above it: crushing case,
            // out of scope for stage 1 (see AUDIT.md). Leave the entity alone.
            return Result.NONE;
        }
        Box pushed = entity.offset(d.x, 0, d.z);
        double lift = liftOut(deck, newOrigin, pushed, Math.abs(d.y));
        return new Result(Kind.PUSHED, d.x, lift, d.z);
    }

    /** True if the entity stands on, or hovers within {@code height} above, a deck box at {@code origin}. */
    public static boolean isOnOrAbove(DeckGeometry deck, Vec3 origin, Box entity, double height) {
        List<Box> under = deck.boxesUnder(origin, entity);
        return !under.isEmpty() && (supportTop(under, entity) != null || isAboveWithin(under, entity, height));
    }

    /** True if the entity's feet rest on a deck box at {@code origin}. */
    public static boolean isGrounded(DeckGeometry deck, Vec3 origin, Box entity) {
        List<Box> under = deck.boxesUnder(origin, entity);
        return !under.isEmpty() && supportTop(under, entity) != null;
    }

    private static Double supportTop(List<Box> under, Box entity) {
        Double best = null;
        for (Box b : under) {
            if (b.maxY <= entity.minY + GROUND_TOL_UP && b.maxY >= entity.minY - GROUND_TOL_DOWN
                    && b.minY < entity.minY) {
                if (best == null || b.maxY > best) best = b.maxY;
            }
        }
        return best;
    }

    /** Deepest a sunk entity's feet may be in a floor box and still be put back on top: one block. */
    public static final double SINK_MAX_LIFT = 1.0;
    /**
     * A sunk entity must overlap the floor box by at least this much across, both ways, so one merely
     * pressed against the side of a low wall (overlapping it by rounding) isn't lifted on top of it.
     */
    public static final double SINK_MIN_OVERLAP = 0.05;

    /** The top of the highest box the entity's feet are sunk into (see {@link #SINK_MAX_LIFT}), or null. */
    private static Double sunkTop(List<Box> under, Box entity) {
        Double best = null;
        for (Box b : under) {
            double depth = b.maxY - entity.minY;
            if (b.minY >= entity.minY || depth <= GROUND_TOL_DOWN || depth > SINK_MAX_LIFT) continue;
            double ox = Math.min(b.maxX, entity.maxX) - Math.max(b.minX, entity.minX);
            double oz = Math.min(b.maxZ, entity.maxZ) - Math.max(b.minZ, entity.minZ);
            if (ox < SINK_MIN_OVERLAP || oz < SINK_MIN_OVERLAP) continue;
            if (best == null || b.maxY > best) best = b.maxY;
        }
        return best;
    }

    /** True if {@code box} is inside a structure box at {@code origin} by more than rounding. */
    private static boolean overlapsDeeply(DeckGeometry deck, Vec3 origin, Box box) {
        List<Box> hits = new java.util.ArrayList<>();
        deck.collectWorldBoxes(origin, box, hits);
        for (Box b : hits) {
            double px = Math.min(box.maxX, b.maxX) - Math.max(box.minX, b.minX);
            double py = Math.min(box.maxY, b.maxY) - Math.max(box.minY, b.minY);
            double pz = Math.min(box.maxZ, b.maxZ) - Math.max(box.minZ, b.minZ);
            if (Math.min(px, Math.min(py, pz)) > UNSTICK_MAX) return true;
        }
        return false;
    }

    private static boolean isAboveWithin(List<Box> under, Box entity, double height) {
        for (Box b : under) {
            double gap = entity.minY - b.maxY;
            if (gap >= -GROUND_TOL_DOWN && gap <= height) return true;
        }
        return false;
    }

    /** Upward correction needed to get {@code moved} out of the deck's boxes at {@code origin}, or 0. */
    private static double liftOut(DeckGeometry deck, Vec3 origin, Box moved, double extra) {
        List<Box> hits = new java.util.ArrayList<>();
        deck.collectWorldBoxes(origin, moved, hits);
        double lift = 0;
        for (Box b : hits) {
            double need = b.maxY - moved.minY;
            if (need > lift && need <= MAX_LIFT + extra) lift = need;
        }
        return lift;
    }

    /** Overlaps shallower than this are rounding, not a real overlap: {@link #unstick} undoes them. */
    public static final double UNSTICK_MAX = 1.0E-3;
    /** Gap left after unsticking, so the next rounding error can't put the entity back in. */
    public static final double UNSTICK_GAP = 1.0E-7;

    /**
     * The offset that takes the entity out of any structure box it overlaps by less than
     * {@code maxDepth}. Carrying an entity and moving the structure each round slightly
     * differently, so an entity pressed against a moving wall can end a tick a hair inside it, and
     * vanilla collision ignores a box the entity already overlaps: the next step would go through
     * the wall. Deeper overlaps are left alone (they're real and the rider check handles them).
     */
    public static Vec3 unstick(DeckGeometry deck, Vec3 origin, Box entity, double maxDepth) {
        java.util.List<Box> hits = new java.util.ArrayList<>();
        deck.collectWorldBoxes(origin, entity, hits);
        double ox = 0, oy = 0, oz = 0;
        Box cur = entity;
        for (Box b : hits) {
            if (!b.intersects(cur)) continue;
            double[] pen = { cur.maxX - b.minX, b.maxX - cur.minX, cur.maxY - b.minY, b.maxY - cur.minY, cur.maxZ - b.minZ, b.maxZ - cur.minZ };
            int best = -1;
            double p = maxDepth;
            for (int i = 0; i < 6; i++) if (pen[i] >= 0 && pen[i] < p) { p = pen[i]; best = i; }
            if (best < 0) continue;
            double push = p + UNSTICK_GAP;
            double dx = best == 0 ? -push : best == 1 ? push : 0;
            double dy = best == 2 ? -push : best == 3 ? push : 0;
            double dz = best == 4 ? -push : best == 5 ? push : 0;
            cur = cur.offset(dx, dy, dz);
            ox += dx; oy += dy; oz += dz;
        }
        return new Vec3(ox, oy, oz);
    }
}

package com.bglandolt.immersivevehicles.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Vanilla 1.12's entity movement against a structure, done in the structure's own frame (stage 4).
 * On a turned structure the blocks aren't square to the world, and vanilla's collision only knows
 * boxes that are. In the structure's frame every block is square again, and a body (an upright
 * cylinder, see {@link Pose}) is a square of its width, so vanilla's own sweep works there: Y, then
 * X, then Z, with the same strict comparisons ({@link Box}), and vanilla's step-up onto stairs and
 * slabs.
 *
 * The game runs vanilla's move against terrain only, then this against the structure from the same
 * start (both sides); the headless tests run this alone. Pure maths, no Minecraft classes.
 */
public final class LocalMove {
    private LocalMove() {}

    public static final class Result {
        public final Box box;
        /** Landed on a structure box (moving down and stopped). */
        public final boolean onGround;
        /** Stopped by a box sideways, on the deck's X or Z axis. */
        public final boolean collidedX, collidedZ;
        /** Stopped going up by a box overhead. */
        public final boolean hitCeiling;
        /** False when no structure box was in the way: the move is the entity's own. */
        public final boolean touched;

        Result(Box box, boolean onGround, boolean collidedX, boolean hitCeiling, boolean collidedZ, boolean touched) {
            this.box = box;
            this.onGround = onGround;
            this.collidedX = collidedX;
            this.hitCeiling = hitCeiling;
            this.collidedZ = collidedZ;
            this.touched = touched;
        }
    }

    /**
     * Moves {@code start} (deck-local) by (x, y, z) (deck-local) against the structure's boxes.
     * @param wasOnGround whether the body stood on something at the start (step-up only from the ground)
     */
    public static Result move(DeckGeometry deck, Box start, double x, double y, double z, double stepHeight, boolean wasOnGround) {
        double ox = x, oy = y, oz = z;
        List<Box> boxes = new ArrayList<>();
        Box swept = start.union(start.offset(x, y, z)).grow(1.0E-7);
        deck.collectLocalBoxes(swept.union(swept.offset(0, stepHeight, 0)), boxes);
        if (boxes.isEmpty()) return new Result(start.offset(x, y, z), false, false, false, false, false);

        Box box = start;
        for (Box b : boxes) y = b.calculateYOffset(box, y);
        box = box.offset(0, y, 0);
        for (Box b : boxes) x = b.calculateXOffset(box, x);
        box = box.offset(x, 0, 0);
        for (Box b : boxes) z = b.calculateZOffset(box, z);
        box = box.offset(0, 0, z);

        boolean ground = wasOnGround || (oy != y && oy < 0);
        if (stepHeight > 0 && ground && (ox != x || oz != z)) {
            // Vanilla's step-up: try the move from a raised start, then settle back down; keep it if
            // it went further sideways.
            double sx = ox, sy = stepHeight, sz = oz;
            Box up = start;
            for (Box b : boxes) sy = b.calculateYOffset(up, sy);
            up = up.offset(0, sy, 0);
            for (Box b : boxes) sx = b.calculateXOffset(up, sx);
            up = up.offset(sx, 0, 0);
            for (Box b : boxes) sz = b.calculateZOffset(up, sz);
            up = up.offset(0, 0, sz);
            double down = -sy;
            for (Box b : boxes) down = b.calculateYOffset(up, down);
            up = up.offset(0, down, 0);
            if (sx * sx + sz * sz > x * x + z * z) {
                box = up;
                x = sx;
                z = sz;
                y = sy + down;
            }
        }
        boolean cx = ox != x, cz = oz != z;
        double finalDy = box.minY - start.minY;
        boolean onGround = oy < 0 && finalDy > oy + 1.0E-9;
        boolean ceiling = oy > 0 && finalDy < oy - 1.0E-9;
        boolean touched = cx || cz || Math.abs(finalDy - oy) > 1.0E-9;
        return new Result(box, onGround, cx, ceiling, cz, touched);
    }
}

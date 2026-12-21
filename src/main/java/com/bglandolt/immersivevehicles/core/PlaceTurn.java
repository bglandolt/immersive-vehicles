package com.bglandolt.immersivevehicles.core;

/**
 * What /ivdeck place does with a structure that isn't square to the world (stage 4). Blocks only
 * go back on a quarter turn. Within {@code snap} degrees of one it snaps onto it. Further off, a
 * steered structure that can still move turns there by itself first; one that can't (a wreck, or a
 * boat aground) snaps onto the nearest quarter turn anyway, or it could never be put back and
 * whatever its chests hold would be stuck in it for good. A structure on a path waits for its path
 * to bring it square. Pure logic, no Minecraft classes.
 */
public final class PlaceTurn {
    private PlaceTurn() {}

    public enum Plan {
        /** Put it back now, on the nearest quarter turn. */
        PLACE,
        /** It turns there by itself first; place again once it stops. */
        TURN_FIRST,
        /** Too far off, and it can't be turned there now: refused. */
        REFUSE
    }

    /**
     * @param offDegrees    how far it faces from the nearest quarter turn
     * @param steered       steered from a captain's wheel
     * @param canTurnItself steered and able to move now (EntityMovingPlatform.canTurnItself)
     * @param wheelFree     nobody holds its wheel (the helmsman turns it otherwise)
     */
    public static Plan plan(double offDegrees, double snap, boolean steered, boolean canTurnItself, boolean wheelFree) {
        if (Math.abs(offDegrees) <= snap) return Plan.PLACE;
        if (steered && !canTurnItself) return Plan.PLACE;
        if (steered && wheelFree) return Plan.TURN_FIRST;
        return Plan.REFUSE;
    }
}

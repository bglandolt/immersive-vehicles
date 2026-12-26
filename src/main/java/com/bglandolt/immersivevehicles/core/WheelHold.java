package com.bglandolt.immersivevehicles.core;

/**
 * Whether the player at a captain's wheel is still at it, judged on the ship as that player saw it.
 * A client is a few ticks behind the server (its poses are played back late and its movement takes
 * time to arrive), so on a moving ship the server's copy of the player trails the server's copy of
 * the ship: below the floor of a rising airship, behind the wheel of a fast one. Measured against
 * the ship where it is now, an honest helmsman looked as if they had left, and lost the wheel about
 * a second into every climb. The rider check already knows where they stand ({@link RiderCheck}
 * pairs their reports with the pose they saw), so that place is used when it is fresh.
 */
public final class WheelHold {
    private WheelHold() {}

    /** Let go when the helmsman's feet are further than this from the wheel (knocked away). */
    public static final double REACH = 3.0;

    /** The helmsman's feet, structure-local: the checked place if it is fresh, else against the ship as it is now. */
    public static Vec3 feet(RiderCheck.State state, long now, Pose pose, Vec3 feetWorld) {
        Vec3 checked = state == null ? null : RiderCheck.relay(state, now);
        return checked != null ? checked : pose.local(feetWorld);
    }

    public static boolean inReach(Vec3 feet, int wheelX, int wheelY, int wheelZ) {
        double dx = feet.x - (wheelX + 0.5), dz = feet.z - (wheelZ + 0.5);
        return dx * dx + dz * dz <= REACH * REACH && Math.abs(feet.y - wheelY) <= REACH;
    }

    /** Standing on the structure, or at most two blocks above it. */
    public static boolean aboard(DeckGeometry deck, Vec3 feet, double width, double height) {
        return CarrySolver.isOnOrAbove(deck, Vec3.ZERO, PlayerDeckCheck.body(feet, width, height), 2.0);
    }
}

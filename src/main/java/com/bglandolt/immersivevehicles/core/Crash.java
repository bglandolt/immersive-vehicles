package com.bglandolt.immersivevehicles.core;

/**
 * An airship flown into the ground (stage 7b). Only the hull meeting terrain counts; gentle
 * landings, below {@code crashSpeed}, just stop it. Above it, an explosion goes off where it hit,
 * vanilla's own (so it behaves exactly like TNT), its strength growing with the hull's speed where
 * it hit ({@link #hitSpeed}): from a small pop just over the crash speed up to TNT's 4 at top speed.
 */
public final class Crash {
    private Crash() {}

    /** TNT's explosion strength. */
    public static final float TNT = 4.0F;
    /** The smallest crash's explosion. */
    public static final float SMALLEST = 1.0F;

    /** Whether hitting at {@code speed} (blocks a tick) is a crash. */
    public static boolean isCrash(double speed, double crashSpeed) {
        return speed >= crashSpeed;
    }

    /**
     * How fast the hull was going where it met {@code hit} (blocks a tick): the step's own speed at
     * the middle of what it hit, turning included. A turning ship's far corner moves fastest, so
     * a corner striking a cliff is hard, while the same turn grazing something near the middle is
     * a slow touch.
     */
    public static double hitSpeed(Pose from, Pose to, Box hit) {
        Vec3 c = new Vec3((hit.minX + hit.maxX) / 2, (hit.minY + hit.maxY) / 2, (hit.minZ + hit.maxZ) / 2);
        return PoseCarry.velocityAt(from, to, c).length();
    }

    /** The explosion's strength for a crash at {@code speed}. */
    public static float strength(double speed, double crashSpeed, double topSpeed) {
        if (topSpeed <= crashSpeed) return TNT;
        double f = (speed - crashSpeed) / (topSpeed - crashSpeed);
        f = Math.max(0, Math.min(1, f));
        return (float) (SMALLEST + (TNT - SMALLEST) * f);
    }
}

package com.bglandolt.immersivevehicles.core;

/**
 * How a boat sways on the water and an airship in the air (stages 6 and 7): heave (up and down),
 * pitch and roll, from a formula of world time and where the structure is. Every client works it
 * out for itself, with no packets, the same trick the path structures use; two boats side by side
 * sway out of step.
 *
 * The sway is drawn, not collided with: a deck's walkable floor stays level and where it is, so
 * nobody slides, sinks or rubberbands, and the angles stay gentle (at most {@link #MAX_ANGLE}
 * degrees in a thunderstorm), where standing on a level floor under a deck that looks tilted is
 * hard to notice. People standing on it are drawn lifted with it ({@link #lift}). There is no wave
 * shader (decided Dec 17): visible waves are left to players' own shaders.
 */
public final class Waves {
    private Waves() {}

    /** Largest pitch or roll, degrees, in a thunderstorm. */
    public static final double MAX_ANGLE = 7.0;

    public static final class Sway {
        public final double heave, pitch, roll;

        Sway(double heave, double pitch, double roll) {
            this.heave = heave;
            this.pitch = pitch;
            this.roll = roll;
        }
    }

    public static final Sway NONE = new Sway(0, 0, 0);

    /** {@code s} made {@code k} times as big (the config's swayScale); 0 gives {@link #NONE}. */
    public static Sway scaled(Sway s, double k) {
        if (k <= 0) return NONE;
        if (k == 1) return s;
        return new Sway(s.heave * k, s.pitch * k, s.roll * k);
    }

    /**
     * @param time    world time in ticks, with the partial tick for drawing
     * @param x       where the structure is (its pivot), so neighbours sway apart
     * @param weather 0 clear, up to 1 for rain, up to 2 for a thunderstorm
     * @param air     an airship: a slower, smaller sway
     */
    public static Sway at(double time, double x, double z, double weather, boolean air) {
        double w = Math.max(0, Math.min(2, weather));
        double size = 1 + w; // rain doubles it, thunder triples it
        double slow = air ? 1.6 : 1.0;
        double scale = air ? 0.5 : 1.0;
        double phase = StrictMath.sin(x * 0.071) * 3.1 + StrictMath.cos(z * 0.053) * 2.3;
        double t = time / slow;
        double heave = scale * 0.05 * size * (StrictMath.sin(t * 0.075 + phase) + 0.4 * StrictMath.sin(t * 0.131 + phase * 1.7));
        double pitch = scale * (MAX_ANGLE / 3 / 1.4) * size * (StrictMath.sin(t * 0.061 + phase * 0.6) + 0.4 * StrictMath.sin(t * 0.113 + 1.1));
        double roll = scale * (MAX_ANGLE / 3 / 1.4) * size * (StrictMath.sin(t * 0.047 + phase * 1.3 + 2.0) + 0.4 * StrictMath.sin(t * 0.097 + 0.4));
        return new Sway(heave, pitch, roll);
    }

    /**
     * How far up a point on the deck is drawn by the sway: deck-local offsets (dx, h, dz) from the
     * point the deck sways about. The same turns the drawing makes, in its order: roll about the
     * deck's z axis, then pitch about its x axis, then heave.
     */
    public static double lift(Sway s, double dx, double h, double dz) {
        double a = StrictMath.toRadians(s.pitch), b = StrictMath.toRadians(s.roll);
        double y1 = dx * StrictMath.sin(b) + h * StrictMath.cos(b);
        double y2 = y1 * StrictMath.cos(a) - dz * StrictMath.sin(a);
        return s.heave + y2 - h;
    }
}

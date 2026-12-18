package com.bglandolt.immersivevehicles.core;

/**
 * Stage 1 motion: back and forth along a straight line at constant speed, with a pause at each end.
 * Position is a pure function of the tick count, so server and client compute the same position
 * from the same tick and only the tick needs syncing (no position packets, no interpolation lag).
 */
public final class PingPongPath {
    public final Vec3 start;
    public final Vec3 direction; // unit vector
    public final double distance; // blocks
    public final double speed; // blocks per tick
    public final int pauseTicks;

    public PingPongPath(Vec3 start, Vec3 direction, double distance, double speed, int pauseTicks) {
        if (speed <= 0) throw new IllegalArgumentException("speed must be > 0");
        if (distance < 0) throw new IllegalArgumentException("distance must be >= 0");
        this.start = start;
        this.direction = direction.normalize();
        this.distance = distance;
        this.speed = speed;
        this.pauseTicks = Math.max(0, pauseTicks);
    }

    public double legTicks() { return distance / speed; }

    public double cycleTicks() { return 2.0 * (legTicks() + pauseTicks); }

    /** How far along the line (0..distance) the structure is at {@code tick}. */
    public double travelled(long tick) {
        double cycle = cycleTicks();
        if (cycle <= 0) return 0;
        double phase = ((tick % cycle) + cycle) % cycle; // tick is converted to double; exact below 2^53
        double leg = legTicks();
        double s;
        if (phase < pauseTicks) {
            s = 0;
        } else if (phase < pauseTicks + leg) {
            s = (phase - pauseTicks) * speed;
        } else if (phase < 2 * pauseTicks + leg) {
            s = distance;
        } else {
            s = distance - (phase - 2 * pauseTicks - leg) * speed;
        }
        return Math.max(0, Math.min(distance, s));
    }

    public Vec3 positionAt(long tick) {
        return start.add(direction.scale(travelled(tick)));
    }

    /**
     * A tick at which the structure is where it is at {@code tick} but heading the other way, for
     * turning back when something blocks it. On a leg the phase is mirrored; in a pause (or on a
     * path of length 0) the tick is returned as it is. The result is rounded to whole ticks, so it
     * can be up to half a tick's travel off: the caller moves on from where the structure is, it
     * doesn't jump.
     */
    public long reverseTick(long tick) {
        double cycle = cycleTicks();
        double leg = legTicks();
        if (cycle <= 0 || leg <= 0) return tick;
        double phase = ((tick % cycle) + cycle) % cycle;
        boolean forward = phase >= pauseTicks && phase < pauseTicks + leg;
        boolean backward = phase >= 2 * pauseTicks + leg;
        if (!forward && !backward) return tick;
        // Forward phase p maps to 3P + 2L - p on the way back, and the reverse: the same formula.
        long out = Math.round(tick + (3.0 * pauseTicks + 2 * leg - 2 * phase));
        return Math.max(0, out);
    }
}

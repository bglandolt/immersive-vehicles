package com.bglandolt.immersivevehicles.core;

/**
 * A steered structure's motion (stage 5): the captain's wheel's keys in, the next pose out. Server
 * only: clients are sent the poses ({@link PoseHistory}), never this, so nobody predicts a ship
 * wrongly. Pure maths, StrictMath through {@link Pose}, no Minecraft classes.
 *
 * It feels like a vanilla boat (the design's default): hold forward to speed up to the top speed;
 * back brakes, then reverses at a third of it; with no key, drag slows it to a stop. Left and right
 * turn it, up to the turn rate its size allows ({@link Pose#maxTurnRate}), easing in and out. An
 * airship (stage 7) also rises and sinks; anything else keeps its height.
 *
 * Input older than {@link #INPUT_TIMEOUT} ticks counts as no keys, so a lagging or vanished
 * helmsman never leaves a ship under full helm.
 */
public final class HelmMotion {
    public static final int FORWARD = 1, BACK = 2, LEFT = 4, RIGHT = 8, UP = 16, DOWN = 32;
    /** Ticks after which the helmsman's last keys no longer count. */
    public static final int INPUT_TIMEOUT = 10;

    /** How a structure handles; from the config and its size. */
    public static final class Params {
        /** Blocks a tick. */
        public final double topSpeed;
        /** Blocks a tick, gained each tick while forward is held. */
        public final double accel;
        /** Share of the speed lost each tick with no key. */
        public final double drag;
        /** Degrees a tick, at most; already capped by size. */
        public final double maxTurn;
        /** Rises and sinks (an airship); blocks a tick at most. 0 for a boat. */
        public final double climb;

        public Params(double topSpeed, double accel, double drag, double maxTurn, double climb) {
            this.topSpeed = topSpeed;
            this.accel = accel;
            this.drag = drag;
            this.maxTurn = maxTurn;
            this.climb = climb;
        }
    }

    /** Blocks a tick along the bow; negative is astern. */
    public double speed;
    /** Degrees a tick; positive turns right (Minecraft's yaw grows to the right). */
    public double turnRate;
    /** Blocks a tick up (airships only). */
    public double climbRate;
    /** A heading the structure turns to by itself while nobody holds the wheel (placing it square), or NaN. */
    public double autoYaw = Double.NaN;

    public void stop() {
        speed = 0;
        turnRate = 0;
        climbRate = 0;
    }

    public boolean isStill() { return speed == 0 && turnRate == 0 && climbRate == 0; }

    /**
     * Updates speed, turn and climb for one tick of {@code keys} and returns where the structure
     * would go: the turn first, then the move along the turned bow. Call {@link #stop} if that step
     * turns out to be blocked.
     *
     * @param bow the way forward, deck-local, horizontal unit vector (the held wheel's facing)
     */
    public Pose step(Pose pose, int keys, Params k, Vec3 bow) {
        // Speed.
        if ((keys & FORWARD) != 0 && (keys & BACK) == 0) {
            speed = speed < 0 ? Math.min(0, speed + 2 * k.accel) : Math.min(k.topSpeed, speed + k.accel);
        } else if ((keys & BACK) != 0 && (keys & FORWARD) == 0) {
            speed = speed > 0 ? Math.max(0, speed - 2 * k.accel) : Math.max(-k.topSpeed / 3, speed - k.accel);
        } else {
            speed *= 1 - k.drag;
            if (Math.abs(speed) < 1.0E-3) speed = 0;
        }
        // Turn, easing toward what the keys ask; with nobody steering, toward a set heading if any.
        boolean auto = keys == 0 && !Double.isNaN(autoYaw);
        if (auto) {
            double left = Pose.yawDelta(pose.yaw, autoYaw);
            if (Math.abs(left) <= k.maxTurn) {
                double target = autoYaw;
                autoYaw = Double.NaN;
                turnRate = 0;
                Pose there = pose.withYaw(target);
                return speed == 0 ? there : there.withOrigin(there.origin.add(alongBow(there, bow, speed)));
            }
            turnRate = Math.signum(left) * k.maxTurn;
        } else {
            if (keys != 0) autoYaw = Double.NaN; // the helmsman takes over
            double want = 0;
            if ((keys & LEFT) != 0 && (keys & RIGHT) == 0) want = -k.maxTurn;
            else if ((keys & RIGHT) != 0 && (keys & LEFT) == 0) want = k.maxTurn;
            double ease = Math.max(k.maxTurn / 8, 0.05);
            turnRate += Math.max(-ease, Math.min(ease, want - turnRate));
            if (want == 0 && Math.abs(turnRate) < 1.0E-3) turnRate = 0;
        }
        // Climb.
        if (k.climb > 0) {
            double c = 0;
            if ((keys & UP) != 0 && (keys & DOWN) == 0) c = k.climb;
            else if ((keys & DOWN) != 0 && (keys & UP) == 0) c = -k.climb;
            double ease = k.climb / 10;
            climbRate += Math.max(-ease, Math.min(ease, c - climbRate));
            if (c == 0 && Math.abs(climbRate) < 1.0E-3) climbRate = 0;
        } else {
            climbRate = 0;
        }
        if (isStill()) return pose;
        Pose turned = turnRate == 0 ? pose : pose.withYaw(pose.yaw + turnRate);
        Vec3 o = turned.origin.add(alongBow(turned, bow, speed)).add(new Vec3(0, climbRate, 0));
        return turned.withOrigin(o);
    }

    private static Vec3 alongBow(Pose p, Vec3 bow, double speed) {
        Vec3 dir = p.worldVec(bow);
        return new Vec3(dir.x * speed, 0, dir.z * speed);
    }

    /** The world-space speed of the structure's fastest point (its far corner), for a crash's strength. */
    public double pointSpeed(double radius) {
        double turn = StrictMath.toRadians(Math.abs(turnRate)) * radius;
        return Math.sqrt((Math.abs(speed) + turn) * (Math.abs(speed) + turn) + climbRate * climbRate);
    }
}

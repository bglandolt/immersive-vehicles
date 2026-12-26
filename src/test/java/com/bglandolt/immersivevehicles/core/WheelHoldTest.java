package com.bglandolt.immersivevehicles.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * The player at an airship's wheel keeps it while it climbs and flies at full speed, however far
 * behind the server their game runs; one who really leaves loses it.
 */
public class WheelHoldTest {
    private static final double W = 0.6, H = 1.8;
    private static final int[] WHEEL = {4, 1, 7};
    private static final Vec3 AT_WHEEL = new Vec3(4.5, 1, 6.4);
    private final DeckGeometry g = DeckGeometry.flatFloor(9, 13);
    private final PoseHistory poses = new PoseHistory();
    private long tick;
    private final RiderCheck.Deck deck = new RiderCheck.Deck() {
        @Override public DeckGeometry geometry() { return g; }
        @Override public Vec3 originAt(long t) { return poseAt(t).origin; }
        @Override public Pose poseAt(long t) { return poses.at(t); }
        @Override public long pathTick() { return tick; }
        @Override public double speed() { return 0.3; }
    };

    /** The ticks in 200 that the helmsman counted as at the wheel and aboard, seen {@code lag} ticks late. */
    private int heldTicks(int lag, Vec3 speed) {
        RiderCheck.State s = new RiderCheck.State(0);
        Pose pose = new Pose(new Vec3(100, 80, 100), 0, Pose.pivotFor(9, 13));
        int held = 0;
        for (tick = 0; tick < 200; tick++) {
            poses.put(tick, pose);
            long seen = Math.max(0, tick - lag);
            Vec3 world = poses.at(seen).world(AT_WHEEL); // where the server has the player
            RiderCheck.report(deck, s, tick, (int) seen, AT_WHEEL.x, AT_WHEEL.y, AT_WHEEL.z, world);
            RiderCheck.check(deck, s, tick, world, W, H, lag);
            Vec3 feet = WheelHold.feet(s, tick, pose, world);
            if (WheelHold.inReach(feet, WHEEL[0], WHEEL[1], WHEEL[2]) && WheelHold.aboard(g, feet, W, H)) held++;
            pose = pose.withOrigin(pose.origin.add(speed));
        }
        return held;
    }

    @Test
    public void climbingAndFlyingFastKeepTheWheel() {
        for (int lag : new int[]{0, 2, 4, 8, 12}) {
            assertEquals("climbing, lag " + lag, 200, heldTicks(lag, new Vec3(0, 0.08, 0)));
            assertEquals("flying, lag " + lag, 200, heldTicks(lag, new Vec3(0, 0, 0.25)));
            assertEquals("both, lag " + lag, 200, heldTicks(lag, new Vec3(0.25, 0.08, 0)));
        }
    }

    @Test
    public void againstTheShipAsItIsNowTheyLookGone() {
        // What the check used to do: this is why it has to ask the rider check first.
        Pose seen = Pose.at(Vec3.ZERO), now = Pose.at(new Vec3(0, 4 * 0.08, 0));
        assertFalse(WheelHold.aboard(g, WheelHold.feet(null, 0, now, seen.world(AT_WHEEL)), W, H));
    }

    @Test
    public void leavingLosesIt() {
        assertFalse(WheelHold.inReach(new Vec3(4.5, 1, 3), WHEEL[0], WHEEL[1], WHEEL[2]));
        assertFalse(WheelHold.aboard(g, new Vec3(4.5, 1, 20), W, H));
        assertTrue(WheelHold.inReach(AT_WHEEL, WHEEL[0], WHEEL[1], WHEEL[2]));
        // No fresh report (they went overboard and stopped sending): the server's own copy decides.
        RiderCheck.State s = new RiderCheck.State(0);
        s.lastChecked = AT_WHEEL;
        s.lastCheckedTime = 0;
        Vec3 sea = new Vec3(4.5, -3, 30);
        assertEquals(sea.z, WheelHold.feet(s, RiderCheck.RELAY_MAX_AGE + 1, Pose.at(Vec3.ZERO), sea).z, 0);
    }
}

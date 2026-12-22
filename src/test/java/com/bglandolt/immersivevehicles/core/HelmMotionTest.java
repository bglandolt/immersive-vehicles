package com.bglandolt.immersivevehicles.core;

import org.junit.Test;

import static org.junit.Assert.*;

/** Stage 5: the helm's feel, and the pose history the rider check reads. */
public class HelmMotionTest {
    private static final HelmMotion.Params BOAT = new HelmMotion.Params(0.15, 0.005, 0.03, 2.0, 0);
    private static final HelmMotion.Params AIRSHIP = new HelmMotion.Params(0.25, 0.006, 0.03, 2.0, 0.08);
    private static final Vec3 BOW_SOUTH = new Vec3(0, 0, 1);

    @Test
    public void forwardSpeedsUpToTheTopAndDragStopsIt() {
        HelmMotion m = new HelmMotion();
        Pose p = new Pose(new Vec3(0, 62, 0), 0, new Vec3(3, 0, 5));
        for (int t = 0; t < 200; t++) p = m.step(p, HelmMotion.FORWARD, BOAT, BOW_SOUTH);
        assertEquals(0.15, m.speed, 1e-12);
        assertTrue(p.origin.z > 20); // went south, the wheel's way
        assertEquals(0, p.origin.x, 1e-9);
        assertEquals(62, p.origin.y, 0); // a boat keeps its height
        for (int t = 0; t < 400; t++) p = m.step(p, 0, BOAT, BOW_SOUTH);
        assertEquals(0, m.speed, 0);
        assertTrue(m.isStill());
    }

    @Test
    public void backBrakesThenReversesAtAThird() {
        HelmMotion m = new HelmMotion();
        m.speed = 0.15;
        Pose p = Pose.at(Vec3.ZERO);
        for (int t = 0; t < 400; t++) p = m.step(p, HelmMotion.BACK, BOAT, BOW_SOUTH);
        assertEquals(-0.05, m.speed, 1e-12);
    }

    @Test
    public void turningIsCappedAndBowFollowsTheTurn() {
        HelmMotion m = new HelmMotion();
        Pose p = new Pose(Vec3.ZERO, 0, new Vec3(3, 0, 5));
        for (int t = 0; t < 90; t++) {
            Pose n = m.step(p, HelmMotion.FORWARD | HelmMotion.RIGHT, BOAT, BOW_SOUTH);
            assertTrue(Math.abs(Pose.yawDelta(p.yaw, n.yaw)) <= BOAT.maxTurn + 1e-12);
            p = n;
        }
        assertTrue(p.yaw > 100);
        // Facing yaw 90 (west in Minecraft), forward goes toward -X.
        HelmMotion w = new HelmMotion();
        w.speed = 0.1;
        Pose west = new Pose(Vec3.ZERO, 90, new Vec3(3, 0, 5));
        Pose n = w.step(west, HelmMotion.FORWARD, BOAT, BOW_SOUTH);
        assertTrue(n.origin.x < 0);
        assertEquals(0, n.origin.z, 1e-12);
    }

    @Test
    public void airshipClimbsAndHolds() {
        HelmMotion m = new HelmMotion();
        Pose p = Pose.at(new Vec3(0, 100, 0));
        for (int t = 0; t < 100; t++) p = m.step(p, HelmMotion.UP, AIRSHIP, BOW_SOUTH);
        double high = p.origin.y;
        assertTrue(high > 105);
        for (int t = 0; t < 100; t++) p = m.step(p, 0, AIRSHIP, BOW_SOUTH);
        assertEquals(0, m.climbRate, 0);
        assertTrue(p.origin.y - high < 1); // eases to a hold
        Pose q = p;
        for (int t = 0; t < 50; t++) q = m.step(q, 0, AIRSHIP, BOW_SOUTH);
        assertEquals(p.origin.y, q.origin.y, 0);
    }

    @Test
    public void autoTurnLandsExactlyOnTheHeading() {
        HelmMotion m = new HelmMotion();
        Pose p = new Pose(Vec3.ZERO, 37.3, new Vec3(3, 0, 5));
        m.autoYaw = 0;
        for (int t = 0; t < 100 && !Double.isNaN(m.autoYaw); t++) p = m.step(p, 0, BOAT, BOW_SOUTH);
        assertTrue(Double.isNaN(m.autoYaw));
        assertEquals(0.0, p.yaw, 0);
        assertTrue(p.isUnturned());
        // A key press takes over from the auto turn.
        m.autoYaw = 90;
        m.step(p, HelmMotion.LEFT, BOAT, BOW_SOUTH);
        assertTrue(Double.isNaN(m.autoYaw));
    }

    @Test
    public void historyAnswersByTick() {
        PoseHistory h = new PoseHistory();
        for (long t = 100; t < 300; t += 5) h.put(t, Pose.at(new Vec3(t, 0, 0)));
        assertEquals(295, h.newestTick());
        assertEquals(290, h.exact(290).origin.x, 0);
        assertNull(h.exact(291));
        assertEquals(290, h.at(293).origin.x, 0); // the last one before
        assertNotNull(h.at(0)); // older than anything held: the oldest held
        PoseHistory every = new PoseHistory();
        for (long t = 0; t < 200; t++) every.put(t, Pose.at(new Vec3(t, 0, 0)));
        assertNull(every.exact(100)); // pushed out of the ring
        assertEquals(199 - PoseHistory.SIZE + 1, every.at(0).origin.x, 0);
    }

    @Test
    public void pointSpeedCountsTheTurn() {
        HelmMotion m = new HelmMotion();
        m.speed = 0.1;
        m.turnRate = 2;
        assertEquals(0.1 + Math.toRadians(2) * 10, m.pointSpeed(10), 1e-9);
    }
}

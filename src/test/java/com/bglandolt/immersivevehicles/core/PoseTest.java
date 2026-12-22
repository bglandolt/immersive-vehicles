package com.bglandolt.immersivevehicles.core;

import org.junit.Test;

import java.util.Random;

import static org.junit.Assert.*;

/** Stage 4: the pose's maths. */
public class PoseTest {
    private static final Vec3 PIVOT = new Vec3(3.5, 0, 2.5);

    @Test
    public void unturnedIsExactlyTheOldOffset() {
        Random rnd = new Random(1);
        for (int i = 0; i < 1000; i++) {
            Vec3 o = new Vec3(rnd.nextDouble() * 6e7 - 3e7, rnd.nextDouble() * 256, rnd.nextDouble() * 6e7 - 3e7);
            Vec3 p = new Vec3(rnd.nextDouble() * 32, rnd.nextDouble() * 32, rnd.nextDouble() * 32);
            Pose pose = new Pose(o, 0, PIVOT);
            Vec3 w = pose.world(p);
            Vec3 old = o.add(p);
            assertEquals(old.x, w.x, 0);
            assertEquals(old.y, w.y, 0);
            assertEquals(old.z, w.z, 0);
            Box b = new Box(p.x, p.y, p.z, p.x + 0.6, p.y + 1.8, p.z + 0.6);
            Box wb = pose.worldBody(b), ob = b.offset(o.x, o.y, o.z);
            assertEquals(ob.minX, wb.minX, 0);
            assertEquals(ob.maxZ, wb.maxZ, 0);
            assertTrue(new Pose(o, 360, PIVOT).isUnturned());
        }
    }

    @Test
    public void roundTripsAtAnyAngle() {
        Random rnd = new Random(2);
        for (int i = 0; i < 5000; i++) {
            Pose pose = new Pose(new Vec3(rnd.nextDouble() * 2e7, 64, -rnd.nextDouble() * 2e7), rnd.nextDouble() * 720 - 360, PIVOT);
            Vec3 p = new Vec3(rnd.nextDouble() * 32, rnd.nextDouble() * 32, rnd.nextDouble() * 32);
            Vec3 back = pose.local(pose.world(p));
            assertEquals(p.x, back.x, 1e-6);
            assertEquals(p.y, back.y, 1e-9);
            assertEquals(p.z, back.z, 1e-6);
            Vec3 v = new Vec3(rnd.nextDouble() - 0.5, rnd.nextDouble(), rnd.nextDouble() - 0.5);
            Vec3 vb = pose.localVec(pose.worldVec(v));
            assertEquals(v.x, vb.x, 1e-12);
            assertEquals(v.z, vb.z, 1e-12);
        }
    }

    @Test
    public void quarterTurnsAreExact() {
        Vec3 o = new Vec3(100, 64, -200);
        for (int k = 0; k < 8; k++) {
            Pose pose = new Pose(o, 90 * k, PIVOT);
            assertTrue(pose.isSquare());
            assertEquals(k % 4, pose.quarter);
            Box b = pose.worldBounds(new Box(1, 0, 2, 2, 1, 3));
            // A whole block stays a whole block, on whole-block-aligned corners offset by the pivot's halves.
            assertEquals(1.0, b.maxX - b.minX, 0);
            assertEquals(1.0, b.maxZ - b.minZ, 0);
            assertEquals(b.minX, Math.floor(b.minX * 2) / 2, 0);
        }
        assertFalse(new Pose(o, 45, PIVOT).isSquare());
    }

    @Test
    public void turnMatchesMinecraftFacing() {
        // Minecraft's facing for yaw f is (-sin f, cos f); turning the deck by d must turn it to f + d.
        Random rnd = new Random(3);
        for (int i = 0; i < 1000; i++) {
            double f = rnd.nextDouble() * 360, d = rnd.nextDouble() * 360 - 180;
            Pose pose = new Pose(Vec3.ZERO, d, PIVOT);
            double fr = Math.toRadians(f), gr = Math.toRadians(f + d);
            Vec3 turned = pose.worldVec(new Vec3(-Math.sin(fr), 0, Math.cos(fr)));
            assertEquals(-Math.sin(gr), turned.x, 1e-9);
            assertEquals(Math.cos(gr), turned.z, 1e-9);
        }
    }

    @Test
    public void pivotStaysPutWhileTurning() {
        Vec3 o = new Vec3(10, 70, 10);
        for (double yaw = 0; yaw < 360; yaw += 7.3) {
            Vec3 w = new Pose(o, yaw, PIVOT).world(PIVOT);
            assertEquals(13.5, w.x, 1e-9);
            assertEquals(12.5, w.z, 1e-9);
        }
    }

    @Test
    public void yawDeltaWraps() {
        assertEquals(10, Pose.yawDelta(355, 5), 1e-9);
        assertEquals(-10, Pose.yawDelta(5, 355), 1e-9);
        assertEquals(180, Pose.yawDelta(0, 180), 1e-9);
        assertEquals(0, Pose.yawDelta(720, 0), 1e-9);
    }

    @Test
    public void turnRateKeepsTheFarCornerUnderAStep() {
        Box hull = new Box(0, 0, 0, 32, 4, 32);
        Vec3 pivot = Pose.pivotFor(32, 32);
        double r = Pose.radius(hull, pivot);
        double rate = Pose.maxTurnRate(r);
        Pose a = new Pose(Vec3.ZERO, 0, pivot), b = new Pose(Vec3.ZERO, rate, pivot);
        Vec3 corner = new Vec3(32, 0, 32);
        assertTrue(b.world(corner).sub(a.world(corner)).length() <= Pose.MAX_EDGE_STEP + 1e-9);
        assertTrue(rate > 1.0); // still a usable turn for the largest default structure
    }
}

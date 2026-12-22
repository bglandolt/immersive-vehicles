package com.bglandolt.immersivevehicles.core;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/** Stage 7b: what counts as a crash, how big it is, and where it goes off. */
public class CrashTest {
    @Test
    public void gentleLandingsAreSafeAndFastOnesGrowToTnt() {
        assertFalse(Crash.isCrash(0.05, 0.12));
        assertTrue(Crash.isCrash(0.12, 0.12));
        assertEquals(1.0F, Crash.strength(0.12, 0.12, 0.25), 1e-6);
        assertEquals(4.0F, Crash.strength(0.25, 0.12, 0.25), 1e-6);
        assertEquals(4.0F, Crash.strength(9, 0.12, 0.25), 1e-6);
        float mid = Crash.strength(0.185, 0.12, 0.25);
        assertTrue(mid > 2 && mid < 3);
    }

    @Test
    public void onlyTheHullMeetingTerrainIsACrash() {
        DeckGeometry ship = DeckGeometry.flatFloor(5, 9);
        TurnedTerrainTest.Boxes ground = new TurnedTerrainTest.Boxes();
        ground.add(new Box(0, 60, 11.2, 5, 61, 12.2)); // a ridge just ahead of the bow
        Pose from = Pose.at(new Vec3(0, 60, 2)), to = Pose.at(new Vec3(0, 60, 2.3));
        Box[] hit = new Box[2];
        assertEquals(TerrainCollision.Result.BLOCKED, TerrainCollision.checkPose(ship, from, to, Collections.emptyList(),
                Collections.emptyList(), ground, true, hit));
        assertNotNull(hit[0]);
        assertNull("the hull hit terrain", hit[1]);
        assertEquals(11.2, hit[0].minZ, 0);

        // A rider's head brushing a branch blocks the move but is no crash.
        TurnedTerrainTest.Boxes branch = new TurnedTerrainTest.Boxes();
        branch.add(new Box(2, 62.5, 6.85, 3, 63.5, 7.85));
        List<Box> riders = new ArrayList<>();
        riders.add(new Box(2.2, 61, 6.0, 2.8, 62.8, 6.6));
        Box[] hit2 = new Box[2];
        assertEquals(TerrainCollision.Result.BLOCKED, TerrainCollision.checkPose(ship, Pose.at(new Vec3(0, 60, 0)),
                Pose.at(new Vec3(0, 60, 0.3)), riders, Collections.emptyList(), branch, true, hit2));
        assertNotNull(hit2[1]);
    }

    @Test
    public void theCrashSpeedIsTheHullsSpeedWhereItHit() {
        // A 32 by 32 airship turning 2 degrees a tick about its middle, not moving forward.
        Vec3 pivot = Pose.pivotFor(32, 32);
        Pose from = new Pose(new Vec3(0, 100, 0), 0, pivot), to = new Pose(new Vec3(0, 100, 0), 2, pivot);
        // Its far corner strikes a cliff: about 0.79 blocks a tick, a hard crash.
        Box corner = new Box(32, 100, 32, 33, 101, 33);
        assertTrue(Crash.hitSpeed(from, to, corner) > 0.7);
        assertTrue(Crash.isCrash(Crash.hitSpeed(from, to, corner), 0.12));
        // The same turn grazing a treetop under its middle: a slow touch, no crash.
        Box middle = new Box(16, 99, 16, 17, 100, 17);
        assertTrue(Crash.hitSpeed(from, to, middle) < 0.05);
        assertFalse(Crash.isCrash(Crash.hitSpeed(from, to, middle), 0.12));
        // Flying straight, every point moves at the ship's speed.
        Pose a = Pose.at(new Vec3(0, 100, 0)), b = Pose.at(new Vec3(0, 100, 0.2));
        assertEquals(0.2, Crash.hitSpeed(a, b, corner), 1e-9);
        assertEquals(0.2, Crash.hitSpeed(a, b, middle), 1e-9);
    }
}

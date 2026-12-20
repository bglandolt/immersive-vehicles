package com.bglandolt.immersivevehicles.core;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.Assert.*;

/** Stage 4: hitting terrain and other structures while turning ({@link TerrainCollision#checkPose}). */
public class TurnedTerrainTest {

    /** Terrain made of given boxes, by block cell; everything loaded. */
    static final class Boxes implements TerrainCollision.Terrain {
        final Map<Long, List<Box>> cells = new HashMap<>();

        void add(Box b) {
            for (int x = (int) Math.floor(b.minX); x < Math.ceil(b.maxX); x++)
                for (int y = (int) Math.floor(b.minY); y < Math.ceil(b.maxY); y++)
                    for (int z = (int) Math.floor(b.minZ); z < Math.ceil(b.maxZ); z++)
                        cells.computeIfAbsent(key(x, y, z), k -> new ArrayList<>()).add(b);
        }

        static long key(int x, int y, int z) { return ((long) x & 0xFFFFF) << 40 | ((long) y & 0xFFFFF) << 20 | ((long) z & 0xFFFFF); }

        @Override public boolean isLoaded(int x, int z) { return true; }

        @Override public void addBoxes(int x, int y, int z, Box query, List<Box> out) {
            List<Box> l = cells.get(key(x, y, z));
            if (l != null) for (Box b : l) if (b.intersects(query) && !out.contains(b)) out.add(b);
        }
    }

    @Test
    public void turnedBoxTestMatchesSampling() {
        Random rnd = new Random(7);
        int agree = 0;
        for (int i = 0; i < 4000; i++) {
            Box local = new Box(0, 0, 0, 0.2 + rnd.nextDouble() * 2, 1, 0.2 + rnd.nextDouble() * 2);
            Pose pose = new Pose(new Vec3(rnd.nextDouble() * 4 - 2, 0, rnd.nextDouble() * 4 - 2), rnd.nextDouble() * 360,
                    new Vec3(rnd.nextDouble(), 0, rnd.nextDouble()));
            double ax = rnd.nextDouble() * 4 - 2, az = rnd.nextDouble() * 4 - 2;
            Box world = new Box(ax, 0.5, az, ax + 0.1 + rnd.nextDouble(), 2, az + 0.1 + rnd.nextDouble());
            boolean sat = TerrainCollision.Flat.of(local, pose).overlaps(TerrainCollision.Flat.of(world));
            // Sample the turned box finely; a point well inside the world box means they overlap.
            boolean deep = false, any = false;
            for (int a = 0; a <= 80; a++) for (int b = 0; b <= 80; b++) {
                Vec3 p = pose.world(new Vec3(local.minX + (local.maxX - local.minX) * a / 80.0, 0,
                        local.minZ + (local.maxZ - local.minZ) * b / 80.0));
                if (p.x > world.minX && p.x < world.maxX && p.z > world.minZ && p.z < world.maxZ) any = true;
                if (p.x > world.minX + 0.03 && p.x < world.maxX - 0.03 && p.z > world.minZ + 0.03 && p.z < world.maxZ - 0.03) deep = true;
            }
            if (deep) assertTrue("missed an overlap, case " + i, sat);
            if (sat == any) agree++;
        }
        assertTrue("agreement " + agree, agree > 3900); // the rest are corner touches finer than the sampling
    }

    @Test
    public void unturnedGivesTheSameAnswerAsBefore() {
        Random rnd = new Random(11);
        for (int i = 0; i < 1500; i++) {
            List<Box> boxes = new ArrayList<>();
            for (int k = 0; k < 12; k++) {
                int x = rnd.nextInt(5), y = rnd.nextInt(3), z = rnd.nextInt(5);
                boxes.add(rnd.nextBoolean() ? new Box(x, y, z, x + 1, y + 1, z + 1) : new Box(x, y, z, x + 1, y + 0.5, z + 1));
            }
            DeckGeometry deck = new DeckGeometry(boxes);
            Boxes terrain = new Boxes();
            for (int k = 0; k < 20; k++) {
                int x = rnd.nextInt(9) - 2, y = rnd.nextInt(5) - 1, z = rnd.nextInt(9) - 2;
                terrain.add(rnd.nextBoolean() ? new Box(x, y, z, x + 1, y + 1, z + 1) : new Box(x + 0.375, y, z + 0.375, x + 0.625, y + 1.5, z + 0.625));
            }
            Vec3 from = new Vec3(rnd.nextDouble() * 0.5, rnd.nextDouble() * 0.5, rnd.nextDouble() * 0.5);
            Vec3 to = from.add(new Vec3(rnd.nextDouble() * 0.6 - 0.3, rnd.nextDouble() * 0.6 - 0.3, rnd.nextDouble() * 0.6 - 0.3));
            List<Box> riders = Collections.singletonList(new Box(from.x + 2, from.y + 3, from.z + 2, from.x + 2.6, from.y + 4.8, from.z + 2.6));
            TerrainCollision.Result a = TerrainCollision.check(deck, from, to, riders, Collections.emptyList(), terrain, true);
            TerrainCollision.Result b = TerrainCollision.checkPose(deck, Pose.at(from), Pose.at(to), riders, Collections.emptyList(),
                    terrain, true, null);
            assertEquals("case " + i, a, b);
        }
    }

    @Test
    public void longHullTurningIntoAPostStopsBeforeIt() {
        DeckGeometry deck = new DeckGeometry(Collections.singletonList(new Box(0, 0, 0, 15, 1, 1)));
        Vec3 pivot = new Vec3(7.5, 0, 0.5);
        Boxes terrain = new Boxes();
        Box post = new Box(13.375, 0, 4.375, 13.625, 1.5, 4.625); // a fence post the far end swings into
        terrain.add(post);
        Pose pose = new Pose(new Vec3(100, 64, 100).sub(new Vec3(100, 64, 100)), 0, pivot);
        double rate = Pose.maxTurnRate(Pose.radius(deck.localBounds(), pivot));
        boolean stopped = false;
        for (int t = 0; t < 400 && !stopped; t++) {
            Pose next = pose.withYaw(pose.yaw + rate);
            Box[] hit = new Box[1];
            TerrainCollision.Result r = TerrainCollision.checkPose(deck, pose, next, Collections.emptyList(),
                    Collections.emptyList(), terrain, true, hit);
            if (r == TerrainCollision.Result.BLOCKED) {
                stopped = true;
                assertEquals(post.minX, hit[0].minX, 1e-9);
                break;
            }
            pose = next;
            // Never inside the post at any pose it took.
            assertFalse("went into the post at yaw " + pose.yaw,
                    TerrainCollision.Flat.of(deck.localBoxes().get(0), pose).overlaps(TerrainCollision.Flat.of(post)));
        }
        assertTrue("never hit the post", stopped);
        assertTrue(pose.yaw > 5 && pose.yaw < 40);
    }

    @Test
    public void turningIntoAnotherTurnedStructure() {
        DeckGeometry a = DeckGeometry.flatFloor(9, 1);
        DeckGeometry b = DeckGeometry.flatFloor(1, 9);
        Pose pa = new Pose(Vec3.ZERO, 0, new Vec3(4.5, 0, 0.5));
        TerrainCollision.Other other = new TerrainCollision.Other(b, new Pose(new Vec3(7, 0, -7), -60, new Vec3(0.5, 0, 4.5)));
        Boxes empty = new Boxes();
        boolean blocked = false;
        for (int t = 0; t < 200; t++) {
            Pose next = pa.withYaw(pa.yaw - 2);
            if (TerrainCollision.checkPose(a, pa, next, Collections.emptyList(), Collections.singletonList(other), empty, true, null)
                    == TerrainCollision.Result.BLOCKED) {
                blocked = true;
                break;
            }
            pa = next;
            for (Box x : a.localBoxes()) for (Box y : b.localBoxes())
                assertFalse(TerrainCollision.Flat.of(x, pa).overlaps(TerrainCollision.Flat.of(y, other.pose)));
        }
        assertTrue(blocked);
    }

    @Test
    public void riderCarriedIntoAWallBlocksTheTurn() {
        DeckGeometry deck = DeckGeometry.flatFloor(9, 3);
        Vec3 pivot = Pose.pivotFor(9, 3);
        Pose from = new Pose(Vec3.ZERO, 0, pivot);
        Boxes terrain = new Boxes();
        terrain.add(new Box(8, 1, 3.2, 9, 4, 4.2)); // a wall beside the deck at rider height, clear of the hull's sweep below
        Box rider = from.worldBody(new Box(8.1, 1, 2.3, 8.7, 2.8, 2.9));
        TerrainCollision.Result r = TerrainCollision.checkPose(deck, from, from.withYaw(5), Collections.singletonList(rider),
                Collections.emptyList(), terrain, true, null);
        assertEquals(TerrainCollision.Result.BLOCKED, r);
        // Turning the other way carries the rider away from it.
        assertEquals(TerrainCollision.Result.CLEAR, TerrainCollision.checkPose(deck, from, from.withYaw(-5),
                Collections.singletonList(rider), Collections.emptyList(), terrain, true, null));
    }
}

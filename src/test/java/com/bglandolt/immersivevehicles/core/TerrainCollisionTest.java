package com.bglandolt.immersivevehicles.core;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static com.bglandolt.immersivevehicles.core.TerrainCollision.Result.BLOCKED;
import static com.bglandolt.immersivevehicles.core.TerrainCollision.Result.CLEAR;
import static com.bglandolt.immersivevehicles.core.TerrainCollision.Result.UNLOADED;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Review item 4, first version: terrain, rider and structure-to-structure collision. */
public class TerrainCollisionTest {

    /** Blocks by the cell that owns them; columns can be unloaded. Records every column it is asked about. */
    static final class FakeTerrain implements TerrainCollision.Terrain {
        final Map<Long, List<Box>> cells = new HashMap<>();
        final Set<Long> unloaded = new HashSet<>();
        final Set<Long> readUnloaded = new HashSet<>();
        int reads;

        static long col(int x, int z) { return ((long) x << 32) ^ (z & 0xFFFFFFFFL); }

        static long cell(int x, int y, int z) { return ((long) (x & 0xFFFFF) << 40) | ((long) (y & 0xFFFFF) << 20) | (z & 0xFFFFF); }

        void block(int x, int y, int z) { add(new Box(x, y, z, x + 1, y + 1, z + 1)); }

        void add(Box b) {
            cells.computeIfAbsent(cell((int) Math.floor(b.minX), (int) Math.floor(b.minY), (int) Math.floor(b.minZ)),
                    k -> new ArrayList<>()).add(b);
        }

        void clear() { cells.clear(); }

        List<Box> all() {
            List<Box> out = new ArrayList<>();
            for (List<Box> l : cells.values()) out.addAll(l);
            return out;
        }

        @Override public boolean isLoaded(int x, int z) { return !unloaded.contains(col(x, z)); }

        @Override public void addBoxes(int x, int y, int z, Box query, List<Box> out) {
            reads++;
            if (unloaded.contains(col(x, z))) readUnloaded.add(col(x, z));
            List<Box> l = cells.get(cell(x, y, z));
            if (l == null) return;
            for (Box b : l) if (b.intersects(query)) out.add(b);
        }
    }

    private static final List<Box> NONE = Collections.emptyList();
    private static final List<TerrainCollision.Other> NO_OTHERS = Collections.emptyList();

    private static boolean overlaps(DeckGeometry g, Vec3 o, List<Box> boxes) {
        List<Box> tmp = new ArrayList<>();
        for (Box b : boxes) {
            tmp.clear();
            g.collectWorldBoxes(o, b, tmp);
            if (!tmp.isEmpty()) return true;
        }
        return false;
    }

    private static List<Box> worldBoxes(DeckGeometry g, Vec3 o) {
        List<Box> out = new ArrayList<>();
        for (Box b : g.localBoxes()) out.add(b.offset(o.x, o.y, o.z));
        return out;
    }

    /** A structure on a path, run the way the game runs it: check, maybe reverse, then step. */
    static final class Mover {
        final DeckGeometry g;
        final PingPongPath path;
        final TerrainCollision.Gate gate = new TerrainCollision.Gate();
        long tick;
        Vec3 pos;
        int reversals;

        Mover(DeckGeometry g, PingPongPath path, long tick) {
            this.g = g;
            this.path = path;
            this.tick = tick;
            this.pos = path.positionAt(tick);
        }

        TerrainCollision.Result check(FakeTerrain t, List<TerrainCollision.Other> others) {
            return TerrainCollision.check(g, pos, path.positionAt(tick + 1), NONE, others, t, true);
        }

        boolean step(FakeTerrain t, List<TerrainCollision.Other> others) {
            boolean go = gate.step(() -> check(t, others), () -> { tick = path.reverseTick(tick); reversals++; });
            if (go) {
                tick++;
                pos = path.positionAt(tick);
            }
            return go;
        }
    }

    @Test
    public void reversingKeepsThePlaceAndTurnsTheDirection() {
        PingPongPath p = new PingPongPath(new Vec3(3, 64, 7), new Vec3(1, 0.5, 0), 17.3, 0.23, 13);
        for (long t = 0; t < 2000; t++) {
            long r = p.reverseTick(t);
            Vec3 a = p.positionAt(t), b = p.positionAt(r);
            assertTrue("same place at " + t, a.sub(b).length() <= p.speed * 0.5 + 1e-9);
            Vec3 va = p.positionAt(t + 1).sub(a), vb = p.positionAt(r + 1).sub(b);
            Vec3 before = a.sub(p.positionAt(Math.max(0, t - 1)));
            if (va.length() < 1e-12) {
                assertEquals("a pause stays a pause", t, r);
            } else if (before.length() > 1e-12) {
                // In the middle of a leg: it turns round.
                // Rounding can land it in the pause at that end: still, never onward.
                assertTrue("other way at " + t, va.x * vb.x + va.y * vb.y + va.z * vb.z <= 0);
            }
            assertTrue(r >= 0);
        }
    }

    @Test
    public void aWallAheadTurnsTheStructureBackAndItNeverGoesIn() {
        DeckGeometry g = DeckGeometry.flatFloor(5, 5);
        PingPongPath path = new PingPongPath(new Vec3(0, 64, 0), new Vec3(1, 0, 0), 20, 0.3, 10);
        FakeTerrain t = new FakeTerrain();
        for (int y = 63; y <= 66; y++) for (int z = -1; z <= 6; z++) t.block(14, y, z);
        Mover m = new Mover(g, path, 0);
        double maxX = 0;
        for (int i = 0; i < 2000; i++) {
            m.step(t, NO_OTHERS);
            assertFalse("inside the wall at step " + i, overlaps(g, m.pos, t.all()));
            maxX = Math.max(maxX, m.pos.x);
        }
        assertTrue("turned back several times: " + m.reversals, m.reversals >= 5);
        assertTrue("got close to the wall: " + maxX, maxX > 14 - 5 - path.speed - 1e-9);
        assertTrue(maxX <= 14 - 5 + 1e-9);
    }

    @Test
    public void shutInBothWaysItWaitsAndGoesOnceAWayClears() {
        DeckGeometry g = DeckGeometry.flatFloor(3, 3);
        PingPongPath path = new PingPongPath(new Vec3(0, 64, -10), new Vec3(0, 0, 1), 30, 0.25, 0);
        FakeTerrain t = new FakeTerrain();
        for (int x = -1; x <= 3; x++) {
            t.block(x, 64, 9); // just ahead
            t.block(x, 64, 5); // just behind
        }
        Mover m = new Mover(g, path, 64); // z 6..9, touching both
        assertFalse(overlaps(g, m.pos, t.all()));
        Vec3 held = m.pos;
        for (int i = 0; i < 100; i++) {
            assertFalse(m.step(t, NO_OTHERS));
            assertFalse(overlaps(g, m.pos, t.all()));
        }
        assertTrue(held == m.pos);
        assertTrue("keeps trying, once a second: " + m.reversals, m.reversals >= 5 && m.reversals <= 6);
        // Clear the wall behind: within a second it goes, backwards.
        t.clear();
        for (int x = -1; x <= 3; x++) t.block(x, 64, 9);
        int waited = 0;
        while (!m.step(t, NO_OTHERS)) {
            waited++;
            assertTrue(waited <= TerrainCollision.Gate.RETRY_TICKS);
        }
        assertTrue(m.pos.z < held.z);
    }

    @Test
    public void anUnloadedChunkHoldsOnTheServerIsSkippedOnTheClientAndIsNeverRead() {
        DeckGeometry g = DeckGeometry.flatFloor(4, 4);
        FakeTerrain t = new FakeTerrain();
        for (int z = -2; z < 8; z++) t.unloaded.add(FakeTerrain.col(4, z));
        Vec3 from = new Vec3(0, 64, 0), to = new Vec3(0.2, 64, 0);
        assertEquals(UNLOADED, TerrainCollision.check(g, from, to, NONE, NO_OTHERS, t, true));
        assertEquals(CLEAR, TerrainCollision.check(g, from, to, NONE, NO_OTHERS, t, false));
        assertTrue("never read an unloaded column", t.readUnloaded.isEmpty());
        // Not touching it yet: clear on both sides.
        assertEquals(CLEAR, TerrainCollision.check(g, from, new Vec3(-0.2, 64, 0), NONE, NO_OTHERS, t, true));
        // The gate only waits for it; it doesn't turn round.
        TerrainCollision.Gate gate = new TerrainCollision.Gate();
        int[] reversed = {0};
        for (int i = 0; i < 50; i++)
            assertFalse(gate.step(() -> TerrainCollision.check(g, from, to, NONE, NO_OTHERS, t, true), () -> reversed[0]++));
        assertEquals(0, reversed[0]);
    }

    @Test
    public void aRiderIsNotLiftedIntoALowCeiling() {
        DeckGeometry g = DeckGeometry.flatFloor(5, 5);
        FakeTerrain t = new FakeTerrain();
        // Ceiling three blocks above the floor's top over the middle only; the deck itself clears it.
        t.block(2, 67, 2);
        Box rider = new Box(2.2, 65, 2.2, 2.8, 66.8, 2.8);
        Vec3 from = new Vec3(0, 64, 0);
        Vec3 up = new Vec3(0, 64.3, 0);
        assertEquals(CLEAR, TerrainCollision.check(g, from, up, NONE, NO_OTHERS, t, true));
        assertEquals(BLOCKED, TerrainCollision.check(g, from, up, Collections.singletonList(rider), NO_OTHERS, t, true));
        // Going down with the same rider is fine.
        assertEquals(CLEAR, TerrainCollision.check(g, from, new Vec3(0, 63.7, 0), Collections.singletonList(rider), NO_OTHERS, t, true));
    }

    @Test
    public void aRiderIsNotPushedIntoAWallTheDeckPassesUnder() {
        DeckGeometry g = DeckGeometry.flatFloor(5, 5);
        FakeTerrain t = new FakeTerrain();
        // A wall standing on the deck's level ahead, from one block above the floor top: the floor
        // slides under it, the rider standing at the front edge would be shoved into it.
        for (int z = 0; z < 5; z++) for (int y = 66; y <= 67; y++) t.block(5, y, z);
        Box rider = new Box(4.3, 65, 2.2, 4.9, 66.8, 2.8);
        Vec3 from = new Vec3(0, 64, 0), to = new Vec3(0.2, 64, 0);
        assertEquals(CLEAR, TerrainCollision.check(g, from, to, NONE, NO_OTHERS, t, true));
        assertEquals(BLOCKED, TerrainCollision.check(g, from, to, Collections.singletonList(rider), NO_OTHERS, t, true));
        // A rider further back still has room.
        Box back = rider.offset(-2, 0, 0);
        assertEquals(CLEAR, TerrainCollision.check(g, from, to, Collections.singletonList(back), NO_OTHERS, t, true));
    }

    @Test
    public void aRiderStandingHalfOnTheGroundDoesNotStopTheDeckGoingDownOrSideways() {
        DeckGeometry g = DeckGeometry.flatFloor(3, 3);
        FakeTerrain t = new FakeTerrain();
        for (int x = 3; x < 6; x++) for (int z = 0; z < 3; z++) t.block(x, 64, z); // ground beside the deck, same top
        Box rider = new Box(2.7, 65, 1.2, 3.3, 66.8, 1.8);
        Vec3 from = new Vec3(0, 64, 0);
        List<Box> r = Collections.singletonList(rider);
        assertEquals(CLEAR, TerrainCollision.check(g, from, new Vec3(0, 63.8, 0), r, NO_OTHERS, t, true));
        assertEquals(CLEAR, TerrainCollision.check(g, from, new Vec3(0, 64, 0.3), r, NO_OTHERS, t, true));
    }

    @Test
    public void partBlocksCountAndFencesReachIntoTheCellAbove() {
        DeckGeometry g = DeckGeometry.flatFloor(3, 3);
        Vec3 from = new Vec3(0, 64, 0), ahead = new Vec3(0.3, 64, 0);
        FakeTerrain slab = new FakeTerrain();
        slab.add(new Box(3, 64, 1, 4, 64.5, 2));
        assertEquals(BLOCKED, TerrainCollision.check(g, from, ahead, NONE, NO_OTHERS, slab, true));
        FakeTerrain lowSlab = new FakeTerrain();
        lowSlab.add(new Box(3, 63, 1, 4, 63.5, 2));
        assertEquals(CLEAR, TerrainCollision.check(g, from, ahead, NONE, NO_OTHERS, lowSlab, true));
        FakeTerrain fence = new FakeTerrain();
        fence.add(new Box(3.375, 63, 1.375, 3.625, 64.5, 1.625)); // owned by the cell below the floor
        assertEquals(BLOCKED, TerrainCollision.check(g, from, new Vec3(0.5, 64, 0), NONE, NO_OTHERS, fence, true));
        assertEquals(CLEAR, TerrainCollision.check(g, from, ahead, NONE, NO_OTHERS, fence, true));
    }

    @Test
    public void somethingAlreadyTouchingDoesNotStopIt() {
        DeckGeometry g = DeckGeometry.flatFloor(5, 5);
        FakeTerrain t = new FakeTerrain();
        t.add(new Box(2.4, 64.2, 2.4, 2.6, 64.8, 2.6)); // inside a floor block already (spawned over it)
        assertEquals(CLEAR, TerrainCollision.check(g, new Vec3(0, 64, 0), new Vec3(0.05, 64, 0), NONE, NO_OTHERS, t, true));
    }

    @Test
    public void nothingIsCheckedWhilePausing() {
        DeckGeometry g = DeckGeometry.flatFloor(5, 5);
        FakeTerrain t = new FakeTerrain();
        Vec3 o = new Vec3(0, 64, 0);
        assertEquals(CLEAR, TerrainCollision.check(g, o, o, NONE, NO_OTHERS, t, true));
        assertEquals(0, t.reads);
    }

    @Test
    public void onlyTheFrontOfASolidHullIsRead() {
        List<Box> boxes = new ArrayList<>();
        for (int x = 0; x < 10; x++) for (int y = 0; y < 10; y++) for (int z = 0; z < 10; z++)
            boxes.add(new Box(x, y, z, x + 1, y + 1, z + 1));
        DeckGeometry g = new DeckGeometry(boxes);
        assertEquals(100, g.leadingBoxes(1, 0, 0).length);
        assertEquals(190, g.leadingBoxes(1, 0, -1).length);
        assertEquals(271, g.leadingBoxes(-1, 1, 1).length);
        assertEquals(0, g.leadingBoxes(0, 0, 0).length);
    }

    /**
     * The shortcut (front boxes only) gives exactly the answer of testing every box, on random
     * shapes with part blocks, random terrain and random steps of up to one block.
     */
    @Test
    public void frontBoxesOnlyGivesTheSameAnswerAsEveryBox() {
        Random rnd = new Random(42);
        int blocked = 0, clear = 0;
        for (int run = 0; run < 3000; run++) {
            List<Box> boxes = new ArrayList<>();
            for (int x = 0; x < 4; x++) for (int y = 0; y < 3; y++) for (int z = 0; z < 4; z++) {
                double r = rnd.nextDouble();
                if (r < 0.65) boxes.add(new Box(x, y, z, x + 1, y + 1, z + 1));
                else if (r < 0.8) boxes.add(randomPart(rnd, x, y, z));
            }
            if (boxes.isEmpty()) boxes.add(new Box(0, 0, 0, 1, 1, 1));
            DeckGeometry g = new DeckGeometry(boxes);
            Vec3 from = new Vec3(10 + rnd.nextDouble(), 64 + rnd.nextDouble(), -3 + rnd.nextDouble());
            Vec3 d = new Vec3(step(rnd), step(rnd), step(rnd));
            Vec3 to = from.add(d);
            FakeTerrain t = new FakeTerrain();
            int ox = (int) Math.floor(from.x), oy = (int) Math.floor(from.y), oz = (int) Math.floor(from.z);
            for (int i = 0; i < 25; i++) {
                int x = ox - 1 + rnd.nextInt(7), y = oy - 1 + rnd.nextInt(6), z = oz - 1 + rnd.nextInt(7);
                if (rnd.nextBoolean()) t.block(x, y, z);
                else t.add(randomPart(rnd, x, y, z));
            }
            TerrainCollision.Result fast = TerrainCollision.check(g, from, to, NONE, NO_OTHERS, t, true);
            boolean slow = false;
            List<Box> before = worldBoxes(g, from);
            for (Box b : worldBoxes(g, to)) {
                for (Box tb : t.all()) {
                    if (!b.intersects(tb)) continue;
                    boolean old = false;
                    for (Box a : before) if (a.intersects(tb)) old = true;
                    if (!old) slow = true;
                }
            }
            assertEquals("run " + run, slow ? BLOCKED : CLEAR, fast);
            if (slow) blocked++; else clear++;
        }
        assertTrue("both answers came up: " + blocked + " / " + clear, blocked > 300 && clear > 300);
    }

    private static double step(Random rnd) {
        double r = rnd.nextDouble();
        return r < 0.3 ? 0 : (rnd.nextDouble() * 2 - 1);
    }

    private static Box randomPart(Random rnd, int x, int y, int z) {
        double a = rnd.nextDouble() * 0.6, b = rnd.nextDouble() * 0.6, c = rnd.nextDouble() * 0.6;
        double h = 0.2 + rnd.nextDouble() * 0.8; // fences and walls: up to 1.5 high, in the cell below
        boolean tall = rnd.nextInt(5) == 0;
        return new Box(x + a, y, z + c, x + a + 0.2 + rnd.nextDouble() * (0.8 - a), y + (tall ? 1.5 : h), z + c + 0.2 + rnd.nextDouble() * (0.8 - c));
    }

    @Test
    public void twoStructuresOnCrossingPathsNeverOverlap() {
        Random rnd = new Random(7);
        int reversals = 0;
        for (int run = 0; run < 40; run++) {
            DeckGeometry a = DeckGeometry.flatFloor(3 + rnd.nextInt(4), 3 + rnd.nextInt(4));
            DeckGeometry b = DeckGeometry.flatFloor(3 + rnd.nextInt(4), 3 + rnd.nextInt(4));
            double sa = 0.1 + rnd.nextDouble() * 0.6, sb = 0.1 + rnd.nextDouble() * 0.6;
            PingPongPath pa = new PingPongPath(new Vec3(0, 64, rnd.nextDouble() * 2), new Vec3(1, rnd.nextDouble() * 0.2, 0), 30, sa, rnd.nextInt(20));
            PingPongPath pb = new PingPongPath(new Vec3(40, 64 + rnd.nextDouble(), rnd.nextDouble() * 2), new Vec3(-1, 0, 0.1 * rnd.nextGaussian()), 30, sb, rnd.nextInt(20));
            Mover ma = new Mover(a, pa, rnd.nextInt(100));
            Mover mb = new Mover(b, pb, rnd.nextInt(100));
            if (overlaps(a, ma.pos, worldBoxes(b, mb.pos))) continue; // only placed apart
            FakeTerrain t = new FakeTerrain();
            for (int i = 0; i < 3000; i++) {
                // The ticker moves one after the other; each sees the other where it is now.
                Mover first = (i % 2 == 0) ? ma : mb, second = first == ma ? mb : ma;
                first.step(t, Collections.singletonList(new TerrainCollision.Other(second.g, second.pos)));
                second.step(t, Collections.singletonList(new TerrainCollision.Other(first.g, first.pos)));
                if (overlaps(a, ma.pos, worldBoxes(b, mb.pos))) fail("overlap in run " + run + " at tick " + i);
            }
            reversals += ma.reversals + mb.reversals;
        }
        assertTrue("they met and turned back: " + reversals, reversals > 100);
    }
}

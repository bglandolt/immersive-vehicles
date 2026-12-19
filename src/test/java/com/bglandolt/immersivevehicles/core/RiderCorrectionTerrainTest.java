package com.bglandolt.immersivevehicles.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;

/**
 * PR #4's open problem 2: a player the server moves back onto a structure must not be put inside
 * the world's blocks next to it (a ceiling, a cliff).
 */
public class RiderCorrectionTerrainTest {
    static final double W = 0.6, H = 1.8;
    static final Vec3 ORIGIN = new Vec3(100, 64, 100);

    /** A 5x1x5 floor. */
    static DeckGeometry floor() {
        List<Box> boxes = new ArrayList<>();
        for (int x = 0; x < 5; x++) for (int z = 0; z < 5; z++) boxes.add(new Box(x, 0, z, x + 1, 1, z + 1));
        return new DeckGeometry(boxes);
    }

    /** Full blocks at chosen world positions; columns in {@code unloaded} report not loaded. */
    static final class Blocks implements TerrainCollision.Terrain {
        final Set<String> solid = new HashSet<>();
        final Set<String> unloaded = new HashSet<>();
        void add(int x, int y, int z) { solid.add(x + "," + y + "," + z); }
        @Override public boolean isLoaded(int x, int z) { return !unloaded.contains(x + "," + z); }
        @Override public void addBoxes(int x, int y, int z, Box q, List<Box> out) {
            if (solid.contains(x + "," + y + "," + z)) out.add(new Box(x, y, z, x + 1, y + 1, z + 1));
        }
    }

    static RiderCheck.Deck deck(DeckGeometry g, TerrainCollision.Terrain t) {
        return new RiderCheck.Deck() {
            public DeckGeometry geometry() { return g; }
            public Vec3 originAt(long tick) { return ORIGIN; }
            public long pathTick() { return 10; }
            public double speed() { return 0.1; }
            public TerrainCollision.Terrain terrain() { return t; }
        };
    }

    /** A player sunk into the floor at local (2.5, 0.5, 2.5): the check pushes them up onto it. */
    static PlayerDeckCheck.Verdict sunk(DeckGeometry g) {
        PlayerDeckCheck.Verdict v = PlayerDeckCheck.check(g, null, new Vec3(2.5, 0.5, 2.5), W, H);
        assertEquals(PlayerDeckCheck.Kind.INSIDE, v.kind);
        assertEquals(1.0, v.correctedFeet.y, 1e-9);
        return v;
    }

    @Test
    public void openSkyKeepsTheChecksSpot() {
        DeckGeometry g = floor();
        PlayerDeckCheck.Verdict v = sunk(g);
        RiderCheck.State s = new RiderCheck.State(0);
        Vec3 t = RiderCheck.pickTarget(deck(g, new Blocks()), s, v, ORIGIN.add(new Vec3(2.5, 0.5, 2.5)), W, H);
        assertEquals(v.correctedFeet.x, t.x, 1e-9);
        assertEquals(v.correctedFeet.y, t.y, 1e-9);
        assertEquals(v.correctedFeet.z, t.z, 1e-9);
    }

    @Test
    public void ceilingSendsPlayerToLastGoodSpotOnTheStructure() {
        DeckGeometry g = floor();
        PlayerDeckCheck.Verdict v = sunk(g);
        Blocks b = new Blocks();
        b.add(102, 66, 102); // a world block right over the push-out spot, at head height
        RiderCheck.State s = new RiderCheck.State(0);
        s.lastChecked = new Vec3(0.5, 1, 0.5); // where they last passed a check, clear of the ceiling
        Vec3 t = RiderCheck.pickTarget(deck(g, b), s, v, ORIGIN.add(new Vec3(2.5, 0.5, 2.5)), W, H);
        assertEquals(0.5, t.x, 1e-9);
        assertEquals(1.0, t.y, 1e-9);
        assertEquals(0.5, t.z, 1e-9);
        assertFalse(RiderCheck.hitsTerrain(b, PlayerDeckCheck.body(t, W, H).offset(ORIGIN.x, ORIGIN.y, ORIGIN.z)));
    }

    @Test
    public void fallsBackToLastGoodWorldSpot() {
        DeckGeometry g = floor();
        PlayerDeckCheck.Verdict v = sunk(g);
        Blocks b = new Blocks();
        for (int x = 100; x < 105; x++) for (int z = 100; z < 105; z++) b.add(x, 66, z); // a ceiling over the whole deck
        RiderCheck.State s = new RiderCheck.State(0);
        s.lastChecked = new Vec3(0.5, 1, 0.5); // under the ceiling too
        s.lastGoodWorld = new Vec3(107.5, 64, 102.5); // beside the structure, in the open
        Vec3 t = RiderCheck.pickTarget(deck(g, b), s, v, ORIGIN.add(new Vec3(2.5, 0.5, 2.5)), W, H);
        Vec3 world = ORIGIN.add(t);
        assertEquals(107.5, world.x, 1e-9);
        assertEquals(64, world.y, 1e-9);
        assertEquals(102.5, world.z, 1e-9);
    }

    @Test
    public void unloadedChunkCountsAsBlocked() {
        Blocks b = new Blocks();
        b.unloaded.add("102,102");
        assertTrue(RiderCheck.hitsTerrain(b, PlayerDeckCheck.body(new Vec3(102.5, 65, 102.5), W, H)));
        assertFalse(RiderCheck.hitsTerrain(new Blocks(), PlayerDeckCheck.body(new Vec3(102.5, 65, 102.5), W, H)));
    }

    @Test
    public void nothingFreeKeepsTheOldChoice() {
        DeckGeometry g = floor();
        PlayerDeckCheck.Verdict v = sunk(g);
        Blocks b = new Blocks();
        for (int x = 95; x < 110; x++) for (int z = 95; z < 110; z++) for (int y = 64; y < 70; y++) if (y != 64 || x < 100 || x > 104 || z < 100 || z > 104) b.add(x, y, z);
        RiderCheck.State s = new RiderCheck.State(0);
        Vec3 t = RiderCheck.pickTarget(deck(g, b), s, v, ORIGIN.add(new Vec3(2.5, 0.5, 2.5)), W, H);
        assertEquals(v.correctedFeet.y, t.y, 1e-9);
    }

    @Test
    public void checkRecordsLastGoodWorldSpot() {
        DeckGeometry g = floor();
        RiderCheck.State s = new RiderCheck.State(0);
        Vec3 feet = ORIGIN.add(new Vec3(2.5, 1, 2.5));
        RiderCheck.Result r = RiderCheck.check(deck(g, new Blocks()), s, 100, feet, W, H, 0);
        assertEquals(RiderCheck.Action.OK, r.action);
        assertEquals(feet.y, s.lastGoodWorld.y, 1e-9);
    }
}

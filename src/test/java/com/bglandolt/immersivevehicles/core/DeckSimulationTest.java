package com.bglandolt.immersivevehicles.core;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Headless stand-in for the in-game acceptance test: player-sized bodies with vanilla-style
 * movement (gravity 0.08, drag 0.98, jump 0.42, Y-then-X-then-Z sweep with vanilla's offset
 * maths) walk, jump and stand still on a moving 5x5 deck for thousands of ticks.
 *
 * What this proves: the carry rules and collision boxes keep bodies on the deck with zero drift,
 * whatever order bodies and the deck tick in. What it cannot prove: anything about Minecraft's
 * own code paths (networking, client prediction, AI). Those need the in-game test.
 */
public class DeckSimulationTest {

    static final double W = 0.6, H = 1.8; // player size

    /** A player-sized body using vanilla-style movement against the deck's boxes only. */
    static final class Body {
        Box box;
        double mx, my, mz;
        boolean onGround;
        final boolean idle;
        double tx, tz; // walk target in deck-local coordinates
        boolean attached;

        Body(Vec3 deckOrigin, double localX, double localZ, boolean idle) {
            double x = deckOrigin.x + localX, z = deckOrigin.z + localZ, y = deckOrigin.y + 1.0;
            this.box = new Box(x - W / 2, y, z - W / 2, x + W / 2, y + H, z + W / 2);
            this.idle = idle;
            this.tx = localX;
            this.tz = localZ;
        }

        double cx() { return (box.minX + box.maxX) / 2; }

        double cz() { return (box.minZ + box.maxZ) / 2; }

        void tick(DeckGeometry deck, Vec3 origin, Random rnd) {
            if (!idle) {
                double lx = cx() - origin.x, lz = cz() - origin.z;
                double ex = tx - lx, ez = tz - lz;
                double dist = Math.sqrt(ex * ex + ez * ez);
                if (dist < 0.2) {
                    tx = 1.2 + rnd.nextDouble() * 2.6; // stay inside the 5x5 deck
                    tz = 1.2 + rnd.nextDouble() * 2.6;
                } else if (onGround) {
                    // Steer toward the target relative to the deck, slowing down on approach
                    // (a stand-in for a player who means to stay aboard).
                    double want = Math.min(0.15, dist * 0.3);
                    mx += (ex / dist * want - mx) * 0.5;
                    mz += (ez / dist * want - mz) * 0.5;
                }
                // Jump only from the middle of the deck, so momentum cannot carry the walker off an edge.
                boolean central = lx > 2.0 && lx < 3.0 && lz > 2.0 && lz < 3.0;
                if (onGround && central && rnd.nextDouble() < 0.03) my = 0.42;
            }
            move(deck, origin, mx, my, mz);
            my = (my - 0.08) * 0.98;
            if (idle || !onGround) {
                double f = onGround ? 0.546 : 0.91; // vanilla ground friction and air drag
                mx *= f;
                mz *= f;
            }
        }

        void move(DeckGeometry deck, Vec3 origin, double x, double y, double z) {
            List<Box> boxes = new ArrayList<>();
            Box swept = box.union(box.offset(x, y, z));
            deck.collectWorldBoxes(origin, swept, boxes);
            double ox = x, oy = y, oz = z;
            for (Box b : boxes) y = b.calculateYOffset(box, y);
            box = box.offset(0, y, 0);
            for (Box b : boxes) x = b.calculateXOffset(box, x);
            box = box.offset(x, 0, 0);
            for (Box b : boxes) z = b.calculateZOffset(box, z);
            box = box.offset(0, 0, z);
            onGround = oy != y && oy < 0;
            if (ox != x) mx = 0;
            if (oy != y) my = 0;
            if (oz != z) mz = 0;
        }
    }

    private static void run(String name, PingPongPath path, long ticks, long seed) {
        DeckGeometry deck = DeckGeometry.flatFloor(5, 5);
        Random rnd = new Random(seed);
        Vec3 o0 = path.positionAt(0);
        List<Body> bodies = new ArrayList<>();
        bodies.add(new Body(o0, 2.5, 2.5, true)); // stands still: checks drift
        bodies.add(new Body(o0, 1.2, 3.8, true)); // stands still near an edge
        bodies.add(new Body(o0, 1.5, 1.5, false)); // walks and jumps
        bodies.add(new Body(o0, 3.5, 3.5, false)); // walks and jumps
        bodies.add(new Body(o0, 2.0, 3.0, false)); // walks and jumps (the "guard")

        // Let everyone settle onto the deck before measuring drift.
        double[][] idleLocal = new double[bodies.size()][];

        for (long t = 0; t < ticks; t++) {
            Vec3 oldO = path.positionAt(t);
            Vec3 newO = path.positionAt(t + 1);
            boolean[] before = new boolean[bodies.size()];
            for (int i = 0; i < bodies.size(); i++) {
                before[i] = rnd.nextBoolean(); // tick order is not under our control in Minecraft
                if (before[i]) bodies.get(i).tick(deck, oldO, rnd);
            }
            for (Body b : bodies) {
                CarrySolver.Result r = CarrySolver.solve(deck, oldO, newO, b.box, b.attached);
                if (r.moves()) b.box = b.box.offset(r.dx, r.dy, r.dz);
                b.attached = r.attached();
            }
            for (int i = 0; i < bodies.size(); i++) {
                if (!before[i]) bodies.get(i).tick(deck, newO, rnd);
            }

            double top = newO.y + 1.0;
            for (int i = 0; i < bodies.size(); i++) {
                Body b = bodies.get(i);
                double lx = b.cx() - newO.x, lz = b.cz() - newO.z;
                boolean overDeck = lx > W / 2 && lx < 5 - W / 2 && lz > W / 2 && lz < 5 - W / 2;
                assertTrue(name + ": body " + i + " left the deck at tick " + t + " local=(" + lx + "," + lz + ")", overDeck);
                assertTrue(name + ": body " + i + " sank into the deck at tick " + t + " minY=" + b.box.minY + " top=" + top,
                        b.box.minY >= top - 1.0E-6);
                assertTrue(name + ": body " + i + " is implausibly far above the deck at tick " + t,
                        b.box.minY <= top + 25);
                if (b.idle) {
                    double[] now = {b.box.minX - newO.x, b.box.minY - newO.y, b.box.minZ - newO.z};
                    if (t == 5) idleLocal[i] = now;
                    if (t > 5) {
                        assertEquals(name + ": idle body " + i + " drifted in X at tick " + t, idleLocal[i][0], now[0], 1.0E-6);
                        assertEquals(name + ": idle body " + i + " drifted in Y at tick " + t, idleLocal[i][1], now[1], 1.0E-6);
                        assertEquals(name + ": idle body " + i + " drifted in Z at tick " + t, idleLocal[i][2], now[2], 1.0E-6);
                    }
                }
            }
        }
    }

    @Test public void slowAlongX() { run("slow X", new PingPongPath(new Vec3(0.5, 64, 0.5), new Vec3(1, 0, 0), 20, 0.1, 20), 24000, 1); }

    @Test public void fastAlongZ() { run("fast Z", new PingPongPath(new Vec3(-3.25, 70, 11.75), new Vec3(0, 0, -1), 30, 0.5, 5), 24000, 2); }

    @Test public void diagonal() { run("diagonal", new PingPongPath(new Vec3(100.1, 80, -50.3), new Vec3(1, 0, 1), 25, 0.3, 0), 24000, 3); }

    @Test public void elevator() { run("elevator", new PingPongPath(new Vec3(0, 64, 0), new Vec3(0, 1, 0), 20, 0.15, 20), 24000, 4); }

    @Test public void fastElevator() { run("fast elevator", new PingPongPath(new Vec3(7, 64, 7), new Vec3(0, 1, 0), 40, 0.5, 0), 24000, 5); }

    @Test public void climbingDiagonal() { run("climb", new PingPongPath(new Vec3(0, 64, 0), new Vec3(1, 0.5, 0), 30, 0.25, 10), 24000, 6); }

    /** Deck drops away fast while sliding sideways: jumpers end up more than 3 blocks above it mid-air. */
    @Test public void steepFastDiagonal() { run("steep", new PingPongPath(new Vec3(0, 100, 0), new Vec3(1, 1.2, 0), 40, 0.5, 0), 24000, 8); }

    @Test public void farFromOrigin() { run("far", new PingPongPath(new Vec3(29_000_000.5, 200, -29_000_000.5), new Vec3(1, 0, 0), 20, 0.2, 10), 6000, 7); }

    @Test
    public void manySeeds() {
        for (long s = 100; s < 120; s++) {
            run("seed " + s, new PingPongPath(new Vec3(0, 64, 0), new Vec3(1, 0.3, -0.7), 15, 0.05 + (s % 9) * 0.05, (int) (s % 3) * 10), 4000, s);
        }
    }

    /** A body standing still in the deck's path (not on it) is pushed aside, never swallowed. */
    @Test
    public void pushedNotSwallowed() {
        DeckGeometry deck = DeckGeometry.flatFloor(5, 5);
        PingPongPath path = new PingPongPath(new Vec3(0, 64, 0), new Vec3(1, 0, 0), 20, 0.2, 0);
        // Body hovering level with the deck, 3 blocks ahead of it, centred in Z.
        Box body = new Box(8, 64.2, 2.2, 8.6, 66.0, 2.8);
        boolean everPushed = false;
        for (long t = 0; t < 60; t++) {
            Vec3 oldO = path.positionAt(t), newO = path.positionAt(t + 1);
            CarrySolver.Result r = CarrySolver.solve(deck, oldO, newO, body);
            if (r.kind == CarrySolver.Kind.PUSHED) everPushed = true;
            if (r.moves()) body = body.offset(r.dx, r.dy, r.dz);
            List<Box> hits = new ArrayList<>();
            deck.collectWorldBoxes(newO, body.grow(-1.0E-7), hits);
            // Either clear of the deck, or lifted on top of it.
            for (Box h : hits) assertTrue("swallowed at tick " + t, body.minY >= h.maxY - 1.0E-6);
        }
        assertTrue(everPushed);
    }

    /** A body standing on the ground under a deck that passes overhead is left alone. */
    @Test
    public void passingOverheadLeavesEntityAlone() {
        DeckGeometry deck = DeckGeometry.flatFloor(5, 5);
        Vec3 oldO = new Vec3(0, 70, 0), newO = new Vec3(0.2, 70, 0);
        Box body = new Box(2, 64, 2, 2.6, 65.8, 2.6);
        assertFalse(CarrySolver.solve(deck, oldO, newO, body).moves());
    }

    /** A jump lands where it started relative to the deck. */
    @Test
    public void jumpLandsInPlace() {
        DeckGeometry deck = DeckGeometry.flatFloor(5, 5);
        PingPongPath path = new PingPongPath(new Vec3(0, 64, 0), new Vec3(1, 0, 0), 50, 0.4, 0);
        Body b = new Body(path.positionAt(0), 2.5, 2.5, true);
        Random rnd = new Random(9);
        Vec3 o = path.positionAt(0);
        double startLocalX = b.box.minX - o.x;
        for (long t = 0; t < 40; t++) {
            if (t == 2) b.my = 0.42;
            Vec3 oldO = path.positionAt(t), newO = path.positionAt(t + 1);
            b.tick(deck, oldO, rnd);
            CarrySolver.Result r = CarrySolver.solve(deck, oldO, newO, b.box, b.attached);
            if (r.moves()) b.box = b.box.offset(r.dx, r.dy, r.dz);
            b.attached = r.attached();
            o = newO;
        }
        assertTrue("should have landed", b.onGround || CarrySolver.isGrounded(deck, o, b.box));
        assertEquals(startLocalX, b.box.minX - o.x, 1.0E-6);
    }
}

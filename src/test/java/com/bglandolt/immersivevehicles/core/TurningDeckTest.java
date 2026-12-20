package com.bglandolt.immersivevehicles.core;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.Assert.*;

/**
 * Stage 4: standing, walking and jumping on a structure while it turns, with the game's order each
 * tick: the body moves on its own (vanilla, here with no terrain), then against the deck in the
 * deck's frame ({@link LocalMove}, as the game does after vanilla's move on a turned deck, or
 * vanilla's own boxes on a quarter turn), then the deck takes its step and carries ({@link PoseCarry})
 * and unsticks. Nobody may sink into the floor, fall through it, slide off, or drift while standing.
 */
public class TurningDeckTest {
    private static final double W = 0.6, H = 1.8;

    static final class Body {
        Box box; // world
        double mx, my, mz; // world motion
        boolean onGround, attached;
        double lx, lz; // walk target, deck-local
        final boolean idle;

        Body(Pose pose, double localX, double localZ, double floorTop, boolean idle) {
            Vec3 c = pose.world(new Vec3(localX, floorTop, localZ));
            box = new Box(c.x - W / 2, c.y, c.z - W / 2, c.x + W / 2, c.y + H, c.z + W / 2);
            this.idle = idle;
            lx = localX;
            lz = localZ;
            onGround = true;
        }

        Vec3 feet() { return new Vec3((box.minX + box.maxX) / 2, box.minY, (box.minZ + box.maxZ) / 2); }

        /** One tick of own movement, then the deck's collision at {@code pose}. */
        void tick(DeckGeometry deck, Pose pose, Random rnd, double min, double max) {
            if (!idle && onGround) {
                Vec3 l = pose.local(feet());
                double ex = lx - l.x, ez = lz - l.z, dist = Math.sqrt(ex * ex + ez * ez);
                if (dist < 0.2) {
                    lx = min + 1.2 + rnd.nextDouble() * (max - min - 2.4); // stay inside the deck
                    lz = min + 1.2 + rnd.nextDouble() * (max - min - 2.4);
                } else {
                    double want = Math.min(0.15, dist * 0.3);
                    Vec3 wv = pose.worldVec(new Vec3(ex / dist * want, 0, ez / dist * want));
                    mx += (wv.x - mx) * 0.5;
                    mz += (wv.z - mz) * 0.5;
                }
                double mid = (min + max) / 2; // jump only from the middle, so momentum can't carry a walker off
                boolean central = Math.abs(l.x - mid) < 0.5 && Math.abs(l.z - mid) < 0.5;
                if (central && rnd.nextDouble() < 0.03) my = 0.42;
            }
            Box start = box;
            boolean was = onGround;
            // Vanilla's move with no terrain: free.
            Box local = pose.localBody(start);
            Vec3 lv = pose.localVec(new Vec3(mx, my, mz));
            if (pose.isSquare()) {
                // On a quarter turn vanilla collides with the deck's own boxes, square to the world.
                List<Box> boxes = new ArrayList<>();
                deck.collectWorldBoxes(pose, start.union(start.offset(mx, my, mz)), boxes);
                double x = mx, y = my, z = mz;
                Box b = start;
                for (Box o : boxes) y = o.calculateYOffset(b, y);
                b = b.offset(0, y, 0);
                for (Box o : boxes) x = o.calculateXOffset(b, x);
                b = b.offset(x, 0, 0);
                for (Box o : boxes) z = o.calculateZOffset(b, z);
                b = b.offset(0, 0, z);
                onGround = my != y && my < 0;
                if (mx != x) mx = 0;
                if (my != y) my = 0;
                if (mz != z) mz = 0;
                box = b;
            } else {
                LocalMove.Result r = LocalMove.move(deck, local, lv.x, lv.y, lv.z, 0.6, was);
                box = pose.worldBody(r.box);
                onGround = r.onGround;
                if (r.onGround || r.hitCeiling) my = 0;
                if (r.collidedX || r.collidedZ) {
                    Vec3 m = pose.localVec(new Vec3(mx, 0, mz));
                    m = new Vec3(r.collidedX ? 0 : m.x, 0, r.collidedZ ? 0 : m.z);
                    Vec3 back = pose.worldVec(m);
                    mx = back.x;
                    mz = back.z;
                }
            }
            my = (my - 0.08) * 0.98;
            if (idle || !onGround) {
                double f = onGround ? 0.546 : 0.91;
                mx *= f;
                mz *= f;
            }
        }

        void carry(DeckGeometry deck, Pose from, Pose to) {
            PoseCarry.Result r = PoseCarry.solve(deck, from, to, box, attached);
            if (r.moves()) box = box.offset(r.dx, r.dy, r.dz);
            Vec3 u = PoseCarry.unstick(deck, to, box, CarrySolver.UNSTICK_MAX);
            box = box.offset(u.x, u.y, u.z);
            attached = r.attached();
            if (r.kind == CarrySolver.Kind.GROUNDED) onGround = true;
        }
    }

    private static void run(String name, DeckGeometry deck, PingPongPath path, Vec3 pivot, double floorTop,
                            double min, double max, long ticks, long seed) {
        Random rnd = new Random(seed);
        List<Body> bodies = new ArrayList<>();
        Pose p0 = new Pose(path.positionAt(0), path.yawAt(0), pivot);
        for (int i = 0; i < 5; i++) {
            bodies.add(new Body(p0, min + 0.5 + rnd.nextDouble() * (max - min - 1), min + 0.5 + rnd.nextDouble() * (max - min - 1),
                    floorTop, i == 0));
        }
        Vec3 idleStart = p0.local(bodies.get(0).feet());
        long tick = 0;
        Pose pose = p0;
        for (long t = 0; t < ticks; t++) {
            for (Body b : bodies) b.tick(deck, pose, rnd, min, max);
            Pose next = new Pose(path.positionAt(tick + 1), path.yawAt(tick + 1), pivot);
            for (Body b : bodies) b.carry(deck, pose, next);
            pose = next;
            tick++;
            for (int i = 0; i < bodies.size(); i++) {
                Body b = bodies.get(i);
                Vec3 l = pose.local(b.feet());
                String where = name + " seed " + seed + " tick " + t + " body " + i + " local " + l + " yaw " + pose.yaw;
                assertTrue("fell off or slid out: " + where, l.x > min - 0.6 && l.x < max + 0.6 && l.z > min - 0.6 && l.z < max + 0.6);
                assertTrue("sank into the floor: " + where, l.y > floorTop - 0.01);
                assertTrue("launched: " + where, l.y < floorTop + 1.6);
            }
            Vec3 il = pose.local(bodies.get(0).feet());
            assertEquals(name + " idle drift x at " + t, idleStart.x, il.x, 0.02);
            assertEquals(name + " idle drift z at " + t, idleStart.z, il.z, 0.02);
        }
    }

    @Test
    public void swingInPlaceThroughEveryQuarterTurn() {
        DeckGeometry deck = DeckGeometry.flatFloor(7, 7);
        Vec3 pivot = Pose.pivotFor(7, 7);
        for (double turn : new double[]{90, -90, 270, 400}) {
            // Moves 1 block slowly while it turns: the swing test structure (/ivdeck spawn ... turn).
            PingPongPath path = new PingPongPath(new Vec3(100, 64, 100), new Vec3(1, 0, 0), 1, 1.0 / 120, 10, turn);
            assertTrue(path.turnRate() <= Pose.maxTurnRate(Pose.radius(deck.localBounds(), pivot)) + 1e-9
                    || Math.abs(turn) > 300);
            for (long seed = 1; seed <= 6; seed++) run("swing " + turn, deck, path, pivot, 1, 0, 7, 1200, seed);
        }
    }

    @Test
    public void moveAndTurnAtOnce() {
        DeckGeometry deck = DeckGeometry.flatFloor(7, 7);
        Vec3 pivot = Pose.pivotFor(7, 7);
        PingPongPath path = new PingPongPath(new Vec3(-5000, 80, 3000), new Vec3(0.6, 0.2, 0.8), 20, 0.12, 15, 135);
        for (long seed = 1; seed <= 6; seed++) run("move+turn", deck, path, pivot, 1, 0, 7, 1500, seed);
    }

    @Test
    public void farFromSpawn() {
        DeckGeometry deck = DeckGeometry.flatFloor(7, 7);
        Vec3 pivot = Pose.pivotFor(7, 7);
        PingPongPath path = new PingPongPath(new Vec3(29_000_000, 100, -29_000_000), new Vec3(1, 0, 0), 4, 0.05, 5, 90);
        for (long seed = 1; seed <= 3; seed++) run("far", deck, path, pivot, 1, 0, 7, 800, seed);
    }

    @Test
    public void stairsAtAnAngleStepUp() {
        // A floor with a slab step: a body walking across it at 30 degrees steps up rather than stops.
        List<Box> boxes = new ArrayList<>();
        for (int x = 0; x < 6; x++) for (int z = 0; z < 3; z++) boxes.add(new Box(x, 0, z, x + 1, 1, z + 1));
        for (int z = 0; z < 3; z++) boxes.add(new Box(3, 1, z, 4, 1.5, z + 1));
        DeckGeometry deck = new DeckGeometry(boxes);
        Pose pose = new Pose(new Vec3(50, 64, 50), 30, Pose.pivotFor(6, 3));
        Box local = new Box(1.2, 1, 1.2, 1.8, 2.8, 1.8);
        boolean stepped = false;
        for (int t = 0; t < 26; t++) { // 26 ticks at 0.15 ends before the far edge of the 6-long floor
            LocalMove.Result r = LocalMove.move(deck, local, 0.15, -0.08, 0, 0.6, true);
            local = r.box;
            if (local.minY >= 1.5 - 1e-9) stepped = true;
            assertTrue(local.minY >= 1 - 1e-9);
        }
        assertTrue("never stepped onto the slab", stepped);
        assertTrue(local.minX > 4); // carried on past it
        // And the same body in world space at that pose stays where the local result says.
        Box w = pose.worldBody(local);
        Box back = pose.localBody(w);
        assertEquals(local.minX, back.minX, 1e-9);
    }

    @Test
    public void doorwayAt45DegreesIsPassable() {
        // A wall along x = 3 with a one-block door at z 2..3. At 45 degrees the door is still a door.
        List<Box> boxes = new ArrayList<>();
        for (int x = 0; x < 7; x++) for (int z = 0; z < 7; z++) boxes.add(new Box(x, 0, z, x + 1, 1, z + 1));
        for (int z = 0; z < 7; z++) if (z != 3) boxes.add(new Box(3, 1, z, 4, 3, z + 1));
        DeckGeometry deck = new DeckGeometry(boxes);
        Box local = new Box(1.2, 1, 3.2, 1.8, 2.8, 3.8);
        for (int t = 0; t < 40; t++) local = LocalMove.move(deck, local, 0.15, -0.08, 0, 0.6, true).box;
        assertTrue("stopped at the door", local.minX > 4.5);
        // A body beside the door stops at the wall.
        Box blocked = new Box(1.2, 1, 1.2, 1.8, 2.8, 1.8);
        for (int t = 0; t < 40; t++) blocked = LocalMove.move(deck, blocked, 0.15, -0.08, 0, 0.6, true).box;
        assertEquals(3.0, blocked.maxX, 1e-9);
    }

    @Test
    public void standingRiderKeepsItsPlaceThroughAFullTurn() {
        DeckGeometry deck = DeckGeometry.flatFloor(9, 5);
        Vec3 pivot = Pose.pivotFor(9, 5);
        Pose pose = new Pose(new Vec3(0, 64, 0), 0, pivot);
        Box rider = pose.worldBody(new Box(7.7, 1, 0.7, 8.3, 2.8, 1.3)); // near a far corner
        double yawSeen = 0;
        for (int t = 0; t < 360; t++) {
            Pose next = pose.withYaw(pose.yaw + 1);
            PoseCarry.Result r = PoseCarry.solve(deck, pose, next, rider, true);
            assertEquals(CarrySolver.Kind.GROUNDED, r.kind);
            rider = rider.offset(r.dx, r.dy, r.dz);
            yawSeen += r.dyaw;
            pose = next;
        }
        Box l = pose.localBody(rider);
        assertEquals(7.7, l.minX, 1e-6);
        assertEquals(1.0, l.minY, 1e-9);
        assertEquals(0.7, l.minZ, 1e-6);
        assertEquals(360, yawSeen, 1e-6);
    }

    @Test
    public void hullSwingingIntoABodyPushesItOut() {
        DeckGeometry deck = new DeckGeometry(java.util.Collections.singletonList(new Box(0, 0, 0, 9, 2, 1)));
        Vec3 pivot = new Vec3(4.5, 0, 0.5);
        Pose from = new Pose(Vec3.ZERO, 0, pivot);
        // A body standing on the ground just beside the long hull's end.
        Box body = new Box(8.5, 0, 1.05, 9.1, 1.8, 1.65);
        Pose to = from.withYaw(Pose.maxTurnRate(Pose.radius(deck.localBounds(), pivot)));
        PoseCarry.Result r = PoseCarry.solve(deck, from, to, body, false);
        assertEquals(CarrySolver.Kind.PUSHED, r.kind);
        Box after = body.offset(r.dx, r.dy, r.dz);
        assertFalse(PlayerDeckCheck.isInside(deck, to.localBody(after)));
    }
}

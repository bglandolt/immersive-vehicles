package com.bglandolt.immersivevehicles.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** A server teleport across a structure (pearl, /tp, Shadow Step) is not swept as a walk through it. */
public class TeleportCheckTest {
    static final double W = 0.6, H = 1.8;

    /** A still 5x5 floor with a 3-high wall along x = 2 (cells x=2, y=1..3, every z). */
    static RiderCheck.Deck deck() {
        java.util.List<Box> boxes = new java.util.ArrayList<>();
        for (int z = 0; z < 5; z++) for (int x = 0; x < 5; x++) boxes.add(new Box(x, 0, z, x + 1, 1, z + 1));
        for (int z = 0; z < 5; z++) for (int y = 1; y <= 3; y++) boxes.add(new Box(2, y, z, 3, y + 1, z + 1));
        DeckGeometry g = new DeckGeometry(boxes);
        return new RiderCheck.Deck() {
            public DeckGeometry geometry() { return g; }
            public Vec3 originAt(long tick) { return new Vec3(100, 64, 100); }
            public long pathTick() { return 50; }
            public double speed() { return 0; }
        };
    }

    static RiderCheck.Result walk(RiderCheck.Deck d, RiderCheck.State s, long now, Vec3 local) {
        Vec3 world = d.poseAt(d.pathTick()).world(local);
        RiderCheck.report(d, s, now, (int) d.pathTick(), local.x, local.y, local.z, world);
        return RiderCheck.check(d, s, now, world, W, H, 0);
    }

    @Test
    public void jumpThroughWallIsCorrected() {
        RiderCheck.Deck d = deck();
        RiderCheck.State s = new RiderCheck.State(0);
        assertEquals(RiderCheck.Action.OK, walk(d, s, 1, new Vec3(0.5, 1, 2.5)).action);
        assertEquals(RiderCheck.Action.CORRECT, walk(d, s, 2, new Vec3(4.5, 1, 2.5)).action);
    }

    @Test
    public void serverTeleportThroughWallIsKept() {
        RiderCheck.Deck d = deck();
        RiderCheck.State s = new RiderCheck.State(0);
        assertEquals(RiderCheck.Action.OK, walk(d, s, 1, new Vec3(0.5, 1, 2.5)).action);
        RiderCheck.teleported(s, 2);
        assertEquals(RiderCheck.Action.OK, walk(d, s, 3, new Vec3(4.5, 1, 2.5)).action);
        assertEquals(RiderCheck.Action.OK, walk(d, s, 4, new Vec3(4.5, 1, 3.0)).action);
    }

    @Test
    public void teleportIntoTheWallIsStillCorrected() {
        RiderCheck.Deck d = deck();
        RiderCheck.State s = new RiderCheck.State(0);
        walk(d, s, 1, new Vec3(0.5, 1, 2.5));
        RiderCheck.teleported(s, 2);
        assertEquals(RiderCheck.Action.CORRECT, walk(d, s, 3, new Vec3(2.5, 1, 2.5)).action);
    }
}

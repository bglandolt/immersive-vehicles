package com.bglandolt.immersivevehicles.core;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.Assert.*;

/**
 * Stage 4: the server's check of a player on a turning structure. The client collides in the
 * deck's frame and reports its deck-local position; the server pairs that with the turned pose of
 * the same tick and checks the same square body in the same frame. An honest player is never
 * corrected; walking through a wall still is.
 */
public class TurnedRiderCheckTest {
    private static final double W = 0.6, H = 1.8;

    private static DeckGeometry walledDeck() {
        List<Box> boxes = new ArrayList<>();
        for (int x = 0; x < 9; x++) for (int z = 0; z < 9; z++) boxes.add(new Box(x, 0, z, x + 1, 1, z + 1));
        for (int z = 0; z < 9; z++) if (z != 4) boxes.add(new Box(6, 1, z, 7, 3, z + 1)); // a wall with a door
        return new DeckGeometry(boxes);
    }

    private static RiderCheck.Deck view(DeckGeometry g, PingPongPath path, Vec3 pivot, long[] now) {
        return new RiderCheck.Deck() {
            @Override public DeckGeometry geometry() { return g; }
            @Override public Vec3 originAt(long tick) { return path.positionAt(tick); }
            @Override public Pose poseAt(long tick) { return new Pose(path.positionAt(tick), path.yawAt(tick), pivot); }
            @Override public long pathTick() { return now[0]; }
            @Override public double speed() { return path.speed; }
        };
    }

    @Test
    public void honestRiderOnASwingingDeckIsNeverCorrected() {
        DeckGeometry g = walledDeck();
        Vec3 pivot = Pose.pivotFor(9, 9);
        PingPongPath path = new PingPongPath(new Vec3(40, 70, -20), new Vec3(1, 0, 0), 2, 1.0 / 60, 10, 90);
        Random rnd = new Random(5);
        long[] tick = {0};
        RiderCheck.Deck d = view(g, path, pivot, tick);
        RiderCheck.State s = new RiderCheck.State(0);
        Box local = new Box(2.2, 1, 2.2, 2.8, 2.8, 2.8);
        double my = 0;
        boolean ground = true;
        int corrections = 0;
        for (long t = 1; t < 3000; t++) {
            Pose pose = d.poseAt(tick[0]);
            // Walk about, jumping now and then, sometimes into the wall (stopped by it, honestly).
            double mx = (rnd.nextDouble() - 0.4) * 0.2, mz = (rnd.nextDouble() - 0.5) * 0.2;
            if (ground && rnd.nextDouble() < 0.05) my = 0.42;
            LocalMove.Result r = LocalMove.move(g, local, mx, my, mz, 0.6, ground);
            if (r.box.minX < 0.3 || r.box.maxX > 8.7 || r.box.minZ < 0.3 || r.box.maxZ > 8.7) r = LocalMove.move(g, local, 0, my, 0, 0.6, ground);
            local = r.box;
            ground = r.onGround;
            if (r.onGround || r.hitCeiling) my = 0;
            my = (my - 0.08) * 0.98;
            Vec3 feetLocal = new Vec3((local.minX + local.maxX) / 2, local.minY, (local.minZ + local.maxZ) / 2);
            Vec3 feetWorld = pose.world(feetLocal);
            // Report, then vanilla's position arrives, then the server checks before the deck moves.
            RiderCheck.report(d, s, t, (int) (tick[0] & 0x7fffffff), feetLocal.x, feetLocal.y, feetLocal.z, feetWorld);
            RiderCheck.Result res = RiderCheck.check(d, s, t, feetWorld, W, H, 0);
            if (res.action == RiderCheck.Action.CORRECT) corrections++;
            tick[0]++; // the deck moves; the rider is carried rigidly, so its local place stays
        }
        assertEquals(0, corrections);
    }

    @Test
    public void walkingThroughAWallOnATurnedDeckIsCorrected() {
        DeckGeometry g = walledDeck();
        Vec3 pivot = Pose.pivotFor(9, 9);
        PingPongPath path = new PingPongPath(new Vec3(0, 70, 0), new Vec3(1, 0, 0), 2, 1.0 / 60, 10, 37);
        long[] tick = {30};
        RiderCheck.Deck d = view(g, path, pivot, tick);
        RiderCheck.State s = new RiderCheck.State(0);
        Vec3 a = new Vec3(5.5, 1, 1.5), b = new Vec3(7.5, 1, 1.5); // across the wall at x 6..7
        Pose p = d.poseAt(tick[0]);
        RiderCheck.report(d, s, 1, (int) tick[0], a.x, a.y, a.z, p.world(a));
        assertEquals(RiderCheck.Action.OK, RiderCheck.check(d, s, 1, p.world(a), W, H, 0).action);
        tick[0]++;
        p = d.poseAt(tick[0]);
        RiderCheck.report(d, s, 2, (int) tick[0], b.x, b.y, b.z, p.world(b));
        RiderCheck.Result r = RiderCheck.check(d, s, 2, p.world(b), W, H, 0);
        assertEquals(RiderCheck.Action.CORRECT, r.action);
    }
}

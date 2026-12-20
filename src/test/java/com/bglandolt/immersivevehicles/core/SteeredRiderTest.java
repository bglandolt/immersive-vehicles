package com.bglandolt.immersivevehicles.core;

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.Random;

import static org.junit.Assert.*;

/**
 * Stage 5: a steered structure, as the game runs it. The server steps the helm from the helmsman's
 * keys and keeps its poses by tick; poses go to a client over a laggy link (every tick while it
 * moves, every 5 while still); the client plays them back 2 ticks behind the newest, its rider walks
 * and jumps on its own copy and reports its tick and deck-local place; the server pairs each report
 * with its own pose for that tick and checks it. Riders on any ping are never corrected, the
 * client's copy is the server's pose of the same tick exactly, and a runaway ship stops once the
 * keys stop arriving.
 */
public class SteeredRiderTest {
    private static final double W = 0.6, H = 1.8;
    private static final HelmMotion.Params PARAMS = new HelmMotion.Params(0.15, 0.005, 0.03, 2.0, 0);

    static final class Packet {
        final long arrive, tick;
        final Pose pose;

        Packet(long arrive, long tick, Pose pose) {
            this.arrive = arrive;
            this.tick = tick;
            this.pose = pose;
        }
    }

    private static void run(int lag, long seed) {
        Random rnd = new Random(seed);
        DeckGeometry g = DeckGeometry.flatFloor(9, 13);
        Vec3 pivot = Pose.pivotFor(9, 13);
        Vec3 bow = new Vec3(0, 0, 1);
        HelmMotion motion = new HelmMotion();
        PoseHistory server = new PoseHistory();
        long serverTick = 0;
        Pose serverPose = new Pose(new Vec3(1000, 62, -400), 0, pivot);
        server.put(0, serverPose);
        PoseHistory client = new PoseHistory();
        client.put(0, serverPose);
        long clientTick = 0;
        ArrayDeque<Packet> wire = new ArrayDeque<>();
        long lastSent = 0;
        RiderCheck.State state = new RiderCheck.State(0);
        long[] now = {0};
        RiderCheck.Deck view = new RiderCheck.Deck() {
            @Override public DeckGeometry geometry() { return g; }
            @Override public Vec3 originAt(long tick) { return poseAt(tick).origin; }
            @Override public Pose poseAt(long tick) { return server.at(tick); }
            @Override public long pathTick() { return now[0]; }
            @Override public double speed() { return motion.pointSpeed(Pose.radius(g.localBounds(), pivot)); }
        };
        Box local = new Box(4.2, 1, 6.2, 4.8, 2.8, 6.8);
        boolean ground = true;
        double my = 0;
        int keys = 0, corrections = 0, paired = 0;
        ArrayDeque<double[]> reports = new ArrayDeque<>(); // {arrive, tick, x, y, z}
        for (long t = 1; t < 6000; t++) {
            // Helmsman: change keys now and then; sometimes stop steering for a while.
            if (rnd.nextInt(60) == 0) keys = rnd.nextInt(3) == 0 ? 0 : (rnd.nextBoolean() ? HelmMotion.FORWARD : HelmMotion.BACK)
                    | (rnd.nextInt(3) == 0 ? HelmMotion.LEFT : rnd.nextInt(2) == 0 ? HelmMotion.RIGHT : 0);
            // Client: play back, rider moves on its copy, reports.
            while (!wire.isEmpty() && wire.peekFirst().arrive <= t) {
                Packet p = wire.removeFirst();
                client.put(p.tick, p.pose);
            }
            long nextTick = client.playBackTick(clientTick, 2, 8);
            Pose clientPose = client.at(nextTick);
            clientTick = nextTick;
            assertEquals("client copy differs from the server's pose of that tick", 0,
                    clientPose.origin.sub(server.at(clientTick).origin).length(), 0);
            double mx = (rnd.nextDouble() - 0.5) * 0.25, mz = (rnd.nextDouble() - 0.5) * 0.25;
            if (ground && rnd.nextDouble() < 0.04) my = 0.42;
            LocalMove.Result r = LocalMove.move(g, local, mx, my, mz, 0.6, ground);
            if (r.box.minX < 0.4 || r.box.maxX > 8.6 || r.box.minZ < 0.4 || r.box.maxZ > 12.6) r = LocalMove.move(g, local, 0, my, 0, 0.6, ground);
            local = r.box;
            ground = r.onGround;
            if (r.onGround) my = 0;
            my = (my - 0.08) * 0.98;
            Vec3 feet = new Vec3((local.minX + local.maxX) / 2, local.minY, (local.minZ + local.maxZ) / 2);
            reports.addLast(new double[]{t + lag, clientTick, feet.x, feet.y, feet.z});
            // Server: handle what arrived, check, then step the helm.
            now[0] = serverTick;
            while (!reports.isEmpty() && reports.peekFirst()[0] <= t) {
                double[] rep = reports.removeFirst();
                Vec3 lf = new Vec3(rep[2], rep[3], rep[4]);
                Vec3 world = server.at((long) rep[1]).world(lf); // where vanilla accepted the player
                RiderCheck.report(view, state, t, (int) ((long) rep[1] & 0x7fffffff), lf.x, lf.y, lf.z, world);
                RiderCheck.Result res = RiderCheck.check(view, state, t, world, W, H, lag);
                if (res.action == RiderCheck.Action.CORRECT) corrections++;
                if (res.action == RiderCheck.Action.OK && state.lastChecked != null) paired++;
            }
            boolean keysArrive = t % 400 < 380; // the helmsman's client drops out now and then
            Pose next = motion.step(serverPose, keysArrive ? keys : 0, PARAMS, bow);
            boolean moved = !next.origin.equals3(serverPose.origin) || next.yaw != serverPose.yaw;
            serverPose = next;
            serverTick++;
            server.put(serverTick, serverPose);
            if (moved || serverTick - lastSent >= 5) {
                lastSent = serverTick;
                wire.addLast(new Packet(t + lag + (rnd.nextInt(3) == 0 ? 1 : 0), serverTick, serverPose));
            }
        }
        assertEquals("corrections at lag " + lag + " seed " + seed, 0, corrections);
        assertTrue("checked by pairing only " + paired + " times", paired > 5000); // the strict check really ran
    }

    @Test
    public void honestRidersOnASteeredShipAreNeverCorrected() {
        for (int lag : new int[]{0, 1, 3, 6, 10}) for (long seed = 1; seed <= 3; seed++) run(lag, seed);
    }

    @Test
    public void lostKeysStopTheShip() {
        HelmMotion m = new HelmMotion();
        Pose p = Pose.at(Vec3.ZERO);
        for (int t = 0; t < 100; t++) p = m.step(p, HelmMotion.FORWARD | HelmMotion.RIGHT, PARAMS, new Vec3(0, 0, 1));
        // The server treats keys older than INPUT_TIMEOUT as none: it coasts to a stop.
        for (int t = 0; t < 400; t++) p = m.step(p, 0, PARAMS, new Vec3(0, 0, 1));
        assertTrue(m.isStill());
    }
}

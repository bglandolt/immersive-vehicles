package com.bglandolt.immersivevehicles.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.Test;

/**
 * Review item 2, simulated: several players with different pings and some mobs on one moving
 * structure. Each client runs its copy of the structure behind the server by its lag, carries its
 * own player with {@link CarrySolver} (as the game does) and sends a report plus a movement packet
 * every tick, in order, with jitter. The server feeds them to {@link RiderCheck} exactly as
 * RiderSyncServer does, corrects when told to, and relays checked positions and its mobs' places
 * to every client, which shows them with {@link RemoteRiders}.
 *
 * Honest players (walking, sprint-jumping, knocked back, stepping off the edge) must never be
 * corrected; players who claim to pass through walls or floors must be; and each client's view of
 * the others must stay close to the truth however fast the structure moves.
 */
public class RiderSimTest {
    static final double W = PlayerDeckCheckTest.W, H = PlayerDeckCheckTest.H;
    static final Vec3 START = new Vec3(100, 64, 100);

    static final class Packet {
        final long sentAt, arrives;
        final long deckTick;
        final Vec3 local, world;
        Packet(long sentAt, long arrives, long deckTick, Vec3 local, Vec3 world) {
            this.sentAt = sentAt; this.arrives = arrives; this.deckTick = deckTick; this.local = local; this.world = world;
        }
    }

    /** One player's client and the server's copy of that player. */
    final class Client {
        final int id, lag;
        final boolean sendsReports, wanders;
        Box world; // feet box in world coordinates, as this client has it
        double vy, kx, kz, angle;
        boolean onGround = true, attached = true, gone;
        final ArrayDeque<Packet> outbox = new ArrayDeque<>();
        long lastArrival;
        // teleports from the server, by the client time they arrive
        final ArrayDeque<long[]> teleportAt = new ArrayDeque<>();
        final ArrayDeque<Vec3> teleportTo = new ArrayDeque<>();
        long ignoreSentBefore = -1; // server ignores movement sent before the client had the teleport
        Vec3 serverFeet;
        RiderCheck.State state;
        int corrections;
        String why = "";
        final RemoteRiders view = new RemoteRiders();
        final Map<Long, Vec3> localAtDeckTick = new HashMap<>();
        double viewErrMax, viewErrSum; long viewErrN, viewTooFar;
        /** A cheat to try at this client tick: a local position, or null. */
        final Map<Long, Vec3> cheats = new HashMap<>();

        Client(int id, int lag, boolean sendsReports, boolean wanders, Vec3 local) {
            this.id = id; this.lag = lag; this.sendsReports = sendsReports; this.wanders = wanders;
            Vec3 w = path.positionAt(0).add(local);
            world = PlayerDeckCheck.body(w, W, H);
            serverFeet = w;
        }
    }

    final class Mob {
        final int id;
        Vec3 local; // truth, server side
        double vy, angle;
        boolean onGround = true;
        final Map<Long, Vec3> history = new HashMap<>();
        Mob(int id, Vec3 local) { this.id = id; this.local = local; }
    }

    PingPongPath path;
    DeckGeometry g;
    Random r;
    final List<Client> clients = new ArrayList<>();
    final List<Mob> mobs = new ArrayList<>();
    double knockChance = 0.01;

    Vec3 origin(long t) { return path.positionAt(Math.max(0, t)); }

    RiderCheck.Deck deck(long now) {
        return new RiderCheck.Deck() {
            public DeckGeometry geometry() { return g; }
            public Vec3 originAt(long tick) { return origin(tick); }
            public long pathTick() { return now; }
            public double speed() { return path.speed; }
        };
    }

    void setup(long seed, Vec3 dir, double speed, int[] lags, boolean[] reports, boolean[] wanders, int mobCount) {
        r = new Random(seed);
        g = PlayerDeckCheckTest.ship();
        path = new PingPongPath(START, dir, 24, speed, 15);
        clients.clear();
        mobs.clear();
        for (int i = 0; i < lags.length; i++) clients.add(new Client(i, lags[i], reports[i], wanders[i], freeSpot()));
        for (int i = 0; i < mobCount; i++) mobs.add(new Mob(100 + i, freeSpot()));
    }

    Vec3 freeSpot() {
        while (true) {
            Vec3 f = new Vec3(1.5 + r.nextInt(7), 1, 1.5 + r.nextInt(5));
            if (!PlayerDeckCheck.isInside(g, PlayerDeckCheck.body(f, W, H))) return f;
        }
    }

    /** One body's own movement for a tick, colliding with the structure at {@code o} in world coordinates, as the game does. */
    Box walk(Box worldBody, Vec3 o, double dx, double dy, double dz, boolean[] onGround) {
        return PlayerDeckCheckTest.move(g, o, worldBody, dx, dy, dz, onGround);
    }

    /** As DeckTicker does after carrying: undo rounding that left the body a hair inside a wall. */
    Box unstick(Box world, Vec3 o) {
        Vec3 u = CarrySolver.unstick(g, o, world, CarrySolver.UNSTICK_MAX);
        return world.offset(u.x, u.y, u.z);
    }

    static Vec3 feet(Box b) { return PlayerDeckCheckTest.feetOf(b); }

    void clientTick(Client c, long n) {
        if (c.gone) return;
        long ct = n - c.lag; // the client's copy of the structure runs behind the server
        Vec3 oldO = origin(ct - 1), newO = origin(ct);
        // A teleport from the server lands.
        while (!c.teleportAt.isEmpty() && c.teleportAt.peekFirst()[0] <= n) {
            c.teleportAt.removeFirst();
            Vec3 local = c.teleportTo.removeFirst();
            // The server sent world = its origin then + local; this client's copy is there now.
            c.world = PlayerDeckCheck.body(origin(n - c.lag).add(local), W, H);
            c.vy = c.kx = c.kz = 0;
            oldO = newO; // already in the new frame
        }
        // The structure carries the player (DeckTicker on the client).
        CarrySolver.Result carry = CarrySolver.solve(g, oldO, newO, c.world, c.attached);
        if (carry.moves()) c.world = c.world.offset(carry.dx, carry.dy, carry.dz);
        c.world = unstick(c.world, newO);
        c.attached = carry.attached();
        // The player's own move.
        Vec3 f = feet(c.world).sub(newO);
        if (r.nextInt(20) == 0) c.angle = r.nextDouble() * Math.PI * 2;
        if (!c.wanders && (f.x < 1.2 || f.x > 7.8 || f.z < 1.2 || f.z > 7.8))
            c.angle = Math.atan2(4.5 - f.z, 4.5 - f.x) + (r.nextDouble() - 0.5);
        double sp = r.nextInt(4) == 0 ? 0.28 : 0.13;
        if (c.onGround && r.nextInt(15) == 0) c.vy = 0.42;
        if (r.nextDouble() < knockChance) { // hit by something: knockback
            double a = r.nextDouble() * Math.PI * 2;
            c.kx = Math.cos(a) * 0.4;
            c.kz = Math.sin(a) * 0.4;
            c.vy = Math.max(c.vy, 0.36);
        }
        boolean[] og = { c.onGround };
        c.world = walk(c.world, newO, Math.cos(c.angle) * sp + c.kx, c.vy, Math.sin(c.angle) * sp + c.kz, og);
        c.onGround = og[0];
        c.vy = c.onGround ? 0 : (c.vy - 0.08) * 0.98;
        c.kx *= 0.6;
        c.kz *= 0.6;
        Vec3 local = feet(c.world).sub(newO);
        if (local.y < -30) { c.gone = true; return; } // fell off and away
        Vec3 cheat = c.cheats.remove(n);
        if (cheat != null) { // a modified client claims a position it couldn't walk to
            local = cheat;
            c.world = PlayerDeckCheck.body(newO.add(cheat), W, H);
        }
        c.localAtDeckTick.put(ct, local);
        long arrive = Math.max(c.lastArrival, n + c.lag + r.nextInt(3)); // jitter, but TCP keeps order
        c.lastArrival = arrive;
        c.outbox.addLast(new Packet(n, arrive, ct, local, newO.add(local)));

        // This client's view of everyone else.
        c.view.tick();
        for (Map.Entry<Integer, RemoteRiders.Track> e : c.view.tracks().entrySet()) {
            Vec3 truth = truthAt(e.getKey(), ct);
            if (truth == null) truth = truthAt(e.getKey(), ct - 1); // not simulated yet this tick
            if (truth == null) continue;
            double err = e.getValue().local().sub(truth).length();
            c.viewErrMax = Math.max(c.viewErrMax, err);
            c.viewErrSum += err;
            c.viewErrN++;
            // The view may be as old as the data's trip: the rider's own report (its lag) and the
            // relay (this client's lag, already in ct), plus the glide. Within that window the
            // error can only come from the rider's own walking, never from the structure moving.
            // The glide retargets every packet, so it smooths like an average over the last few ticks.
            int window = (e.getKey() >= 100 ? 0 : 2 * lagOf(e.getKey())) + RemoteRiders.LERP_STEPS + 8;
            double reach = 0;
            for (long k = ct - window; k <= ct; k++) {
                Vec3 then = truthAt(e.getKey(), k);
                if (then != null) reach = Math.max(reach, then.sub(truth).length());
            }
            if (err > reach + 0.1) {
                c.viewTooFar++;
                c.why += " [view of " + e.getKey() + " at " + n + ": off " + err + ", own move " + reach + ", shown " + e.getValue().local() + ", truth " + truth + "]";
            }
        }
    }

    int lagOf(int id) {
        for (Client o : clients) if (o.id == id) return o.lag;
        return 0;
    }

    /** Where rider {@code id} really was, structure-local, when the structure was at {@code tick}. */
    Vec3 truthAt(int id, long tick) {
        for (Mob m : mobs) if (m.id == id) return m.history.get(tick);
        for (Client o : clients) if (o.id == id) return o.localAtDeckTick.get(tick);
        return null;
    }


    void serverTick(long m) {
        // Mobs: carried by the structure and walking, on the server.
        Vec3 oldO = origin(m - 1), newO = origin(m);
        for (Mob b : mobs) {
            Box world = PlayerDeckCheck.body(oldO.add(b.local), W, H);
            CarrySolver.Result carry = CarrySolver.solve(g, oldO, newO, world, true);
            if (carry.moves()) world = world.offset(carry.dx, carry.dy, carry.dz);
            world = unstick(world, newO);
            if (r.nextInt(25) == 0) b.angle = r.nextDouble() * Math.PI * 2;
            Vec3 f = feet(world).sub(newO);
            if (f.x < 1.2 || f.x > 7.8 || f.z < 1.2 || f.z > 7.8) b.angle = Math.atan2(4.5 - f.z, 4.5 - f.x);
            if (b.onGround && r.nextInt(30) == 0) b.vy = 0.42;
            boolean[] og = { b.onGround };
            world = walk(world, newO, Math.cos(b.angle) * 0.2, b.vy, Math.sin(b.angle) * 0.2, og);
            b.onGround = og[0];
            b.vy = b.onGround ? 0 : (b.vy - 0.08) * 0.98;
            b.local = feet(world).sub(newO);
            b.history.put(m, b.local);
        }
        // Players: packets that have arrived, in order, then the check.
        RiderCheck.Deck d = deck(m);
        for (Client c : clients) {
            while (!c.outbox.isEmpty() && c.outbox.peekFirst().arrives <= m) {
                Packet p = c.outbox.removeFirst();
                if (c.sendsReports) RiderCheck.report(d, stateOf(c, m), m, (int) (p.deckTick & 0x7fffffff), p.local.x, p.local.y, p.local.z, c.serverFeet);
                if (p.sentAt >= c.ignoreSentBefore) c.serverFeet = p.world; // vanilla waits for the teleport to be confirmed
            }
            if (c.gone || !RiderCheck.isNear(d, c.serverFeet, W, H, c.lag)) continue;
            RiderCheck.State s = stateOf(c, m);
            RiderCheck.Result res = RiderCheck.check(d, s, m, c.serverFeet, W, H, c.lag);
            if (res.action == RiderCheck.Action.CORRECT) {
                c.corrections++;
                c.why += " [tick " + m + " " + res.kind + " at " + c.serverFeet.sub(newO) + " last " + s.lastChecked + " -> " + res.targetLocal + "]";
                c.serverFeet = newO.add(res.targetLocal);
                assertFalse("corrected into a block", PlayerDeckCheck.isInside(g, PlayerDeckCheck.body(res.targetLocal, W, H)));
                c.teleportAt.addLast(new long[] { m + c.lag });
                c.teleportTo.addLast(res.targetLocal);
                c.ignoreSentBefore = m + c.lag;
            }
        }
        // Relay: every rider's place on the structure, to every client.
        List<Integer> ids = new ArrayList<>();
        List<Vec3> locs = new ArrayList<>();
        for (Mob b : mobs) { ids.add(b.id); locs.add(b.local); }
        for (Client c : clients) {
            if (c.state == null) continue;
            Vec3 v = RiderCheck.relay(c.state, m);
            if (v != null) { ids.add(c.id); locs.add(v); }
        }
        for (Client c : clients) {
            List<Integer> mine = new ArrayList<>();
            List<Vec3> ml = new ArrayList<>();
            for (int i = 0; i < ids.size(); i++) if (ids.get(i) != c.id) { mine.add(ids.get(i)); ml.add(locs.get(i)); }
            int[] a = new int[mine.size()];
            float[] xyz = new float[mine.size() * 3];
            for (int i = 0; i < a.length; i++) {
                a[i] = mine.get(i);
                xyz[i * 3] = (float) ml.get(i).x; xyz[i * 3 + 1] = (float) ml.get(i).y; xyz[i * 3 + 2] = (float) ml.get(i).z;
            }
            pendingRelays.add(new Object[] { c, m + c.lag, a, xyz });
        }
    }

    final List<Object[]> pendingRelays = new ArrayList<>();

    void deliverRelays(long n) {
        for (java.util.Iterator<Object[]> it = pendingRelays.iterator(); it.hasNext();) {
            Object[] p = it.next();
            if ((long) p[1] > n) continue;
            ((Client) p[0]).view.receive((int[]) p[2], (float[]) p[3]);
            it.remove();
        }
    }

    RiderCheck.State stateOf(Client c, long m) {
        if (c.state == null) c.state = new RiderCheck.State(m);
        return c.state;
    }

    void run(int ticks) {
        for (long n = 1; n <= ticks; n++) {
            deliverRelays(n);
            for (Client c : clients) clientTick(c, n);
            serverTick(n);
        }
    }

    static final int[] LAGS = { 0, 1, 3, 6, 10 };
    static final Vec3[] DIRS = { new Vec3(1, 0, 0), new Vec3(0, 1, 0), new Vec3(1, 0.5, 1), new Vec3(0, 0, -1) };
    static final double[] SPEEDS = { 0.05, 0.2, 0.4, 0.7 };

    @Test
    public void honestRidersWithAnyPingAreNeverCorrected() {
        int runs = 0;
        long checksWithReports = 0;
        for (Vec3 dir : DIRS) {
            for (double speed : SPEEDS) {
                for (long seed = 0; seed < 4; seed++) {
                    setup(seed, dir, speed, LAGS, new boolean[] { true, true, true, true, true },
                            new boolean[] { false, false, false, false, false }, 3);
                    run(600);
                    for (Client c : clients) {
                        assertEquals("dir " + dir + " speed " + speed + " seed " + seed + " lag " + c.lag + c.why, 0, c.corrections);
                        assertFalse("fell off while staying on the deck: lag " + c.lag, c.gone);
                    }
                    runs++;
                }
            }
        }
        assertEquals(64, runs);
    }

    @Test
    public void ridersWhoWalkOrJumpOffTheEdgeAreNotCorrected() {
        for (Vec3 dir : DIRS) {
            for (double speed : SPEEDS) {
                for (long seed = 0; seed < 4; seed++) {
                    setup(seed, dir, speed, LAGS, new boolean[] { true, true, true, true, true },
                            new boolean[] { true, true, true, true, true }, 0);
                    knockChance = 0.03;
                    run(500);
                    knockChance = 0.01;
                    int off = 0;
                    for (Client c : clients) {
                        assertEquals("dir " + dir + " speed " + speed + " seed " + seed + " lag " + c.lag + c.why, 0, c.corrections);
                        if (c.gone) off++;
                    }
                    assertTrue("nobody left the deck: dir " + dir + " speed " + speed, off > 0 || speed < 0.1);
                }
            }
        }
    }

    @Test
    public void ridersWithoutReportsGetTheLooseCheckAndAreNotCorrected() {
        for (Vec3 dir : DIRS) {
            for (double speed : SPEEDS) {
                setup(7, dir, speed, new int[] { 0, 3, 8 }, new boolean[] { false, false, false },
                        new boolean[] { false, false, false }, 0);
                run(400);
                for (Client c : clients) assertEquals("dir " + dir + " speed " + speed + " lag " + c.lag, 0, c.corrections);
            }
        }
    }

    @Test
    public void passingThroughWallsOrFloorsIsCorrectedWithAnyPing() {
        for (double speed : SPEEDS) {
            setup(3, new Vec3(1, 0, 0), speed, LAGS, new boolean[] { true, true, true, true, true },
                    new boolean[] { false, false, false, false, false }, 0);
            // Each client, at some point, claims to stand on the far side of the wall or under the floor.
            int k = 0;
            for (Client c : clients) {
                c.cheats.put(100L + 37 * k, new Vec3(2.5, 1, 8.4)); // beyond the 1-block wall
                c.cheats.put(300L + 41 * k, new Vec3(7.5, -2.0, 3.5)); // below the floor
                k++;
            }
            run(600);
            for (Client c : clients) {
                assertTrue("speed " + speed + " lag " + c.lag + ": corrections " + c.corrections + c.why, c.corrections >= 2);
                assertTrue("speed " + speed + " lag " + c.lag + ": too many corrections " + c.corrections, c.corrections <= 4);
            }
        }
    }

    @Test
    public void everyClientSeesTheOthersWhereTheyAreHoweverFastTheStructureMoves() {
        for (Vec3 dir : DIRS) {
            for (double speed : SPEEDS) {
                for (long seed = 0; seed < 2; seed++) {
                    setup(seed, dir, speed, LAGS, new boolean[] { true, true, true, true, true },
                            new boolean[] { false, false, false, false, false }, 4);
                    run(600);
                    for (Client c : clients) {
                        assertTrue("nothing viewed by lag " + c.lag + ": " + c.viewErrN, c.viewErrN > 1000);
                        assertEquals("dir " + dir + " speed " + speed + " viewer lag " + c.lag
                                + ": views further off than the riders' own walking explains" + c.why, 0, c.viewTooFar);
                        // Mostly within a block or so: players are shown as of their last report.
                        assertTrue("dir " + dir + " speed " + speed + " viewer lag " + c.lag + " mean " + c.viewErrSum / c.viewErrN,
                                c.viewErrSum / c.viewErrN < 1.2);
                    }
                }
            }
        }
    }

    @Test
    public void mobsAreSeenWithinAFewTicksOfWalkingWherever() {
        setup(11, new Vec3(1, 0, 1), 0.7, LAGS, new boolean[] { true, true, true, true, true },
                new boolean[] { false, false, false, false, false }, 6);
        run(600);
        // Mobs only: compare each client's view of mobs to the server's truth at its structure tick.
        for (Client c : clients) {
            long ct = 600 - c.lag;
            for (Mob b : mobs) {
                RemoteRiders.Track t = c.view.tracks().get(b.id);
                assertTrue("mob not shown to lag " + c.lag, t != null);
                Vec3 truth = b.history.get(ct);
                assertTrue("lag " + c.lag + " mob off by " + t.local().sub(truth).length(), t.local().sub(truth).length() < 0.2 * (RemoteRiders.LERP_STEPS + 3));
            }
        }
    }
}

package com.bglandolt.immersivevehicles.core;

import java.util.ArrayDeque;
import java.util.ArrayList;

/**
 * The server's check of one player on one moving structure (review item 2), with no Minecraft
 * classes so lag, several riders, jumping, knockback and leaving the deck can all be simulated
 * headless (RiderSimTest). RiderSyncServer feeds it from the game.
 *
 * Every tick a client's player is on or next to a structure, the client reports which path tick its
 * copy of the structure was at, and where its player stood relative to it. The report arrives just
 * before vanilla's movement packet for the same moment. The server pairs them (report position plus
 * the structure's position at that tick equals the position vanilla accepted), then works out the
 * player's place on the structure from ITS OWN copy of the player's position and checks it against
 * the structure's real block boxes with {@link PlayerDeckCheck}: not inside a block, didn't pass
 * through one since the last check. If that fails it sends the player to a free spot.
 *
 * Players who send no usable reports get a looser check, with the structure's position guessed from
 * their ping. Nothing here loads chunks or reads the world: only the structure's own boxes.
 */
public final class RiderCheck {
    /** Players within this distance of a structure's bounds are checked. */
    public static final double CHECK_MARGIN = 2.5;
    /** Reports older than this (ticks) are dropped unpaired. */
    public static final int REPORT_MAX_AGE = 10;
    /** A report may name a path tick at most this far behind the server's (about a 2 s ping). */
    public static final int MAX_LAG_TICKS = 40;
    /** Reports and their vanilla position must agree this closely (blocks) to be paired. */
    public static final double PAIR_DISTANCE = 0.02;
    /** After a correction, skip checks this many ticks (plus the player's lag) while the teleport lands. */
    public static final int CORRECTION_COOLDOWN = 10;
    /** A checked position older than this (ticks) isn't relayed to other clients. */
    public static final int RELAY_MAX_AGE = 5;
    /** Supported this recently: excused from vanilla's flying kick. */
    public static final int SUPPORTED_GRACE = 20;

    /** What the check needs to know about the structure. */
    public interface Deck {
        DeckGeometry geometry();
        /** The structure's position at a path tick. */
        Vec3 originAt(long tick);
        /**
         * Where the structure was, and which way it faced, at a tick (stage 4). Unturned structures
         * need not override this; turned or steered ones answer from their path or pose history.
         */
        default Pose poseAt(long tick) { return Pose.at(originAt(tick)); }
        /** The server's path tick now. */
        long pathTick();
        /** Blocks per tick. */
        double speed();
        /**
         * The world's blocks around the structure, for the spot a correction puts a player at (only
         * read when a player is corrected). Null: no world blocks (the headless simulations).
         */
        default TerrainCollision.Terrain terrain() { return null; }
    }

    /** Two waypoints further apart than this (structure ticks) aren't swept between. */
    public static final int MAX_SWEEP_GAP = 3;

    /** One player's state on one structure. */
    public static final class State {
        /** {pathTick, time, x, y, z, seen, worldX, worldY, worldZ}: a report and, once known, where vanilla had the player for it. */
        final ArrayDeque<double[]> reports = new ArrayDeque<>();
        /** Feet, structure-local, that passed the check; what other clients are sent. */
        public Vec3 lastChecked;
        /** The structure tick {@link #lastChecked} belongs to. */
        public long lastCheckedTick = Long.MIN_VALUE / 2;
        public long lastCheckedTime = Long.MIN_VALUE / 2;
        public long lastReportTime = Long.MIN_VALUE / 2;
        public long lastSupportedTime = Long.MIN_VALUE / 2;
        public long cooldownUntil;
        /** Feet, world, the last time the player passed a check: a correction's last resort. */
        public Vec3 lastGoodWorld;
        long lastPairedTime;
        public int recentCorrections, totalCorrections;
        long correctionWindowStart;

        public State(long now) {
            lastPairedTime = now; // a newcomer gets one report window before the loose check kicks in
        }
    }

    public enum Action { OK, WAIT, CORRECT }

    public static final class Result {
        public static final Result OK = new Result(Action.OK, null, PlayerDeckCheck.Kind.OK);
        public static final Result WAIT = new Result(Action.WAIT, null, PlayerDeckCheck.Kind.OK);
        public final Action action;
        /** CORRECT: where to put the player's feet, structure-local, in the structure's current frame. */
        public final Vec3 targetLocal;
        public final PlayerDeckCheck.Kind kind;

        Result(Action action, Vec3 targetLocal, PlayerDeckCheck.Kind kind) {
            this.action = action;
            this.targetLocal = targetLocal;
            this.kind = kind;
        }
    }

    private RiderCheck() {}

    /**
     * A client's report: its copy of the structure was at {@code clientTick31} (31 bits, as sent)
     * and its player's feet at this local position. Returns false if the tick is stale or forged.
     *
     * {@code feetNow} is where the server has the player as the report is handled. Reports and
     * vanilla movement packets are handled in the order they were sent (report, move, report, move),
     * so that is vanilla's position for the previous report: it becomes a checked waypoint, and a
     * burst of packets after a lag spike is checked step by step, not as one straight line that
     * could cut a corner.
     */
    public static boolean report(Deck d, State s, long now, int clientTick31, double x, double y, double z, Vec3 feetNow) {
        long tick = PlayerDeckCheck.resolveClientTick(d.pathTick(), clientTick31, MAX_LAG_TICKS);
        if (tick < 0) return false;
        double[] prev = s.reports.peekLast();
        if (prev != null && prev[5] == 0) {
            prev[5] = 1;
            prev[6] = feetNow.x;
            prev[7] = feetNow.y;
            prev[8] = feetNow.z;
        }
        s.lastReportTime = now;
        if (s.reports.size() >= 12) s.reports.removeFirst();
        s.reports.addLast(new double[] { tick, now, x, y, z, 0, 0, 0, 0 });
        return true;
    }

    /**
     * Checks one player at the end of a server tick, before the structure moves, so vanilla's
     * movement packets for this tick are in. {@code feetWorld} is the position the server holds for
     * the player; {@code lagTicks} its one-way lag from its ping.
     */
    public static Result check(Deck d, State s, long now, Vec3 feetWorld, double w, double h, int lagTicks) {
        while (!s.reports.isEmpty() && now - s.reports.peekFirst()[1] > REPORT_MAX_AGE) s.reports.removeFirst();
        if (now < s.cooldownUntil) return Result.WAIT;

        DeckGeometry g = d.geometry();
        // Waypoints: reports whose claimed position is where vanilla had the player (for the newest
        // report, the position the server holds now). The newest such report says which structure
        // tick the server's position belongs to.
        ArrayList<double[]> path = new ArrayList<>(); // {tick, x, y, z}
        int paired = -1, i = 0;
        for (double[] r : s.reports) {
            Vec3 seen = r[5] != 0 ? new Vec3(r[6], r[7], r[8]) : feetWorld;
            Pose o = d.poseAt((long) r[0]);
            if (o.world(new Vec3(r[2], r[3], r[4])).sub(seen).length() < PAIR_DISTANCE) {
                Vec3 l = o.local(seen);
                path.add(new double[] { r[0], l.x, l.y, l.z });
                if (r[5] == 0) paired = i;
            }
            i++;
        }

        PlayerDeckCheck.Verdict v = PlayerDeckCheck.Verdict.OK;
        Vec3 local = null;
        long tick = -1;
        if (paired >= 0) {
            s.lastPairedTime = now;
            for (int k = 0; k <= paired; k++) s.reports.removeFirst(); // used
            Vec3 prev = s.lastChecked;
            long prevTick = s.lastCheckedTick;
            if (now - s.lastCheckedTime > REPORT_MAX_AGE) prev = null;
            for (double[] wp : path) {
                Vec3 l = new Vec3(wp[1], wp[2], wp[3]);
                if (prev != null && wp[0] - prevTick > MAX_SWEEP_GAP) prev = null; // gap: a straight sweep would be wrong
                v = PlayerDeckCheck.check(g, prev, l, w, h);
                if (!v.ok()) break;
                prev = l;
                prevTick = (long) wp[0];
                local = l;
                tick = (long) wp[0];
            }
        } else if (now - s.lastReportTime <= REPORT_MAX_AGE && now - s.lastPairedTime <= REPORT_MAX_AGE) {
            return Result.WAIT; // reports are coming in, just not paired yet this tick
        } else {
            // No usable reports: guess the client's tick from its ping and check loosely.
            int lag = Math.max(0, Math.min(MAX_LAG_TICKS, lagTicks));
            long guess = Math.max(0, d.pathTick() - lag);
            local = d.poseAt(guess).local(feetWorld);
            v = PlayerDeckCheck.checkLoose(g, local, w, h, d.speed() * (lag + 2));
            s.lastChecked = null;
            if (v.ok() && isSupported(d, feetWorld, w, h, guess, 2)) s.lastSupportedTime = now;
            if (v.ok()) s.lastGoodWorld = feetWorld;
            return v.ok() ? Result.OK : correct(d, s, v, feetWorld, w, h, now, lag);
        }

        if (v.ok()) {
            s.lastChecked = local;
            s.lastCheckedTick = tick;
            s.lastCheckedTime = now;
            s.lastGoodWorld = feetWorld;
            if (CarrySolver.isOnOrAbove(g, Vec3.ZERO, PlayerDeckCheck.body(local, w, h), 2.0)) s.lastSupportedTime = now;
            return Result.OK;
        }
        return correct(d, s, v, feetWorld, w, h, now, lagTicks);
    }

    private static Result correct(Deck d, State s, PlayerDeckCheck.Verdict v, Vec3 feetWorld, double w, double h,
                                  long now, int lagTicks) {
        Vec3 target = pickTarget(d, s, v, feetWorld, w, h);
        // The client gets this about half a ping from now, when its copy of the structure is about
        // where the server's is now (it runs half a ping behind), so the current frame is right.
        s.lastChecked = target;
        s.lastCheckedTick = d.pathTick();
        s.lastCheckedTime = now;
        s.reports.clear();
        s.cooldownUntil = now + CORRECTION_COOLDOWN + Math.max(0, lagTicks);
        if (now - s.correctionWindowStart > 200) {
            s.correctionWindowStart = now;
            s.recentCorrections = 0;
        }
        s.recentCorrections++;
        s.totalCorrections++;
        return new Result(Action.CORRECT, target, v.kind);
    }

    /**
     * Where a correction puts the player (feet, structure-local, current frame): the first spot that
     * is free of both the structure and the world's blocks, of
     * <ol>
     * <li>the check's own free spot (pushed out of the structure),</li>
     * <li>on top of the whole structure, if the check found none,</li>
     * <li>where the player last passed a check on this structure (moves with it),</li>
     * <li>where the player last passed a check in the world.</li>
     * </ol>
     * Without the world test a player pushed out of the structure could land in a cliff or a
     * ceiling next to it. An unloaded chunk counts as blocked. If nothing is free, the first
     * choice is used, as before (vanilla then pushes the player out of the world's blocks).
     */
    static Vec3 pickTarget(Deck d, State s, PlayerDeckCheck.Verdict v, Vec3 feetWorld, double w, double h) {
        DeckGeometry g = d.geometry();
        Pose pose = d.poseAt(d.pathTick());
        Vec3 onTop = null;
        if (v.correctedFeet == null) {
            Box b = g.localBounds();
            Vec3 local = pose.local(feetWorld);
            onTop = new Vec3(local.x, b.maxY, local.z); // on top of the whole structure
        }
        Vec3 first = v.correctedFeet != null ? v.correctedFeet : onTop;
        TerrainCollision.Terrain t = d.terrain();
        if (t == null) return first;
        Vec3[] candidates = {
                v.correctedFeet,
                onTop,
                s.lastChecked,
                s.lastGoodWorld == null ? null : pose.local(s.lastGoodWorld),
        };
        for (Vec3 c : candidates) {
            if (c == null) continue;
            Box body = PlayerDeckCheck.body(c, w, h);
            if (PlayerDeckCheck.isInside(g, body)) continue;
            if (!hitsTerrain(t, pose.worldBody(body))) return c;
        }
        return first;
    }

    /** True if the body overlaps a block in the world, or touches a chunk that isn't loaded. */
    static boolean hitsTerrain(TerrainCollision.Terrain t, Box body) {
        java.util.List<Box> boxes = new ArrayList<>();
        int x0 = (int) Math.floor(body.minX), x1 = (int) Math.floor(body.maxX);
        int y0 = (int) Math.floor(body.minY) - 1, y1 = (int) Math.floor(body.maxY); // -1: fences and walls are 1.5 tall
        int z0 = (int) Math.floor(body.minZ), z1 = (int) Math.floor(body.maxZ);
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                if (!t.isLoaded(x, z)) return true;
                for (int y = y0; y <= y1; y++) {
                    boxes.clear();
                    t.addBoxes(x, y, z, body, boxes);
                    for (Box b : boxes) if (PlayerDeckCheck.overlapDepth(body, b) > PlayerDeckCheck.TOLERANCE) return true;
                }
            }
        }
        return false;
    }

    /** Standing on, or within 2 blocks above, the structure at any tick near {@code guess}? */
    private static boolean isSupported(Deck d, Vec3 feetWorld, double w, double h, long guess, int spread) {
        for (long t = guess - spread; t <= guess + spread; t++) {
            if (t < 0) continue;
            Vec3 local = d.poseAt(t).local(feetWorld);
            if (CarrySolver.isOnOrAbove(d.geometry(), Vec3.ZERO, PlayerDeckCheck.body(local, w, h), 2.0)) return true;
        }
        return false;
    }

    /**
     * Should this player be checked against this structure? True if their body is within
     * {@link #CHECK_MARGIN} of where the structure is now, or of where it was a round trip ago (what
     * their reports describe arrives that late), or anywhere between.
     */
    public static boolean isNear(Deck d, Vec3 feetWorld, double w, double h, int lagTicks) {
        int lag = Math.max(0, Math.min(MAX_LAG_TICKS, lagTicks));
        long now = d.pathTick();
        Box b = PlayerDeckCheck.body(feetWorld, w, h);
        DeckGeometry g = d.geometry();
        long back = 2L * lag + 4;
        long step = Math.max(1, back / 8);
        for (long t = now; t >= now - back; t -= step) {
            if (g.worldBounds(d.poseAt(Math.max(0, t))).grow(CHECK_MARGIN).intersects(b)) return true;
        }
        return g.worldBounds(d.poseAt(Math.max(0, now - back))).grow(CHECK_MARGIN).intersects(b);
    }

    /**
     * The server itself is moving this player somewhere else (an ender pearl, /tp, Immersive
     * Combat's Shadow Step, a TQR town scroll, or a correction of ours): called every tick until
     * the client has confirmed it. Forgets the path so far, so the jump is never swept as a walk
     * through the hull and snapped back; where the player lands is still checked (not inside a
     * block) once reports pair again.
     */
    public static void teleported(State s, long now) {
        s.reports.clear();
        s.lastChecked = null;
        s.lastCheckedTick = Long.MIN_VALUE / 2;
        s.lastPairedTime = now; // one report window before the loose check, as for a newcomer
        if (s.cooldownUntil < now + 1) s.cooldownUntil = now + 1;
    }

    /** Excused from vanilla's flying kick: supported recently, or just corrected onto the structure. */
    public static boolean recentlySupported(State s, long now) {
        return now - s.lastSupportedTime <= SUPPORTED_GRACE || now < s.cooldownUntil;
    }

    /** The checked local position to relay to other clients, or null if it's too old. */
    public static Vec3 relay(State s, long now) {
        return s.lastChecked != null && now - s.lastCheckedTime <= RELAY_MAX_AGE ? s.lastChecked : null;
    }
}

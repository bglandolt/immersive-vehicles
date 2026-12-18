package com.bglandolt.immersivevehicles.core;

import java.util.ArrayDeque;
import java.util.Iterator;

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
        /** The server's path tick now. */
        long pathTick();
        /** Blocks per tick. */
        double speed();
    }

    /** One player's state on one structure. */
    public static final class State {
        final ArrayDeque<double[]> reports = new ArrayDeque<>(); // {pathTick, time, x, y, z}
        /** Feet, structure-local, that passed the check; what other clients are sent. */
        public Vec3 lastChecked;
        public long lastCheckedTime = Long.MIN_VALUE / 2;
        public long lastReportTime = Long.MIN_VALUE / 2;
        public long lastSupportedTime = Long.MIN_VALUE / 2;
        public long cooldownUntil;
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
     */
    public static boolean report(Deck d, State s, long now, int clientTick31, double x, double y, double z) {
        long tick = PlayerDeckCheck.resolveClientTick(d.pathTick(), clientTick31, MAX_LAG_TICKS);
        if (tick < 0) return false;
        s.lastReportTime = now;
        if (s.reports.size() >= 4) s.reports.removeFirst();
        s.reports.addLast(new double[] { tick, now, x, y, z });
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
        if (now - s.lastCheckedTime > 2) s.lastChecked = null; // gap: a straight-line sweep would be wrong

        DeckGeometry g = d.geometry();
        // Pair the newest report whose claimed position is the one vanilla accepted.
        long tick = -1;
        for (Iterator<double[]> it = s.reports.descendingIterator(); it.hasNext(); ) {
            double[] r = it.next();
            Vec3 claimed = d.originAt((long) r[0]).add(new Vec3(r[2], r[3], r[4]));
            if (claimed.sub(feetWorld).length() < PAIR_DISTANCE) {
                tick = (long) r[0];
                s.lastPairedTime = now;
                break;
            }
        }

        PlayerDeckCheck.Verdict v;
        Vec3 local;
        if (tick >= 0) {
            local = feetWorld.sub(d.originAt(tick));
            v = PlayerDeckCheck.check(g, s.lastChecked, local, w, h);
        } else if (now - s.lastReportTime <= REPORT_MAX_AGE && now - s.lastPairedTime <= REPORT_MAX_AGE) {
            return Result.WAIT; // reports are coming in, just not paired yet this tick
        } else {
            // No usable reports: guess the client's tick from its ping and check loosely.
            int lag = Math.max(0, Math.min(MAX_LAG_TICKS, lagTicks));
            long guess = Math.max(0, d.pathTick() - lag);
            local = feetWorld.sub(d.originAt(guess));
            v = PlayerDeckCheck.checkLoose(g, local, w, h, d.speed() * (lag + 2));
            s.lastChecked = null;
            if (v.ok() && isSupported(d, feetWorld, w, h, guess, 2)) s.lastSupportedTime = now;
            return v.ok() ? Result.OK : correct(d, s, v, feetWorld, now, lag);
        }

        if (v.ok()) {
            s.lastChecked = local;
            s.lastCheckedTime = now;
            if (CarrySolver.isOnOrAbove(g, Vec3.ZERO, PlayerDeckCheck.body(local, w, h), 2.0)) s.lastSupportedTime = now;
            return Result.OK;
        }
        return correct(d, s, v, feetWorld, now, lagTicks);
    }

    private static Result correct(Deck d, State s, PlayerDeckCheck.Verdict v, Vec3 feetWorld, long now, int lagTicks) {
        Vec3 target = v.correctedFeet;
        if (target == null) {
            Box b = d.geometry().localBounds();
            Vec3 local = feetWorld.sub(d.originAt(d.pathTick()));
            target = new Vec3(local.x, b.maxY, local.z); // on top of the whole structure
        }
        // The client gets this about half a ping from now, when its copy of the structure is about
        // where the server's is now (it runs half a ping behind), so the current frame is right.
        s.lastChecked = target;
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

    /** Standing on, or within 2 blocks above, the structure at any tick near {@code guess}? */
    private static boolean isSupported(Deck d, Vec3 feetWorld, double w, double h, long guess, int spread) {
        for (long t = guess - spread; t <= guess + spread; t++) {
            if (t < 0) continue;
            Vec3 local = feetWorld.sub(d.originAt(t));
            if (CarrySolver.isOnOrAbove(d.geometry(), Vec3.ZERO, PlayerDeckCheck.body(local, w, h), 2.0)) return true;
        }
        return false;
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

package com.bglandolt.immersivevehicles.core;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Where other players and mobs stand on one deck, as seen by a client that only hears about them
 * from the server. Positions are deck-local (entity position minus deck origin), so once the
 * client adds its own deck origin they sit exactly on its copy of the deck, whatever the network
 * delay. Without this, everyone else on a moving deck trails behind it by their ping.
 *
 * Idea from Immersive Vehicles' newer rider sync (ideas only, written fresh): a short lerp to each
 * new local position, and a timeout so riders go back to vanilla movement if packets stop.
 *
 * Pure maths, no Minecraft classes. One instance per deck on the client.
 */
public final class RemoteRiders {
    /** Ticks to glide from the old local position to a newly received one. */
    public static final int LERP_STEPS = 3;
    /** Drop every rider if no packet arrives for this many ticks (deck out of range, server lag). */
    public static final int TIMEOUT_TICKS = 10;

    /** One rider's lerp state. */
    public static final class Track {
        double x, y, z;
        double tx, ty, tz;
        int steps;

        Track(double x, double y, double z) {
            this.x = this.tx = x;
            this.y = this.ty = y;
            this.z = this.tz = z;
        }

        void target(double nx, double ny, double nz) {
            tx = nx;
            ty = ny;
            tz = nz;
            steps = LERP_STEPS;
        }

        void step() {
            if (steps <= 0) return;
            x += (tx - x) / steps;
            y += (ty - y) / steps;
            z += (tz - z) / steps;
            steps--;
        }

        public Vec3 local() { return new Vec3(x, y, z); }
    }

    private final Map<Integer, Track> tracks = new HashMap<>();
    private int age;

    /**
     * A new packet: the full list of riders on this deck right now. Riders not in it are dropped
     * (they stepped off). A rider seen for the first time snaps to its position; others glide.
     */
    public void receive(int[] ids, float[] xyz) {
        Map<Integer, Track> keep = new HashMap<>();
        for (int i = 0; i < ids.length; i++) {
            double x = xyz[i * 3], y = xyz[i * 3 + 1], z = xyz[i * 3 + 2];
            Track t = tracks.get(ids[i]);
            if (t == null) t = new Track(x, y, z);
            else t.target(x, y, z);
            keep.put(ids[i], t);
        }
        tracks.clear();
        tracks.putAll(keep);
        age = 0;
    }

    /** Advance one client tick. Returns false once timed out (the caller can forget this deck). */
    public boolean tick() {
        if (++age > TIMEOUT_TICKS) {
            tracks.clear();
            return false;
        }
        for (Track t : tracks.values()) t.step();
        return true;
    }

    public Map<Integer, Track> tracks() { return Collections.unmodifiableMap(tracks); }

    public boolean isEmpty() { return tracks.isEmpty(); }

    /**
     * Server-side sanity check for a position a client reports for its own player: keep it inside
     * the deck's local bounds, widened by {@code side} sideways and {@code above} upwards, so a
     * modified client can't make itself appear far from the deck on everyone else's screen.
     */
    public static Vec3 clamp(Box localBounds, Vec3 p, double side, double above) {
        return new Vec3(
                Math.max(localBounds.minX - side, Math.min(localBounds.maxX + side, p.x)),
                Math.max(localBounds.minY - 1, Math.min(localBounds.maxY + above, p.y)),
                Math.max(localBounds.minZ - side, Math.min(localBounds.maxZ + side, p.z)));
    }
}

package com.bglandolt.immersivevehicles.core;

/**
 * The last {@link #SIZE} poses of a steered structure, by tick (stage 5). A steered structure's
 * pose isn't a function of the tick any more, so the server keeps where it was at each recent tick:
 * a client's report names the tick its copy was at, and the rider check reads that pose here,
 * exactly as it reads a path structure's pose from its path. Clients keep the poses they were sent
 * the same way, and play them back a little behind the newest.
 */
public final class PoseHistory {
    /** Covers the rider check's oldest report (40 ticks), clients' buffer and a still ship's 5-tick sends. */
    public static final int SIZE = 64;
    private final Pose[] poses = new Pose[SIZE];
    private final long[] ticks = new long[SIZE];
    private long newest = Long.MIN_VALUE;

    public PoseHistory() {
        java.util.Arrays.fill(ticks, Long.MIN_VALUE);
    }

    public void put(long tick, Pose pose) {
        int i = (int) Math.floorMod(tick, (long) SIZE);
        poses[i] = pose;
        ticks[i] = tick;
        if (tick > newest) newest = tick;
    }

    /** The pose at exactly this tick, or null if it isn't held. */
    public Pose exact(long tick) {
        int i = (int) Math.floorMod(tick, (long) SIZE);
        return ticks[i] == tick ? poses[i] : null;
    }

    /**
     * The pose at this tick, or else the latest held before it, or else the oldest held: a client's
     * view that skipped ticks still had the pose of the last one it saw.
     */
    public Pose at(long tick) {
        Pose p = exact(tick);
        if (p != null) return p;
        Pose before = null, oldest = null;
        long bt = Long.MIN_VALUE, ot = Long.MAX_VALUE;
        for (int i = 0; i < SIZE; i++) {
            if (poses[i] == null) continue;
            if (ticks[i] <= tick && ticks[i] > bt) { bt = ticks[i]; before = poses[i]; }
            if (ticks[i] < ot) { ot = ticks[i]; oldest = poses[i]; }
        }
        return before != null ? before : oldest;
    }

    public long newestTick() { return newest; }

    /**
     * A client's next tick to show, from the one it shows now: one on, while that stays at least
     * {@code delay} ticks behind the newest pose held (a jitter buffer); held where it is when
     * nothing newer has come; straight to that point when more than {@code catchUp} behind.
     */
    public long playBackTick(long current, int delay, int catchUp) {
        if (isEmpty()) return current;
        long want = newest - delay;
        long next = want - current > catchUp ? want : current + 1;
        return next > want ? current : next;
    }

    public boolean isEmpty() { return newest == Long.MIN_VALUE; }

    public void clear() {
        java.util.Arrays.fill(poses, null);
        java.util.Arrays.fill(ticks, Long.MIN_VALUE);
        newest = Long.MIN_VALUE;
    }
}

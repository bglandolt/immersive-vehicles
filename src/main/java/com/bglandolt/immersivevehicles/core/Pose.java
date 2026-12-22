package com.bglandolt.immersivevehicles.core;

/**
 * Where a structure is and which way it faces (stage 4): an origin plus a turn (yaw) about a fixed
 * pivot. The origin is where the structure's local corner (0, 0, 0) is while it faces yaw 0; the
 * pivot is the middle of its block footprint, so turning in place neither moves the origin nor
 * swings the hull about a corner.
 *
 * <pre>
 * world(p) = origin + pivot + R(yaw) (p - pivot)        local(w) is the inverse
 * R(yaw):  x' = x cos - z sin,   z' = x sin + z cos      (Minecraft's yaw, degrees)
 * </pre>
 *
 * That turn matches Minecraft's own yaw (0 faces +Z, 90 faces -X), so adding the structure's turn
 * to a rider's rotationYaw keeps them facing the same way on the deck.
 *
 * <ul>
 * <li><b>Yaw 0 is exactly the old code.</b> {@code world(p)} is then {@code origin + p}, bit for bit,
 * so a structure that never turns behaves as it did before turning existed.</li>
 * <li><b>Quarter turns are exact.</b> At 90, 180 and 270 the cosine and sine are set to 0 and 1 by
 * hand (the library's cos(90) is 6e-17, not 0), so the structure's boxes stay square to the world
 * with no rounding and vanilla's own collision can use them.</li>
 * <li>StrictMath throughout: every computer and both sides get the same numbers for the same yaw,
 * which is what lets the server pair a client's report with its own pose.</li>
 * </ul>
 *
 * Bodies (players, mobs, items) are upright cylinders here: a body's box in the deck's frame is a
 * square of its own width around its turned middle, at any angle. That is how a body looks the
 * same from any direction, and both the client's collision and the server's check use it.
 */
public final class Pose {
    public final Vec3 origin;
    /** Degrees, any value; turning is continuous (0 then 361 is a full turn and one degree). */
    public final double yaw;
    /** Deck-local turning point (y is always 0). */
    public final Vec3 pivot;
    private final double cos, sin;
    /** Quarter turns (0 to 3) when the yaw is a whole number of them, else -1. */
    public final int quarter;

    /** Within this many degrees of a quarter turn, the pose is treated as exactly on it. */
    public static final double QUARTER_EPSILON = 1.0E-9;

    public Pose(Vec3 origin, double yaw, Vec3 pivot) {
        this.origin = origin;
        this.yaw = yaw;
        this.pivot = new Vec3(pivot.x, 0, pivot.z);
        double q = yaw / 90.0;
        long rq = Math.round(q);
        if (Math.abs(q - rq) * 90.0 < QUARTER_EPSILON) {
            int k = (int) (((rq % 4) + 4) % 4);
            this.quarter = k;
            this.cos = k == 0 ? 1 : k == 2 ? -1 : 0;
            this.sin = k == 1 ? 1 : k == 3 ? -1 : 0;
        } else {
            this.quarter = -1;
            double r = StrictMath.toRadians(yaw);
            this.cos = StrictMath.cos(r);
            this.sin = StrictMath.sin(r);
        }
    }

    /** An unturned pose: the structure as it was before turning existed. */
    public static Pose at(Vec3 origin) {
        return new Pose(origin, 0, Vec3.ZERO);
    }

    /** The pivot for a structure grid of this footprint: the middle of its blocks. */
    public static Vec3 pivotFor(int sizeX, int sizeZ) {
        return new Vec3(sizeX / 2.0, 0, sizeZ / 2.0);
    }

    public Pose withOrigin(Vec3 o) { return new Pose(o, yaw, pivot); }

    public Pose withYaw(double y) { return new Pose(origin, y, pivot); }

    /** Facing yaw 0 exactly: every transform is a plain offset by the origin. */
    public boolean isUnturned() { return quarter == 0; }

    /** On a quarter turn (0 included): turned boxes are still square to the world, exactly. */
    public boolean isSquare() { return quarter >= 0; }

    public double cos() { return cos; }

    public double sin() { return sin; }

    // ------------------------------------------------------------------ points and vectors

    public Vec3 world(Vec3 local) {
        if (quarter == 0) return origin.add(local);
        double px = local.x - pivot.x, pz = local.z - pivot.z;
        return new Vec3(origin.x + pivot.x + px * cos - pz * sin, origin.y + local.y,
                origin.z + pivot.z + px * sin + pz * cos);
    }

    public Vec3 local(Vec3 world) {
        if (quarter == 0) return world.sub(origin);
        double wx = world.x - origin.x - pivot.x, wz = world.z - origin.z - pivot.z;
        return new Vec3(pivot.x + wx * cos + wz * sin, world.y - origin.y, pivot.z - wx * sin + wz * cos);
    }

    /** A direction (velocity, displacement) from the deck's frame to the world's. */
    public Vec3 worldVec(Vec3 v) {
        if (quarter == 0) return v;
        return new Vec3(v.x * cos - v.z * sin, v.y, v.x * sin + v.z * cos);
    }

    /** A direction from the world's frame to the deck's. */
    public Vec3 localVec(Vec3 v) {
        if (quarter == 0) return v;
        return new Vec3(v.x * cos + v.z * sin, v.y, -v.x * sin + v.z * cos);
    }

    // ------------------------------------------------------------------ boxes

    /**
     * A body's box (players, mobs, items) from the world into the deck's frame: the square of its
     * width around its turned middle. Unturned: the box offset by the origin, exactly.
     */
    public Box localBody(Box worldBody) {
        if (quarter == 0) return worldBody.offset(-origin.x, -origin.y, -origin.z);
        return turnBody(worldBody, false);
    }

    /** A body's box from the deck's frame into the world: the inverse of {@link #localBody}. */
    public Box worldBody(Box localBody) {
        if (quarter == 0) return localBody.offset(origin.x, origin.y, origin.z);
        return turnBody(localBody, true);
    }

    private Box turnBody(Box b, boolean toWorld) {
        double hx = (b.maxX - b.minX) / 2, hz = (b.maxZ - b.minZ) / 2;
        Vec3 c = new Vec3((b.minX + b.maxX) / 2, b.minY, (b.minZ + b.maxZ) / 2);
        Vec3 t = toWorld ? world(c) : local(c);
        double h = Math.max(hx, hz);
        return new Box(t.x - h, t.y, t.z - h, t.x + h, t.y + (b.maxY - b.minY), t.z + h);
    }

    /**
     * A structure box (a block's shape) from the deck's frame into the world, as the smallest box
     * square to the world around it. Exact on a quarter turn; bigger than the block at any other
     * angle, so only used for bounds and for the quarter-turn collision vanilla gets.
     */
    public Box worldBounds(Box local) {
        if (quarter == 0) return local.offset(origin.x, origin.y, origin.z);
        return turnCorners(local, true);
    }

    /** The smallest deck-local box holding a world box: for finding which of the deck's boxes are near. */
    public Box localBounds(Box world) {
        if (quarter == 0) return world.offset(-origin.x, -origin.y, -origin.z);
        return turnCorners(world, false);
    }

    private Box turnCorners(Box b, boolean toWorld) {
        double minX = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        double dy = toWorld ? origin.y : -origin.y;
        for (int i = 0; i < 4; i++) {
            Vec3 p = new Vec3((i & 1) == 0 ? b.minX : b.maxX, 0, (i & 2) == 0 ? b.minZ : b.maxZ);
            Vec3 t = toWorld ? world(p) : local(p);
            minX = Math.min(minX, t.x);
            maxX = Math.max(maxX, t.x);
            minZ = Math.min(minZ, t.z);
            maxZ = Math.max(maxZ, t.z);
        }
        return new Box(minX, b.minY + dy, minZ, maxX, b.maxY + dy, maxZ);
    }

    /** Largest distance from the pivot to a corner of {@code localBounds}, in the horizontal plane. */
    public static double radius(Box localBounds, Vec3 pivot) {
        double dx = Math.max(Math.abs(localBounds.minX - pivot.x), Math.abs(localBounds.maxX - pivot.x));
        double dz = Math.max(Math.abs(localBounds.minZ - pivot.z), Math.abs(localBounds.maxZ - pivot.z));
        return Math.sqrt(dx * dx + dz * dz);
    }

    /** A turn may move the hull's far corner at most this far in a tick, so it can't skip over a thin post. */
    public static final double MAX_EDGE_STEP = 0.8;
    /** Fastest turn for any structure, degrees a tick (a small one could otherwise spin very fast). */
    public static final double MAX_TURN_RATE = 6.0;

    /** Fastest turn, degrees a tick, for a hull reaching {@code radius} blocks from its pivot. */
    public static double maxTurnRate(double radius) {
        if (radius <= 0) return MAX_TURN_RATE;
        return Math.min(MAX_TURN_RATE, StrictMath.toDegrees(MAX_EDGE_STEP / radius));
    }

    /** The difference {@code to - from} in degrees, between -180 and 180. */
    public static double yawDelta(double from, double to) {
        double d = (to - from) % 360.0;
        if (d > 180) d -= 360;
        if (d <= -180) d += 360;
        return d;
    }

    @Override
    public String toString() {
        return String.format("Pose[%s yaw %.3f pivot %s]", origin, yaw, pivot);
    }
}

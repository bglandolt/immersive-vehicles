package com.bglandolt.immersivevehicles.core;

/** Tiny immutable vector, Minecraft-free. */
public final class Vec3 {
    public static final Vec3 ZERO = new Vec3(0, 0, 0);
    public final double x, y, z;

    public Vec3(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public Vec3 add(Vec3 o) { return new Vec3(x + o.x, y + o.y, z + o.z); }

    public Vec3 sub(Vec3 o) { return new Vec3(x - o.x, y - o.y, z - o.z); }

    public Vec3 scale(double s) { return new Vec3(x * s, y * s, z * s); }

    /** Exactly the same three numbers. */
    public boolean equals3(Vec3 o) { return x == o.x && y == o.y && z == o.z; }

    public double length() { return Math.sqrt(x * x + y * y + z * z); }

    public Vec3 normalize() {
        double l = length();
        return l < 1.0E-9 ? ZERO : scale(1.0 / l);
    }

    @Override
    public String toString() {
        return String.format("(%.4f, %.4f, %.4f)", x, y, z);
    }
}

package com.bglandolt.immersivevehicles.core;

/**
 * Where a look meets the blocks of a structure, in the structure's own frame: the first block along
 * a ray whose own shape it hits. By shape and not by cell, as vanilla's crosshair does it: a torch
 * beside the helmsman's head, or a carpet under the wheel, fills a small part of its cell, and must
 * not take the click meant for the wheel or chest behind it.
 */
public final class CellTrace {
    private CellTrace() {}

    /** The shape a block can be clicked by, structure-local. Null: its whole cell. */
    public interface Shapes {
        Box at(int x, int y, int z);
    }

    public static final class Hit {
        public final int x, y, z;
        /** Along the ray, in the ray direction's own lengths. */
        public final double distance;

        Hit(int x, int y, int z, double distance) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.distance = distance;
        }
    }

    /** The first block the ray (o + t d) hits, for t up to {@code reach}; or null. */
    public static Hit first(BlockGrid grid, Shapes shapes, Vec3 o, Vec3 d, double reach) {
        double t0 = enter(o, d, new Box(0, 0, 0, grid.sizeX, grid.sizeY, grid.sizeZ));
        if (t0 < 0 || t0 > reach) return null;
        double px = o.x + d.x * t0, py = o.y + d.y * t0, pz = o.z + d.z * t0;
        int x = clampCell(px, d.x, grid.sizeX), y = clampCell(py, d.y, grid.sizeY), z = clampCell(pz, d.z, grid.sizeZ);
        int sx = d.x > 0 ? 1 : -1, sy = d.y > 0 ? 1 : -1, sz = d.z > 0 ? 1 : -1;
        double dx = Math.abs(d.x) < 1e-12 ? Double.MAX_VALUE : Math.abs(1 / d.x);
        double dy = Math.abs(d.y) < 1e-12 ? Double.MAX_VALUE : Math.abs(1 / d.y);
        double dz = Math.abs(d.z) < 1e-12 ? Double.MAX_VALUE : Math.abs(1 / d.z);
        double nx = Math.abs(d.x) < 1e-12 ? Double.MAX_VALUE : t0 + ((sx > 0 ? x + 1 - px : px - x) * dx);
        double ny = Math.abs(d.y) < 1e-12 ? Double.MAX_VALUE : t0 + ((sy > 0 ? y + 1 - py : py - y) * dy);
        double nz = Math.abs(d.z) < 1e-12 ? Double.MAX_VALUE : t0 + ((sz > 0 ? z + 1 - pz : pz - z) * dz);
        double t = t0;
        while (t <= reach && grid.inside(x, y, z)) {
            if (grid.get(x, y, z) != 0) {
                Box shape = shapes.at(x, y, z);
                double at = enter(o, d, shape != null ? shape : new Box(x, y, z, x + 1, y + 1, z + 1));
                if (at >= 0 && at <= reach) return new Hit(x, y, z, at);
            }
            if (nx <= ny && nx <= nz) { t = nx; nx += dx; x += sx; }
            else if (ny <= nz) { t = ny; ny += dy; y += sy; }
            else { t = nz; nz += dz; z += sz; }
        }
        return null;
    }

    private static int clampCell(double p, double d, int size) {
        int c = (int) Math.floor(p);
        if (d < 0 && p == Math.floor(p)) c--; // entering through a far face going backwards
        return Math.max(0, Math.min(size - 1, c));
    }

    /** Where the ray enters the box: 0 if it starts inside, -1 if it misses. */
    static double enter(Vec3 o, Vec3 d, Box b) {
        double t0 = 0, t1 = Double.MAX_VALUE;
        double[] os = {o.x, o.y, o.z}, ds = {d.x, d.y, d.z}, lo = {b.minX, b.minY, b.minZ}, hi = {b.maxX, b.maxY, b.maxZ};
        for (int i = 0; i < 3; i++) {
            if (Math.abs(ds[i]) < 1.0E-12) {
                if (os[i] < lo[i] || os[i] > hi[i]) return -1;
                continue;
            }
            double p = (lo[i] - os[i]) / ds[i], q = (hi[i] - os[i]) / ds[i];
            t0 = Math.max(t0, Math.min(p, q));
            t1 = Math.min(t1, Math.max(p, q));
            if (t0 > t1) return -1;
        }
        return t0;
    }
}

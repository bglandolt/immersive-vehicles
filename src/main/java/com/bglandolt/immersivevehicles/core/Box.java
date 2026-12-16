package com.bglandolt.immersivevehicles.core;

/**
 * Immutable axis-aligned box. Minecraft-free on purpose so the deck maths can be unit-tested
 * without a game. The three offset methods copy vanilla 1.12 AxisAlignedBB behaviour exactly
 * (same strict comparisons), so what the headless tests prove carries over to the game.
 * {@code this} is the obstacle, {@code mover} is the moving entity box.
 */
public final class Box {
    public final double minX, minY, minZ, maxX, maxY, maxZ;

    public Box(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        this.minX = Math.min(minX, maxX);
        this.minY = Math.min(minY, maxY);
        this.minZ = Math.min(minZ, maxZ);
        this.maxX = Math.max(minX, maxX);
        this.maxY = Math.max(minY, maxY);
        this.maxZ = Math.max(minZ, maxZ);
    }

    public Box offset(double x, double y, double z) {
        return new Box(minX + x, minY + y, minZ + z, maxX + x, maxY + y, maxZ + z);
    }

    public Box grow(double d) {
        return new Box(minX - d, minY - d, minZ - d, maxX + d, maxY + d, maxZ + d);
    }

    /** Union of two boxes (smallest box containing both). */
    public Box union(Box o) {
        return new Box(Math.min(minX, o.minX), Math.min(minY, o.minY), Math.min(minZ, o.minZ),
                Math.max(maxX, o.maxX), Math.max(maxY, o.maxY), Math.max(maxZ, o.maxZ));
    }

    public boolean intersects(Box o) {
        return minX < o.maxX && maxX > o.minX && minY < o.maxY && maxY > o.minY && minZ < o.maxZ && maxZ > o.minZ;
    }

    /** Strict overlap in the horizontal plane only. */
    public boolean overlapsXZ(Box o) {
        return minX < o.maxX && maxX > o.minX && minZ < o.maxZ && maxZ > o.minZ;
    }

    public double calculateXOffset(Box mover, double offsetX) {
        if (mover.maxY > minY && mover.minY < maxY && mover.maxZ > minZ && mover.minZ < maxZ) {
            if (offsetX > 0.0D && mover.maxX <= minX) {
                double d = minX - mover.maxX;
                if (d < offsetX) offsetX = d;
            } else if (offsetX < 0.0D && mover.minX >= maxX) {
                double d = maxX - mover.minX;
                if (d > offsetX) offsetX = d;
            }
        }
        return offsetX;
    }

    public double calculateYOffset(Box mover, double offsetY) {
        if (mover.maxX > minX && mover.minX < maxX && mover.maxZ > minZ && mover.minZ < maxZ) {
            if (offsetY > 0.0D && mover.maxY <= minY) {
                double d = minY - mover.maxY;
                if (d < offsetY) offsetY = d;
            } else if (offsetY < 0.0D && mover.minY >= maxY) {
                double d = maxY - mover.minY;
                if (d > offsetY) offsetY = d;
            }
        }
        return offsetY;
    }

    public double calculateZOffset(Box mover, double offsetZ) {
        if (mover.maxX > minX && mover.minX < maxX && mover.maxY > minY && mover.minY < maxY) {
            if (offsetZ > 0.0D && mover.maxZ <= minZ) {
                double d = minZ - mover.maxZ;
                if (d < offsetZ) offsetZ = d;
            } else if (offsetZ < 0.0D && mover.minZ >= maxZ) {
                double d = maxZ - mover.minZ;
                if (d > offsetZ) offsetZ = d;
            }
        }
        return offsetZ;
    }

    @Override
    public String toString() {
        return String.format("Box[%.4f,%.4f,%.4f -> %.4f,%.4f,%.4f]", minX, minY, minZ, maxX, maxY, maxZ);
    }
}

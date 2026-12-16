package com.bglandolt.immersivevehicles.deck;

import com.bglandolt.immersivevehicles.core.Box;
import com.bglandolt.immersivevehicles.core.Vec3;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.AxisAlignedBB;

/** Conversions between the Minecraft-free core types and Minecraft's. */
public final class McBox {
    private McBox() {}

    public static Box of(AxisAlignedBB bb) {
        return new Box(bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ);
    }

    public static AxisAlignedBB toMc(Box b) {
        return new AxisAlignedBB(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ);
    }

    public static Vec3 pos(Entity e) {
        return new Vec3(e.posX, e.posY, e.posZ);
    }
}

package com.bglandolt.immersivevehicles.deck;

import com.bglandolt.immersivevehicles.core.Box;
import com.bglandolt.immersivevehicles.core.LocalMove;
import com.bglandolt.immersivevehicles.core.Pose;
import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.AxisAlignedBB;

/**
 * Stage 4: an entity's move this tick against a structure that isn't on a quarter turn, in the
 * structure's own frame ({@link LocalMove}). Vanilla's {@code Entity.move} only knows boxes square
 * to the world, so DeckEvents leaves such a structure out of vanilla's collision and vanilla moves
 * the entity against terrain only. This then replays the same move, from where the entity started
 * the tick ({@code lastTickPos}: the world sets it before the entity's update, and the carry only
 * ever sets the position) against the structure's boxes, and puts the result back with the flags
 * vanilla would have set: on the ground (so it can jump next tick), bumped sideways (so mob AI
 * turns or jumps), vertical speed and fall distance.
 *
 * Terrain stays safe: the result is checked once against the world's blocks. If it would be inside
 * a block (a rider brushing a cliff beside the deck), the entity keeps vanilla's terrain-only move.
 *
 * No coremod, no mixin. Runs on the server for mobs, items and orbs (DeckTicker, END of the world
 * tick, before the deck turns) and on the client for its own player (ClientDeckEvents, before the
 * player's report and movement packet), so the server never sees a position that sank into the floor.
 */
public final class TurnedDeckCollision {
    private TurnedDeckCollision() {}

    /** A move longer than this (blocks) is a teleport, not a step: left alone. */
    private static final double MAX_STEP = 4.0;

    public static void resolve(Entity e, EntityMovingPlatform deck, Pose pose) {
        if (pose.isSquare() || e.noClip || e.isRiding()) return;
        double sx = e.lastTickPosX, sy = e.lastTickPosY, sz = e.lastTickPosZ;
        double dx = e.posX - sx, dy = e.posY - sy, dz = e.posZ - sz;
        if (dx * dx + dy * dy + dz * dz > MAX_STEP * MAX_STEP) return;
        AxisAlignedBB bb = e.getEntityBoundingBox();
        double hw = (bb.maxX - bb.minX) / 2, h = bb.maxY - bb.minY;
        Box start = new Box(sx - hw, sy, sz - hw, sx + hw, sy + h, sz + hw);
        Box reach = start.union(start.offset(dx, dy, dz)).grow(1);
        if (!deck.getGeometry().worldBounds(pose).intersects(reach)) return;

        Box localStart = pose.localBody(start);
        Vec3 ld = pose.localVec(new Vec3(dx, dy, dz));
        boolean wasOnGround = e.onGround || e.collidedVertically;
        LocalMove.Result r = LocalMove.move(deck.getGeometry(), localStart, ld.x, ld.y, ld.z, e.stepHeight, wasOnGround);
        if (!r.touched) return;
        Box w = pose.worldBody(r.box);
        double nx = (w.minX + w.maxX) / 2, ny = w.minY, nz = (w.minZ + w.maxZ) / 2;
        AxisAlignedBB target = new AxisAlignedBB(nx - hw, ny, nz - hw, nx + hw, ny + h, nz + hw);
        if (e.world.collidesWithAnyBlock(target)) return; // terrain in the way: vanilla's terrain-only result stands
        e.setPosition(nx, ny, nz);
        if (r.onGround) {
            e.onGround = true;
            e.collidedVertically = true;
            if (e.motionY < 0) e.motionY = 0;
            // Landing, as vanilla's fall state does it: a real fall onto the deck still hurts.
            if (e.fallDistance > 0) e.fall(e.fallDistance, 1.0F);
            e.fallDistance = 0;
        }
        if (r.hitCeiling) {
            e.collidedVertically = true;
            if (e.motionY > 0) e.motionY = 0;
        }
        if (r.collidedX || r.collidedZ) {
            e.collidedHorizontally = true;
            Vec3 m = pose.localVec(new Vec3(e.motionX, 0, e.motionZ));
            Vec3 back = pose.worldVec(new Vec3(r.collidedX ? 0 : m.x, 0, r.collidedZ ? 0 : m.z));
            e.motionX = back.x;
            e.motionZ = back.z;
        }
        e.collided = e.collidedHorizontally || e.collidedVertically;
    }
}

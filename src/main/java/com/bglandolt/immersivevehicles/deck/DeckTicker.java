package com.bglandolt.immersivevehicles.deck;

import com.bglandolt.immersivevehicles.core.Box;
import com.bglandolt.immersivevehicles.core.CarrySolver;
import com.bglandolt.immersivevehicles.core.DeckGeometry;
import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.MoverType;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.item.EntityXPOrb;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.world.World;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Moves decks and carries what stands on them. Runs once per world per tick, at the END of the
 * tick, after every entity (players and mobs included) has done its own movement against the
 * deck's start-of-tick position. That ordering is what the headless tests check
 * (DeckSimulationTest) and it makes the carry independent of entity update order.
 *
 * Who carries whom:
 * <ul>
 * <li>Server: every carryable non-player entity (mobs, items, XP orbs).</li>
 * <li>Client: the local player, plus items and XP orbs (cosmetic). In Minecraft 1.12 the client
 * owns its player's position and the server checks it; carrying players on the server would fight
 * the client and cause rubberbanding. Other players and mobs arrive on the client from the server
 * as usual.</li>
 * </ul>
 * A deck that may not move this tick still runs the carry, by zero: the hold step (CarrySolver).
 * Server only, before the move: players near the deck are checked against it (RiderSyncServer),
 * and a deck whose next position is in an unloaded chunk waits. Both sides: a deck whose next
 * step would hit terrain or another deck, or carry a rider into terrain, doesn't take it (the
 * server turns it back; see EntityMovingPlatform#mayMove). Decks move one after another, so each
 * checks against the others' latest positions.
 *
 * Cost: nothing for worlds without decks; otherwise one entity query per deck per tick.
 */
public final class DeckTicker {
    private DeckTicker() {}

    public static void tickWorld(World world, @Nullable EntityPlayer localPlayer) {
        List<EntityMovingPlatform> decks = DeckRegistry.get(world);
        if (decks.isEmpty()) return;
        for (EntityMovingPlatform deck : new ArrayList<>(decks)) {
            if (deck.isDead || !deck.hasPath() || !deck.updatedThisTick) {
                deck.ticksSinceWorldUpdate++;
                continue;
            }
            deck.updatedThisTick = false;
            if (!world.isRemote) {
                // Vanilla's movement packets for this tick are in, and the deck hasn't moved yet:
                // the moment to check players against it (review item 2).
                RiderSyncServer.checkPlayers(world, deck);
            }
            if (!deck.mayMove()) {
                // Server: the next chunk isn't loaded (wait at the edge rather than move into it and
                // be lost, review item 3), or terrain or another structure is in the way both ways
                // (review item 4). Client: blocked until the server's turn-back arrives. The deck
                // doesn't move, but whoever is aboard still gets the hold step (a carry by zero):
                // anything whose feet ended up in the floor is put back on top. Without it a mob
                // that sank a little (it ticked before the deck after a chunk load) kept sinking,
                // and fell through, for as long as the deck waited.
                if (!world.isRemote && world.getTotalWorldTime() % 20 == 0) deck.syncNow();
                Vec3 here = deck.getOrigin();
                carryAll(world, deck, here, here, localPlayer);
                continue;
            }
            Vec3 oldO = deck.advance();
            Vec3 newO = deck.getOrigin();
            carryAll(world, deck, oldO, newO, localPlayer);
        }
        DeckRegistry.prune(world);
    }

    private static void carryAll(World world, EntityMovingPlatform deck, Vec3 oldO, Vec3 newO,
                                 @Nullable EntityPlayer localPlayer) {
        DeckGeometry g = deck.getGeometry();
        Box a = g.worldBounds(oldO).union(g.worldBounds(newO));
        AxisAlignedBB query = new AxisAlignedBB(a.minX - 1, a.minY - 1, a.minZ - 1,
                a.maxX + 1, a.maxY + CarrySolver.AIR_CARRY_HEIGHT + 2, a.maxZ + 1);
        Set<Integer> now = new HashSet<>();
        Set<Integer> seen = new HashSet<>();
        for (Entity e : world.getEntitiesWithinAABBExcludingEntity(deck, query)) {
            seen.add(e.getEntityId());
            if (isCarryable(world, e, localPlayer)) carry(deck, oldO, newO, e, now);
            else if (isServerPlayerAboard(world, e)) trackServerPlayer(deck, oldO, newO, e, now);
        }
        // Entities carried last tick but now high above the deck (mid-jump on a falling deck).
        for (Integer id : deck.attached) {
            if (seen.contains(id)) continue;
            Entity e = world.getEntityByID(id);
            if (e == null) continue;
            if (isCarryable(world, e, localPlayer)) carry(deck, oldO, newO, e, now);
            else if (isServerPlayerAboard(world, e)) trackServerPlayer(deck, oldO, newO, e, now);
        }
        keepMomentumOnLeaving(world, deck, oldO, newO, now, localPlayer);
        deck.attached = now;
        if (!world.isRemote) RiderSyncServer.send(world, deck, newO, now);
    }

    /**
     * Something that was riding the deck last tick and isn't now (walked or was knocked off the
     * edge, or rose too far above it) keeps the deck's speed, so it doesn't stop dead in mid-air
     * while the deck carries on. Air drag then slows it as usual. Idea from Immersive Vehicles,
     * written fresh. Players get this on their own client, mobs and items on the server.
     */
    private static void keepMomentumOnLeaving(World world, EntityMovingPlatform deck, Vec3 oldO, Vec3 newO,
                                              Set<Integer> now, @Nullable EntityPlayer localPlayer) {
        double dx = newO.x - oldO.x, dy = newO.y - oldO.y, dz = newO.z - oldO.z;
        if (dx == 0 && dy == 0 && dz == 0) return;
        for (Integer id : deck.attached) {
            if (now.contains(id)) continue;
            Entity e = world.getEntityByID(id);
            if (e == null || !isCarryable(world, e, localPlayer)) continue; // never server-side players
            e.motionX += dx;
            e.motionY += dy;
            e.motionZ += dz;
        }
    }

    static boolean isCarryable(World world, Entity e, @Nullable EntityPlayer localPlayer) {
        if (e.isDead || e.noClip || e.isRiding()) return false; // riders follow their mount
        if (e instanceof EntityMovingPlatform) return false;
        if (world.isRemote) {
            // Client: its own player (the client owns that position), plus items and XP orbs, which
            // the client simulates between server updates and would otherwise visibly slide.
            if (e == localPlayer) return !localPlayer.isSpectator();
            return e instanceof EntityItem || e instanceof EntityXPOrb;
        }
        // Server: everything physical except players, whose clients carry them.
        if (e instanceof EntityPlayer) return false;
        return e instanceof EntityLivingBase || e instanceof EntityItem || e instanceof EntityXPOrb;
    }

    private static void carry(EntityMovingPlatform deck, Vec3 oldO, Vec3 newO, Entity e, Set<Integer> now) {
        int id = e.getEntityId();
        CarrySolver.Result r = CarrySolver.solve(deck.getGeometry(), oldO, newO,
                McBox.of(e.getEntityBoundingBox()), deck.attached.contains(id));
        if (r.moves()) apply(e, r);
        // Rounding can leave it a hair inside a wall it was pressed against: take it back out.
        Vec3 u = CarrySolver.unstick(deck.getGeometry(), newO, McBox.of(e.getEntityBoundingBox()), CarrySolver.UNSTICK_MAX);
        if (u.x != 0 || u.y != 0 || u.z != 0) e.setPosition(e.posX + u.x, e.posY + u.y, e.posZ + u.z);
        if (r.attached()) {
            now.add(id);
            creditDeckDrop(e, oldO, newO);
        }
    }

    private static boolean isServerPlayerAboard(World world, Entity e) {
        return !world.isRemote && e instanceof EntityPlayer && !e.isDead && !e.isRiding()
                && !((EntityPlayer) e).isSpectator();
    }

    /**
     * Server-side players aren't moved here (their client carries them), but the server still
     * counts their fall distance from the positions the client sends, and those include the deck's
     * own descent. Without this, jumping on a fast-descending deck would hurt on landing.
     */
    private static void trackServerPlayer(EntityMovingPlatform deck, Vec3 oldO, Vec3 newO, Entity e,
                                          Set<Integer> now) {
        int id = e.getEntityId();
        double height = deck.attached.contains(id) ? CarrySolver.ATTACHED_MAX_HEIGHT : CarrySolver.AIR_CARRY_HEIGHT;
        if (CarrySolver.isOnOrAbove(deck.getGeometry(), newO, McBox.of(e.getEntityBoundingBox()), height)) {
            now.add(id);
            creditDeckDrop(e, oldO, newO);
        }
    }

    /**
     * Fall distance should be measured relative to the deck. Take off however far the deck itself
     * dropped this tick, so a hop on a descending elevator doesn't count as a long fall, while a
     * real fall onto the deck still does. (Lesson from Immersive Vehicles, which zeroes fall
     * distance when it carries an entity; this keeps genuine falls instead.)
     */
    private static void creditDeckDrop(Entity e, Vec3 oldO, Vec3 newO) {
        double drop = oldO.y - newO.y;
        if (drop > 0 && e.fallDistance > 0) e.fallDistance = (float) Math.max(0, e.fallDistance - drop);
    }

    private static void apply(Entity e, CarrySolver.Result r) {
        AxisAlignedBB target = e.getEntityBoundingBox().offset(r.dx, r.dy, r.dz);
        if (!e.world.collidesWithAnyBlock(target)) {
            // Moves with the deck; rounding is undone by unstick afterwards.
            e.setPosition(e.posX + r.dx, e.posY + r.dy, e.posZ + r.dz);
        } else {
            // World terrain in the way: let vanilla collision stop the entity against it.
            e.move(MoverType.SHULKER_BOX, r.dx, r.dy, r.dz);
        }
    }
}

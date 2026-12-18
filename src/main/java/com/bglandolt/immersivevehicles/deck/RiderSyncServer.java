package com.bglandolt.immersivevehicles.deck;

import com.bglandolt.immersivevehicles.core.Box;
import com.bglandolt.immersivevehicles.core.RemoteRiders;
import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import com.bglandolt.immersivevehicles.net.IVNetwork;
import com.bglandolt.immersivevehicles.net.MessageRiderSync;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.World;
import net.minecraftforge.fml.common.network.NetworkRegistry;

import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * Server half of rider sync (stage 1b). Mobs: the server carries them, so it knows their deck-local
 * position itself. Players: each client reports its own (MessageOwnRider), because the client owns
 * its player's position; the server clamps the report to the deck and relays it.
 */
public final class RiderSyncServer {
    /** A player report older than this (ticks) is not relayed; the player probably stepped off. */
    static final int REPORT_MAX_AGE = 5;
    /** How far from the deck (blocks) a report may be: sideways, and above the deck top. */
    static final double CLAMP_SIDE = 2, CLAMP_ABOVE = 6;
    /** Players this close to the deck receive the sync. Matches the deck's tracking range. */
    static final double SEND_RANGE = 128;

    private RiderSyncServer() {}

    /** A client's report of where its own player stands on a deck. Runs on the server thread. */
    public static void report(EntityPlayerMP player, int deckId, float x, float y, float z) {
        Entity e = player.world.getEntityByID(deckId);
        if (!(e instanceof EntityMovingPlatform) || e.isDead) return;
        EntityMovingPlatform deck = (EntityMovingPlatform) e;
        Box world = deck.getGeometry().worldBounds(deck.getOrigin());
        if (!world.grow(8).intersects(McBox.of(player.getEntityBoundingBox()))) return; // nowhere near it
        Vec3 local = RemoteRiders.clamp(deck.getGeometry().localBounds(), new Vec3(x, y, z), CLAMP_SIDE, CLAMP_ABOVE);
        deck.playerLocals.put(player.getEntityId(),
                new double[]{local.x, local.y, local.z, player.world.getTotalWorldTime()});
    }

    /** After the deck moved and carried this tick: send the riders to nearby players. */
    static void send(World world, EntityMovingPlatform deck, Vec3 origin, Set<Integer> carried) {
        long now = world.getTotalWorldTime();
        int max = MessageRiderSync.MAX_RIDERS;
        int[] ids = new int[max];
        float[] xyz = new float[max * 3];
        int n = 0;
        for (Integer id : carried) {
            if (n >= max) break;
            Entity e = world.getEntityByID(id);
            if (!(e instanceof EntityLivingBase) || e instanceof EntityPlayer) continue; // items stay vanilla
            ids[n] = id;
            xyz[n * 3] = (float) (e.posX - origin.x);
            xyz[n * 3 + 1] = (float) (e.posY - origin.y);
            xyz[n * 3 + 2] = (float) (e.posZ - origin.z);
            n++;
        }
        Iterator<Map.Entry<Integer, double[]>> it = deck.playerLocals.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, double[]> r = it.next();
            double[] v = r.getValue();
            if (now - (long) v[3] > REPORT_MAX_AGE || world.getEntityByID(r.getKey()) == null) {
                it.remove();
                continue;
            }
            if (n >= max) continue;
            ids[n] = r.getKey();
            xyz[n * 3] = (float) v[0];
            xyz[n * 3 + 1] = (float) v[1];
            xyz[n * 3 + 2] = (float) v[2];
            n++;
        }
        // Send while there are riders, plus one empty packet when the last one leaves, so clients
        // let go at once instead of waiting for the timeout.
        if (n == 0 && !deck.hadRidersLastSync) return;
        deck.hadRidersLastSync = n > 0;
        int[] outIds = java.util.Arrays.copyOf(ids, n);
        float[] outXyz = java.util.Arrays.copyOf(xyz, n * 3);
        IVNetwork.CHANNEL.sendToAllAround(new MessageRiderSync(deck.getEntityId(), outIds, outXyz),
                new NetworkRegistry.TargetPoint(world.provider.getDimension(), deck.posX, deck.posY, deck.posZ, SEND_RANGE));
    }
}

package com.bglandolt.immersivevehicles.deck;

import com.bglandolt.immersivevehicles.ImmersiveVehicles;
import com.bglandolt.immersivevehicles.core.Box;
import com.bglandolt.immersivevehicles.core.CarrySolver;
import com.bglandolt.immersivevehicles.core.DeckGeometry;
import com.bglandolt.immersivevehicles.core.PlayerDeckCheck;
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

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * Server half of rider sync (stage 1b) and the server's check of players on structures (review
 * item 2: the server no longer trusts the client about deck collision).
 *
 * Every tick a client's player is on or next to a structure, the client reports which path tick its
 * copy of the structure was at, and where its player stood relative to it (MessageOwnRider). The
 * report arrives just before vanilla's movement packet for the same moment. Once both are in, the
 * server pairs them: the report's position plus the structure's position at that tick must match
 * the position vanilla accepted. Then the server works out the player's place on the structure
 * from ITS OWN copy of the player's position, checks it with {@link PlayerDeckCheck} (not inside
 * a block, didn't pass through one since the last check) and teleports the player back to a free
 * spot if it fails. The same checked position is what other clients are sent for this rider.
 *
 * A client that sends no reports (or ones that never match) still gets a looser check, with the
 * frame guessed from its ping. Cost: a few box tests per nearby player per tick, nothing when no
 * player is near a structure.
 */
public final class RiderSyncServer {
    /** Players this close to the structure receive the sync. Matches the deck's tracking range. */
    static final double SEND_RANGE = 128;
    /** Players within this distance of a structure's bounds are checked. */
    static final double CHECK_MARGIN = 2.5;
    /** Reports older than this (ticks) are dropped unpaired. */
    static final int REPORT_MAX_AGE = 10;
    /** A report may name a path tick at most this far behind the server's (about a 2 s ping). */
    static final int MAX_LAG_TICKS = 40;
    /** Reports and their vanilla position must agree this closely (blocks) to be paired. */
    static final double PAIR_DISTANCE = 0.02;
    /** After a correction, skip checks this many ticks (plus the player's lag) while the teleport lands. */
    static final int CORRECTION_COOLDOWN = 10;
    /** A checked position older than this (ticks) isn't relayed to other clients. */
    static final int RELAY_MAX_AGE = 5;

    private RiderSyncServer() {}

    /** One player's state on one structure. Server only. */
    public static final class RiderState {
        final ArrayDeque<long[]> reports = new ArrayDeque<>(); // {pathTick, time, xBits, yBits, zBits}
        Vec3 lastChecked; // feet, structure-local, passed the check
        long lastCheckedTime = Long.MIN_VALUE / 2;
        long lastReportTime = Long.MIN_VALUE / 2;
        long lastSupportedTime = Long.MIN_VALUE / 2;
        long cooldownUntil;
        long lastPairedTime;
        int recentCorrections;
        long correctionWindowStart;

        RiderState(long now) {
            lastPairedTime = now; // a newcomer gets one report window before the loose check kicks in
        }
    }

    /** A client's report about its own player. Runs on the server thread. */
    public static void report(EntityPlayerMP player, int deckId, int pathTick31, float x, float y, float z) {
        Entity e = player.world.getEntityByID(deckId);
        if (!(e instanceof EntityMovingPlatform) || e.isDead) return;
        EntityMovingPlatform deck = (EntityMovingPlatform) e;
        if (!deck.hasPath() || !deck.isVerified()) return;
        long now = player.world.getTotalWorldTime();
        long tick = PlayerDeckCheck.resolveClientTick(deck.getPathTick(), pathTick31, MAX_LAG_TICKS);
        if (tick < 0) return; // stale or forged
        RiderState s = deck.riders.computeIfAbsent(player.getEntityId(), k -> new RiderState(now));
        s.lastReportTime = now;
        if (s.reports.size() >= 4) s.reports.removeFirst();
        s.reports.addLast(new long[]{tick, now, Double.doubleToLongBits(x), Double.doubleToLongBits(y), Double.doubleToLongBits(z)});
    }

    /**
     * Checks every player near this structure. Called once per server tick at the END of the tick,
     * before the structure moves, so vanilla's movement packets for this tick are already in.
     */
    static void checkPlayers(World world, EntityMovingPlatform deck) {
        long now = world.getTotalWorldTime();
        DeckGeometry g = deck.getGeometry();
        Box near = g.worldBounds(deck.getOrigin()).grow(CHECK_MARGIN + deck.getSpeed() * MAX_LAG_TICKS * 0.25);
        for (EntityPlayer p : world.playerEntities) {
            if (!(p instanceof EntityPlayerMP) || p.isDead || p.isSpectator() || p.isRiding() || p.noClip) continue;
            if (!near.intersects(McBox.of(p.getEntityBoundingBox()))) continue;
            RiderState s = deck.riders.computeIfAbsent(p.getEntityId(), k -> new RiderState(now));
            checkOne(world, deck, (EntityPlayerMP) p, s, now);
        }
        // Forget players that left.
        Iterator<Map.Entry<Integer, RiderState>> it = deck.riders.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, RiderState> r = it.next();
            RiderState s = r.getValue();
            long last = Math.max(s.lastCheckedTime, s.lastReportTime);
            if (now - last > 100 || world.getEntityByID(r.getKey()) == null) it.remove();
        }
    }

    private static void checkOne(World world, EntityMovingPlatform deck, EntityPlayerMP p, RiderState s, long now) {
        while (!s.reports.isEmpty() && now - s.reports.peekFirst()[1] > REPORT_MAX_AGE) s.reports.removeFirst();
        if (now < s.cooldownUntil) return;
        if (now - s.lastCheckedTime > 2) s.lastChecked = null; // gap: a straight-line sweep would be wrong

        DeckGeometry g = deck.getGeometry();
        double w = p.width, h = p.height;
        Vec3 feetWorld = new Vec3(p.posX, p.posY, p.posZ);

        // Pair the newest report whose claimed position is the one vanilla accepted.
        long tick = -1;
        for (Iterator<long[]> it = s.reports.descendingIterator(); it.hasNext(); ) {
            long[] r = it.next();
            Vec3 claimed = deck.originAt(r[0]).add(new Vec3(Double.longBitsToDouble(r[2]),
                    Double.longBitsToDouble(r[3]), Double.longBitsToDouble(r[4])));
            if (claimed.sub(feetWorld).length() < PAIR_DISTANCE) {
                tick = r[0];
                s.lastPairedTime = now;
                break;
            }
        }

        PlayerDeckCheck.Verdict v;
        Vec3 local;
        if (tick >= 0) {
            local = feetWorld.sub(deck.originAt(tick));
            v = PlayerDeckCheck.check(g, s.lastChecked, local, w, h);
        } else if (now - s.lastReportTime <= REPORT_MAX_AGE && now - s.lastPairedTime <= REPORT_MAX_AGE) {
            return; // reports are coming in, just not paired yet this tick: wait for the next one
        } else {
            // No usable reports (none, or none that ever match what vanilla accepted): guess the
            // client's tick from its ping and check loosely.
            int lag = lagTicks(p);
            long guess = Math.max(0, deck.getPathTick() - lag);
            local = feetWorld.sub(deck.originAt(guess));
            v = PlayerDeckCheck.checkLoose(g, local, w, h, deck.getSpeed() * (lag + 2));
            s.lastChecked = null;
            if (v.ok() && isSupported(g, deck, feetWorld, w, h, guess, 2)) s.lastSupportedTime = now;
            if (!v.ok()) correct(world, deck, p, s, v, now);
            return;
        }

        if (v.ok()) {
            s.lastChecked = local;
            s.lastCheckedTime = now;
            if (CarrySolver.isOnOrAbove(g, Vec3.ZERO, PlayerDeckCheck.body(local, w, h), 2.0)) s.lastSupportedTime = now;
        } else {
            correct(world, deck, p, s, v, now);
        }
    }

    /** Puts the player at the verdict's free spot (or above the structure if none was found). */
    private static void correct(World world, EntityMovingPlatform deck, EntityPlayerMP p, RiderState s,
                                PlayerDeckCheck.Verdict v, long now) {
        Vec3 target = v.correctedFeet;
        if (target == null) {
            Box b = deck.getGeometry().localBounds();
            Vec3 local = new Vec3(p.posX, p.posY, p.posZ).sub(deck.getOrigin());
            target = new Vec3(local.x, b.maxY, local.z); // on top of the whole structure
        }
        // The client gets this about half a ping from now, when its copy of the structure is about
        // where the server's is now (it runs half a ping behind), so the server's current position
        // is the right frame.
        Vec3 world3 = deck.getOrigin().add(target);
        p.connection.setPlayerLocation(world3.x, world3.y, world3.z, p.rotationYaw, p.rotationPitch);
        p.motionX = p.motionY = p.motionZ = 0;
        p.fallDistance = 0;
        s.lastChecked = target;
        s.lastCheckedTime = now;
        s.reports.clear();
        s.cooldownUntil = now + CORRECTION_COOLDOWN + lagTicks(p);
        if (now - s.correctionWindowStart > 200) {
            s.correctionWindowStart = now;
            s.recentCorrections = 0;
        }
        if (++s.recentCorrections == 5) {
            ImmersiveVehicles.LOG.warn("{} was moved out of a moving structure 5 times in 10 seconds ({}). "
                    + "Possible lag, a desync bug, or a modified client.", p.getName(), v.kind);
        }
    }

    /** Is the player standing on, or within 2 blocks above, the structure at any tick near {@code guess}? */
    private static boolean isSupported(DeckGeometry g, EntityMovingPlatform deck, Vec3 feetWorld, double w, double h,
                                       long guess, int spread) {
        for (long t = guess - spread; t <= guess + spread; t++) {
            if (t < 0) continue;
            Vec3 local = feetWorld.sub(deck.originAt(t));
            if (CarrySolver.isOnOrAbove(g, Vec3.ZERO, PlayerDeckCheck.body(local, w, h), 2.0)) return true;
        }
        return false;
    }

    /** One-way lag in ticks, from the player's ping. */
    static int lagTicks(EntityPlayerMP p) {
        return Math.max(0, Math.min(MAX_LAG_TICKS, p.ping / 100)); // ping is round trip in ms; half of it, in 50 ms ticks
    }

    /**
     * True if the server has recently seen this player supported by some structure. Used instead of
     * "anywhere near a structure" to decide whether to excuse the player from vanilla's
     * "flying is not enabled" kick, so hovering beside a structure doesn't excuse a flying client.
     */
    public static boolean recentlySupported(World world, EntityPlayer player) {
        long now = world.getTotalWorldTime();
        for (EntityMovingPlatform deck : DeckRegistry.get(world)) {
            RiderState s = deck.riders.get(player.getEntityId());
            if (s != null && now - s.lastSupportedTime <= 20) return true;
            if (s != null && now < s.cooldownUntil) return true; // just corrected onto the structure
        }
        return false;
    }

    /** After the structure moved and carried this tick: send the riders to nearby players. */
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
        // Players: the position the server itself checked (structure-local, so it holds in any frame).
        for (Map.Entry<Integer, RiderState> r : deck.riders.entrySet()) {
            RiderState s = r.getValue();
            if (n >= max) break;
            if (s.lastChecked == null || now - s.lastCheckedTime > RELAY_MAX_AGE) continue;
            if (!carried.contains(r.getKey())) continue; // beside the structure, not on it
            ids[n] = r.getKey();
            xyz[n * 3] = (float) s.lastChecked.x;
            xyz[n * 3 + 1] = (float) s.lastChecked.y;
            xyz[n * 3 + 2] = (float) s.lastChecked.z;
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

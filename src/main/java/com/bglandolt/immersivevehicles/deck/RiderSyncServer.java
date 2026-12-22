package com.bglandolt.immersivevehicles.deck;

import com.bglandolt.immersivevehicles.ImmersiveVehicles;
import com.bglandolt.immersivevehicles.core.Box;
import com.bglandolt.immersivevehicles.core.DeckGeometry;
import com.bglandolt.immersivevehicles.core.Pose;
import com.bglandolt.immersivevehicles.core.RiderCheck;
import com.bglandolt.immersivevehicles.core.TerrainCollision;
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
 * Server half of rider sync (stage 1b) and the game side of the server's check of players on
 * structures (review item 2: the server no longer trusts the client about deck collision). The
 * check itself is {@link RiderCheck}, simulated headless with many laggy riders (RiderSimTest).
 *
 * Every tick a client's player is on or next to a structure, the client reports which path tick its
 * copy of the structure was at, and where its player stood relative to it (MessageOwnRider). The
 * report arrives just before vanilla's movement packet for the same moment. Once both are in, the
 * server pairs them: the report's position plus the structure's position at that tick must match
 * the position vanilla accepted. Then the server works out the player's place on the structure
 * from ITS OWN copy of the player's position, checks it with PlayerDeckCheck (not inside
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

    private RiderSyncServer() {}

    /** The structure as {@link RiderCheck} sees it. */
    static RiderCheck.Deck view(EntityMovingPlatform deck) {
        return new RiderCheck.Deck() {
            @Override public DeckGeometry geometry() { return deck.getGeometry(); }
            @Override public Vec3 originAt(long tick) { return deck.poseAt(tick).origin; }
            @Override public Pose poseAt(long tick) { return deck.poseAt(tick); }
            @Override public long pathTick() { return deck.getPathTick(); }
            @Override public double speed() { return deck.getSpeed(); }
            @Override public TerrainCollision.Terrain terrain() { return new McTerrain(deck.world); }
        };
    }

    /** A client's report about its own player. Runs on the server thread. */
    public static void report(EntityPlayerMP player, int deckId, int pathTick31, float x, float y, float z) {
        Entity e = player.world.getEntityByID(deckId);
        if (!(e instanceof EntityMovingPlatform) || e.isDead) return;
        EntityMovingPlatform deck = (EntityMovingPlatform) e;
        if (!deck.hasPath() || !deck.isVerified()) return;
        long now = player.world.getTotalWorldTime();
        RiderCheck.State s = deck.riders.computeIfAbsent(player.getEntityId(), k -> new RiderCheck.State(now));
        RiderCheck.report(view(deck), s, now, pathTick31, x, y, z, new Vec3(player.posX, player.posY, player.posZ));
    }

    /**
     * Checks every player near this structure. Called once per server tick at the END of the tick,
     * before the structure moves, so vanilla's movement packets for this tick are already in.
     */
    static void checkPlayers(World world, EntityMovingPlatform deck) {
        long now = world.getTotalWorldTime();
        RiderCheck.Deck view = view(deck);
        Box far = deck.worldBounds()
                .grow(RiderCheck.CHECK_MARGIN + deck.getSpeed() * RiderCheck.MAX_LAG_TICKS * 2 + 1);
        for (EntityPlayer p : world.playerEntities) {
            if (!(p instanceof EntityPlayerMP) || p.isDead || p.isSpectator() || p.isRiding() || p.noClip) continue;
            if (!far.intersects(McBox.of(p.getEntityBoundingBox()))) continue; // cheap first cut
            EntityPlayerMP mp = (EntityPlayerMP) p;
            if (!RiderCheck.isNear(view, new Vec3(p.posX, p.posY, p.posZ), p.width, p.height, lagTicks(mp))) continue;
            RiderCheck.State s = deck.riders.computeIfAbsent(p.getEntityId(), k -> new RiderCheck.State(now));
            if (awaitingTeleport(mp)) {
                RiderCheck.teleported(s, now); // the server moved them: a jump, not a walk through the hull
                continue;
            }
            RiderCheck.Result r = RiderCheck.check(view, s, now, new Vec3(p.posX, p.posY, p.posZ), p.width, p.height, lagTicks(mp));
            if (r.action == RiderCheck.Action.CORRECT) correct(deck, mp, s, r);
        }
        // Forget players that left.
        Iterator<Map.Entry<Integer, RiderCheck.State>> it = deck.riders.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, RiderCheck.State> r = it.next();
            RiderCheck.State s = r.getValue();
            long last = Math.max(s.lastCheckedTime, s.lastReportTime);
            if (now - last > 100 || world.getEntityByID(r.getKey()) == null) it.remove();
        }
    }

    /** Puts the player at the check's free spot, in the structure's current frame. */
    private static void correct(EntityMovingPlatform deck, EntityPlayerMP p, RiderCheck.State s, RiderCheck.Result r) {
        Vec3 world3 = deck.getPose().world(r.targetLocal);
        p.connection.setPlayerLocation(world3.x, world3.y, world3.z, p.rotationYaw, p.rotationPitch);
        p.motionX = p.motionY = p.motionZ = 0;
        p.fallDistance = 0;
        if (s.recentCorrections == 5) {
            ImmersiveVehicles.LOG.warn("{} was moved out of a moving structure 5 times in 10 seconds ({}). "
                    + "Possible lag, a desync bug, or a modified client.", p.getName(), r.kind);
        }
    }

    private static java.lang.reflect.Field targetPos;
    private static boolean targetPosLookupDone;

    /**
     * True while the server has moved this player (setPlayerLocation: pearls, /tp, other mods'
     * teleports) and the client hasn't confirmed it yet: vanilla's NetHandlerPlayServer.targetPos
     * is set then and its movement packets are ignored.
     */
    static boolean awaitingTeleport(EntityPlayerMP p) {
        if (!targetPosLookupDone) {
            targetPosLookupDone = true;
            try {
                targetPos = net.minecraftforge.fml.relauncher.ReflectionHelper.findField(
                        net.minecraft.network.NetHandlerPlayServer.class, "targetPos", "field_184362_y");
            } catch (Exception e) {
                ImmersiveVehicles.LOG.warn("NetHandlerPlayServer.targetPos not found; a teleport across a moving structure "
                        + "may be snapped back", e);
            }
        }
        if (targetPos == null || p.connection == null) return false;
        try {
            return targetPos.get(p.connection) != null;
        } catch (IllegalAccessException e) {
            targetPos = null;
            return false;
        }
    }

    /** One-way lag in ticks, from the player's ping. */
    static int lagTicks(EntityPlayerMP p) {
        return Math.max(0, Math.min(RiderCheck.MAX_LAG_TICKS, p.ping / 100)); // ping is round trip in ms; half of it, in 50 ms ticks
    }

    /**
     * True if the server has recently seen this player supported by some structure. Used instead of
     * "anywhere near a structure" to decide whether to excuse the player from vanilla's
     * "flying is not enabled" kick, so hovering beside a structure doesn't excuse a flying client.
     */
    public static boolean recentlySupported(World world, EntityPlayer player) {
        long now = world.getTotalWorldTime();
        for (EntityMovingPlatform deck : DeckRegistry.get(world)) {
            RiderCheck.State s = deck.riders.get(player.getEntityId());
            if (s != null && RiderCheck.recentlySupported(s, now)) return true;
        }
        return false;
    }

    /** After the structure moved and carried this tick: send the riders to nearby players. */
    static void send(World world, EntityMovingPlatform deck, Pose pose, Set<Integer> carried) {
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
            Vec3 l = pose.local(new Vec3(e.posX, e.posY, e.posZ));
            xyz[n * 3] = (float) l.x;
            xyz[n * 3 + 1] = (float) l.y;
            xyz[n * 3 + 2] = (float) l.z;
            n++;
        }
        // Players: the position the server itself checked (structure-local, so it holds in any frame).
        for (Map.Entry<Integer, RiderCheck.State> r : deck.riders.entrySet()) {
            if (n >= max) break;
            Vec3 checked = RiderCheck.relay(r.getValue(), now);
            if (checked == null || !carried.contains(r.getKey())) continue; // stale, or beside the structure, not on it
            ids[n] = r.getKey();
            xyz[n * 3] = (float) checked.x;
            xyz[n * 3 + 1] = (float) checked.y;
            xyz[n * 3 + 2] = (float) checked.z;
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

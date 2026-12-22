package com.bglandolt.immersivevehicles.client;

import com.bglandolt.immersivevehicles.core.HelmMotion;
import com.bglandolt.immersivevehicles.core.Pose;
import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.deck.DeckRegistry;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import com.bglandolt.immersivevehicles.net.IVNetwork;
import com.bglandolt.immersivevehicles.net.MessageHelm;
import immersivelibrary.client.input.ClickClaims;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.MovementInput;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.Vec3d;
import net.minecraftforge.client.event.InputUpdateEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

import javax.annotation.Nullable;

/**
 * The client's side of the captain's wheel (stage 5).
 *
 * <ul>
 * <li><b>Taking it:</b> a right-click is traced against the wheels of nearby structures, in each
 * structure's own frame (its blocks aren't world blocks). A wheel nearer than whatever vanilla's
 * crosshair hit is the target: the press is claimed through Immersive Library's {@link ClickClaims}
 * (rank ABILITY), so Immersive Combat and vanilla leave it alone, and the server is asked to give
 * the wheel. Right-clicking the held wheel again lets go.</li>
 * <li><b>Steering:</b> while this player is the helmsman (the structure's synced data says so),
 * movement keys steer instead of walking: forward and back set the speed, left and right turn, and
 * on an airship jump rises and the sprint key sinks. The keys go to the server as one byte, when
 * they change and every 5 ticks; the player stays standing, carried like any rider, and mouse look
 * stays free. Sneak lets go.</li>
 * </ul>
 */
public final class HelmClient {
    /** Vanilla's reach for using a block. */
    private static final double REACH = 4.5;
    private static final int RESEND_TICKS = 5;

    private static int lastKeys = -1;
    private static long lastSent;
    private static boolean wasSneaking;

    /** Registered with Immersive Library on the client, during loading. */
    public static void register() {
        ClickClaims.register("immersivevehicles:captains_wheel", ClickClaims.ABILITY, HelmClient::claim);
    }

    static boolean claim(Minecraft mc, ClickClaims.Button button) {
        if (button != ClickClaims.Button.USE || mc.player == null || mc.player.isSpectator()) return false;
        Hit hit = traceWheel(mc.player, mc.player.isSneaking());
        if (hit == null) return false;
        RayTraceResult vanilla = mc.objectMouseOver;
        Vec3d eye = mc.player.getPositionEyes(1.0F);
        if (vanilla != null && vanilla.typeOfHit != RayTraceResult.Type.MISS && vanilla.hitVec != null
                && vanilla.hitVec.distanceTo(eye) < hit.distance) {
            return false; // something real is nearer under the crosshair
        }
        if (mc.player.isSneaking()) {
            // Sneak and right-click: put the ship back as blocks (the server checks it is still).
            IVNetwork.CHANNEL.sendToServer(MessageHelm.dock(hit.deck.getEntityId(), hit.x, hit.y, hit.z));
        } else if (hit.deck.getHelmsmanId() == mc.player.getEntityId()) {
            IVNetwork.CHANNEL.sendToServer(MessageHelm.release(hit.deck.getEntityId()));
        } else {
            IVNetwork.CHANNEL.sendToServer(MessageHelm.take(hit.deck.getEntityId(), hit.x, hit.y, hit.z));
        }
        return true;
    }

    private static final class Hit {
        EntityMovingPlatform deck;
        int x, y, z;
        double distance;
    }

    /** The nearest wheel along the player's look, within reach, on any structure (wrecks only when asked: they can be put back, not steered). */
    @Nullable
    private static Hit traceWheel(EntityPlayer player, boolean wrecksToo) {
        Vec3d eye = player.getPositionEyes(1.0F), look = player.getLook(1.0F);
        Hit best = null;
        for (EntityMovingPlatform deck : DeckRegistry.get(player.world)) {
            if (deck.isDead || !deck.isSteered() || deck.getHelm() == null || (deck.isWrecked() && !wrecksToo)) continue;
            if (deck.getEntityBoundingBox().grow(REACH).calculateIntercept(eye, eye.add(look.scale(REACH))) == null
                    && !deck.getEntityBoundingBox().grow(REACH).contains(eye)) continue;
            Pose pose = deck.getPose();
            Vec3 e = pose.local(new Vec3(eye.x, eye.y, eye.z));
            Vec3 d = pose.localVec(new Vec3(look.x, look.y, look.z));
            for (int[] w : deck.getHelm().wheels) {
                double t = slab(e, d, w[0], w[1], w[2]);
                if (t >= 0 && t <= REACH && (best == null || t < best.distance)) {
                    best = new Hit();
                    best.deck = deck;
                    best.x = w[0];
                    best.y = w[1];
                    best.z = w[2];
                    best.distance = t;
                }
            }
        }
        return best;
    }

    /** Distance along the ray (o + t d, d a unit vector) to the unit cell at (x, y, z), or -1. */
    static double slab(Vec3 o, Vec3 d, int x, int y, int z) {
        double t0 = 0, t1 = Double.MAX_VALUE;
        double[] os = {o.x, o.y, o.z}, ds = {d.x, d.y, d.z}, lo = {x, y, z};
        for (int i = 0; i < 3; i++) {
            if (Math.abs(ds[i]) < 1.0E-12) {
                if (os[i] < lo[i] || os[i] > lo[i] + 1) return -1;
                continue;
            }
            double a = (lo[i] - os[i]) / ds[i], b = (lo[i] + 1 - os[i]) / ds[i];
            t0 = Math.max(t0, Math.min(a, b));
            t1 = Math.min(t1, Math.max(a, b));
            if (t0 > t1) return -1;
        }
        return t0;
    }

    /** The structure this client's player holds the wheel of, or null. */
    @Nullable
    static EntityMovingPlatform heldBy(EntityPlayer player) {
        for (EntityMovingPlatform deck : DeckRegistry.get(player.world)) {
            if (!deck.isDead && deck.isSteered() && deck.getHelmsmanId() == player.getEntityId()) return deck;
        }
        return null;
    }

    /** At the wheel, the movement keys steer instead of walking. */
    @SubscribeEvent
    public void onInput(InputUpdateEvent event) {
        EntityPlayer player = event.getEntityPlayer();
        Minecraft mc = Minecraft.getMinecraft();
        if (player != mc.player) return;
        EntityMovingPlatform deck = heldBy(player);
        MovementInput in = event.getMovementInput();
        if (deck == null) {
            lastKeys = -1;
            wasSneaking = in.sneak;
            return;
        }
        if (in.sneak && !wasSneaking) {
            wasSneaking = true;
            IVNetwork.CHANNEL.sendToServer(MessageHelm.release(deck.getEntityId()));
            return;
        }
        wasSneaking = in.sneak;
        int keys = 0;
        if (in.moveForward > 0) keys |= HelmMotion.FORWARD;
        if (in.moveForward < 0) keys |= HelmMotion.BACK;
        if (in.moveStrafe > 0) keys |= HelmMotion.LEFT;
        if (in.moveStrafe < 0) keys |= HelmMotion.RIGHT;
        if (in.jump) keys |= HelmMotion.UP;
        if (mc.gameSettings.keyBindSprint.isKeyDown()) keys |= HelmMotion.DOWN;
        in.moveForward = 0;
        in.moveStrafe = 0;
        in.jump = false;
        in.forwardKeyDown = in.backKeyDown = in.leftKeyDown = in.rightKeyDown = false;
        player.setSprinting(false);
        long now = player.world.getTotalWorldTime();
        if (keys != lastKeys || now - lastSent >= RESEND_TICKS) {
            lastKeys = keys;
            lastSent = now;
            IVNetwork.CHANNEL.sendToServer(MessageHelm.input(deck.getEntityId(), keys));
        }
    }

    /** A pose for a steered structure arrived. Client thread. */
    static void receivePose(int deckId, long tick, double x, double y, double z, double yaw) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null) return;
        Entity e = mc.world.getEntityByID(deckId);
        if (!(e instanceof EntityMovingPlatform)) return;
        EntityMovingPlatform deck = (EntityMovingPlatform) e;
        if (deck.getHelm() != null) deck.getHelm().receive(deck, tick, x, y, z, yaw);
    }
}

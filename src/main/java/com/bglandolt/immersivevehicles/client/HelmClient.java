package com.bglandolt.immersivevehicles.client;

import com.bglandolt.immersivevehicles.core.HelmMotion;
import com.bglandolt.immersivevehicles.core.Pose;
import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.deck.DeckRegistry;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import com.bglandolt.immersivevehicles.net.IVNetwork;
import com.bglandolt.immersivevehicles.net.MessageHelm;
import com.bglandolt.immersivevehicles.IVConfig;
import com.bglandolt.immersivevehicles.block.ModBlocks;
import com.bglandolt.immersivevehicles.structure.BlockStructure;
import immersivelibrary.client.input.ClickClaims;
import net.minecraft.block.BlockChest;
import net.minecraft.block.BlockEnderChest;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.BlockPos;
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
        RayTraceResult vanilla = mc.objectMouseOver;
        Vec3d eye = mc.player.getPositionEyes(1.0F);
        Hit hit = traceDecks(mc.player);
        double vanillaDist = vanilla != null && vanilla.typeOfHit != RayTraceResult.Type.MISS && vanilla.hitVec != null
                ? vanilla.hitVec.distanceTo(eye) : Double.MAX_VALUE;
        if (hit == null || vanillaDist < hit.distance) {
            // Nothing aboard is nearer. A captain's wheel in the world, sneaking with an empty hand:
            // build the ship around it (asked here, so other mods' click handling can't swallow it).
            if (vanilla != null && vanilla.typeOfHit == RayTraceResult.Type.BLOCK && IVConfig.assembleFromWheel
                    && mc.player.isSneaking() && mc.player.getHeldItemMainhand().isEmpty()
                    && mc.world.getBlockState(vanilla.getBlockPos()).getBlock() == ModBlocks.CAPTAINS_WHEEL) {
                BlockPos p = vanilla.getBlockPos();
                IVNetwork.CHANNEL.sendToServer(MessageHelm.at(MessageHelm.ASSEMBLE, 0, p.getX(), p.getY(), p.getZ()));
                mc.player.swingArm(EnumHand.MAIN_HAND);
                return true;
            }
            return false;
        }
        EntityMovingPlatform deck = hit.deck;
        IBlockState state = deck.getStructure().getState(hit.x, hit.y, hit.z);
        if (state.getBlock() == ModBlocks.CAPTAINS_WHEEL && deck.isSteered() && !deck.isWrecked()) {
            if (mc.player.isSneaking()) {
                // The server's assembleFromWheel decides (it refuses when off): the client's own config may differ.
                if (!mc.player.getHeldItemMainhand().isEmpty()) return false;
                IVNetwork.CHANNEL.sendToServer(MessageHelm.at(MessageHelm.PLACE, deck.getEntityId(), hit.x, hit.y, hit.z));
            } else if (deck.getHelmsmanId() == mc.player.getEntityId()) {
                IVNetwork.CHANNEL.sendToServer(MessageHelm.release(deck.getEntityId()));
            } else {
                IVNetwork.CHANNEL.sendToServer(MessageHelm.take(deck.getEntityId(), hit.x, hit.y, hit.z));
            }
            mc.player.swingArm(EnumHand.MAIN_HAND);
            return true;
        }
        if (state.getBlock() == ModBlocks.CAPTAINS_WHEEL && deck.isWrecked() && mc.player.isSneaking()
                && mc.player.getHeldItemMainhand().isEmpty()) {
            // A wreck's wheel steers nothing, but the wreck can still be put back as blocks.
            IVNetwork.CHANNEL.sendToServer(MessageHelm.at(MessageHelm.PLACE, deck.getEntityId(), hit.x, hit.y, hit.z));
            mc.player.swingArm(EnumHand.MAIN_HAND);
            return true;
        }
        // The server's chestsAboard decides (it refuses when off), as above.
        if (!mc.player.isSneaking()
                && (state.getBlock() instanceof BlockChest || state.getBlock() instanceof BlockEnderChest)) {
            IVNetwork.CHANNEL.sendToServer(MessageHelm.at(MessageHelm.OPEN, deck.getEntityId(), hit.x, hit.y, hit.z));
            return true;
        }
        return false;
    }

    private static final class Hit {
        EntityMovingPlatform deck;
        int x, y, z;
        double distance;
    }

    /**
     * The first block of any structure along the player's look, within reach, traced in each
     * structure's own frame (its blocks aren't world blocks), so a wheel or chest behind a wall of
     * the same ship can't be reached through it.
     */
    @Nullable
    private static Hit traceDecks(EntityPlayer player) {
        Vec3d eye = player.getPositionEyes(1.0F), look = player.getLook(1.0F);
        Hit best = null;
        for (EntityMovingPlatform deck : DeckRegistry.get(player.world)) {
            if (deck.isDead || !deck.hasPath()) continue;
            if (deck.getEntityBoundingBox().grow(REACH).calculateIntercept(eye, eye.add(look.scale(REACH))) == null
                    && !deck.getEntityBoundingBox().grow(REACH).contains(eye)) continue;
            Pose pose = deck.getPose();
            Vec3 e = pose.local(new Vec3(eye.x, eye.y, eye.z));
            Vec3 d = pose.localVec(new Vec3(look.x, look.y, look.z));
            int[] cell = firstCell(deck.getStructure(), e, d, REACH);
            if (cell == null) continue;
            double t = slab(e, d, cell[0], cell[1], cell[2]);
            if (t < 0) t = 0;
            if (best == null || t < best.distance) {
                best = new Hit();
                best.deck = deck;
                best.x = cell[0];
                best.y = cell[1];
                best.z = cell[2];
                best.distance = t;
            }
        }
        return best;
    }

    /** First non-air cell of the structure the ray (o + t d) passes through, for t up to {@code reach}; or null. */
    @Nullable
    static int[] firstCell(BlockStructure s, Vec3 o, Vec3 d, double reach) {
        double t0 = slabEnter(o, d, s.sizeX(), s.sizeY(), s.sizeZ());
        if (t0 < 0 || t0 > reach) return null;
        double px = o.x + d.x * t0, py = o.y + d.y * t0, pz = o.z + d.z * t0;
        int x = clampCell(px, d.x, s.sizeX()), y = clampCell(py, d.y, s.sizeY()), z = clampCell(pz, d.z, s.sizeZ());
        int sx = d.x > 0 ? 1 : -1, sy = d.y > 0 ? 1 : -1, sz = d.z > 0 ? 1 : -1;
        double dx = Math.abs(d.x) < 1e-12 ? Double.MAX_VALUE : Math.abs(1 / d.x);
        double dy = Math.abs(d.y) < 1e-12 ? Double.MAX_VALUE : Math.abs(1 / d.y);
        double dz = Math.abs(d.z) < 1e-12 ? Double.MAX_VALUE : Math.abs(1 / d.z);
        double nx = Math.abs(d.x) < 1e-12 ? Double.MAX_VALUE : t0 + ((sx > 0 ? x + 1 - px : px - x) * dx);
        double ny = Math.abs(d.y) < 1e-12 ? Double.MAX_VALUE : t0 + ((sy > 0 ? y + 1 - py : py - y) * dy);
        double nz = Math.abs(d.z) < 1e-12 ? Double.MAX_VALUE : t0 + ((sz > 0 ? z + 1 - pz : pz - z) * dz);
        double t = t0;
        while (t <= reach && x >= 0 && y >= 0 && z >= 0 && x < s.sizeX() && y < s.sizeY() && z < s.sizeZ()) {
            if (s.grid().get(x, y, z) != 0) return new int[]{x, y, z};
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

    /** Where the ray enters the box (0,0,0)-(sx,sy,sz): 0 if it starts inside, -1 if it misses. */
    static double slabEnter(Vec3 o, Vec3 d, int sx, int sy, int sz) {
        double t0 = 0, t1 = Double.MAX_VALUE;
        double[] os = {o.x, o.y, o.z}, ds = {d.x, d.y, d.z}, hi = {sx, sy, sz};
        for (int i = 0; i < 3; i++) {
            if (Math.abs(ds[i]) < 1.0E-12) {
                if (os[i] < 0 || os[i] > hi[i]) return -1;
                continue;
            }
            double a = -os[i] / ds[i], b = (hi[i] - os[i]) / ds[i];
            t0 = Math.max(t0, Math.min(a, b));
            t1 = Math.min(t1, Math.max(a, b));
            if (t0 > t1) return -1;
        }
        return t0;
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

package com.bglandolt.immersivevehicles.client;

import com.bglandolt.immersivevehicles.core.CarrySolver;
import com.bglandolt.immersivevehicles.core.Pose;
import com.bglandolt.immersivevehicles.core.PoseCarry;
import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.core.Waves;
import com.bglandolt.immersivevehicles.deck.DeckRegistry;
import com.bglandolt.immersivevehicles.deck.McBox;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.entity.EntityLivingBase;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

import java.util.ArrayDeque;

/**
 * Stages 6 and 7: people standing on a swaying boat or airship are drawn lifted with the deck
 * under their feet, by the same turns the deck is drawn with ({@link Waves#lift}), so they don't
 * float above it or sink into it as it rolls. Drawing only: where they are, and what they collide
 * with, doesn't change. The player's own first-person view tilts with the deck too, by
 * {@code cameraSway} of the deck's own tilt (camera only).
 */
public final class DeckSway {
    /** One offset per entity being drawn (Pre pushes, Post pops), so nested drawing stays matched. */
    private final ArrayDeque<Double> lifts = new ArrayDeque<>();

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onRenderPre(RenderLivingEvent.Pre<?> event) {
        if (event.isCanceled()) return; // not drawn, so no Post to undo it
        double lift = liftOf(event.getEntity(), event.getPartialRenderTick());
        lifts.push(lift);
        if (lift != 0) GlStateManager.translate(0, lift, 0);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void onRenderPost(RenderLivingEvent.Post<?> event) {
        Double lift = lifts.poll();
        if (lift != null && lift != 0) GlStateManager.translate(0, -lift, 0);
    }

    /**
     * First person, standing on a swaying deck: the view tilts with it. The deck's pitch and roll
     * are about its own axes; seen from where the player faces on it they become the view's pitch
     * and roll, scaled by {@code cameraSway} (0 turns it off).
     */
    @SubscribeEvent
    public void onCamera(net.minecraftforge.client.event.EntityViewRenderEvent.CameraSetup event) {
        double share = com.bglandolt.immersivevehicles.IVConfig.cameraSway;
        if (share <= 0 || !(event.getEntity() instanceof EntityLivingBase)) return;
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
        if (mc.gameSettings.thirdPersonView != 0) return;
        EntityLivingBase e = (EntityLivingBase) event.getEntity();
        float pt = (float) event.getRenderPartialTicks();
        for (EntityMovingPlatform deck : DeckRegistry.get(e.world)) {
            if (deck.isDead || !deck.isSwaying()) continue;
            if (!deck.getEntityBoundingBox().grow(1, CarrySolver.AIR_CARRY_HEIGHT, 1).intersects(e.getEntityBoundingBox())) continue;
            if (!PoseCarry.isOnOrAbove(deck.getGeometry(), deck.getPose(), McBox.of(e.getEntityBoundingBox()), 0.6)) continue;
            Waves.Sway sway = deck.sway(pt);
            double rel = Math.toRadians(e.rotationYaw - (deck.getPrevYaw() + (deck.getYaw() - deck.getPrevYaw()) * pt));
            double cos = Math.cos(rel), sin = Math.sin(rel);
            event.setRoll((float) (event.getRoll() + share * (sway.roll * cos - sway.pitch * sin)));
            event.setPitch((float) (event.getPitch() + share * (sway.pitch * cos + sway.roll * sin)));
            return;
        }
    }

    private static double liftOf(EntityLivingBase e, float partialTicks) {
        for (EntityMovingPlatform deck : DeckRegistry.get(e.world)) {
            if (deck.isDead || !deck.isSwaying()) continue;
            if (!deck.getEntityBoundingBox().grow(1, CarrySolver.AIR_CARRY_HEIGHT, 1).intersects(e.getEntityBoundingBox())) continue;
            Pose pose = deck.getPose();
            if (!PoseCarry.isOnOrAbove(deck.getGeometry(), pose, McBox.of(e.getEntityBoundingBox()), 0.6)) continue;
            Vec3 l = pose.local(new Vec3(e.posX, e.posY, e.posZ));
            Vec3 c = deck.swayCentre();
            return Waves.lift(deck.sway(partialTicks), l.x - c.x, l.y - c.y, l.z - c.z);
        }
        return 0;
    }
}

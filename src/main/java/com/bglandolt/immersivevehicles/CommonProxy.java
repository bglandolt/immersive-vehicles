package com.bglandolt.immersivevehicles;

import net.minecraft.entity.player.EntityPlayer;

public class CommonProxy {
    public void preInit() {
    }

    /** The player this game instance controls, or null on a dedicated server. */
    public EntityPlayer getLocalPlayer() {
        return null;
    }

    /** A rider-sync packet arrived (network thread). Only the client does anything with it. */
    public void onRiderSync(int deckId, int[] ids, float[] xyz) {
    }

    /** A steered structure's pose arrived (network thread). Only the client does anything with it. */
    public void onDeckPose(int deckId, long tick, double x, double y, double z, double yaw) {
    }
}

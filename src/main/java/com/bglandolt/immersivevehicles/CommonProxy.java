package com.bglandolt.immersivevehicles;

import net.minecraft.entity.player.EntityPlayer;

public class CommonProxy {
    public void preInit() {
    }

    /** The player this game instance controls, or null on a dedicated server. */
    public EntityPlayer getLocalPlayer() {
        return null;
    }
}

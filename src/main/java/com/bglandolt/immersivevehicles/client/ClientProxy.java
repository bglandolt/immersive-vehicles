package com.bglandolt.immersivevehicles.client;

import com.bglandolt.immersivevehicles.CommonProxy;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.client.registry.RenderingRegistry;

public class ClientProxy extends CommonProxy {
    @Override
    public void preInit() {
        RenderingRegistry.registerEntityRenderingHandler(EntityMovingPlatform.class, RenderMovingPlatform::new);
        MinecraftForge.EVENT_BUS.register(new ClientDeckEvents());
    }

    @Override
    public EntityPlayer getLocalPlayer() {
        return Minecraft.getMinecraft().player;
    }

    @Override
    public void onRiderSync(int deckId, int[] ids, float[] xyz) {
        Minecraft.getMinecraft().addScheduledTask(() -> ClientRiderSync.receive(deckId, ids, xyz));
    }
}

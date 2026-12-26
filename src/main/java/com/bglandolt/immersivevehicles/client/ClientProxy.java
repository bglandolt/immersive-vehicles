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
        DeckDrawer.register();
        MinecraftForge.EVENT_BUS.register(new ClientDeckEvents());
        MinecraftForge.EVENT_BUS.register(new HelmClient());
        MinecraftForge.EVENT_BUS.register(new DeckSway());
        HelmClient.register();
    }

    @Override
    public void onDeckPose(int deckId, long tick, double x, double y, double z, double yaw) {
        Minecraft.getMinecraft().addScheduledTask(() -> HelmClient.receivePose(deckId, tick, x, y, z, yaw));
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

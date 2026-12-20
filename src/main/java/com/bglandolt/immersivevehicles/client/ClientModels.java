package com.bglandolt.immersivevehicles.client;

import com.bglandolt.immersivevehicles.ImmersiveVehicles;
import com.bglandolt.immersivevehicles.block.ModBlocks;
import net.minecraft.client.renderer.block.model.ModelResourceLocation;
import net.minecraftforge.client.event.ModelRegistryEvent;
import net.minecraftforge.client.model.ModelLoader;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.relauncher.Side;

/** The captain's wheel's item model (stage 5). */
@Mod.EventBusSubscriber(modid = ImmersiveVehicles.MODID, value = Side.CLIENT)
public final class ClientModels {
    private ClientModels() {}

    @SubscribeEvent
    public static void registerModels(ModelRegistryEvent event) {
        ModelLoader.setCustomModelResourceLocation(ModBlocks.CAPTAINS_WHEEL_ITEM, 0,
                new ModelResourceLocation(ModBlocks.CAPTAINS_WHEEL_ITEM.getRegistryName(), "inventory"));
    }
}

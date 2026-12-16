package com.bglandolt.immersivevehicles;

import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.registry.EntityEntry;
import net.minecraftforge.fml.common.registry.EntityEntryBuilder;

@Mod.EventBusSubscriber(modid = ImmersiveVehicles.MODID)
public final class ModEntities {
    private ModEntities() {}

    @SubscribeEvent
    public static void registerEntities(RegistryEvent.Register<EntityEntry> event) {
        event.getRegistry().register(EntityEntryBuilder.create()
                .entity(EntityMovingPlatform.class)
                .id(new ResourceLocation(ImmersiveVehicles.MODID, "moving_platform"), 0)
                .name(ImmersiveVehicles.MODID + ".moving_platform")
                // Range 128 blocks. Position packets are not used (both sides compute the position
                // from a synced tick), so a slow update interval and no velocity packets.
                .tracker(128, 20, false)
                .build());
    }
}

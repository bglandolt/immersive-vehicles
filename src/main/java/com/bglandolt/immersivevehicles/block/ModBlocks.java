package com.bglandolt.immersivevehicles.block;

import com.bglandolt.immersivevehicles.ImmersiveVehicles;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

/** The mod's blocks: the captain's wheel (stage 5). */
@Mod.EventBusSubscriber(modid = ImmersiveVehicles.MODID)
public final class ModBlocks {
    private ModBlocks() {}

    /** Set when blocks register; null before (structures read that early find no wheels). */
    public static Block CAPTAINS_WHEEL;
    public static Item CAPTAINS_WHEEL_ITEM;

    @SubscribeEvent
    public static void registerBlocks(RegistryEvent.Register<Block> event) {
        CAPTAINS_WHEEL = new BlockCaptainsWheel()
                .setRegistryName(ImmersiveVehicles.MODID, "captains_wheel")
                .setUnlocalizedName(ImmersiveVehicles.MODID + ".captains_wheel");
        event.getRegistry().register(CAPTAINS_WHEEL);
    }

    @SubscribeEvent
    public static void registerItems(RegistryEvent.Register<Item> event) {
        CAPTAINS_WHEEL_ITEM = new ItemBlock(CAPTAINS_WHEEL).setRegistryName(CAPTAINS_WHEEL.getRegistryName());
        event.getRegistry().register(CAPTAINS_WHEEL_ITEM);
    }
}

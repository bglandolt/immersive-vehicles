package com.bglandolt.immersivevehicles;

import net.minecraftforge.common.config.Config;
import net.minecraftforge.common.config.ConfigManager;
import net.minecraftforge.fml.client.event.ConfigChangedEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

/**
 * Settings in config/immersivevehicles.cfg. Defaults are placeholders for choices the user hasn't
 * made yet (see PLAN.md "Decisions"); change them here or in the file.
 */
@Config(modid = ImmersiveVehicles.MODID)
public final class IVConfig {
    private IVConfig() {}

    @Config.Comment({"Largest side, in blocks, of a structure that can become a vehicle",
            "(/ivdeck assemble and .rcst loading). Bigger costs more memory and network on spawn."})
    @Config.RangeInt(min = 1, max = 128)
    public static int maxStructureSize = 32;

    @Config.Comment({"Folders searched, in order, for .rcst files by /ivdeck load. Relative to the game folder.",
            "structures/active and structures/inactive are where Recurrent Complex keeps its files."})
    public static String[] structureFolders = {
            "config/immersivevehicles/structures", "structures/active", "structures/inactive"};

    @Mod.EventBusSubscriber(modid = ImmersiveVehicles.MODID)
    public static final class Sync {
        private Sync() {}

        @SubscribeEvent
        public static void onConfigChanged(ConfigChangedEvent.OnConfigChangedEvent event) {
            if (ImmersiveVehicles.MODID.equals(event.getModID())) {
                ConfigManager.sync(ImmersiveVehicles.MODID, Config.Type.INSTANCE);
            }
        }
    }
}

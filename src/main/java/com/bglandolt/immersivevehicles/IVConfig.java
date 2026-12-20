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

    @Config.Comment({"Top speed of a boat at the captain's wheel, in blocks per tick (0.15 is about a vanilla boat)."})
    @Config.RangeDouble(min = 0.01, max = 1.0)
    public static double boatTopSpeed = 0.15;

    @Config.Comment({"Fastest turn at the captain's wheel, in degrees per tick. Big structures turn slower than this",
            "by themselves, so their far end never moves more than 0.8 blocks a tick."})
    @Config.RangeDouble(min = 0.1, max = 6.0)
    public static double helmTurnRate = 2.0;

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

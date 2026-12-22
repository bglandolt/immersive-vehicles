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

    @Config.Comment({"Blocks that lift an airship (its balloon), by registry name. A steered structure is an airship when",
            "these make up at least liftShare of its blocks."})
    public static String[] liftBlocks = {"minecraft:wool"};

    @Config.Comment({"Share of an airship's blocks that must be lift blocks (0.2 = one in five)."})
    @Config.RangeDouble(min = 0.01, max = 1.0)
    public static double liftShare = 0.2;

    @Config.Comment({"Top speed of an airship at the captain's wheel, in blocks per tick."})
    @Config.RangeDouble(min = 0.01, max = 1.0)
    public static double airshipTopSpeed = 0.25;

    @Config.Comment({"How fast an airship rises or sinks at the wheel (jump to rise, sprint key to sink), in blocks per tick."})
    @Config.RangeDouble(min = 0.01, max = 0.5)
    public static double airshipClimbSpeed = 0.08;

    @Config.Comment({"An airship whose hull hits the ground at this speed or faster (blocks per tick) crashes: it explodes",
            "where it hit, from a small pop up to TNT's strength at top speed, and is left a wreck. Slower is a safe landing."})
    @Config.RangeDouble(min = 0.01, max = 1.0)
    public static double crashSpeed = 0.12;

    @Config.Comment({"Whether an airship crash's explosion breaks blocks, as TNT does. Off: it only hurts and knocks back."})
    public static boolean crashBreaksTerrain = false;

    @Config.Comment({"Sneak and right-click a captain's wheel placed in the world, with an empty hand, to turn every block",
            "joined to it into a ship steered from it; sneak and right-click the wheel of a still ship to put it back as",
            "blocks. Off: only the /ivdeck commands make or place structures."})
    public static boolean wheelAssembly = true;

    @Config.Comment({"Most blocks a ship made from its wheel may have. The fill stops at air, water and the",
            "assemblyStopBlocks; a ship that touches a pier, wall or tree goes past this and is refused."})
    @Config.RangeInt(min = 1, max = 32768)
    public static int maxAssemblyBlocks = 4096;

    @Config.Comment({"Blocks a ship made from its wheel never takes along, by registry name: the ground it was built on.",
            "Air, liquids and unbreakable blocks are never taken either."})
    public static String[] assemblyStopBlocks = {
            "minecraft:grass", "minecraft:dirt", "minecraft:stone", "minecraft:sand", "minecraft:gravel",
            "minecraft:sandstone", "minecraft:red_sandstone", "minecraft:clay", "minecraft:hardened_clay",
            "minecraft:stained_hardened_clay", "minecraft:mycelium", "minecraft:farmland", "minecraft:grass_path",
            "minecraft:snow", "minecraft:snow_layer", "minecraft:ice", "minecraft:packed_ice", "minecraft:netherrack",
            "minecraft:soul_sand", "minecraft:end_stone", "minecraft:tallgrass", "minecraft:double_plant",
            "minecraft:red_flower", "minecraft:yellow_flower", "minecraft:leaves", "minecraft:leaves2",
            "minecraft:waterlily", "minecraft:reeds", "minecraft:cactus",
            "minecraft:coal_ore", "minecraft:iron_ore", "minecraft:gold_ore", "minecraft:diamond_ore",
            "minecraft:redstone_ore", "minecraft:lapis_ore", "minecraft:emerald_ore"};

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

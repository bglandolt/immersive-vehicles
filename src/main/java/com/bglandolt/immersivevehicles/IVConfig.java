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

    @Config.Comment({"Sneak and right-click a captain's wheel placed in the world, with an empty hand, to turn the ship built",
            "around it into a moving structure; sneak and right-click the wheel of a stopped one to put it back as blocks.",
            "Off: only the /ivdeck commands make and place structures."})
    public static boolean assembleFromWheel = true;

    @Config.Comment({"Most blocks a ship found from its wheel may have. A ship touching the ground or a building is refused",
            "instead of taking them with it."})
    @Config.RangeInt(min = 1, max = 32768)
    public static int maxAssembleBlocks = 4096;

    @Config.Comment({"Blocks never taken into a ship found from its wheel: the ground, plants and ice it rests on or in.",
            "Registry names. Air, liquids and unbreakable blocks are always left out."})
    public static String[] assembleSkipBlocks = {
            "minecraft:grass", "minecraft:dirt", "minecraft:stone", "minecraft:sand", "minecraft:gravel", "minecraft:clay",
            "minecraft:mycelium", "minecraft:netherrack", "minecraft:end_stone", "minecraft:soul_sand", "minecraft:farmland",
            "minecraft:grass_path", "minecraft:tallgrass", "minecraft:double_plant", "minecraft:red_flower",
            "minecraft:yellow_flower", "minecraft:deadbush", "minecraft:leaves", "minecraft:leaves2", "minecraft:snow_layer",
            "minecraft:ice", "minecraft:packed_ice", "minecraft:frosted_ice", "minecraft:waterlily", "minecraft:reeds",
            "minecraft:cactus", "minecraft:vine", "minecraft:brown_mushroom", "minecraft:red_mushroom", "minecraft:sapling"};

    @Config.Comment({"Ask other mods (land claims, villages) before taking a ship's blocks out of the world",
            "or putting them back from the wheel, as if the player broke and placed each one. Refused anywhere: nothing changes.",
            "Spawn protection, the world border and adventure mode are always respected."})
    public static boolean askProtectionMods = true;

    @Config.Comment({"Chests (and ender chests) on a moving structure open with a right-click while it moves or stands."})
    public static boolean chestsAboard = true;

    @Config.Comment({"STOPGAP until mobs can find paths on a structure: a mob standing on one, with a target on it and no path,",
            "walks straight at its target. Off: mobs aboard only fight what they can reach."})
    public static boolean deckMobSteering = true;

    @Config.Comment({"Whether that stopgap also drives other mods' mobs. Off by default: their own fighting and waiting AI",
            "(ToroQuest guards and archers, Immersive Spawning's ambushers) is left alone."})
    public static boolean steerModdedMobs = false;

    @Config.Comment({"How much your own first-person view tilts with a swaying boat or airship you stand on (client):",
            "0 keeps the view level, 1 tilts it as much as the deck is drawn tilting."})
    @Config.RangeDouble(min = 0, max = 1)
    public static double cameraSway = 0.5;

    @Config.Comment({"No mob spawns inside a moving structure's blocks (natural spawning and spawners)."})
    public static boolean noSpawnsInsideStructures = true;

    @Config.Comment({"How much a boat afloat and an airship sway (drawn only; the floor stays level for walking).",
            "1 is the normal gentle sway, 2 doubles it, 0 turns it off."})
    @Config.RangeDouble(min = 0.0, max = 2.0)
    public static double swayScale = 1.0;

    @Config.Comment({"How far a captain's wheel on a moving structure spins as the structure turns: degrees of wheel for",
            "each degree of turn. 0: the wheel stays still."})
    @Config.RangeDouble(min = 0.0, max = 20.0)
    public static double wheelSpin = 6.0;

    @Config.Comment({"Whether an airship that hits the ground at crashSpeed or faster crashes (explodes and is left a wreck).",
            "Off: every landing just stops it."})
    public static boolean crashes = true;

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

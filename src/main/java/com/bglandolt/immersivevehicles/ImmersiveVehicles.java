package com.bglandolt.immersivevehicles;

import com.bglandolt.immersivevehicles.command.CommandDeck;
import com.bglandolt.immersivevehicles.deck.DeckEvents;
import com.bglandolt.immersivevehicles.net.IVNetwork;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.SidedProxy;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.event.FMLServerStartingEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Moving-structure engine. Stage 1: one 5x5 platform that moves back and forth, which players and
 * mobs can stand, walk, jump and fight on. No coremod, no mixins: everything goes through Forge events.
 *
 * MODID and NAME are working names; see AUDIT.md "Decisions for you".
 */
@Mod(modid = ImmersiveVehicles.MODID, name = ImmersiveVehicles.NAME, version = ImmersiveVehicles.VERSION,
        acceptedMinecraftVersions = "[1.12.2]")
public class ImmersiveVehicles {
    public static final String MODID = "immersivevehicles";
    public static final String NAME = "Immersive Vehicles (working name)";
    public static final String VERSION = "0.2.0-stage1b";

    public static final Logger LOG = LogManager.getLogger(MODID);

    @SidedProxy(clientSide = "com.bglandolt.immersivevehicles.client.ClientProxy",
            serverSide = "com.bglandolt.immersivevehicles.CommonProxy")
    public static CommonProxy proxy;

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        MinecraftForge.EVENT_BUS.register(new DeckEvents());
        IVNetwork.init();
        proxy.preInit();
    }

    @Mod.EventHandler
    public void serverStarting(FMLServerStartingEvent event) {
        event.registerServerCommand(new CommandDeck());
    }
}

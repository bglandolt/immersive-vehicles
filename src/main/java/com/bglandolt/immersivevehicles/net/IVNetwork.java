package com.bglandolt.immersivevehicles.net;

import com.bglandolt.immersivevehicles.ImmersiveVehicles;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraftforge.fml.relauncher.Side;

/** The mod's one network channel. Message ids are fixed: only append new ones. */
public final class IVNetwork {
    public static final SimpleNetworkWrapper CHANNEL = NetworkRegistry.INSTANCE.newSimpleChannel(ImmersiveVehicles.MODID);

    private IVNetwork() {}

    public static void init() {
        CHANNEL.registerMessage(MessageRiderSync.Handler.class, MessageRiderSync.class, 0, Side.CLIENT);
        CHANNEL.registerMessage(MessageOwnRider.Handler.class, MessageOwnRider.class, 1, Side.SERVER);
        CHANNEL.registerMessage(MessageDeckPose.Handler.class, MessageDeckPose.class, 2, Side.CLIENT);
        CHANNEL.registerMessage(MessageHelm.Handler.class, MessageHelm.class, 3, Side.SERVER);
    }
}

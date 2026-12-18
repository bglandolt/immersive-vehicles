package com.bglandolt.immersivevehicles.client;

import com.bglandolt.immersivevehicles.deck.DeckTicker;
import net.minecraft.client.Minecraft;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

/**
 * Client side of the deck tick. ClientTickEvent END runs after the client world has updated every
 * entity (the local player included), which gives the same order as the server's WorldTickEvent END.
 * Decks only move if the world actually updated them this tick, so nothing moves while paused.
 * Then remote riders are placed on the moved decks (stage 1b, ClientRiderSync).
 */
public class ClientDeckEvents {
    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world != null) {
            DeckTicker.tickWorld(mc.world, mc.player);
            ClientRiderSync.tick(mc.world, mc.player);
            if (mc.world.getTotalWorldTime() % 40 == 0) RenderMovingPlatform.sweep(false);
        } else {
            ClientRiderSync.clear();
            RenderMovingPlatform.sweep(true);
        }
    }
}

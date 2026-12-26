package com.bglandolt.immersivevehicles.client;

import com.bglandolt.immersivevehicles.core.Pose;
import com.bglandolt.immersivevehicles.deck.DeckRegistry;
import com.bglandolt.immersivevehicles.deck.DeckTicker;
import com.bglandolt.immersivevehicles.deck.TurnedDeckCollision;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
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
            DeckDrawer.tick(mc);
            if (mc.world.getTotalWorldTime() % 40 == 0) RenderMovingPlatform.sweep(false);
        } else {
            ClientRiderSync.clear();
            DeckDrawer.clear();
            RenderMovingPlatform.sweep(true);
        }
    }

    /**
     * The local player's own report (review item 2). PlayerTickEvent END fires at the end of
     * EntityPlayer.onUpdate; EntityPlayerSP sends its movement packet right after, in
     * onUpdateWalkingPlayer, so the server gets the report and the matching position in order.
     */
    @SubscribeEvent
    public void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || event.side.isServer()) return;
        if (!(event.player instanceof EntityPlayerSP)) return; // other players' copies don't report
        // Stage 4: a turned deck isn't in vanilla's collision; meet it in its own frame first, so the
        // report and vanilla's movement packet both carry the resolved position.
        if (!event.player.isSpectator()) {
            for (EntityMovingPlatform deck : DeckRegistry.get(event.player.world)) {
                if (deck.isDead || !deck.hasPath()) continue;
                Pose pose = deck.getPose();
                if (!pose.isSquare()) TurnedDeckCollision.resolve(event.player, deck, pose);
            }
        }
        ClientRiderSync.reportSelf(event.player.world, event.player);
    }
}

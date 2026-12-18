package com.bglandolt.immersivevehicles.client;

import com.bglandolt.immersivevehicles.core.RemoteRiders;
import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.deck.DeckRegistry;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import com.bglandolt.immersivevehicles.net.IVNetwork;
import com.bglandolt.immersivevehicles.net.MessageOwnRider;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Client half of rider sync (stage 1b). Places other players and mobs on this client's copy of
 * each deck from the deck-local positions the server sends, and reports the local player's own
 * deck-local position to the server.
 *
 * Runs at ClientTickEvent END, after the decks advanced, so riders land on the deck's new position.
 * Vanilla's own interpolation still runs during the tick; we overwrite its result at the end, and
 * rendering interpolates between our last two placements. When packets stop, vanilla takes over.
 */
public final class ClientRiderSync {
    private static final Map<Integer, RemoteRiders> DECKS = new HashMap<>();

    private ClientRiderSync() {}

    /** Called on the client thread with a received MessageRiderSync. */
    static void receive(int deckId, int[] ids, float[] xyz) {
        RemoteRiders r = DECKS.get(deckId);
        if (r == null) {
            if (ids.length == 0) return;
            r = new RemoteRiders();
            DECKS.put(deckId, r);
        }
        r.receive(ids, xyz);
    }

    static void tick(World world, EntityPlayer self) {
        if (!DECKS.isEmpty()) placeRemoteRiders(world, self);
        reportSelf(world, self);
    }

    private static void placeRemoteRiders(World world, EntityPlayer self) {
        Iterator<Map.Entry<Integer, RemoteRiders>> it = DECKS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, RemoteRiders> d = it.next();
            Entity deckEntity = world.getEntityByID(d.getKey());
            RemoteRiders riders = d.getValue();
            if (!(deckEntity instanceof EntityMovingPlatform) || !riders.tick() || riders.isEmpty()) {
                it.remove();
                continue;
            }
            Vec3 o = ((EntityMovingPlatform) deckEntity).getOrigin();
            for (Map.Entry<Integer, RemoteRiders.Track> t : riders.tracks().entrySet()) {
                if (self != null && t.getKey() == self.getEntityId()) continue; // we carry ourselves
                Entity e = world.getEntityByID(t.getKey());
                if (e == null || e.isRiding()) continue;
                Vec3 l = t.getValue().local();
                e.setPosition(o.x + l.x, o.y + l.y, o.z + l.z);
            }
        }
    }

    private static void reportSelf(World world, EntityPlayer self) {
        if (self == null) return;
        int id = self.getEntityId();
        for (EntityMovingPlatform deck : DeckRegistry.get(world)) {
            if (!deck.attached.contains(id)) continue;
            Vec3 o = deck.getOrigin();
            IVNetwork.CHANNEL.sendToServer(new MessageOwnRider(deck.getEntityId(),
                    (float) (self.posX - o.x), (float) (self.posY - o.y), (float) (self.posZ - o.z)));
            return; // one deck at a time
        }
    }

    /** Forget everything when leaving a world. */
    static void clear() {
        DECKS.clear();
    }
}

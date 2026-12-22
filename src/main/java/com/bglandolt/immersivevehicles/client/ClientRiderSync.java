package com.bglandolt.immersivevehicles.client;

import com.bglandolt.immersivevehicles.core.Box;
import com.bglandolt.immersivevehicles.core.Pose;
import com.bglandolt.immersivevehicles.core.RemoteRiders;
import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.deck.DeckRegistry;
import com.bglandolt.immersivevehicles.deck.McBox;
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
 * deck-local position and deck tick to the server so the server can check it (reportSelf).
 *
 * Runs at ClientTickEvent END, after the decks advanced, so riders land on the deck's new position.
 * Vanilla's own interpolation still runs during the tick; we overwrite its result at the end, and
 * rendering interpolates between our last two placements. When packets stop, vanilla takes over.
 */
public final class ClientRiderSync {
    private static final Map<Integer, RemoteRiders> DECKS = new HashMap<>();
    /** Report while within this distance of a deck's bounds (the server checks within 2.5). */
    private static final double REPORT_MARGIN = 2.0;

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
            Pose o = ((EntityMovingPlatform) deckEntity).getPose();
            for (Map.Entry<Integer, RemoteRiders.Track> t : riders.tracks().entrySet()) {
                if (self != null && t.getKey() == self.getEntityId()) continue; // we carry ourselves
                Entity e = world.getEntityByID(t.getKey());
                if (e == null || e.isRiding()) continue;
                Vec3 w = o.world(t.getValue().local());
                e.setPosition(w.x, w.y, w.z);
            }
        }
    }

    /**
     * Tells the server which deck tick this client saw and where its player stood relative to it.
     * Called at PlayerTickEvent END for the local player: the player has just moved against the
     * deck's current (not yet advanced) position, and vanilla sends its movement packet for this
     * same position right after this event, so the server can pair the two. Sent while the
     * player is on or within reach of a deck, so walking up to a hull is checked too.
     */
    static void reportSelf(World world, EntityPlayer self) {
        if (self == null || self.isSpectator() || self.isRiding()) return;
        int id = self.getEntityId();
        Box body = McBox.of(self.getEntityBoundingBox());
        EntityMovingPlatform best = null;
        for (EntityMovingPlatform deck : DeckRegistry.get(world)) {
            if (deck.isDead || !deck.hasPath()) continue;
            if (deck.attached.contains(id)) { best = deck; break; }
            if (best == null && deck.worldBounds().grow(REPORT_MARGIN).intersects(body)) best = deck;
        }
        if (best == null) return;
        Vec3 l = best.getPose().local(new Vec3(self.posX, self.posY, self.posZ));
        IVNetwork.CHANNEL.sendToServer(new MessageOwnRider(best.getEntityId(), (int) (best.getPathTick() & 0x7FFFFFFF),
                (float) l.x, (float) l.y, (float) l.z));
    }

    /** Forget everything when leaving a world. */
    static void clear() {
        DECKS.clear();
    }
}

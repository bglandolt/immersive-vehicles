package com.bglandolt.immersivevehicles.deck;

import com.bglandolt.immersivevehicles.core.DeckPresence;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Live decks per world. The collision hook runs for every entity move in the world, so the common
 * case (no decks in this world) must cost one map lookup and nothing else.
 *
 * Client and server worlds get separate maps because in single player both threads run at once and
 * each only ever touches its own map. No locking needed.
 *
 * The lists are copy-on-write: adding or dropping a structure makes a new list, so a structure that
 * joins the world while another part of the mod is going through the list (a chunk loading in the
 * middle of a tick) can't break that loop.
 */
public final class DeckRegistry {
    private static final Map<World, List<EntityMovingPlatform>> SERVER = new WeakHashMap<>();
    private static final Map<World, List<EntityMovingPlatform>> CLIENT = new WeakHashMap<>();

    private DeckRegistry() {}

    private static Map<World, List<EntityMovingPlatform>> side(World world) {
        return world.isRemote ? CLIENT : SERVER;
    }

    /** Decks in this world. Never null. Do not modify the returned list. */
    public static List<EntityMovingPlatform> get(World world) {
        if (world == null) return Collections.emptyList();
        List<EntityMovingPlatform> list = side(world).get(world);
        return list == null ? Collections.<EntityMovingPlatform>emptyList() : list;
    }

    /**
     * Called when the deck joins the world (spawned, or read from a chunk) and every tick it is
     * updated; cheap for the handful of decks we expect.
     */
    public static void ensure(EntityMovingPlatform deck) {
        Map<World, List<EntityMovingPlatform>> map = side(deck.world);
        List<EntityMovingPlatform> list = map.get(deck.world);
        if (list != null && list.contains(deck)) return;
        List<EntityMovingPlatform> next = list == null ? new ArrayList<>(2) : new ArrayList<>(list);
        next.add(deck);
        map.put(deck.world, next);
    }

    /**
     * Drops dead decks, and decks the world stopped updating that no loaded chunk holds any more
     * (their chunk unloaded). A deck the world merely isn't updating (near the edge of the loaded
     * area) stays solid: see {@link DeckPresence}. Called from the tick handler. A deck that starts
     * updating again re-registers.
     */
    public static void prune(World world) {
        List<EntityMovingPlatform> list = side(world).get(world);
        if (list == null) return;
        List<EntityMovingPlatform> next = new ArrayList<>(list.size());
        for (EntityMovingPlatform d : list) {
            boolean stale = d.ticksSinceWorldUpdate > DeckPresence.FORGET_AFTER_TICKS;
            if (DeckPresence.keep(d.isDead, d.world == world, d.ticksSinceWorldUpdate,
                    stale && EntityMovingPlatform.heldByLoadedChunk(d))) next.add(d);
        }
        if (next.size() == list.size()) return;
        if (next.isEmpty()) side(world).remove(world);
        else side(world).put(world, next);
    }

    /** The world is unloading: forget its decks (they hold the world, so the weak map would keep it). */
    public static void forget(World world) {
        side(world).remove(world);
    }
}

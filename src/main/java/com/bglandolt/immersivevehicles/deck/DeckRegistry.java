package com.bglandolt.immersivevehicles.deck;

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

    /** Called by the deck every tick it is updated; cheap for the handful of decks we expect. */
    public static void ensure(EntityMovingPlatform deck) {
        Map<World, List<EntityMovingPlatform>> map = side(deck.world);
        List<EntityMovingPlatform> list = map.get(deck.world);
        if (list == null) {
            list = new ArrayList<>(2);
            map.put(deck.world, list);
        }
        if (!list.contains(deck)) list.add(deck);
    }

    /**
     * Drops dead decks and decks the world stopped updating (chunk unloaded). Called from the tick
     * handler, never from inside the collision hook. A deck that starts updating again re-registers.
     */
    public static void prune(World world) {
        List<EntityMovingPlatform> list = side(world).get(world);
        if (list == null) return;
        list.removeIf(d -> d.isDead || d.world != world || d.ticksSinceWorldUpdate > 40);
        if (list.isEmpty()) side(world).remove(world);
    }

    /** The world is unloading: forget its decks (they hold the world, so the weak map would keep it). */
    public static void forget(World world) {
        side(world).remove(world);
    }
}

package com.bglandolt.immersivevehicles.core;

/**
 * When a structure's collision is in the world for everyone else (DeckRegistry), as plain rules
 * the headless tests can check.
 *
 * A structure is solid from the moment it joins the world until it leaves it: not only while the
 * world updates it. Minecraft only updates an entity while every chunk within 32 blocks of it is
 * loaded, so near the edge of the loaded area a structure can sit still, not updated, while a mob
 * standing on its far end (up to a structure's length closer to the players) is still updated and
 * walks, falls and gets pushed as usual. If the structure's blocks stopped being solid then, that
 * mob would fall through the floor.
 */
public final class DeckPresence {
    /**
     * Ticks without an update before a structure that no loaded chunk holds is forgotten. Chunk
     * unloading is the usual reason; a short wait covers the tick or two a moving entity spends
     * between chunks.
     */
    public static final int FORGET_AFTER_TICKS = 40;

    private DeckPresence() {}

    /**
     * Whether a structure stays solid for other entities.
     *
     * @param dead               removed from the world (or a duplicate copy that marked itself dead)
     * @param sameWorld          still in the world whose list this is
     * @param ticksSinceUpdate   world ticks since the world last updated it
     * @param heldByLoadedChunk  a loaded chunk still lists it (false once its chunk has unloaded)
     */
    public static boolean keep(boolean dead, boolean sameWorld, int ticksSinceUpdate, boolean heldByLoadedChunk) {
        if (dead || !sameWorld) return false;
        return ticksSinceUpdate <= FORGET_AFTER_TICKS || heldByLoadedChunk;
    }
}

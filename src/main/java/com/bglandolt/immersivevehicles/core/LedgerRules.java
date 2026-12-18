package com.bglandolt.immersivevehicles.core;

import java.util.function.DoubleSupplier;

/**
 * The rules that keep a moving structure's blocks from being lost or duplicated (review item 3),
 * with no Minecraft classes so every case can be tested headless (LedgerRulesTest).
 *
 * <h3>The problem</h3>
 * Assembling a structure takes blocks out of some chunks and puts an entity (holding those blocks
 * and their chest contents) into another chunk. Placing it does the reverse. Minecraft saves each
 * chunk on its own schedule, so after a crash any mix of those chunks may be on disk: the blocks
 * AND the entity (a duplicate), or neither (a loss). A chunk saved at two moments can also leave two
 * copies of the entity on disk.
 *
 * <h3>The fix: a ledger</h3>
 * Each world keeps a small ledger file, written to disk (atomically) BEFORE every assemble, load,
 * spawn, place or clear takes effect, so the ledger always knows what was meant to happen. Each
 * structure has one entry, keyed by the entity's UUID, holding:
 * <ul>
 * <li>its state: {@link State#MOVING} (an entity), {@link State#PLACED} (put back as blocks) or
 * {@link State#REMOVED} (cleared on purpose);</li>
 * <li>a generation number, raised whenever the ledger rebuilds the entity from its backup, so an
 * older copy that turns up later is recognised;</li>
 * <li>a backup of the blocks and chest contents (taken once: they can't change while moving);</li>
 * <li>a path-tick floor: the entity's path tick only goes up, so a copy whose tick is below what
 * the ledger knows was surely saved earlier is a stale copy;</li>
 * <li>how many autosaves are still "pending" since the last change. Within that window, the chunks
 * involved may not be on disk yet, so the world itself is looked at to see which half survived.
 * After two autosaves (or a clean shutdown) everything is surely on disk and the window closes.</li>
 * </ul>
 * When a structure entity loads, {@link #onEntityLoaded} says whether to keep it. When an entry's
 * entity hasn't turned up although its chunk has been loaded a while, {@link #onUnseen} says
 * whether to rebuild it from the backup. The "are the blocks still there" questions are only asked
 * (and the chunks only read) inside the pending window.
 */
public final class LedgerRules {
    public enum State { MOVING, PLACED, REMOVED }

    /** Autosaves to wait after a change before trusting that every chunk involved is on disk. */
    public static final int PENDING_SAVES = 2;
    /** A structure counts as "there" in the world if at least this share of its blocks match. */
    public static final double THERE_FRACTION = 0.5;
    /** Unseen checks (100 ticks apart) the entry's chunk must stay loaded before a rebuild. */
    public static final int LOADED_CHECKS_BEFORE_REBUILD = 2;

    /** The ledger's knowledge about one structure. The Minecraft side adds the backup and positions. */
    public static final class Entry {
        public State state = State.MOVING;
        public int gen;
        /** Autosaves left before the last place or clear is surely on disk. */
        public int pendingSaves = PENDING_SAVES;
        /** Assembled from world blocks (true) or spawned / loaded from a file (false). */
        public boolean hasSource;
        /** Autosaves left before the removal of the assembled blocks is surely on disk. */
        public int sourcePendingSaves;
        /** Path tick at the most recent autosave while the entity was loaded. */
        public long tickAtLastSave;
        /** Path tick that is surely on disk: copies below it are stale. */
        public long tickFloor;

        // Not saved: this server session only.
        public boolean seenThisSession;
        public long sessionMaxTick = -1;
        public int loadedChecks;

        public boolean pending() { return pendingSaves > 0; }

        public boolean sourcePending() { return hasSource && sourcePendingSaves > 0; }

        /** A new entry for a structure just assembled from the world ({@code fromWorld}) or spawned. */
        public static Entry create(boolean fromWorld) {
            Entry e = new Entry();
            e.hasSource = fromWorld;
            e.sourcePendingSaves = fromWorld ? PENDING_SAVES : 0;
            return e;
        }
    }

    public enum OnLoad {
        /** A real copy: keep it running. */
        KEEP,
        /** A real copy of a structure whose place was lost in a crash: keep it and mark it moving again. */
        KEEP_REVIVE,
        /** A stale or duplicate copy: remove the entity, put no blocks anywhere. */
        REMOVE_ENTITY,
        /** The world kept the blocks and this copy is extra: remove the entity and the entry. */
        REMOVE_ENTITY_AND_ENTRY,
        /**
         * Both the assembled-from blocks and the put-back blocks reached disk (a crash right after an
         * assemble and a quick place): remove the entity, take the put-back copy out of the world
         * again, and drop the entry. The original blocks stay where they always were.
         */
        REMOVE_ENTITY_UNDO_PLACE
    }

    public enum OnUnseen {
        WAIT, DROP_ENTRY, REBUILD,
        /** As {@link OnLoad#REMOVE_ENTITY_UNDO_PLACE}, with no entity to remove. */
        UNDO_PLACE
    }

    private LedgerRules() {}

    /**
     * A structure entity has just loaded (or been spawned) and is about to run its first tick.
     *
     * @param e              its ledger entry, or null if the ledger has none
     * @param entityGen      the generation saved in the entity
     * @param entityTick     its path tick
     * @param sourceShare    share of its blocks still at the place it was assembled from (read lazily)
     * @param placedShare    share of its blocks at the place it was put back (read lazily)
     */
    public static OnLoad onEntityLoaded(Entry e, int entityGen, long entityTick,
                                        DoubleSupplier sourceShare, DoubleSupplier placedShare) {
        if (e == null) return OnLoad.REMOVE_ENTITY; // the ledger was told it's gone, long ago
        if (entityGen < e.gen) return OnLoad.REMOVE_ENTITY; // rebuilt since this copy was saved
        if (e.state == State.REMOVED) return OnLoad.REMOVE_ENTITY;
        if (entityTick < e.tickFloor) return OnLoad.REMOVE_ENTITY; // an older save of the same entity
        if (e.sessionMaxTick >= 0 && entityTick < e.sessionMaxTick) return OnLoad.REMOVE_ENTITY; // a newer copy already ran
        boolean sourceThere = e.sourcePending() && sourceShare.getAsDouble() >= THERE_FRACTION;
        boolean placedThere = e.state == State.PLACED && e.pending() && placedShare.getAsDouble() >= THERE_FRACTION;
        if (sourceThere && placedThere) return OnLoad.REMOVE_ENTITY_UNDO_PLACE;
        if (sourceThere) return OnLoad.REMOVE_ENTITY_AND_ENTRY; // the assemble never reached disk: the world kept the blocks
        if (e.state == State.PLACED) {
            if (!e.pending() || placedThere) return OnLoad.REMOVE_ENTITY_AND_ENTRY; // the place is on disk
            return OnLoad.KEEP_REVIVE; // the place was lost in a crash; this copy is the structure
        }
        return OnLoad.KEEP;
    }

    /**
     * An entry whose entity hasn't shown up this session, checked every 100 ticks.
     *
     * @param chunkLoaded whether the chunk where the entity was last known to be is loaded now
     */
    public static OnUnseen onUnseen(Entry e, boolean chunkLoaded, DoubleSupplier sourceShare, DoubleSupplier placedShare) {
        if (e.seenThisSession) return OnUnseen.WAIT; // it exists; it's just unloaded now
        if (e.state == State.REMOVED) return e.pending() ? OnUnseen.WAIT : OnUnseen.DROP_ENTRY;
        if (!chunkLoaded) {
            e.loadedChecks = 0;
            return OnUnseen.WAIT;
        }
        if (++e.loadedChecks < LOADED_CHECKS_BEFORE_REBUILD) return OnUnseen.WAIT;
        boolean sourceThere = e.sourcePending() && sourceShare.getAsDouble() >= THERE_FRACTION;
        boolean placedThere = e.state == State.PLACED && e.pending() && placedShare.getAsDouble() >= THERE_FRACTION;
        if (sourceThere && placedThere) return OnUnseen.UNDO_PLACE;
        if (sourceThere) return OnUnseen.DROP_ENTRY; // the world still has the original blocks
        if (e.state == State.PLACED) {
            // Entity gone and blocks there: the place is on disk. Entity gone and no blocks: the
            // place was lost in a crash after the entity's chunk was saved; rebuild it.
            return !e.pending() || placedThere ? OnUnseen.DROP_ENTRY : OnUnseen.REBUILD;
        }
        return OnUnseen.REBUILD;
    }

    /** Applies a rebuild: the new entity gets the next generation, starting at {@code tick}. */
    public static void rebuilt(Entry e, long tick) {
        e.gen++;
        e.state = State.MOVING;
        e.pendingSaves = PENDING_SAVES;
        e.tickAtLastSave = tick;
        e.tickFloor = tick;
        e.seenThisSession = true;
        e.sessionMaxTick = tick;
        e.loadedChecks = 0;
    }

    /** A loaded entity passed {@link #onEntityLoaded} (or is running): note its tick. */
    public static void seen(Entry e, long tick) {
        e.seenThisSession = true;
        if (tick > e.sessionMaxTick) e.sessionMaxTick = tick;
    }

    /**
     * An autosave is happening. {@code loadedTick} is the entity's path tick if it is loaded now
     * (its chunk is being saved with it), else null. Returns true if the entry can be deleted.
     */
    public static boolean onAutosave(Entry e, Long loadedTick) {
        e.tickFloor = e.tickAtLastSave; // the previous autosave's chunk writes have surely finished
        if (loadedTick != null) e.tickAtLastSave = loadedTick;
        if (e.pendingSaves > 0) e.pendingSaves--;
        if (e.sourcePendingSaves > 0) e.sourcePendingSaves--;
        return e.state != State.MOVING && e.pendingSaves == 0 && e.sourcePendingSaves == 0;
    }

    /** The world was saved and flushed on a clean shutdown or unload. Returns true if deletable. */
    public static boolean onCleanUnload(Entry e, Long loadedTick) {
        if (loadedTick != null) e.tickAtLastSave = loadedTick;
        e.tickFloor = e.tickAtLastSave;
        e.pendingSaves = 0;
        e.sourcePendingSaves = 0;
        return e.state != State.MOVING;
    }

    /** About to put the structure back as blocks. */
    public static void placing(Entry e) {
        e.state = State.PLACED;
        e.pendingSaves = PENDING_SAVES;
    }

    /** About to delete the structure on purpose. */
    public static void removing(Entry e) {
        e.state = State.REMOVED;
        e.pendingSaves = PENDING_SAVES;
    }

    /** A placed structure turned out not to be in the world after a crash: it's moving again. */
    public static void revived(Entry e) {
        e.state = State.MOVING;
        e.pendingSaves = PENDING_SAVES;
    }
}

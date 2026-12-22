package com.bglandolt.immersivevehicles.core;

import com.bglandolt.immersivevehicles.core.LedgerRules.Entry;
import com.bglandolt.immersivevehicles.core.LedgerRules.PlaceCheck;
import com.bglandolt.immersivevehicles.core.LedgerRules.State;
import com.bglandolt.immersivevehicles.core.LedgerRules.Task;

/**
 * The order of steps for every change to a structure, and for every repair after a crash. The
 * rule throughout: the ledger is written to disk before the world changes, so whatever step a
 * crash interrupts, the ledger on disk says who owns the blocks and the next start repairs the
 * world to match. Minecraft's StructureLedger and the headless CrashRecoveryTest both run these
 * same methods through a {@link Host}.
 */
public final class LedgerDriver {
    /** The world areas a structure touches. */
    public enum Area { SOURCE, PLACED, ENTITY }

    /** What the world side has to provide. Every method must work without loading chunks. */
    public interface Host {
        /**
         * Writes the whole ledger to disk, synchronously and atomically. Throws if it couldn't:
         * every step that would change the world after this write is then skipped.
         */
        void saveLedger();
        /** Writes the structure's backup (blocks, tile entity data, inventories) to disk, synchronously. Throws if it couldn't. */
        void writeBackup(Entry e);
        void addEntry(Entry e);
        void dropEntry(Entry e);
        /** Spawns the structure entity at its last known place with the entry's generation and this age. False if it can't (area not loaded). */
        boolean spawn(Entry e, long tick);
        /** Removes the live entity copy, if loaded. */
        void removeEntity(Entry e);
        /**
         * Removes the blocks at the area that match the structure (inventories emptied first, so
         * nothing drops), never touching blocks a PLACED structure owns, then closes any
         * container screen left open on a removed block.
         */
        void removeBlocks(Entry e, Area a);
        /**
         * Puts the structure's blocks at the placed area. False if something is in the way. What
         * was set stays until {@link #undoPlace}, also when this throws partway through.
         */
        boolean placeBlocks(Entry e);
        /** Takes back what {@link #placeBlocks} set, also after it threw. Throws if it couldn't take everything back. */
        void undoPlace(Entry e);
        PlaceCheck checkPlace(Entry e);
        /** Puts back missing blocks at the placed area from the backup. */
        void fillPlace(Entry e);
        /** True if every chunk of the area is loaded (never loads one). */
        boolean loaded(Entry e, Area a);
        /**
         * Saves the area's chunks to disk now and waits for the write. True only if every chunk
         * of the area was loaded and written.
         */
        boolean flush(Entry e, Area a);
        /** The live entity's age, or null if it isn't loaded. */
        Long loadedTick(Entry e);
        /** True if a copy of the entity is held by a loaded chunk, ticked yet or not. Never loads one. */
        boolean copyLoaded(Entry e);
    }

    private LedgerDriver() {}

    /** Off only in a control test, to show what the crash tests catch without {@link #onDisk}. */
    static boolean trustWrittenChunks = true;

    /** Records a new structure: backup first, then the ledger. Nothing in the world has changed yet. */
    public static Entry create(Host h, Entry e) {
        h.writeBackup(e);
        h.addEntry(e);
        try {
            h.saveLedger();
        } catch (RuntimeException ex) {
            h.dropEntry(e); // the file still holds the old ledger, without this entry
            throw ex;
        }
        return e;
    }

    /** Records a step before the world changes; if the ledger can't be written, takes the step back and rethrows. */
    private static void record(Host h, Entry e, Entry before) {
        try {
            h.saveLedger();
        } catch (RuntimeException ex) {
            e.restore(before);
            throw ex;
        }
    }

    /**
     * /ivdeck assemble. Ledger, then entity, then the source blocks go, then those chunks are saved.
     * Returns false (and nothing changed) if the entity couldn't be spawned.
     */
    public static boolean assemble(Host h, Entry e) {
        create(h, e);
        if (!h.spawn(e, 0)) {
            h.dropEntry(e);
            h.saveLedger();
            return false;
        }
        h.removeBlocks(e, Area.SOURCE);
        boolean onDisk = h.flush(e, Area.SOURCE);
        h.flush(e, Area.ENTITY);
        if (onDisk) onDisk(h, e, Area.SOURCE);
        return true;
    }

    /**
     * The area's chunks were written straight after the change, with no tick between: the ledger
     * stops guarding it. If that ledger write fails it keeps guarding it, which is only slower.
     */
    private static void onDisk(Host h, Entry e, Area a) {
        if (!trustWrittenChunks) return;
        Entry before = e.copy();
        if (a == Area.SOURCE) LedgerRules.sourceOnDisk(e);
        else LedgerRules.placedOnDisk(e);
        if (e.sourceCleanup == before.sourceCleanup && e.placedCleanup == before.placedCleanup && e.placeSaves == before.placeSaves) return;
        try {
            record(h, e, before);
        } catch (RuntimeException ex) {
            // still guarded, as before
        }
    }

    /** /ivdeck load (a structure file): ledger, then entity. */
    public static boolean load(Host h, Entry e) {
        create(h, e);
        if (!h.spawn(e, 0)) {
            h.dropEntry(e);
            h.saveLedger();
            return false;
        }
        h.flush(e, Area.ENTITY);
        return true;
    }

    /**
     * /ivdeck place. The ledger says PLACED before a block is set. If the place is blocked, or a
     * block throws an error partway through, what was set is taken back out and the ledger says
     * MOVING again, with the vehicle untouched. If even that fails, the vehicle goes and the
     * repair completes the place from the backup, so the structure is never half here, half
     * there. An error is passed on after the world is consistent again.
     */
    public static boolean place(Host h, Entry e) {
        Entry before = e.copy();
        LedgerRules.placing(e);
        record(h, e, before);
        boolean ok;
        RuntimeException failure = null;
        try {
            ok = h.placeBlocks(e);
        } catch (RuntimeException ex) {
            ok = false;
            failure = ex;
        }
        if (ok) {
            h.removeEntity(e);
            boolean onDisk = h.flush(e, Area.PLACED);
            h.flush(e, Area.ENTITY);
            if (onDisk) onDisk(h, e, Area.PLACED);
            return true;
        }
        try {
            h.undoPlace(e);
        } catch (RuntimeException ex) {
            LedgerRules.placeInterrupted(e);
            h.removeEntity(e);
            h.flush(e, Area.ENTITY);
            if (failure != null) ex.addSuppressed(failure);
            throw ex;
        }
        LedgerRules.placeUndone(e);
        h.saveLedger();
        if (h.flush(e, Area.PLACED)) onDisk(h, e, Area.PLACED);
        if (failure != null) throw failure;
        return false;
    }

    /** /ivdeck clear: deleted on purpose. */
    public static void clear(Host h, Entry e) {
        Entry before = e.copy();
        LedgerRules.removing(e);
        record(h, e, before);
        h.removeEntity(e);
        h.flush(e, Area.ENTITY);
    }

    /** An autosave is under way (chunks already queued). Returns true if the entry was dropped. */
    public static boolean autosave(Host h, Entry e) {
        if (LedgerRules.onAutosave(e, h.loadedTick(e))) {
            h.dropEntry(e);
            return true;
        }
        return false;
    }

    /**
     * Runs every repair this entry needs and can do now (call every 100 ticks). Each repair is
     * idempotent and is written to the ledger before (or right after, where redoing it is
     * harmless) the world changes. Returns the number of repairs made.
     */
    public static int repair(Host h, Entry e) {
        int done = 0;
        Entry before;
        for (int guard = 0; guard < 8; guard++) {
            Task t = LedgerRules.nextTask(e, h.loaded(e, Area.SOURCE), h.loaded(e, Area.PLACED), h.loaded(e, Area.ENTITY),
                    h.copyLoaded(e));
            switch (t) {
                case NONE:
                    return done;
                case CLEAN_SOURCE:
                    h.removeBlocks(e, Area.SOURCE);
                    before = e.copy();
                    LedgerRules.sourceCleaned(e);
                    record(h, e, before); // if this fails the cleanup runs again later: it's safe to repeat
                    if (h.flush(e, Area.SOURCE)) onDisk(h, e, Area.SOURCE);
                    break;
                case CLEAN_PLACED:
                    h.removeBlocks(e, Area.PLACED);
                    before = e.copy();
                    LedgerRules.placedCleaned(e);
                    record(h, e, before);
                    if (h.flush(e, Area.PLACED)) onDisk(h, e, Area.PLACED);
                    break;
                case CHECK_PLACE: {
                    PlaceCheck c = h.checkPlace(e);
                    if (c == PlaceCheck.BLOCKED) {
                        before = e.copy();
                        LedgerRules.placeFailed(e, LedgerRules.rebuildTick(e));
                        record(h, e, before);
                        spawnRebuilt(h, e);
                        // the next pass removes the placed blocks (CLEAN_PLACED)
                    } else {
                        if (c == PlaceCheck.FILLABLE) h.fillPlace(e);
                        before = e.copy();
                        LedgerRules.placeVerified(e);
                        record(h, e, before);
                        if (h.flush(e, Area.PLACED)) onDisk(h, e, Area.PLACED);
                    }
                    break;
                }
                case REBUILD:
                    before = e.copy();
                    LedgerRules.rebuilt(e, LedgerRules.rebuildTick(e));
                    record(h, e, before);
                    spawnRebuilt(h, e);
                    break;
            }
            done++;
        }
        return done;
    }

    private static void spawnRebuilt(Host h, Entry e) {
        if (e.state != State.MOVING) return;
        if (!h.spawn(e, e.tickAtLastSave)) {
            e.seenThisSession = false; // try again once its area is loaded
            e.sessionMaxTick = -1;
        }
    }
}

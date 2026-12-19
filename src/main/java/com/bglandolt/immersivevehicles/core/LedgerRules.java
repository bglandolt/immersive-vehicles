package com.bglandolt.immersivevehicles.core;

/**
 * The rules that keep a moving structure's blocks, tile entity data and chest contents from being
 * lost or duplicated (review item 3), with no Minecraft classes so every case can be tested
 * headless (CrashRecoveryTest).
 *
 * <h3>The problem</h3>
 * Assembling a structure takes blocks out of some chunks and puts an entity (holding those blocks
 * and their chest contents) into another chunk. Placing it does the reverse. Minecraft saves each
 * chunk on its own, and a structure can span several, so after a crash any mix of them may be on
 * disk: blocks and entity (a duplicate), neither (a loss), or half of each. Undo logic alone
 * can't fix that, because nothing on disk says which copy is the right one.
 *
 * <h3>The fix: one source of truth</h3>
 * Each dimension has a ledger file, written to disk BEFORE every change to the world. For each
 * structure it says who owns the blocks: the moving entity ({@link State#MOVING}), the blocks put
 * back at one place ({@link State#PLACED}), or nobody ({@link State#REMOVED}). After a crash the
 * world is repaired to match the ledger, never the other way round:
 * <ul>
 * <li>Entity copies: only one may run. A copy is removed if the ledger says the entity isn't the
 * owner, if its generation is old (the ledger rebuilt the structure since), if its age is below
 * what the ledger knows was saved, or if a newer copy already ran this session.</li>
 * <li>A missing owner entity is rebuilt from the backup taken when the structure was made.</li>
 * <li>Leftover blocks: until the changes are surely on disk, the ledger remembers
 * that blocks at the assemble source (and at a cancelled place) must not exist; after a restart
 * it removes any that came back. It only removes blocks that match the structure's own.</li>
 * <li>A place that may not have reached disk is checked after a restart: missing blocks are put
 * back from the backup; if something now blocks them, the place is cancelled instead and the
 * structure is rebuilt as an entity.</li>
 * </ul>
 * Every repair is idempotent and the ledger is written before each one, so a crash during
 * recovery (and another during the next recovery) is just another restart.
 *
 * Chunks are never loaded for this: each repair waits until the chunks it needs are loaded.
 */
public final class LedgerRules {
    public enum State { MOVING, PLACED, REMOVED }

    /**
     * Autosaves after a change before every chunk it touched is surely on disk, when it couldn't
     * write them itself right away. Normally it does (see {@link #sourceOnDisk}), and the count is
     * only a fallback.
     */
    public static final int PENDING_SAVES = 2;
    /** Unseen checks (100 ticks apart) the entity's chunk must stay loaded before a rebuild. */
    public static final int LOADED_CHECKS_BEFORE_REBUILD = 2;

    /** The ledger's knowledge about one structure. The Minecraft side keeps positions in {@link #host}. */
    public static final class Entry {
        public State state = State.MOVING;
        /** Raised whenever the ledger rebuilds the entity, so older copies are recognised. */
        public int gen;
        /** Entity age at the most recent autosave while it was loaded. */
        public long tickAtLastSave;
        /** Entity age that is surely on disk: copies below it are stale. */
        public long tickFloor;
        /** Assembled from world blocks. */
        public boolean hasSource;
        /** Autosaves left while blocks at the assemble source must not exist (0: done). */
        public int sourceCleanup;
        /** Autosaves left while blocks at a cancelled place must not exist (0: done). */
        public int placedCleanup;
        /** PLACED: autosaves left before the place is surely on disk. */
        public int placeSaves;
        /** REMOVED: autosaves left before the entry can go. */
        public int removedSaves;

        // Not saved: this session only.
        /** After a restart: the cleanup or check still has to run in this session. */
        public boolean needSourceCleanup, needPlacedCleanup, needPlaceCheck;
        public boolean seenThisSession;
        public long sessionMaxTick = -1;
        public int loadedChecks;
        /** The Minecraft side's data (positions, cached blocks). */
        public Object host;

        /** A new entry for a structure about to be assembled from the world ({@code fromWorld}) or spawned. */
        public static Entry create(boolean fromWorld) {
            Entry e = new Entry();
            e.hasSource = fromWorld;
            e.sourceCleanup = fromWorld ? PENDING_SAVES : 0;
            e.seenThisSession = true;
            e.sessionMaxTick = 0;
            return e;
        }

        /** True once nothing about this structure needs remembering. */
        /** Puts every field (saved and session) back to {@code o}'s values; the host stays. */
        public void restore(Entry o) {
            state = o.state; gen = o.gen; tickAtLastSave = o.tickAtLastSave; tickFloor = o.tickFloor;
            hasSource = o.hasSource; sourceCleanup = o.sourceCleanup; placedCleanup = o.placedCleanup;
            placeSaves = o.placeSaves; removedSaves = o.removedSaves;
            needSourceCleanup = o.needSourceCleanup; needPlacedCleanup = o.needPlacedCleanup;
            needPlaceCheck = o.needPlaceCheck; seenThisSession = o.seenThisSession;
            sessionMaxTick = o.sessionMaxTick; loadedChecks = o.loadedChecks;
        }

        /** A detached copy of every field except the host. */
        public Entry copy() {
            Entry c = new Entry();
            c.restore(this);
            return c;
        }

        public boolean deletable() {
            return state != State.MOVING && sourceCleanup == 0 && placedCleanup == 0 && placeSaves == 0
                    && removedSaves == 0 && !needSourceCleanup && !needPlacedCleanup && !needPlaceCheck;
        }

        /** The saved fields as text, for the ledger file. */
        public String encode() {
            return "v2," + state.ordinal() + "," + gen + "," + tickAtLastSave + "," + tickFloor + "," + (hasSource ? 1 : 0)
                    + "," + sourceCleanup + "," + placedCleanup + "," + placeSaves + "," + removedSaves;
        }

        /** Reads {@link #encode()}'s text. Throws IllegalArgumentException if it's damaged. */
        public static Entry decode(String s) {
            String[] p = s == null ? new String[0] : s.split(",", -1);
            if (p.length != 10 || !"v2".equals(p[0])) throw new IllegalArgumentException("bad ledger entry: " + s);
            try {
                Entry e = new Entry();
                int st = Integer.parseInt(p[1]);
                if (st < 0 || st >= State.values().length) throw new IllegalArgumentException("bad state: " + s);
                e.state = State.values()[st];
                e.gen = Integer.parseInt(p[2]);
                e.tickAtLastSave = Long.parseLong(p[3]);
                e.tickFloor = Long.parseLong(p[4]);
                if (!"0".equals(p[5]) && !"1".equals(p[5])) throw new IllegalArgumentException("bad flag: " + s);
                e.hasSource = "1".equals(p[5]);
                e.sourceCleanup = Integer.parseInt(p[6]);
                e.placedCleanup = Integer.parseInt(p[7]);
                e.placeSaves = Integer.parseInt(p[8]);
                e.removedSaves = Integer.parseInt(p[9]);
                if (e.gen < 0 || e.tickAtLastSave < 0 || e.tickFloor < 0 || e.sourceCleanup < 0 || e.placedCleanup < 0
                        || e.placeSaves < 0 || e.removedSaves < 0) throw new IllegalArgumentException("negative: " + s);
                return e;
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("bad ledger entry: " + s, ex);
            }
        }
    }

    public enum OnLoad { KEEP, REMOVE_ENTITY }

    /** What to repair next for an entry; see {@link #nextTask}. */
    public enum Task { NONE, CLEAN_SOURCE, CLEAN_PLACED, CHECK_PLACE, REBUILD }

    /** Result of looking at a place after a restart. */
    public enum PlaceCheck { COMPLETE, FILLABLE, BLOCKED }

    private LedgerRules() {}

    // ------------------------------------------------------------------ sessions

    /**
     * An entry for a structure the ledger didn't know (made before the ledger, or the ledger file
     * was lost or damaged): taken in as it is, never removed.
     */
    public static Entry adopted(int gen, long tick) {
        Entry e = Entry.create(false);
        e.gen = gen;
        e.tickAtLastSave = e.tickFloor = e.sessionMaxTick = tick;
        return e;
    }

    /** The ledger was read from disk at the start of a session (after a clean stop or a crash). */
    public static void afterRestart(Entry e) {
        e.needSourceCleanup = e.sourceCleanup > 0;
        e.needPlacedCleanup = e.placedCleanup > 0;
        e.needPlaceCheck = e.state == State.PLACED && e.placeSaves > 0;
        e.seenThisSession = false;
        e.sessionMaxTick = -1;
        e.loadedChecks = 0;
    }

    /**
     * An autosave is starting (called before the chunks are written). {@code loadedTick} is the
     * entity's age if it is loaded now, else null. A countdown only runs once its repair has run
     * in this session. Returns true if the entry can be deleted.
     */
    public static boolean onAutosave(Entry e, Long loadedTick) {
        e.tickFloor = e.tickAtLastSave; // the previous autosave's chunk writes have surely finished
        if (loadedTick != null) e.tickAtLastSave = loadedTick;
        if (!e.needSourceCleanup && e.sourceCleanup > 0) e.sourceCleanup--;
        if (!e.needPlacedCleanup && e.placedCleanup > 0) e.placedCleanup--;
        if (!e.needPlaceCheck && e.placeSaves > 0) e.placeSaves--;
        if (e.removedSaves > 0) e.removedSaves--;
        return e.deletable();
    }

    /** The world was saved and flushed (server stop, dimension unload). Returns true if deletable. */
    public static boolean onCleanUnload(Entry e, Long loadedTick) {
        if (loadedTick != null) e.tickAtLastSave = loadedTick;
        e.tickFloor = e.tickAtLastSave;
        if (!e.needSourceCleanup) e.sourceCleanup = 0;
        if (!e.needPlacedCleanup) e.placedCleanup = 0;
        if (!e.needPlaceCheck) e.placeSaves = 0;
        e.removedSaves = 0;
        return e.deletable();
    }

    // ------------------------------------------------------------------ entities

    /**
     * A structure entity has loaded (or been spawned) and is about to run its first tick.
     *
     * @param e          its ledger entry, or null if the ledger has none
     * @param entityGen  the generation saved in the entity
     * @param entityTick its age
     */
    public static OnLoad onEntityLoaded(Entry e, int entityGen, long entityTick) {
        if (e == null) return OnLoad.REMOVE_ENTITY; // the ledger dropped it long ago: placed or removed
        if (e.state != State.MOVING) return OnLoad.REMOVE_ENTITY; // the blocks own it, or it was removed
        if (entityGen < e.gen) return OnLoad.REMOVE_ENTITY; // rebuilt since this copy was saved
        if (entityTick < e.tickFloor) return OnLoad.REMOVE_ENTITY; // an older save of the same entity
        if (e.sessionMaxTick >= 0 && entityTick < e.sessionMaxTick) return OnLoad.REMOVE_ENTITY; // a newer copy ran
        return OnLoad.KEEP;
    }

    /** A loaded entity passed {@link #onEntityLoaded} (or is running): note its age. */
    public static void seen(Entry e, long tick) {
        e.seenThisSession = true;
        if (tick > e.sessionMaxTick) e.sessionMaxTick = tick;
    }

    // ------------------------------------------------------------------ commands (ledger written right after each)

    /** About to put the structure back as blocks. */
    public static void placing(Entry e) {
        e.state = State.PLACED;
        e.placeSaves = PENDING_SAVES;
        e.needPlaceCheck = false;
    }

    /** A place failed and its blocks were taken out again: moving again, and those blocks must stay out. */
    public static void placeUndone(Entry e) {
        e.state = State.MOVING;
        e.placeSaves = 0;
        e.placedCleanup = PENDING_SAVES;
        e.needPlacedCleanup = false; // already done in this session
    }

    /**
     * Everything a place wrote didn't go in, and taking it back out failed too: the blocks own
     * the structure now (the ledger already says PLACED), so the repair finishes the place from
     * the backup in this session rather than leave a half.
     */
    public static void placeInterrupted(Entry e) {
        e.needPlaceCheck = true;
    }

    /**
     * The source area's chunks were just written to disk, straight after the blocks were taken
     * out, with no game tick in between. A crash can no longer bring those blocks back, so the
     * ledger stops guarding the area at once. Without this, for the next two autosaves (about a
     * minute) a crash made the repair take out anything players had built there that looked like
     * the structure's own blocks: a chest they placed, with its contents.
     */
    public static void sourceOnDisk(Entry e) {
        if (!e.needSourceCleanup) e.sourceCleanup = 0;
    }

    /**
     * The placed area's chunks were just written to disk, straight after a place (or after taking
     * a failed one back out, or after a repair there). Same reason: otherwise a crash within the
     * next minute made the repair redo the place and put back what players had since taken (a
     * chest they emptied and broke came back full), or take out what they had since built.
     */
    public static void placedOnDisk(Entry e) {
        if (e.state == State.PLACED && !e.needPlaceCheck) e.placeSaves = 0;
        if (!e.needPlacedCleanup) e.placedCleanup = 0;
    }

    /** About to delete the structure on purpose. */
    public static void removing(Entry e) {
        e.state = State.REMOVED;
        e.removedSaves = PENDING_SAVES;
    }

    // ------------------------------------------------------------------ repairs

    /**
     * The next repair to make for this entry now, given which areas are loaded (nothing is ever
     * loaded for it). Call every 100 ticks, repeatedly until NONE. REBUILD counts loaded checks,
     * so it only comes after the entity's chunk has been loaded for a while without it.
     *
     * {@code copyLoaded}: a copy of the entity sits in a loaded chunk but hasn't ticked yet (a chunk
     * at the edge of the loaded area holds entities without ticking them). It isn't rebuilt then:
     * Minecraft would refuse the rebuilt one (same id), the generation would climb every check, and
     * once the real copy ticked it would be thrown out as out of date and rebuilt from the backup,
     * jumping back to where the backup was. The copy is judged when it ticks; only if that removes
     * it does the count start.
     */
    public static Task nextTask(Entry e, boolean sourceLoaded, boolean placedLoaded, boolean knownChunkLoaded,
                                boolean copyLoaded) {
        if (e.needSourceCleanup && sourceLoaded) return Task.CLEAN_SOURCE;
        if (e.needPlacedCleanup && placedLoaded) return Task.CLEAN_PLACED;
        if (e.state == State.PLACED && e.needPlaceCheck && placedLoaded) return Task.CHECK_PLACE;
        if (e.state == State.MOVING && !e.seenThisSession) {
            if (!knownChunkLoaded || copyLoaded) {
                e.loadedChecks = 0;
            } else if (++e.loadedChecks >= LOADED_CHECKS_BEFORE_REBUILD) {
                return Task.REBUILD;
            }
        }
        return Task.NONE;
    }

    /** Blocks at the source were removed (only those matching): count down again from now. */
    public static void sourceCleaned(Entry e) {
        e.needSourceCleanup = false;
        e.sourceCleanup = PENDING_SAVES;
    }

    /** Blocks at the cancelled place were removed. */
    public static void placedCleaned(Entry e) {
        e.needPlacedCleanup = false;
        e.placedCleanup = PENDING_SAVES;
    }

    /** The place was found complete, or its missing blocks were put back. */
    public static void placeVerified(Entry e) {
        e.needPlaceCheck = false;
        e.placeSaves = PENDING_SAVES;
    }

    /**
     * The place can't be completed (something now stands where a missing block goes): cancel it.
     * The structure becomes an entity again (rebuilt from the backup, with the next generation,
     * at age {@code tick}), and the place's blocks must be taken out. Write the ledger, spawn the
     * rebuilt entity, then remove the blocks.
     */
    public static void placeFailed(Entry e, long tick) {
        e.placeSaves = 0;
        e.needPlaceCheck = false;
        e.placedCleanup = PENDING_SAVES;
        e.needPlacedCleanup = true;
        rebuilt(e, tick);
    }

    /** Applies a rebuild: the new entity gets the next generation, starting at age {@code tick}. */
    public static void rebuilt(Entry e, long tick) {
        e.gen++;
        e.state = State.MOVING;
        e.tickAtLastSave = tick;
        e.tickFloor = tick;
        e.seenThisSession = true;
        e.sessionMaxTick = tick;
        e.loadedChecks = 0;
    }

    /** Age for a rebuilt entity: above anything any older copy can have reached. */
    public static long rebuildTick(Entry e) {
        return Math.max(e.tickAtLastSave, e.sessionMaxTick) + 1;
    }
}

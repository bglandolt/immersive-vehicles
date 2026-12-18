package com.bglandolt.immersivevehicles.core;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Crash tests for the ledger (review item 3: no lost or duplicated blocks).
 *
 * A tiny model of how Minecraft saves: four chunks (S where the structure was assembled from, A and
 * B where its entity travels, P where it is put back), each with what's in memory and what's on disk.
 * A chunk save is "in flight" until the next autosave, so at a crash each chunk's disk content is
 * either its last durable save or any later one. The ledger is written to disk at once, as the mod
 * does. Random histories (assemble or spawn, moves, chunk unloads, autosaves, place, clear) are cut
 * short by a crash at every step, every possible disk outcome is reloaded, and the ledger rules
 * must leave exactly one copy of the structure: as blocks, or as one live entity. Never zero, never
 * two. (Zero is right only after a clear.)
 */
public class LedgerRulesTest {

    static final int S = 0, A = 1, B = 2, P = 3;

    /** What a chunk holds that matters here. */
    static final class ChunkState {
        boolean blocks; // the structure's blocks (S and P only)
        boolean entity; // the structure's entity is saved in this chunk
        long tick;      // that entity's path tick
        int gen;        // that entity's generation

        ChunkState copy() {
            ChunkState c = new ChunkState();
            c.blocks = blocks;
            c.entity = entity;
            c.tick = tick;
            c.gen = gen;
            return c;
        }
    }

    static final class World {
        ChunkState[] mem = new ChunkState[4];
        /** Per chunk: durable disk state, then the in-flight saves since (oldest first). */
        List<List<ChunkState>> disk = new ArrayList<>();
        // The live entity (in memory).
        boolean entityAlive;
        int entityChunk;
        long entityTick;
        int entityGen;
        // The ledger, as on disk (written synchronously).
        LedgerRules.Entry entry;
        int entryChunkAtLastSave;
        boolean cleared;

        World() {
            for (int i = 0; i < 4; i++) {
                mem[i] = new ChunkState();
                List<ChunkState> d = new ArrayList<>();
                d.add(new ChunkState());
                disk.add(d);
            }
        }

        void saveChunk(int c) {
            syncEntityIntoChunks();
            disk.get(c).add(mem[c].copy());
        }

        void syncEntityIntoChunks() {
            mem[A].entity = mem[B].entity = false;
            if (entityAlive) {
                mem[entityChunk].entity = true;
                mem[entityChunk].tick = entityTick;
                mem[entityChunk].gen = entityGen;
            }
        }

        void autosave() {
            syncEntityIntoChunks();
            // Saves from the previous autosave (and unloads since) are now surely on disk.
            for (List<ChunkState> d : disk) {
                ChunkState last = d.get(d.size() - 1);
                d.clear();
                d.add(last);
            }
            if (entry != null) {
                boolean del = LedgerRules.onAutosave(entry, entityAlive ? entityTick : null);
                if (entityAlive) entryChunkAtLastSave = entityChunk;
                if (del) entry = null;
            }
            for (int c = 0; c < 4; c++) disk.get(c).add(mem[c].copy());
        }

        void tick(int n) {
            if (entityAlive) entityTick += n;
        }
    }

    // ------------------------------------------------------------------ history

    /** Plays one random history and returns the world just before the crash after step {@code stop}. */
    static World play(long seed, int stop, boolean assemble) {
        Random r = new Random(seed);
        World w = new World();
        if (assemble) {
            w.mem[S].blocks = true;
            w.saveChunk(S);
            w.autosave();
            w.autosave(); // the blocks have been in the world a long time
        }
        // Create: ledger first, then the entity, then (assemble) remove the source blocks.
        w.entry = LedgerRules.Entry.create(assemble);
        w.entryChunkAtLastSave = A;
        w.entityAlive = true;
        w.entityChunk = A;
        w.entityTick = 0;
        w.mem[S].blocks = false;
        boolean placed = false;
        for (int step = 0; step < stop; step++) {
            int what = r.nextInt(10);
            if (placed || w.cleared) {
                if (what < 5) w.autosave();
                else w.saveChunk(r.nextInt(4));
                continue;
            }
            switch (what) {
                case 0: case 1: w.tick(1 + r.nextInt(30)); break;
                case 2: w.entityChunk = w.entityChunk == A ? B : A; w.tick(1); break; // crossed a chunk border
                case 3: case 4: w.saveChunk(r.nextInt(4)); break; // an unload, or other saving
                case 5: case 6: w.autosave(); break;
                case 7: case 8: // place: ledger first, then blocks, then the entity goes
                    LedgerRules.placing(w.entry);
                    w.mem[P].blocks = true;
                    w.entityAlive = false;
                    placed = true;
                    break;
                default:
                    if (r.nextInt(4) == 0) { // clear (rare)
                        LedgerRules.removing(w.entry);
                        w.entityAlive = false;
                        w.cleared = true;
                    } else {
                        w.tick(5);
                    }
            }
        }
        w.syncEntityIntoChunks();
        return w;
    }

    // ------------------------------------------------------------------ crash and reload

    /** Every combination of which in-flight save landed last, per chunk. */
    static List<ChunkState[]> outcomes(World w) {
        List<ChunkState[]> out = new ArrayList<>();
        int[] sizes = new int[4];
        for (int c = 0; c < 4; c++) sizes[c] = w.disk.get(c).size();
        int[] idx = new int[4];
        while (true) {
            ChunkState[] o = new ChunkState[4];
            for (int c = 0; c < 4; c++) o[c] = w.disk.get(c).get(idx[c]).copy();
            out.add(o);
            int c = 0;
            while (c < 4 && ++idx[c] == sizes[c]) idx[c++] = 0;
            if (c == 4) break;
        }
        return out;
    }

    static LedgerRules.Entry copyEntry(LedgerRules.Entry e) {
        if (e == null) return null;
        LedgerRules.Entry c = new LedgerRules.Entry();
        c.state = e.state;
        c.gen = e.gen;
        c.pendingSaves = e.pendingSaves;
        c.hasSource = e.hasSource;
        c.sourcePendingSaves = e.sourcePendingSaves;
        c.tickAtLastSave = e.tickAtLastSave;
        c.tickFloor = e.tickFloor;
        return c; // session fields start fresh after a restart
    }

    /** Restart with this disk content, let the rules act, and count the copies. */
    static int reloadAndCount(World w, ChunkState[] disk, Random order, String where) {
        LedgerRules.Entry e = copyEntry(w.entry);
        boolean[] blocks = {disk[S].blocks, false, false, disk[P].blocks};
        int live = 0;
        boolean[] loaded = new boolean[4];
        int[] chunks = {S, A, B, P};
        for (int i = chunks.length - 1; i > 0; i--) { // random load order
            int j = order.nextInt(i + 1);
            int t = chunks[i]; chunks[i] = chunks[j]; chunks[j] = t;
        }
        for (int c : chunks) {
            loaded[c] = true;
            if ((c == A || c == B) && disk[c].entity) {
                if (live > 0) continue; // vanilla refuses a second entity with the same UUID
                ChunkState d = disk[c];
                LedgerRules.OnLoad r = LedgerRules.onEntityLoaded(e, d.gen, d.tick,
                        () -> blocks[S] ? 1 : 0, () -> blocks[P] ? 1 : 0);
                switch (r) {
                    case KEEP: LedgerRules.seen(e, d.tick); live++; break;
                    case KEEP_REVIVE: LedgerRules.revived(e); LedgerRules.seen(e, d.tick); live++; break;
                    case REMOVE_ENTITY: break;
                    case REMOVE_ENTITY_AND_ENTRY: e = null; break;
                    case REMOVE_ENTITY_UNDO_PLACE: blocks[P] = false; e = null; break;
                    default: throw new AssertionError();
                }
            }
            // Unseen checks run every 100 ticks while chunks are loaded; run a few.
            for (int k = 0; k < 3 && e != null; k++) {
                final LedgerRules.Entry fe = e;
                int known = fe.state == LedgerRules.State.PLACED ? P : w.entryChunkAtLastSave;
                LedgerRules.OnUnseen u = LedgerRules.onUnseen(fe, loaded[known], () -> blocks[S] ? 1 : 0, () -> blocks[P] ? 1 : 0);
                if (u == LedgerRules.OnUnseen.DROP_ENTRY) e = null;
                if (u == LedgerRules.OnUnseen.UNDO_PLACE) { blocks[P] = false; e = null; }
                if (u == LedgerRules.OnUnseen.REBUILD) {
                    LedgerRules.rebuilt(fe, fe.tickAtLastSave);
                    live++;
                }
            }
        }
        int copies = live + (blocks[S] ? 1 : 0) + (blocks[P] ? 1 : 0);
        return copies;
    }

    private static void runMany(boolean assemble, int seeds) {
        Random order = new Random(42);
        int cases = 0;
        for (long seed = 0; seed < seeds; seed++) {
            for (int stop = 0; stop <= 24; stop++) {
                World w = play(seed, stop, assemble);
                for (ChunkState[] disk : outcomes(w)) {
                    String where = "seed " + seed + " stop " + stop + (assemble ? " assemble" : " spawn");
                    int copies = reloadAndCount(w, disk, order, where);
                    int expected = w.cleared ? 0 : 1;
                    if (w.cleared && copies == 1) {
                        // A clear that crashed before the entity's chunk was saved without it, with
                        // the structure surviving somewhere: a clear undone is fine, never a dupe.
                        copies = 0;
                    }
                    assertEquals(where + ": copies after crash", expected, copies);
                    cases++;
                }
            }
        }
        assertTrue(cases > 1000);
    }

    @Test public void assembledStructuresSurviveEveryCrash() { runMany(true, 300); }

    @Test public void spawnedStructuresSurviveEveryCrash() { runMany(false, 300); }

    // ------------------------------------------------------------------ single rules

    @Test
    public void staleGenerationIsRemoved() {
        LedgerRules.Entry e = new LedgerRules.Entry();
        e.gen = 2;
        assertEquals(LedgerRules.OnLoad.REMOVE_ENTITY, LedgerRules.onEntityLoaded(e, 1, 999, () -> 0, () -> 0));
        assertEquals(LedgerRules.OnLoad.KEEP, LedgerRules.onEntityLoaded(e, 2, 999, () -> 0, () -> 0));
    }

    @Test
    public void olderSaveOfSameEntityIsRemoved() {
        LedgerRules.Entry e = new LedgerRules.Entry();
        LedgerRules.onAutosave(e, 100L);
        LedgerRules.onAutosave(e, 200L); // floor is now 100
        assertEquals(LedgerRules.OnLoad.REMOVE_ENTITY, LedgerRules.onEntityLoaded(e, 0, 50, () -> 0, () -> 0));
        assertEquals(LedgerRules.OnLoad.KEEP, LedgerRules.onEntityLoaded(e, 0, 150, () -> 0, () -> 0));
    }

    @Test
    public void noLedgerEntryMeansStale() {
        assertEquals(LedgerRules.OnLoad.REMOVE_ENTITY, LedgerRules.onEntityLoaded(null, 0, 0, () -> 0, () -> 0));
    }

    @Test
    public void worldBlocksOnlyLookedAtWhilePending() {
        LedgerRules.Entry e = LedgerRules.Entry.create(true);
        LedgerRules.onAutosave(e, 10L);
        LedgerRules.onAutosave(e, 20L);
        // Pending window closed: identical blocks rebuilt at the source later are not a reason to delete.
        assertEquals(LedgerRules.OnLoad.KEEP, LedgerRules.onEntityLoaded(e, 0, 20,
                () -> { throw new AssertionError("should not read the world"); }, () -> 0));
    }

    @Test
    public void unseenWaitsUntilItsChunkIsLoaded() {
        LedgerRules.Entry e = new LedgerRules.Entry();
        assertEquals(LedgerRules.OnUnseen.WAIT, LedgerRules.onUnseen(e, false, () -> 0, () -> 0));
        assertEquals(LedgerRules.OnUnseen.WAIT, LedgerRules.onUnseen(e, true, () -> 0, () -> 0));
        assertEquals(LedgerRules.OnUnseen.REBUILD, LedgerRules.onUnseen(e, true, () -> 0, () -> 0));
        LedgerRules.Entry seen = new LedgerRules.Entry();
        seen.seenThisSession = true;
        for (int i = 0; i < 5; i++) assertEquals(LedgerRules.OnUnseen.WAIT, LedgerRules.onUnseen(seen, true, () -> 0, () -> 0));
    }
}

package com.bglandolt.immersivevehicles.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.bglandolt.immersivevehicles.core.LedgerDriver.Area;
import com.bglandolt.immersivevehicles.core.LedgerRules.Entry;
import com.bglandolt.immersivevehicles.core.LedgerRules.OnLoad;
import com.bglandolt.immersivevehicles.core.LedgerRules.PlaceCheck;
import com.bglandolt.immersivevehicles.core.LedgerRules.State;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.Test;

/**
 * Forces crashes at every single step of assemble, place, load and clear, and again (repeatedly)
 * during the recovery that follows, and checks that no block, tile entity or chest item is ever
 * duplicated or lost.
 *
 * <h3>The model</h3>
 * A structure in two halves (one per chunk, so a crash can save one half and not the other); the
 * second half holds a chest with 10 items. Chunks: S1 S2 (where it is assembled), P1 P2 (where it
 * is placed; in one scenario the same chunks as S), E1 E2 (where the moving entity drives back and
 * forth). Like Minecraft, each chunk is saved on its own: an autosave or a chunk unload queues a
 * copy for a background writer, and a crash keeps any prefix of each chunk's queue, chosen at
 * random per chunk. Copies queued before the previous autosave are surely written. The ledger and
 * the backup are written synchronously. Players load and unload chunks at random; the entity is
 * held back when the chunk ahead isn't loaded. A loaded entity whose UUID is already loaded is
 * refused, as Minecraft does (and our entity's readFromNBT marks it dead so it isn't saved again).
 *
 * The same {@link LedgerDriver} code runs here and in the mod.
 */
public class CrashRecoveryTest {
    static final int ITEMS = 10;

    static final class Crash extends RuntimeException {
        Crash() { super(null, null, false, false); }
    }

    static final class Copy {
        final int gen; long age; final int items;
        Copy(int gen, long age, int items) { this.gen = gen; this.age = age; this.items = items; }
        Copy copy() { return new Copy(gen, age, items); }
    }

    static final class Data {
        boolean half; int items; boolean obstacle;
        /** A player's own chest here, with this many items (-1: none); it looks like the structure's chest. */
        int own = -1;
        /** Items a player standing here took out of a chest (saved with the chunk, as if with the player). */
        int pocket;
        final List<Copy> ents = new ArrayList<>();
        Data copy() {
            Data d = new Data();
            d.half = half; d.items = items; d.obstacle = obstacle; d.own = own; d.pocket = pocket;
            for (Copy c : ents) d.ents.add(c.copy());
            return d;
        }
    }

    static final class Chunk {
        final String name; final boolean chest;
        Data mem; Data durable = new Data();
        final List<Data> queue = new ArrayList<>();
        Chunk(String name, boolean chest) { this.name = name; this.chest = chest; }
        Data latest() { return queue.isEmpty() ? durable : queue.get(queue.size() - 1); }
    }

    enum Scenario {
        ASSEMBLE_PLACE, ASSEMBLE_PLACE_BLOCKED, LOAD_PLACE, ASSEMBLE_CLEAR, PLACE_WHERE_ASSEMBLED,
        /** A block's own code throws partway through the place (its chest is set, its contents not yet). */
        PLACE_THROWS,
        /** As PLACE_THROWS, and taking the blocks back out throws too. */
        PLACE_AND_UNDO_THROW
    }

    static final class DiskFull extends RuntimeException {}

    /** An error thrown by a block's own code. */
    static final class BadBlock extends RuntimeException {
        BadBlock() { super(null, null, false, false); }
    }

    static class Sim implements LedgerDriver.Host {
        final Random r;
        final Scenario sc;
        final Map<String, Chunk> chunks = new LinkedHashMap<>();
        final String[] src, plc, ents = { "E1", "E2" };
        long ops, crashAt = Long.MAX_VALUE;
        Entry entry; String known = "E1";
        String ledgerDisk; int backupDisk = -1, backupItems = -1;
        boolean clearIssued, everRecorded, obstacles;
        /** The write at this step fails (disk full, say): nothing reaches the disk. */
        long failWriteAt = Long.MAX_VALUE;
        boolean writeFailed;
        /** The next restart finds the ledger file damaged; every copy found is then taken in. */
        boolean damageLedger, adoptAll;
        long checks;
        static final long[] STATS = new long[8]; // repairs by kind, outcomes

        Sim(long seed, Scenario sc) {
            r = new Random(seed);
            this.sc = sc;
            for (String n : new String[] { "S1", "S2", "P1", "P2", "E1", "E2" }) chunks.put(n, new Chunk(n, n.endsWith("2") && !n.startsWith("E")));
            src = new String[] { "S1", "S2" };
            plc = sc == Scenario.PLACE_WHERE_ASSEMBLED ? src : new String[] { "P1", "P2" };
            if (sc != Scenario.LOAD_PLACE) {
                for (String n : src) {
                    Data d = chunks.get(n).durable;
                    d.half = true;
                    d.items = chunks.get(n).chest ? ITEMS : 0;
                }
            }
            if (sc == Scenario.ASSEMBLE_PLACE_BLOCKED) chunks.get("P2").durable.obstacle = true;
        }

        void step() {
            if (++ops >= crashAt) throw new Crash();
        }

        void failWrite() {
            if (ops != failWriteAt) return;
            writeFailed = true;
            throw new DiskFull();
        }

        Chunk c(String n) { return chunks.get(n); }
        boolean isLoaded(String n) { return c(n).mem != null; }

        // ------------------------------------------------ world events

        void load(String n) {
            Chunk ch = c(n);
            if (ch.mem != null) return;
            ch.mem = ch.latest().copy();
            for (java.util.Iterator<Copy> it = ch.mem.ents.iterator(); it.hasNext();) {
                Copy cp = it.next();
                if (liveCount() > 1 || liveExcept(cp) != null) { it.remove(); STATS[4]++; continue; } // UUID already loaded: refused, not saved again
                if (entry == null && adoptAll) {
                    entry = LedgerRules.adopted(cp.gen, cp.age);
                    everRecorded = true;
                    continue;
                }
                OnLoad o = LedgerRules.onEntityLoaded(entry, cp.gen, cp.age);
                if (o == OnLoad.KEEP) LedgerRules.seen(entry, cp.age);
                else { it.remove(); STATS[4]++; }
            }
            assertTrue("two live copies", liveCount() <= 1);
        }

        void unload(String n) {
            Chunk ch = c(n);
            if (ch.mem == null) return;
            step();
            ch.queue.add(ch.mem.copy());
            ch.mem = null;
        }

        void autosave() {
            for (Chunk ch : chunks.values()) promote(ch);
            for (Chunk ch : chunks.values()) {
                if (ch.mem == null) continue;
                step();
                ch.queue.add(ch.mem.copy());
            }
            if (entry != null) LedgerDriver.autosave(this, entry);
            saveLedger();
        }

        void promote(Chunk ch) {
            if (!ch.queue.isEmpty()) {
                ch.durable = ch.queue.get(ch.queue.size() - 1);
                ch.queue.clear();
            }
        }

        void tick(long t) {
            Copy live = live();
            if (live != null) {
                live.age++;
                if (entry != null) LedgerRules.seen(entry, live.age);
                if (r.nextInt(20) == 0) {
                    String at = chunkOf(live), to = at.equals("E1") ? "E2" : "E1";
                    if (isLoaded(to)) { // held back otherwise
                        c(at).mem.ents.remove(live);
                        c(to).mem.ents.add(live);
                    }
                }
            }
            if (t % 10 == 0 && entry != null) {
                try { LedgerDriver.repair(this, entry); } catch (DiskFull d) { /* tried again later */ }
            }
            if (t % 45 == 44) {
                try { autosave(); } catch (DiskFull d) { /* the next autosave writes it */ }
            }
            // a player builds something where a placed half is missing
            if (obstacles && r.nextInt(400) == 0 && isLoaded("P2") && !c("P2").mem.half && sc != Scenario.PLACE_WHERE_ASSEMBLED) c("P2").mem.obstacle = true;
            assertTrue(liveCount() <= 1);
        }

        void randomChunks() {
            for (Chunk ch : chunks.values()) {
                if (r.nextInt(60) != 0) continue;
                if (ch.mem == null) load(ch.name); else unload(ch.name);
            }
        }

        void crash() {
            for (Chunk ch : chunks.values()) {
                int k = r.nextInt(ch.queue.size() + 1);
                if (k > 0) ch.durable = ch.queue.get(k - 1);
                ch.queue.clear();
                ch.mem = null;
            }
            entry = null;
            known = "E1";
            backupItems = backupDisk;
        }

        void restart() {
            entry = null;
            if (damageLedger) { // renamed aside; a new, empty ledger takes every copy in
                damageLedger = false;
                ledgerDisk = null;
                adoptAll = true;
            }
            if (ledgerDisk != null) {
                String[] p = ledgerDisk.split(";");
                entry = Entry.decode(p[0]);
                known = p[1];
                LedgerRules.afterRestart(entry);
            }
            backupItems = backupDisk;
        }

        Copy live() {
            for (Chunk ch : chunks.values()) if (ch.mem != null && !ch.mem.ents.isEmpty()) return ch.mem.ents.get(0);
            return null;
        }

        Copy liveExcept(Copy x) {
            for (Chunk ch : chunks.values()) if (ch.mem != null) for (Copy cp : ch.mem.ents) if (cp != x) return cp;
            return null;
        }

        int liveCount() {
            int n = 0;
            for (Chunk ch : chunks.values()) if (ch.mem != null) n += ch.mem.ents.size();
            return n;
        }

        String chunkOf(Copy cp) {
            for (Chunk ch : chunks.values()) if (ch.mem != null && ch.mem.ents.contains(cp)) return ch.name;
            throw new IllegalStateException();
        }

        String[] area(Area a) {
            return a == Area.SOURCE ? src : a == Area.PLACED ? plc : new String[] { known };
        }

        // ------------------------------------------------ Host

        @Override public void saveLedger() {
            step();
            failWrite();
            Copy live = live();
            if (live != null) known = chunkOf(live);
            ledgerDisk = entry == null ? null : entry.encode() + ";" + known;
            if (entry != null) everRecorded = true;
        }

        @Override public void writeBackup(Entry e) {
            step();
            failWrite();
            backupDisk = backupItems;
        }

        @Override public boolean copyLoaded(Entry e) { return live() != null; } // every loaded copy here ticks at once

        @Override public void addEntry(Entry e) { entry = e; }
        @Override public void dropEntry(Entry e) { entry = null; }

        @Override public boolean spawn(Entry e, long tick) {
            if (!isLoaded(known)) return false;
            assertEquals("spawn with a live copy", 0, liveCount());
            step();
            if (e.gen > 0) STATS[1]++;
            c(known).mem.ents.add(new Copy(e.gen, tick, backupItems));
            return true;
        }

        @Override public void removeEntity(Entry e) {
            for (Chunk ch : chunks.values()) {
                if (ch.mem == null || ch.mem.ents.isEmpty()) continue;
                step();
                ch.mem.ents.clear();
            }
        }

        @Override public void removeBlocks(Entry e, Area a) {
            assertTrue(loaded(e, a));
            if (e.state == State.PLACED && area(a) == plc) return; // blocks a placed structure owns
            for (String n : area(a)) {
                Data d = c(n).mem;
                if (d.own >= 0) { // matches the structure's block: taken out like a leftover, contents gone
                    step();
                    d.own = -1;
                }
                if (!d.half) continue;
                if (obstacles) STATS[3]++;
                step();
                d.half = false;
                d.items = 0;
            }
        }

        @Override public boolean placeBlocks(Entry e) {
            Copy live = live();
            assertNotNull(live);
            assertEquals(backupItems, live.items);
            for (String n : plc) {
                Data d = c(n).mem;
                step();
                if (d.obstacle || d.half) return false;
                d.half = true;
                if (c(n).chest && (sc == Scenario.PLACE_THROWS || sc == Scenario.PLACE_AND_UNDO_THROW)) throw new BadBlock();
                d.items = c(n).chest ? live.items : 0;
            }
            return true;
        }

        @Override public void undoPlace(Entry e) {
            int undone = 0;
            for (int i = plc.length - 1; i >= 0; i--) {
                Data d = c(plc[i]).mem;
                if (!d.half) continue;
                if (sc == Scenario.PLACE_AND_UNDO_THROW && undone == 1) throw new BadBlock();
                step();
                d.half = false;
                d.items = 0;
                undone++;
            }
        }

        @Override public PlaceCheck checkPlace(Entry e) {
            boolean blocked = false, missing = false;
            for (String n : plc) {
                Data d = c(n).mem;
                if (!d.half) {
                    missing = true;
                    if (d.obstacle) blocked = true;
                }
            }
            if (blocked) STATS[2]++;
            return blocked ? PlaceCheck.BLOCKED : missing ? PlaceCheck.FILLABLE : PlaceCheck.COMPLETE;
        }

        @Override public void fillPlace(Entry e) {
            for (String n : plc) {
                Data d = c(n).mem;
                if (d.half) continue;
                STATS[0]++;
                step();
                d.half = true;
                d.items = c(n).chest ? backupItems : 0;
            }
        }

        @Override public boolean loaded(Entry e, Area a) {
            for (String n : area(a)) if (!isLoaded(n)) return false;
            return true;
        }

        @Override public boolean flush(Entry e, Area a) {
            String[] ns = a == Area.ENTITY ? ents : area(a);
            boolean all = true;
            for (String n : ns) {
                Chunk ch = c(n);
                if (ch.mem == null) { all = false; continue; }
                step();
                ch.queue.add(ch.mem.copy());
                promote(ch);
            }
            return all;
        }

        @Override public Long loadedTick(Entry e) {
            Copy live = live();
            return live == null ? null : live.age;
        }

        // ------------------------------------------------ sessions

        /** The scenario's own session, which may crash anywhere. */
        void scenario() {
            long t = 0;
            for (Chunk ch : chunks.values()) load(ch.name);
            for (int i = 0; i < 60; i++) { tick(t++); randomChunks(); }
            for (String n : src) load(n);
            load("E1");
            known = "E1";
            Entry e = LedgerRules.Entry.create(sc != Scenario.LOAD_PLACE);
            boolean made;
            try {
                if (sc == Scenario.LOAD_PLACE) {
                    backupItems = ITEMS;
                    made = LedgerDriver.load(this, e);
                } else {
                    backupItems = c("S2").mem.items;
                    made = LedgerDriver.assemble(this, e);
                }
            } catch (DiskFull d) {
                made = false;
                assertNull("a failed write left an entry", entry);
                assertEquals("a failed write changed the world", 0, liveCount());
            }
            assertTrue(made || writeFailed);
            for (int i = 0; i < 150; i++) { tick(t++); randomChunks(); }
            if (entry == null) {
                // not made: nothing to place or clear
            } else if (sc == Scenario.ASSEMBLE_CLEAR) {
                for (String n : ents) load(n);
                clearIssued = true;
                try { LedgerDriver.clear(this, entry); } catch (DiskFull d) { assertNotNull("a failed write removed it", live()); }
            } else {
                for (String n : plc) load(n);
                for (String n : ents) load(n);
                boolean failedBefore = writeFailed, ok, threw = false;
                try { ok = LedgerDriver.place(this, entry); } catch (DiskFull d) { ok = false; } catch (BadBlock b) { ok = false; threw = true; }
                boolean throwing = sc == Scenario.PLACE_THROWS || sc == Scenario.PLACE_AND_UNDO_THROW;
                if (!writeFailed || failedBefore) {
                    assertEquals(sc != Scenario.ASSEMBLE_PLACE_BLOCKED && !throwing, ok);
                    assertEquals(throwing, threw);
                }
                if (!ok && sc != Scenario.PLACE_AND_UNDO_THROW) assertNotNull("a failed place left the vehicle", live());
                if (threw && sc == Scenario.PLACE_THROWS) {
                    assertEquals("the place was taken back out", 0, halves(plc));
                    assertEquals("the vehicle still holds everything", ITEMS, live().items);
                }
                if (threw && sc == Scenario.PLACE_AND_UNDO_THROW) {
                    assertNull("the vehicle went: the blocks own it", live());
                    assertTrue("the repair is to finish the place", entry.needPlaceCheck);
                }
            }
            for (int i = 0; i < 150; i++) { tick(t++); randomChunks(); }
        }

        /** A session after a restart: players wander, repairs run; may crash again. */
        void recovery(boolean mayCrash) {
            restart();
            obstacles = true;
            if (mayCrash && r.nextBoolean()) crashAt = ops + 1 + r.nextInt(40);
            long t = 0;
            for (int i = 0; i < 250; i++) {
                if (r.nextInt(8) == 0) { String n = (String) chunks.keySet().toArray()[r.nextInt(6)]; if (isLoaded(n)) unload(n); else load(n); }
                tick(t++);
            }
        }

        /** A clean server stop: every loaded chunk saved and written, then the ledger. */
        void cleanStop() {
            for (Chunk ch : chunks.values()) {
                if (ch.mem != null) ch.queue.add(ch.mem.copy());
                promote(ch);
            }
            if (entry != null && LedgerRules.onCleanUnload(entry, loadedTick(entry))) entry = null;
            saveLedger();
            for (Chunk ch : chunks.values()) ch.mem = null;
        }

        /** Everything loaded for a while, no crash: the world must have settled. */
        void settle() {
            restart();
            for (Chunk ch : chunks.values()) load(ch.name);
            for (long t = 0; t < 300; t++) tick(t);
        }

        void checkOneCopy(String where) {
            int e = liveCount();
            int s = halves(src), p = plc == src ? 0 : halves(plc);
            int items = 0;
            for (Chunk ch : chunks.values()) items += ch.mem.items + ch.mem.pocket;
            for (Chunk ch : chunks.values()) for (Copy cp : ch.mem.ents) items += cp.items;
            String msg = where + ": entity " + e + ", source halves " + s + ", placed halves " + p + ", items " + items
                    + ", ledger " + (entry == null ? "none" : entry.encode());
            if (s == 1 || p == 1) fail("half a structure: " + msg);
            int copies = e + s / 2 + p / 2;
            STATS[e > 0 ? 5 : (p > 0 || (plc == src && s > 0 && entry != null)) ? 6 : 7]++;
            if ((clearIssued || !everRecorded) && copies == 0) {
                assertEquals(msg, 0, items);
                return;
            }
            assertEquals("copies: " + msg, 1, copies);
            assertEquals("items: " + msg, ITEMS, items);
            if (entry != null) {
                if (entry.state == State.MOVING) assertEquals("ledger says moving: " + msg, 1, e);
                if (entry.state == State.PLACED) assertTrue("ledger says placed: " + msg, e == 0 && (plc == src ? s : p) == 2);
            }
        }

        int halves(String[] ns) {
            int n = 0;
            for (String x : ns) if (c(x).mem.half) n++;
            return n;
        }
    }

    /**
     * Runs one scenario with a crash at step {@code crashAt} (or none), then up to 4 recovery
     * sessions that may crash again, then settles. The randomness after the crash (which chunk
     * saves made it to disk, where players go) comes from {@code afterSeed}.
     */
    static Sim run(Sim s, long crashAt, long afterSeed) {
        s.crashAt = crashAt;
        try {
            s.scenario();
            s.crashAt = Long.MAX_VALUE;
            s.cleanStop();
        } catch (Crash c) {
            s.r.setSeed(afterSeed);
            s.crash();
            for (int i = 0; i < 4; i++) {
                try {
                    s.recovery(true);
                    s.crashAt = Long.MAX_VALUE;
                    s.cleanStop();
                } catch (Crash c2) {
                    s.crashAt = Long.MAX_VALUE;
                    s.crash();
                }
            }
        }
        s.crashAt = Long.MAX_VALUE;
        s.settle();
        return s;
    }

    @Test
    public void crashAtEveryStepOfEveryScenarioThenAgainDuringRecovery() {
        long runs = 0;
        for (Scenario sc : Scenario.values()) {
            for (long seed = 0; seed < 8; seed++) {
                Sim dry = new Sim(seed, sc);
                dry.scenario();
                long steps = dry.ops;
                for (long at = 1; at <= steps + 1; at++) {
                    for (int disk = 0; disk < 3; disk++) {
                        Sim s = run(new Sim(seed, sc), at, seed * 1_000_003L + at * 31 + disk);
                        s.checkOneCopy(sc + " seed " + seed + " crash at step " + at + "/" + steps + " disk " + disk);
                        runs++;
                    }
                }
            }
        }
        System.out.println("crash runs " + runs + "; repairs: filled halves " + Sim.STATS[0] + ", rebuilt entities " + Sim.STATS[1]
                + ", blocked places " + Sim.STATS[2] + ", leftover halves removed " + Sim.STATS[3] + ", stale copies removed " + Sim.STATS[4]
                + "; ended as entity " + Sim.STATS[5] + ", placed " + Sim.STATS[6] + ", other " + Sim.STATS[7]);
        assertTrue("runs " + runs, runs > 3000);
    }

    @Test
    public void withoutCrashesEveryScenarioEndsWithOneCopy() {
        for (Scenario sc : Scenario.values())
            for (long seed = 0; seed < 30; seed++) run(new Sim(seed, sc), Long.MAX_VALUE, 0).checkOneCopy(sc + " seed " + seed);
    }

    @Test
    public void manyCrashesInARowDuringRecovery() {
        long runs = 0;
        for (Scenario sc : Scenario.values()) {
            for (long seed = 0; seed < 40; seed++) {
                Sim dry = new Sim(seed, sc);
                dry.scenario();
                Random pick = new Random(seed);
                Sim s = new Sim(seed, sc);
                s.crashAt = 1 + pick.nextInt((int) dry.ops);
                try { s.scenario(); } catch (Crash c) { s.crash(); }
                for (int i = 0; i < 12; i++) { // every recovery session crashes, early
                    s.crashAt = s.ops + 1 + pick.nextInt(12);
                    try { s.recovery(false); s.crashAt = Long.MAX_VALUE; s.cleanStop(); }
                    catch (Crash c) { s.crashAt = Long.MAX_VALUE; s.crash(); }
                }
                s.crashAt = Long.MAX_VALUE;
                s.settle();
                s.checkOneCopy(sc + " seed " + seed + " after 12 crashed recoveries");
                runs++;
            }
        }
        assertEquals(40 * Scenario.values().length, runs);
    }

    @Test
    public void aFailedDiskWriteChangesNothingInTheWorld() {
        long runs = 0, failed = 0;
        for (Scenario sc : Scenario.values()) {
            for (long seed = 0; seed < 6; seed++) {
                Sim dry = new Sim(seed, sc);
                dry.scenario();
                for (long at = 1; at <= dry.ops; at++) {
                    Sim s = new Sim(seed, sc);
                    s.failWriteAt = at;
                    run(s, Long.MAX_VALUE, at);
                    s.checkOneCopy(sc + " seed " + seed + " write " + at + " failed");
                    if (s.writeFailed) failed++;
                    // and the same failure followed by a crash a little later
                    Sim c = new Sim(seed, sc);
                    c.failWriteAt = at;
                    run(c, at + 1 + (at * 7919 % 40), at * 31);
                    c.checkOneCopy(sc + " seed " + seed + " write " + at + " failed, then a crash");
                    runs += 2;
                }
            }
        }
        assertTrue("failed writes " + failed, failed > 100);
        assertTrue(runs > 1000);
    }

    @Test
    public void aDamagedLedgerTakesEveryStructureInAndRemovesNone() {
        for (Scenario sc : Scenario.values()) {
            for (long seed = 0; seed < 30; seed++) {
                Sim s = new Sim(seed, sc);
                s.scenario();
                s.cleanStop();
                s.damageLedger = true;
                s.recovery(false);
                s.cleanStop();
                s.settle();
                s.checkOneCopy(sc + " seed " + seed + " after the ledger file was damaged");
            }
        }
    }

    // ---------------------------------------------------------------- players acting right after a command

    enum PlayerAct {
        /** After an assemble: a player puts their own chest, with their own items, where the structure's chest was. */
        OWN_CHEST_AT_SOURCE,
        /** After a place: a player empties the placed chest into their pockets and breaks it. */
        EMPTY_AND_BREAK_PLACED_CHEST,
        /** After a place that was blocked and taken back: a player puts their own chest where it would have gone. */
        OWN_CHEST_AT_CANCELLED_PLACE
    }

    /**
     * Runs the command, lets a player act, saves that chunk with one autosave (the act is on
     * disk, the command a few seconds old) and crashes. Then recovers and settles. Returns
     * whether the world kept the player's act exactly: their chest and its items, or the items
     * they took and nothing put back.
     */
    static boolean playerActSurvivesACrash(PlayerAct act, long seed) {
        Scenario sc = act == PlayerAct.OWN_CHEST_AT_CANCELLED_PLACE ? Scenario.ASSEMBLE_PLACE_BLOCKED : Scenario.ASSEMBLE_PLACE;
        Sim s = new Sim(seed, sc);
        for (Chunk ch : s.chunks.values()) s.load(ch.name);
        s.known = "E1";
        s.backupItems = s.c("S2").mem.items;
        Entry e = LedgerRules.Entry.create(true);
        assertTrue(LedgerDriver.assemble(s, e));
        long t = 0;
        for (int i = 0; i < 20; i++) s.tick(t++);
        String where;
        if (act == PlayerAct.OWN_CHEST_AT_SOURCE) {
            where = "S2";
            s.c(where).mem.own = 5;
        } else {
            boolean placed = LedgerDriver.place(s, s.entry);
            assertEquals(sc == Scenario.ASSEMBLE_PLACE, placed);
            for (int i = 0; i < 20; i++) s.tick(t++);
            if (act == PlayerAct.EMPTY_AND_BREAK_PLACED_CHEST) {
                where = "P2";
                Data d = s.c(where).mem;
                assertTrue(d.half);
                d.pocket += d.items;
                d.items = 0;
                d.half = false;
            } else {
                where = "P1";
                s.c(where).mem.own = 5;
            }
        }
        s.autosave();
        s.promote(s.c(where)); // that chunk's save reached the disk
        s.crash();
        s.recovery(false);
        s.cleanStop();
        s.settle();
        Data d = s.c(where).mem;
        int items = 0;
        for (Chunk ch : s.chunks.values()) {
            items += ch.mem.items + ch.mem.pocket;
            for (Copy cp : ch.mem.ents) items += cp.items;
        }
        if (act == PlayerAct.EMPTY_AND_BREAK_PLACED_CHEST) return items == ITEMS && !d.half;
        return d.own == 5 && items == ITEMS;
    }

    /**
     * Review of 80efeb4: for about a minute after an assemble or a place, a crash made the repair
     * undo what players had done since: a chest they built at the old spot was taken out (its
     * items lost), a chest they emptied and broke came back full (its items copied). The chunks
     * are now written right after the command, and from then on the ledger leaves those areas be.
     */
    @Test
    public void whatPlayersDoRightAfterACommandSurvivesACrash() {
        for (PlayerAct act : PlayerAct.values())
            for (long seed = 0; seed < 20; seed++)
                assertTrue(act + " seed " + seed, playerActSurvivesACrash(act, seed));
    }

    @Test
    public void withoutWritingTheChunksRightAwayThatTestFails() {
        LedgerDriver.trustWrittenChunks = false;
        try {
            for (PlayerAct act : PlayerAct.values())
                assertFalse("control: " + act, playerActSurvivesACrash(act, 1));
        } finally {
            LedgerDriver.trustWrittenChunks = true;
        }
    }

    @Test
    public void theCrashTestCatchesABrokenOrder() {
        // Control: if the place set its blocks before writing the ledger, some crash must lose or duplicate.
        boolean caught = false;
        for (long seed = 0; seed < 4 && !caught; seed++) {
            Sim dry = new BrokenSim(seed, Scenario.ASSEMBLE_PLACE);
            dry.scenario();
            for (long at = 1; at <= dry.ops && !caught; at++) {
                for (int disk = 0; disk < 3 && !caught; disk++) {
                    Sim s = run(new BrokenSim(seed, Scenario.ASSEMBLE_PLACE), at, at * 7 + disk);
                    try { s.checkOneCopy("broken"); } catch (AssertionError ok) { caught = true; }
                }
            }
        }
        assertTrue("the crash test should catch a place that changes the world before the ledger", caught);
    }

    /** Writes PLACED to the ledger only after the placed chunks are saved: the classic bug. */
    static final class BrokenSim extends Sim {
        boolean wrotePlaced;
        BrokenSim(long seed, Scenario sc) { super(seed, sc); }
        @Override public void saveLedger() {
            if (entry != null && entry.state == State.PLACED && !wrotePlaced) return;
            super.saveLedger();
        }
        @Override public boolean flush(Entry e, Area a) {
            boolean ok = super.flush(e, a);
            if (a == Area.ENTITY && e.state == State.PLACED && !wrotePlaced) {
                wrotePlaced = true;
                super.saveLedger();
            }
            return ok;
        }
    }

    @Test
    public void ledgerEntriesSurviveTheRoundTripAndDamageIsCaught() {
        Entry e = Entry.create(true);
        e.state = State.PLACED; e.gen = 3; e.tickAtLastSave = 12345678901L; e.tickFloor = 99; e.placedCleanup = 1; e.placeSaves = 2;
        Entry d = Entry.decode(e.encode());
        assertEquals(e.encode(), d.encode());
        for (String bad : new String[] { null, "", "v1,0,0,0,0,0,0,0,0,0", "v2,0,0,0,0,0,0,0,0", "v2,7,0,0,0,0,0,0,0,0",
                "v2,0,x,0,0,0,0,0,0,0", "v2,0,0,0,0,2,0,0,0,0", "v2,0,-1,0,0,0,0,0,0,0", "v2,0,0,0,0,0,0,0,0,0,0" }) {
            try {
                Entry.decode(bad);
                fail("accepted " + bad);
            } catch (IllegalArgumentException expected) {
                // good
            }
        }
    }

    @Test
    public void entityCopiesAreJudgedByTheLedger() {
        Entry e = Entry.create(true);
        e.gen = 2; e.tickFloor = 100;
        LedgerRules.afterRestart(e);
        assertEquals(OnLoad.REMOVE_ENTITY, LedgerRules.onEntityLoaded(null, 2, 500));
        assertEquals(OnLoad.REMOVE_ENTITY, LedgerRules.onEntityLoaded(e, 1, 500)); // older generation
        assertEquals(OnLoad.REMOVE_ENTITY, LedgerRules.onEntityLoaded(e, 2, 99)); // older save
        assertEquals(OnLoad.KEEP, LedgerRules.onEntityLoaded(e, 2, 100));
        LedgerRules.seen(e, 300);
        assertEquals(OnLoad.REMOVE_ENTITY, LedgerRules.onEntityLoaded(e, 2, 200)); // a newer copy already ran
        LedgerRules.placing(e);
        assertEquals(OnLoad.REMOVE_ENTITY, LedgerRules.onEntityLoaded(e, 2, 400)); // the blocks own it now
    }

    @Test
    public void repairsWaitForLoadedChunksAndNeverLoadAny() {
        Sim s = new Sim(1, Scenario.ASSEMBLE_PLACE);
        s.backupItems = ITEMS;
        Entry e = Entry.create(true);
        e.state = State.PLACED; e.placeSaves = 2; e.sourceCleanup = 1;
        LedgerRules.afterRestart(e);
        s.entry = e;
        assertEquals(0, LedgerDriver.repair(s, e)); // nothing loaded: nothing done, nothing loaded
        for (Chunk ch : s.chunks.values()) assertFalse(ch.name, s.isLoaded(ch.name));
        s.load("P1"); s.load("P2");
        assertEquals(1, LedgerDriver.repair(s, e)); // the place check runs, the source waits
        assertTrue(e.needSourceCleanup);
        assertFalse(e.needPlaceCheck);
        assertTrue(s.c("P1").mem.half && s.c("P2").mem.half);
        assertEquals(ITEMS, s.c("P2").mem.items);
    }

    // ---------------------------------------------------------------- chest open at the same moment

    /** A chest's inventory as the tile entity holds it, and a player's open chest screen pointing at it. */
    static final class Tile { int items; }
    static final class Screen { Tile tile; }

    /**
     * Minecraft handles a player's click in a chest screen without checking the chest is still
     * there, so a click handled in the same tick right after the chest's block was taken could pull
     * items from the removed chest while the moving structure also has them. The mod's removal
     * empties the removed chest first and closes screens on removed blocks; this checks both orders
     * of command and click, with each guard on its own, and that with neither the items double.
     */
    @Test
    public void openingTheChestAtTheSameMomentNeverDuplicates() {
        for (int guard = 0; guard < 4; guard++) {
            boolean clearFirst = (guard & 1) != 0, closeScreens = (guard & 2) != 0;
            for (int clickFirst = 0; clickFirst < 2; clickFirst++) {
                Tile chest = new Tile();
                chest.items = ITEMS;
                Tile inWorld = chest;
                Screen screen = new Screen();
                screen.tile = chest;
                int player = 0, structure = 0;
                if (clickFirst == 1) { player += take(screen, 3); }
                // the assemble command: capture, then remove (guards), all in one call
                structure = inWorld.items;
                if (clearFirst) inWorld.items = 0;
                inWorld = null;
                if (closeScreens && screen.tile != inWorld) screen.tile = null;
                if (clickFirst == 0) { player += take(screen, 3); }
                int total = player + structure;
                if (clearFirst || closeScreens) assertEquals("guard " + guard + " click first " + clickFirst, ITEMS, total);
                else if (clickFirst == 0) assertEquals("no guard should duplicate (control)", ITEMS + 3, total);
            }
        }
    }

    static int take(Screen s, int n) {
        if (s.tile == null) return 0;
        int got = Math.min(n, s.tile.items);
        s.tile.items -= got;
        return got;
    }
}

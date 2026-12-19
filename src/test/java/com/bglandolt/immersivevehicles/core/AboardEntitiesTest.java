package com.bglandolt.immersivevehicles.core;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Mobs, NPCs and items aboard a structure (anything the server carries, not players): they must
 * never fall through the floor. Bodies use the vanilla-style movement of {@link DeckSimulationTest}
 * (gravity, drag, a Y-X-Z sweep that, like vanilla, ignores a box the body already overlaps).
 *
 * The three ways they fell through before:
 * <ul>
 * <li>A structure waiting (next chunk not loaded, or blocked both ways) ran no carry at all, so a
 * mob whose feet had dipped into the floor (it ticked before the structure after a chunk load)
 * was never put back, and kept sinking.</li>
 * <li>Feet sunk deeper than the standing tolerance (another mod setting an NPC down at a whole-block
 * height on a structure that isn't at one) were never put back unless the structure was moving
 * sideways.</li>
 * <li>A structure the world stopped updating (near the edge of the loaded area) stopped being solid
 * after 2 seconds, while a mob on its far end, nearer the players, was still updated.</li>
 * </ul>
 * What this can't show: Minecraft's own update order and chunk loading. Those are PC checks.
 */
public class AboardEntitiesTest {

    static final DeckGeometry DECK = DeckGeometry.flatFloor(5, 5);

    private static DeckSimulationTest.Body idleAt(Vec3 origin, double sunk) {
        DeckSimulationTest.Body b = new DeckSimulationTest.Body(origin, 2.5, 2.5, true);
        b.box = b.box.offset(0, -sunk, 0);
        return b;
    }

    private static double top(Vec3 origin) { return origin.y + 1.0; }

    /** One server tick of a structure that may not move: bodies tick, then (if run) the hold step. */
    private static void heldTick(DeckSimulationTest.Body b, Vec3 o, boolean holdStep, Random rnd) {
        b.tick(DECK, o, rnd);
        if (holdStep) {
            CarrySolver.Result r = CarrySolver.solve(DECK, o, o, b.box, b.attached);
            if (r.moves()) b.box = b.box.offset(r.dx, r.dy, r.dz);
            b.attached = r.attached();
        }
    }

    // ------------------------------------------------------------------ waiting structure

    @Test
    public void waitingStructureWithoutHoldStepLetsADippedMobFallThrough() {
        // The bug as it was: a structure that waits ran no carry, and a mob that dipped one tick of
        // gravity (0.0784) into the floor fell through it.
        Vec3 o = new Vec3(10.3, 80.6, -4.2);
        DeckSimulationTest.Body b = idleAt(o, 0.0784);
        b.my = -0.0784;
        Random rnd = new Random(1);
        for (int t = 0; t < 40; t++) heldTick(b, o, false, rnd);
        assertTrue("without the hold step it falls through: minY=" + b.box.minY, b.box.maxY < o.y);
    }

    @Test
    public void waitingStructureHoldStepKeepsADippedMobOnTop() {
        Vec3 o = new Vec3(10.3, 80.6, -4.2);
        for (double dip : new double[]{0.0784, 0.15, 0.24}) {
            DeckSimulationTest.Body b = idleAt(o, dip);
            b.my = -dip;
            Random rnd = new Random(2);
            for (int t = 0; t < 2000; t++) {
                heldTick(b, o, true, rnd);
                assertTrue("dip " + dip + ", tick " + t + ": sank, minY=" + b.box.minY, b.box.minY >= top(o) - CarrySolver.GROUND_TOL_DOWN);
            }
            assertEquals("dip " + dip + ": ends standing on the floor", top(o), b.box.minY, 1.0E-6);
            assertTrue(b.onGround);
        }
    }

    // ------------------------------------------------------------------ sunk deeper than standing

    @Test
    public void sunkFeetArePutBackOnTop() {
        Vec3 o = new Vec3(0.5, 64.37, 0.5);
        for (double sunk : new double[]{0.3, 0.5, 0.75, 0.99}) {
            Box e = idleAt(o, sunk).box;
            CarrySolver.Result r = CarrySolver.solve(DECK, o, o, e, false);
            assertEquals("sunk " + sunk, CarrySolver.Kind.GROUNDED, r.kind);
            assertEquals("sunk " + sunk + ": lifted exactly onto the floor", top(o), e.minY + r.dy, 1.0E-9);
            assertTrue(r.attached());
        }
    }

    @Test
    public void sunkFeetOnAStillOrRisingOrSinkingStructureStayAboard() {
        // A follower set down at the whole block under its owner on a structure going up and down
        // (TQR's errand fallback does this when there's no ground in sight): any fraction of a block.
        PingPongPath path = new PingPongPath(new Vec3(3, 70.0, 3), new Vec3(0, 1, 0), 12, 0.15, 10);
        Random rnd = new Random(3);
        for (int start = 0; start < 400; start += 7) {
            Vec3 o0 = path.positionAt(start);
            double sunk = top(o0) - Math.floor(top(o0));
            if (sunk < 1.0E-6) continue;
            DeckSimulationTest.Body b = idleAt(o0, sunk);
            for (int t = start; t < start + 600; t++) {
                Vec3 oldO = path.positionAt(t), newO = path.positionAt(t + 1);
                if (rnd.nextBoolean()) b.tick(DECK, oldO, rnd);
                CarrySolver.Result r = CarrySolver.solve(DECK, oldO, newO, b.box, b.attached);
                if (r.moves()) b.box = b.box.offset(r.dx, r.dy, r.dz);
                b.attached = r.attached();
                assertTrue("start " + start + " tick " + t + ": fell through, minY=" + b.box.minY + " top=" + top(newO),
                        b.box.minY >= top(newO) - CarrySolver.GROUND_TOL_DOWN);
            }
        }
    }

    @Test
    public void notLiftedWhenUnderneathBesideOrWithoutHeadroom() {
        Vec3 o = new Vec3(0, 64, 0);
        // Under the structure, head poking into the floor (feet below the box): not taken aboard.
        Box under = new Box(2.2, 62.6, 2.2, 2.8, 64.4, 2.8);
        assertFalse(CarrySolver.solve(DECK, o, o, under, false).moves());
        // Beside the floor, pressed against its edge by rounding: no lift onto it.
        Box beside = new Box(-0.6 + 5.0E-4, 64.5, 2.2, 5.0E-4, 66.3, 2.8);
        CarrySolver.Result r = CarrySolver.solve(DECK, o, o, beside, false);
        assertFalse(r.kind == CarrySolver.Kind.GROUNDED);
        // A low ceiling right above: lifting would put its head into the ceiling, so it's left alone.
        DeckGeometry room = new DeckGeometry(Arrays.asList(new Box(0, 0, 0, 5, 1, 5), new Box(0, 2.6, 0, 5, 3.6, 5)));
        Box cramped = new Box(2.2, 64.6, 2.2, 2.8, 66.4, 2.8);
        assertFalse(CarrySolver.solve(room, o, o, cramped, false).kind == CarrySolver.Kind.GROUNDED);
        // Deeper than one block: not this rule's case.
        DeckGeometry thick = new DeckGeometry(Arrays.asList(new Box(0, 0, 0, 5, 2, 5)));
        Box deep = new Box(2.2, 64.5, 2.2, 2.8, 66.3, 2.8);
        assertFalse(CarrySolver.solve(thick, o, o, deep, false).moves());
    }

    @Test
    public void movingStructuresStillPassAllTheirRunsWithSunkStarts() {
        // The walk-and-jump runs of DeckSimulationTest, but every body starts sunk 0.4 into the floor.
        PingPongPath[] paths = {
                new PingPongPath(new Vec3(0.5, 64, 0.5), new Vec3(1, 0, 0), 20, 0.1, 20),
                new PingPongPath(new Vec3(0, 64.25, 0), new Vec3(0, 1, 0), 20, 0.15, 20),
                new PingPongPath(new Vec3(0, 100, 0), new Vec3(1, 1.2, 0), 40, 0.5, 0),
        };
        for (PingPongPath path : paths) {
            Random rnd = new Random(4);
            Vec3 o0 = path.positionAt(0);
            List<DeckSimulationTest.Body> bodies = Arrays.asList(idleAt(o0, 0.4),
                    new DeckSimulationTest.Body(o0, 1.5, 1.5, false), new DeckSimulationTest.Body(o0, 3.5, 3.5, false));
            for (int i = 1; i < bodies.size(); i++) bodies.get(i).box = bodies.get(i).box.offset(0, -0.4, 0);
            for (long t = 0; t < 6000; t++) {
                Vec3 oldO = path.positionAt(t), newO = path.positionAt(t + 1);
                boolean[] before = new boolean[bodies.size()];
                for (int i = 0; i < bodies.size(); i++) if (before[i] = rnd.nextBoolean()) bodies.get(i).tick(DECK, oldO, rnd);
                for (DeckSimulationTest.Body b : bodies) {
                    CarrySolver.Result r = CarrySolver.solve(DECK, oldO, newO, b.box, b.attached);
                    if (r.moves()) b.box = b.box.offset(r.dx, r.dy, r.dz);
                    b.attached = r.attached();
                }
                for (int i = 0; i < bodies.size(); i++) if (!before[i]) bodies.get(i).tick(DECK, newO, rnd);
                if (t < 2) continue; // the first carry puts them back
                for (DeckSimulationTest.Body b : bodies) {
                    assertTrue("tick " + t + ": below the floor", b.box.minY >= top(newO) - 1.0E-6);
                    assertTrue("tick " + t + ": launched", b.box.minY <= top(newO) + 25);
                }
            }
        }
    }

    // ------------------------------------------------------------------ not updated, still solid

    @Test
    public void structureTheWorldStopsUpdatingStaysSolidWhileItsChunkIsLoaded() {
        // The world stops updating the structure (its far side is past the loaded area) but still
        // updates a mob standing on it. It must stay solid as long as a loaded chunk holds it.
        Vec3 o = new Vec3(40, 90, 40);
        DeckSimulationTest.Body keepRule = idleAt(o, 0);
        DeckSimulationTest.Body oldRule = idleAt(o, 0);
        Vec3 gone = new Vec3(10_000, 0, 10_000); // no structure anywhere near: what a forgotten one is to the mob
        Random rnd = new Random(5);
        for (int t = 1; t <= 400; t++) {
            boolean solidNow = DeckPresence.keep(false, true, t, true);
            boolean solidBefore = t <= 40; // the old rule: forgotten after 40 ticks without an update
            keepRule.tick(DECK, solidNow ? o : gone, rnd);
            oldRule.tick(DECK, solidBefore ? o : gone, rnd);
        }
        assertEquals("stays on the floor", top(o), keepRule.box.minY, 1.0E-6);
        assertTrue("the old rule dropped it: minY=" + oldRule.box.minY, oldRule.box.minY < o.y - 10);
    }

    @Test
    public void presenceRules() {
        assertTrue(DeckPresence.keep(false, true, 0, true));
        assertTrue(DeckPresence.keep(false, true, DeckPresence.FORGET_AFTER_TICKS, false)); // a tick or two between chunks
        assertTrue(DeckPresence.keep(false, true, 100_000, true)); // not updated, still in a loaded chunk
        assertFalse(DeckPresence.keep(false, true, DeckPresence.FORGET_AFTER_TICKS + 1, false)); // its chunk unloaded
        assertFalse(DeckPresence.keep(true, true, 0, true)); // removed
        assertFalse(DeckPresence.keep(false, false, 0, true)); // another world
    }
}

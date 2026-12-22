package com.bglandolt.immersivevehicles.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** /ivdeck place on a structure that isn't square to the world. */
public class PlaceTurnTest {
    private static final double SNAP = 0.5;

    @Test
    public void nearAQuarterTurnItSnapsAtOnce() {
        assertEquals(PlaceTurn.Plan.PLACE, PlaceTurn.plan(0.3, SNAP, false, false, true));
        assertEquals(PlaceTurn.Plan.PLACE, PlaceTurn.plan(-0.5, SNAP, true, true, true));
    }

    @Test
    public void aShipThatCanMoveTurnsItselfFirst() {
        assertEquals(PlaceTurn.Plan.TURN_FIRST, PlaceTurn.plan(37, SNAP, true, true, true));
        // Someone holds the wheel: they turn it, the place is refused for now.
        assertEquals(PlaceTurn.Plan.REFUSE, PlaceTurn.plan(37, SNAP, true, true, false));
    }

    @Test
    public void aWreckOrABoatAgroundSnapsAnywaySoItsBlocksAreNeverStuck() {
        assertEquals(PlaceTurn.Plan.PLACE, PlaceTurn.plan(37, SNAP, true, false, true));
        assertEquals(PlaceTurn.Plan.PLACE, PlaceTurn.plan(-44, SNAP, true, false, false));
    }

    @Test
    public void aStructureOnAPathWaitsForItsPath() {
        assertEquals(PlaceTurn.Plan.REFUSE, PlaceTurn.plan(37, SNAP, false, false, true));
    }
}

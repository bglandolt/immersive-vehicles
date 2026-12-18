package com.bglandolt.immersivevehicles.core;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.Test;

/**
 * The server's player check (review item 2): honest movement must never be corrected, and the
 * usual cheats (walking through a hull, jumping through a pane, sinking through the floor) must be.
 * The honest walker below moves like vanilla 1.12: Y first, then X, then Z, each clipped against
 * the solid boxes, with a 0.6 step-up.
 */
public class PlayerDeckCheckTest {
    static final double W = 0.6, H = 1.8;

    /** A 9x9 deck with a floor, stairs, slabs, a fence, a glass pane, a wall with a doorway and a low roof. */
    static DeckGeometry ship() {
        List<Box> b = new ArrayList<>();
        for (int x = 0; x < 9; x++) for (int z = 0; z < 9; z++) b.add(new Box(x, 0, z, x + 1, 1, z + 1));
        // Stairs (bottom half + top quarter), going up to a raised block.
        b.add(new Box(2, 1, 1, 3, 1.5, 2));
        b.add(new Box(2.5, 1.5, 1, 3, 2, 2));
        b.add(new Box(3, 1, 1, 4, 2, 2));
        // Slabs.
        b.add(new Box(5, 1, 1, 6, 1.5, 2));
        b.add(new Box(6, 1, 1, 7, 1.5, 2));
        // Fence posts (1.5 tall) along x = 1.
        for (int z = 4; z < 7; z++) b.add(new Box(1.375, 1, z + 0.375, 1.625, 2.5, z + 0.625));
        // Glass pane wall along x = 4.5 from z = 4 to 6.
        for (int z = 4; z < 6; z++) b.add(new Box(4.4375, 1, z, 4.5625, 2, z + 1));
        // Solid wall along z = 7, with a doorway at x = 4.
        for (int x = 0; x < 9; x++) {
            if (x == 4) continue;
            b.add(new Box(x, 1, 7, x + 1, 3, 8));
        }
        // Low roof block over (6, 4): 2 blocks of headroom.
        b.add(new Box(6, 3, 4, 7, 4, 5));
        return new DeckGeometry(b);
    }

    static Vec3 feetOf(Box body) { return new Vec3((body.minX + body.maxX) / 2, body.minY, (body.minZ + body.maxZ) / 2); }

    /**
     * Vanilla-style move with step-up. Like vanilla, the player's box is the state (turning it
     * into a feet position and back would add rounding that lets the walker slip into walls).
     */
    static Box move(DeckGeometry g, Box body, double dx, double dy, double dz, boolean[] onGround) {
        return move(g, Vec3.ZERO, body, dx, dy, dz, onGround);
    }

    /** The same with the structure at {@code o}, in world coordinates (as the game collides). */
    static Box move(DeckGeometry g, Vec3 o, Box body, double dx, double dy, double dz, boolean[] onGround) {
        List<Box> hits = new ArrayList<>();
        g.collectWorldBoxes(o, body.union(body.offset(dx, dy, dz)).grow(1), hits);
        double ody = dy, odx = dx, odz = dz;
        Box moved = body;
        for (Box s : hits) dy = s.calculateYOffset(moved, dy);
        moved = moved.offset(0, dy, 0);
        for (Box s : hits) dx = s.calculateXOffset(moved, dx);
        moved = moved.offset(dx, 0, 0);
        for (Box s : hits) dz = s.calculateZOffset(moved, dz);
        moved = moved.offset(0, 0, dz);
        boolean grounded = ody < 0 && dy != ody;
        if ((grounded || onGround[0]) && (dx != odx || dz != odz)) {
            // Step-up attempt, like vanilla's stepHeight.
            double sy = PlayerDeckCheck.STEP - 1.0E-4, sx = odx, sz = odz;
            g.collectWorldBoxes(o, body.union(body.offset(sx, sy, sz)).grow(1), hits);
            Box m2 = body;
            for (Box s : hits) sy = s.calculateYOffset(m2, sy);
            m2 = m2.offset(0, sy, 0);
            for (Box s : hits) sx = s.calculateXOffset(m2, sx);
            m2 = m2.offset(sx, 0, 0);
            for (Box s : hits) sz = s.calculateZOffset(m2, sz);
            m2 = m2.offset(0, 0, sz);
            double down = -sy;
            for (Box s : hits) down = s.calculateYOffset(m2, down);
            m2 = m2.offset(0, down, 0);
            if (sx * sx + sz * sz > dx * dx + dz * dz) {
                moved = m2;
                grounded = true;
            }
        }
        onGround[0] = grounded;
        return moved;
    }

    @Test
    public void honestWalkingIsNeverCorrected() {
        DeckGeometry g = ship();
        Random r = new Random(42);
        int checks = 0;
        for (int run = 0; run < 200; run++) {
            Vec3 feet = new Vec3(0.5 + r.nextInt(8), 1, 0.5 + r.nextInt(6));
            if (PlayerDeckCheck.isInside(g, PlayerDeckCheck.body(feet, W, H))) continue;
            Box body = PlayerDeckCheck.body(feet, W, H);
            double vy = 0;
            boolean[] onGround = {true};
            double angle = r.nextDouble() * Math.PI * 2;
            for (int t = 0; t < 300; t++) {
                if (r.nextInt(20) == 0) angle = r.nextDouble() * Math.PI * 2;
                if (feet.x < 1 || feet.x > 8 || feet.z < 1 || feet.z > 8) // keep to the deck
                    angle = Math.atan2(4.5 - feet.z, 4.5 - feet.x) + (r.nextDouble() - 0.5);
                double speed = r.nextInt(4) == 0 ? 0.28 : 0.13; // sprint-jump or walk
                if (onGround[0] && r.nextInt(15) == 0) vy = 0.42;
                double dx = Math.cos(angle) * speed, dz = Math.sin(angle) * speed;
                boolean wasOnGround = onGround[0];
                body = move(g, body, dx, vy, dz, onGround);
                Vec3 next = feetOf(body);
                double usedVy = vy;
                if (onGround[0]) vy = 0; else vy = (vy - 0.08) * 0.98;
                if (next.y < -5) break; // walked off the deck
                PlayerDeckCheck.Verdict v = PlayerDeckCheck.check(g, feet, next, W, H);
                assertTrue("run " + run + " tick " + t + " " + feet + " -> " + next + " d=" + dx + "," + usedVy + "," + dz + " g=" + wasOnGround + ": " + v, v.ok());
                feet = next;
                checks++;
            }
        }
        assertTrue("only " + checks + " checks", checks > 30000);
    }

    @Test
    public void walkingIntoTheWallIsPushedBackOut() {
        DeckGeometry g = ship();
        Vec3 prev = new Vec3(2.5, 1, 6.6);
        Vec3 into = new Vec3(2.5, 1, 7.3);
        PlayerDeckCheck.Verdict v = PlayerDeckCheck.check(g, prev, into, W, H);
        assertFalse(v.ok());
        assertNotNull(v.correctedFeet);
        assertFalse(PlayerDeckCheck.isInside(g, PlayerDeckCheck.body(v.correctedFeet, W, H)));
    }

    @Test
    public void goingThroughTheWallInOneTickIsCaught() {
        DeckGeometry g = ship();
        Vec3 prev = new Vec3(2.5, 1, 6.6);
        Vec3 beyond = new Vec3(2.5, 1, 8.4); // other side of the 1-block wall, not inside it
        PlayerDeckCheck.Verdict v = PlayerDeckCheck.check(g, prev, beyond, W, H);
        assertEquals(PlayerDeckCheck.Kind.PASSED_THROUGH, v.kind);
        assertEquals(prev.z, v.correctedFeet.z, 1e-9);
    }

    @Test
    public void goingThroughAGlassPaneIsCaught() {
        DeckGeometry g = ship();
        Vec3 prev = new Vec3(4.0, 1, 4.5);
        Vec3 beyond = new Vec3(5.0, 1, 4.5);
        assertEquals(PlayerDeckCheck.Kind.PASSED_THROUGH, PlayerDeckCheck.check(g, prev, beyond, W, H).kind);
    }

    @Test
    public void walkingThroughTheDoorwayIsFine() {
        DeckGeometry g = ship();
        assertTrue(PlayerDeckCheck.check(g, new Vec3(4.5, 1, 6.6), new Vec3(4.5, 1, 7.4), W, H).ok());
    }

    @Test
    public void sinkingIntoTheFloorIsLiftedBack() {
        DeckGeometry g = ship();
        Vec3 prev = new Vec3(7.5, 1, 3.5);
        Vec3 sunk = new Vec3(7.5, 0.4, 3.5);
        PlayerDeckCheck.Verdict v = PlayerDeckCheck.check(g, prev, sunk, W, H);
        assertFalse(v.ok());
        assertEquals(1.0, v.correctedFeet.y, 1e-9);
        // With no last good position, the push-out lifts them onto the floor.
        v = PlayerDeckCheck.check(g, null, sunk, W, H);
        assertEquals(PlayerDeckCheck.Kind.INSIDE, v.kind);
        assertEquals(1.0, v.correctedFeet.y, 1e-9);
    }

    @Test
    public void fallingThroughTheFloorIsCaught() {
        DeckGeometry g = ship();
        Vec3 prev = new Vec3(7.5, 1, 3.5);
        Vec3 below = new Vec3(7.5, -2.0, 3.5);
        assertEquals(PlayerDeckCheck.Kind.PASSED_THROUGH, PlayerDeckCheck.check(g, prev, below, W, H).kind);
    }

    @Test
    public void jumpingOntoTheRaisedBlockFromBelowTheEdgeIsFine() {
        // Stepping up a full stair: the step-up rule allows moving up 0.5 and over in one tick.
        DeckGeometry g = ship();
        assertTrue(PlayerDeckCheck.check(g, new Vec3(1.6, 1, 1.5), new Vec3(1.75, 1.5, 1.5), W, H).ok());
    }

    @Test
    public void looseCheckAllowsLagButNotDeepCheats() {
        DeckGeometry g = ship();
        Vec3 grazing = new Vec3(2.5, 1, 6.85); // 0.15 into the wall
        assertTrue(PlayerDeckCheck.checkLoose(g, grazing, W, H, 0.2).ok());
        Vec3 deep = new Vec3(2.5, 1, 7.5);
        assertFalse(PlayerDeckCheck.checkLoose(g, deep, W, H, 0.2).ok());
    }

    @Test
    public void clientTickIsResolvedAcrossTheWrap() {
        long server = (1L << 31) + 5; // client's 31-bit counter has wrapped
        assertEquals(server - 10, PlayerDeckCheck.resolveClientTick(server, (int) ((server - 10) & 0x7FFFFFFF), 40));
        assertEquals(-1, PlayerDeckCheck.resolveClientTick(server, (int) ((server - 41) & 0x7FFFFFFF), 40));
        assertEquals(server + 2, PlayerDeckCheck.resolveClientTick(server, (int) ((server + 2) & 0x7FFFFFFF), 40));
        assertEquals(-1, PlayerDeckCheck.resolveClientTick(server, (int) ((server + 3) & 0x7FFFFFFF), 40));
        assertEquals(100, PlayerDeckCheck.resolveClientTick(100, 100, 40));
    }
}

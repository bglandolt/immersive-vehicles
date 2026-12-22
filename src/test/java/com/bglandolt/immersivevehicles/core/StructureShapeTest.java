package com.bglandolt.immersivevehicles.core;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Stage 2: any block shape (column index, partial blocks, grids). */
public class StructureShapeTest {

    private static String key(Box b) { return b.toString(); }

    /** Sorted keys, duplicates kept: the random shapes can hold two identical boxes. */
    private static List<String> linear(List<Box> boxes, Vec3 o, Box q) {
        List<String> s = new ArrayList<>();
        for (Box b : boxes) {
            Box w = b.offset(o.x, o.y, o.z);
            if (w.intersects(q)) s.add(key(w));
        }
        java.util.Collections.sort(s);
        return s;
    }

    /** The column index finds exactly the boxes a plain loop would, each once, for odd shapes too. */
    @Test
    public void columnIndexMatchesPlainSearch() {
        Random rnd = new Random(42);
        for (int round = 0; round < 50; round++) {
            List<Box> boxes = new ArrayList<>();
            int n = 1 + rnd.nextInt(300);
            for (int i = 0; i < n; i++) {
                double x = rnd.nextInt(20) - 10, y = rnd.nextInt(10), z = rnd.nextInt(20) - 10;
                switch (rnd.nextInt(4)) {
                    case 0: boxes.add(new Box(x, y, z, x + 1, y + 1, z + 1)); break;              // full block
                    case 1: boxes.add(new Box(x, y, z, x + 1, y + 0.5, z + 1)); break;            // slab
                    case 2: boxes.add(new Box(x + 0.375, y, z + 0.375, x + 0.625, y + 1.5, z + 0.625)); break; // fence post
                    default: boxes.add(new Box(x - 0.5, y, z, x + 2.5, y + 0.25, z + 1.7)); break; // spans columns
                }
            }
            DeckGeometry g = new DeckGeometry(boxes);
            Vec3 o = new Vec3(rnd.nextDouble() * 100 - 50, 64.3, rnd.nextDouble() * 100 - 50);
            for (int q = 0; q < 40; q++) {
                double qx = o.x + rnd.nextDouble() * 26 - 13, qy = o.y + rnd.nextDouble() * 12 - 1,
                        qz = o.z + rnd.nextDouble() * 26 - 13;
                Box query = new Box(qx, qy, qz, qx + 0.6 + rnd.nextDouble() * 3, qy + 1.8, qz + 0.6 + rnd.nextDouble() * 3);
                List<Box> found = new ArrayList<>();
                g.collectWorldBoxes(o, query, found);
                List<String> got = new ArrayList<>();
                for (Box b : found) got.add(key(b));
                java.util.Collections.sort(got);
                assertEquals("same boxes, each reported once", linear(boxes, o, query), got);
            }
        }
    }

    /**
     * A ship-like deck: a 7x5 floor with a raised half-slab platform and a fence along one edge.
     * Bodies standing still on the floor and on the slab stay exactly in place while it moves.
     */
    @Test
    public void bodiesStayPutOnStepsAndSlabs() {
        List<Box> boxes = new ArrayList<>();
        for (int x = 0; x < 7; x++)
            for (int z = 0; z < 5; z++) boxes.add(new Box(x, 0, z, x + 1, 1, z + 1));
        for (int x = 4; x < 7; x++)
            for (int z = 0; z < 5; z++) boxes.add(new Box(x, 1, z, x + 1, 1.5, z + 1)); // slabs
        for (int x = 0; x < 7; x++) boxes.add(new Box(x + 0.375, 1, 4.375, x + 0.625, 2.5, 4.625)); // fence
        DeckGeometry deck = new DeckGeometry(boxes);
        PingPongPath path = new PingPongPath(new Vec3(10.3, 70, -4.1), new Vec3(1, 0.4, -1), 20, 0.3, 5);
        Vec3 o0 = path.positionAt(0);
        DeckSimulationTest.Body onFloor = new DeckSimulationTest.Body(o0, 2.0, 2.0, true);
        DeckSimulationTest.Body onSlab = new DeckSimulationTest.Body(o0, 5.5, 2.0, true);
        onSlab.box = onSlab.box.offset(0, 0.5, 0);
        DeckSimulationTest.Body[] bodies = {onFloor, onSlab};
        Random rnd = new Random(3);
        double[][] start = new double[2][];
        for (long t = 0; t < 4000; t++) {
            Vec3 oldO = path.positionAt(t), newO = path.positionAt(t + 1);
            for (DeckSimulationTest.Body b : bodies) b.tick(deck, oldO, rnd);
            for (DeckSimulationTest.Body b : bodies) {
                CarrySolver.Result r = CarrySolver.solve(deck, oldO, newO, b.box, b.attached);
                if (r.moves()) b.box = b.box.offset(r.dx, r.dy, r.dz);
                b.attached = r.attached();
            }
            for (int i = 0; i < 2; i++) {
                Box bb = bodies[i].box;
                double[] local = {bb.minX - newO.x, bb.minY - newO.y, bb.minZ - newO.z};
                if (t == 5) start[i] = local;
                if (t > 5) for (int k = 0; k < 3; k++)
                    assertEquals("body " + i + " axis " + k + " tick " + t, start[i][k], local[k], 1.0E-6);
            }
        }
        assertEquals(1.0, start[0][1], 1.0E-6);
        assertEquals(1.5, start[1][1], 1.0E-6);
    }

    @Test
    public void gridIndexAndTrim() {
        BlockGrid g = new BlockGrid(4, 3, 5);
        g.set(1, 1, 2, 7);
        g.set(2, 2, 3, 9);
        assertEquals(7, g.get(1, 1, 2));
        assertEquals(0, g.get(-1, 0, 0));
        assertEquals(2, g.countFilled());
        int[] off = new int[3];
        BlockGrid t = g.trimmed(off);
        assertEquals(2, t.sizeX);
        assertEquals(2, t.sizeY);
        assertEquals(2, t.sizeZ);
        assertEquals(1, off[0]);
        assertEquals(1, off[1]);
        assertEquals(2, off[2]);
        assertEquals(7, t.get(0, 0, 0));
        assertEquals(9, t.get(1, 1, 1));
        assertNull(new BlockGrid(2, 2, 2).trimmed(null));
        BlockGrid copy = new BlockGrid(4, 3, 5, g.cells());
        assertEquals(9, copy.get(2, 2, 3));
        assertTrue(g.index(3, 2, 4) == g.volume() - 1);
    }
}

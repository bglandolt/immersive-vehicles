package com.bglandolt.immersivevehicles.core;

import org.junit.Assume;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Stage 3: reading Recurrent Complex .rcst files without Recurrent Complex. */
public class RcstReaderTest {

    // ------------------------------------------------------------------ a tiny NBT writer for test files

    private static void name(DataOutputStream o, int type, String name) throws IOException {
        o.writeByte(type);
        o.writeUTF(name);
    }

    /** Packs values MSB-first, the way Recurrent Complex's IvToolkit writes blocksCompressed. */
    static byte[] pack(int[] values, int bits) {
        byte[] out = new byte[(values.length * bits + 7) / 8];
        long pos = 0;
        for (int v : values) {
            for (int k = bits - 1; k >= 0; k--, pos++) {
                if (((v >>> k) & 1) != 0) out[(int) (pos >>> 3)] |= (byte) (0x80 >>> (pos & 7));
            }
        }
        return out;
    }

    /**
     * A 2 wide, 3 high, 2 long structure in Recurrent Complex's layout. Mapping: 0 air,
     * 1 planks, 2 reccomplex:generic_space, 3 oak_stairs. Index = ((z*h)+y)*w + x.
     */
    static byte[] sampleRcst() throws IOException {
        int w = 2, h = 3, l = 2;
        int[] blocks = new int[w * h * l];
        byte[] metas = new byte[w * h * l];
        blocks[((0 * h) + 0) * w + 0] = 1;                                  // planks at (0,0,0)
        blocks[((1 * h) + 0) * w + 1] = 1; metas[((1 * h) + 0) * w + 1] = 2; // birch planks at (1,0,1)
        blocks[((1 * h) + 2) * w + 0] = 3; metas[((1 * h) + 2) * w + 0] = 5; // stairs at (0,2,1)
        blocks[((0 * h) + 1) * w + 1] = 2;                                  // marker at (1,1,0)

        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(raw);
        name(o, 10, "");
        name(o, 10, "blockCollection");
        name(o, 3, "width"); o.writeInt(w);
        name(o, 3, "height"); o.writeInt(h);
        name(o, 3, "length"); o.writeInt(l);
        name(o, 9, "mapping"); o.writeByte(8); o.writeInt(4);
        o.writeUTF("minecraft:air"); o.writeUTF("minecraft:planks");
        o.writeUTF("reccomplex:generic_space"); o.writeUTF("minecraft:oak_stairs");
        name(o, 10, "blocks");
        name(o, 10, "blocksCompressed");
        byte[] packed = pack(blocks, 2);
        name(o, 7, "data_bytes"); o.writeInt(packed.length); o.write(packed);
        name(o, 1, "data_bitLength"); o.writeByte(2);
        name(o, 3, "data_length"); o.writeInt(blocks.length);
        o.writeByte(0); // end blocksCompressed
        o.writeByte(0); // end blocks
        name(o, 7, "metadata"); o.writeInt(metas.length); o.write(metas);
        o.writeByte(0); // end blockCollection
        name(o, 9, "tileEntities"); o.writeByte(10); o.writeInt(0);
        name(o, 9, "entities"); o.writeByte(10); o.writeInt(0);
        o.writeByte(0); // end root
        o.flush();

        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(gz)) {
            g.write(raw.toByteArray());
        }
        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(zip)) {
            z.putNextEntry(new ZipEntry("structure.json"));
            z.write("{}".getBytes("UTF-8"));
            z.closeEntry();
            z.putNextEntry(new ZipEntry("worldData.nbt"));
            z.write(gz.toByteArray());
            z.closeEntry();
        }
        return zip.toByteArray();
    }

    @Test
    public void unpackMatchesPack() throws IOException {
        java.util.Random rnd = new java.util.Random(5);
        for (int bits = 1; bits <= 13; bits++) {
            int[] v = new int[1 + rnd.nextInt(500)];
            for (int i = 0; i < v.length; i++) v[i] = rnd.nextInt(1 << bits);
            assertArrayEquals("bits " + bits, v, RcstReader.unpack(pack(v, bits), bits, v.length));
        }
        assertArrayEquals(new int[4], RcstReader.unpack(new byte[0], 0, 4)); // single-block structure
        // Known bytes: 3 values of 3 bits, 5 6 1 = 101 110 001 -> 10111000 1(0000000)
        assertArrayEquals(new int[]{5, 6, 1}, RcstReader.unpack(new byte[]{(byte) 0xB8, (byte) 0x80}, 3, 3));
    }

    @Test
    public void readsBlocksInTheRightPlaces() throws IOException {
        RcstReader.Result r = RcstReader.read(new ByteArrayInputStream(sampleRcst()));
        BlockGrid g = r.grid;
        assertEquals(2, g.sizeX);
        assertEquals(3, g.sizeY);
        assertEquals(2, g.sizeZ);
        assertEquals("minecraft:planks:0", r.palette.get(g.get(0, 0, 0) - 1).toString());
        assertEquals("minecraft:planks:2", r.palette.get(g.get(1, 0, 1) - 1).toString());
        assertEquals("minecraft:oak_stairs:5", r.palette.get(g.get(0, 2, 1) - 1).toString());
        assertEquals("marker is empty", 0, g.get(1, 1, 0));
        assertEquals(1, r.markerBlocks);
        assertEquals(3, g.countFilled());
    }

    @Test
    public void refusesNonStructures() {
        try {
            RcstReader.read(new ByteArrayInputStream(new byte[]{1, 2, 3, 4}));
            fail("should refuse");
        } catch (IOException expected) {
            // fine
        }
    }

    /**
     * The two small .rcst files in src/test/resources/rcst, written for this project by
     * tools/make_rcst_fixtures.py in Recurrent Complex's layout (no outside structure copied).
     */
    private static RcstReader.Result fixture(String name) throws IOException {
        try (InputStream in = RcstReaderTest.class.getResourceAsStream("/rcst/" + name)) {
            if (in == null) fail("missing test file rcst/" + name);
            return RcstReader.read(in);
        }
    }

    @Test
    public void readsTheDeckWithAChest() throws IOException {
        RcstReader.Result r = fixture("deck_chest_3x3.rcst");
        BlockGrid g = r.grid;
        assertEquals(3, g.sizeX);
        assertEquals(2, g.sizeY);
        assertEquals(3, g.sizeZ);
        for (int x = 0; x < 3; x++) {
            for (int z = 0; z < 3; z++) {
                assertEquals("minecraft:planks:0", r.palette.get(g.get(x, 0, z) - 1).toString());
            }
        }
        assertEquals("minecraft:chest:2", r.palette.get(g.get(1, 1, 1) - 1).toString());
        assertEquals("minecraft:fence:0", r.palette.get(g.get(0, 1, 0) - 1).toString());
        assertEquals("minecraft:fence:0", r.palette.get(g.get(2, 1, 0) - 1).toString());
        assertEquals("marker is empty", 0, g.get(2, 1, 2));
        assertEquals(1, r.markerBlocks);
        assertEquals(12, g.countFilled());

        // The chest's contents come along at its own position.
        List<Object> tiles = NbtReader.list(NbtReader.readRoot(new ByteArrayInputStream(r.worldDataNbt)), "tileEntities");
        assertEquals(1, tiles.size());
        @SuppressWarnings("unchecked")
        Map<String, Object> chest = (Map<String, Object>) tiles.get(0);
        assertEquals(1, NbtReader.getInt(chest, "x"));
        assertEquals(1, NbtReader.getInt(chest, "y"));
        assertEquals(1, NbtReader.getInt(chest, "z"));
        assertEquals(1, NbtReader.list(chest, "Items").size());
    }

    @Test
    public void readsASingleBlockTypeRaft() throws IOException {
        RcstReader.Result r = fixture("raft_spruce_2x2.rcst");
        assertEquals(1, r.palette.size());
        assertEquals("minecraft:planks:1", r.palette.get(0).toString());
        assertEquals(4, r.grid.countFilled());
        assertEquals(0, r.markerBlocks);
    }

    /**
     * Optional: reads every real .rcst in the folder named by the RCST_SAMPLES environment
     * variable (for example Recurrent Complex's own structures). Skipped when it isn't set.
     */
    @Test
    public void readsRealFilesIfProvided() throws IOException {
        String dir = System.getenv("RCST_SAMPLES");
        Assume.assumeTrue(dir != null && new File(dir).isDirectory());
        File[] files = new File(dir).listFiles((d, n) -> n.endsWith(".rcst"));
        Assume.assumeTrue(files != null && files.length > 0);
        for (File f : files) {
            try (InputStream in = new FileInputStream(f)) {
                RcstReader.Result r = RcstReader.read(in);
                assertTrue(f.getName(), r.grid.volume() > 0);
            }
        }
    }
}

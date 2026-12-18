package com.bglandolt.immersivevehicles.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Reads the blocks out of a Recurrent Complex structure file (.rcst), without Recurrent Complex
 * installed (stage 3). Written fresh from the file format; no Recurrent Complex or IvToolkit code
 * is copied (see THIRD_PARTY_NOTICES.md).
 *
 * The format, as Recurrent Complex 1.12 writes it:
 * <ul>
 * <li>A zip holding {@code structure.json} (generation rules, not needed here) and
 * {@code worldData.nbt} (gzip NBT).</li>
 * <li>worldData.nbt: {@code blockCollection} {width, height, length, mapping (list of block names),
 * blocks {blocksCompressed {data_bytes, data_bitLength, data_length}} (older files: blockBytes or
 * blockInts), metadata (one byte per block)}, plus {@code tileEntities} with positions relative
 * to the structure's corner, and {@code entities}.</li>
 * <li>Block order: {@code ((z * height) + y) * width + x}.</li>
 * <li>blocksCompressed packs each mapping number in data_bitLength bits, most significant bit
 * first, with no gaps between values.</li>
 * </ul>
 * Recurrent Complex's own marker blocks ({@code reccomplex:*}, like "generic space") and air become
 * empty cells. Its random block swaps ("transformers") are not applied.
 */
public final class RcstReader {
    /** Unpacked worldData.nbt larger than this is refused (a zip bomb guard). */
    public static final int MAX_WORLD_DATA = 64 * 1024 * 1024;

    /** One palette entry: a block registry name and its metadata. */
    public static final class Entry {
        public final String name;
        public final int meta;

        Entry(String name, int meta) {
            this.name = name;
            this.meta = meta;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Entry && ((Entry) o).name.equals(name) && ((Entry) o).meta == meta;
        }

        @Override
        public int hashCode() { return name.hashCode() * 31 + meta; }

        @Override
        public String toString() { return name + ":" + meta; }
    }

    /** What was read. Cells in {@link #grid} are 1-based indexes into {@link #palette}; 0 is empty. */
    public static final class Result {
        public final BlockGrid grid;
        public final List<Entry> palette;
        /** Recurrent Complex marker blocks dropped (generic space/solid and the like). */
        public final int markerBlocks;
        /** The raw worldData.nbt (uncompressed NBT), for callers that want tile entities. */
        public final byte[] worldDataNbt;

        Result(BlockGrid grid, List<Entry> palette, int markerBlocks, byte[] worldDataNbt) {
            this.grid = grid;
            this.palette = palette;
            this.markerBlocks = markerBlocks;
            this.worldDataNbt = worldDataNbt;
        }
    }

    private RcstReader() {}

    /** Reads a whole .rcst file (the zip). */
    public static Result read(InputStream zipFile) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(zipFile)) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                if ("worldData.nbt".equals(e.getName())) {
                    byte[] nbt = readBounded(new GZIPInputStream(zip));
                    return fromWorldData(nbt);
                }
            }
        }
        throw new IOException("Not a structure file: no worldData.nbt inside");
    }

    /** Reads an uncompressed worldData NBT. */
    public static Result fromWorldData(byte[] nbt) throws IOException {
        Map<String, Object> root = NbtReader.readRoot(new ByteArrayInputStream(nbt));
        Map<String, Object> bc = NbtReader.compound(root, "blockCollection");
        int w = NbtReader.getInt(bc, "width"), h = NbtReader.getInt(bc, "height"), l = NbtReader.getInt(bc, "length");
        if (w < 1 || h < 1 || l < 1) throw new IOException("Structure has no size: " + w + "x" + h + "x" + l);
        long volume = (long) w * h * l;
        if (volume > 16_777_216L) throw new IOException("Structure too large to read: " + w + "x" + h + "x" + l);
        int n = (int) volume;

        List<String> mapping = new ArrayList<>();
        for (Object o : NbtReader.list(bc, "mapping")) mapping.add(String.valueOf(o));
        int[] blocks = readBlockNumbers(NbtReader.compound(bc, "blocks"), n);
        byte[] metas = NbtReader.getBytes(bc, "metadata");
        if (metas.length != n) throw new IOException("metadata has " + metas.length + " entries, expected " + n);

        BlockGrid grid = new BlockGrid(w, h, l);
        List<Entry> palette = new ArrayList<>();
        Map<Entry, Integer> numbers = new HashMap<>();
        int markers = 0;
        for (int z = 0; z < l; z++) {
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int i = (z * h + y) * w + x;
                    int b = blocks[i];
                    if (b < 0 || b >= mapping.size()) throw new IOException("Block number " + b + " not in mapping");
                    String name = mapping.get(b);
                    if (isAir(name)) continue;
                    if (name.startsWith("reccomplex:")) {
                        markers++;
                        continue;
                    }
                    Entry entry = new Entry(name, metas[i] & 0xF);
                    Integer num = numbers.get(entry);
                    if (num == null) {
                        palette.add(entry);
                        num = palette.size();
                        numbers.put(entry, num);
                    }
                    grid.set(x, y, z, num);
                }
            }
        }
        return new Result(grid, palette, markers, nbt);
    }

    private static boolean isAir(String name) {
        return "minecraft:air".equals(name) || "air".equals(name) || "minecraft:structure_void".equals(name);
    }

    private static int[] readBlockNumbers(Map<String, Object> blocks, int n) throws IOException {
        int[] values;
        if (blocks.containsKey("blocksCompressed")) {
            Map<String, Object> c = NbtReader.compound(blocks, "blocksCompressed");
            int bits = NbtReader.getInt(c, "data_bitLength");
            int length = NbtReader.getInt(c, "data_length");
            values = unpack(NbtReader.getBytes(c, "data_bytes"), bits, length);
        } else if (blocks.containsKey("blockBytes")) {
            byte[] b = NbtReader.getBytes(blocks, "blockBytes");
            values = new int[b.length];
            for (int i = 0; i < b.length; i++) values[i] = b[i]; // signed, as the old format wrote them
        } else if (blocks.containsKey("blockInts")) {
            values = NbtReader.getInts(blocks, "blockInts");
        } else {
            throw new IOException("Unknown block data format: " + blocks.keySet());
        }
        if (values.length != n) throw new IOException("Block data has " + values.length + " entries, expected " + n);
        return values;
    }

    /**
     * Unpacks {@code count} values of {@code bits} bits each, most significant bit first.
     * Zero bits means every value is 0 (a structure made of a single block type).
     */
    public static int[] unpack(byte[] packed, int bits, int count) throws IOException {
        if (bits < 0 || bits > 31) throw new IOException("Bad bit length " + bits);
        if (count < 0) throw new IOException("Bad value count " + count);
        int[] values = new int[count];
        if (bits == 0) return values;
        if ((long) count * bits > (long) packed.length * 8) throw new IOException("Packed block data is too short");
        long bitPos = 0;
        for (int i = 0; i < count; i++) {
            int v = 0;
            for (int k = 0; k < bits; k++, bitPos++) {
                int bit = (packed[(int) (bitPos >>> 3)] >>> (7 - (int) (bitPos & 7))) & 1;
                v = (v << 1) | bit;
            }
            values[i] = v;
        }
        return values;
    }

    private static byte[] readBounded(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int r;
        while ((r = in.read(buf)) != -1) {
            out.write(buf, 0, r);
            if (out.size() > MAX_WORLD_DATA) throw new IOException("Structure data is too large");
        }
        return out.toByteArray();
    }
}

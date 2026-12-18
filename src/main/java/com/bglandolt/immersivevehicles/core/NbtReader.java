package com.bglandolt.immersivevehicles.core;

import java.io.DataInput;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal reader for Minecraft's NBT format, with no Minecraft classes, so the .rcst loader can be
 * tested headless. Compounds become {@code Map<String, Object>}, lists {@code List<Object>}, arrays
 * stay {@code byte[] / int[] / long[]}, numbers are boxed, strings are strings.
 *
 * Refuses deeply nested or oversized data, since structure files come from players.
 */
public final class NbtReader {
    private static final int MAX_DEPTH = 512;
    private static final int MAX_ARRAY = 64 * 1024 * 1024;

    private NbtReader() {}

    /** Reads an uncompressed root compound (callers unwrap gzip themselves). */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> readRoot(InputStream in) throws IOException {
        DataInputStream data = new DataInputStream(in);
        int type = data.readUnsignedByte();
        if (type != 10) throw new IOException("NBT root is not a compound (type " + type + ")");
        data.readUTF(); // root name, usually empty
        return (Map<String, Object>) read(data, 10, 0);
    }

    private static Object read(DataInput in, int type, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("NBT nested too deeply");
        switch (type) {
            case 1: return in.readByte();
            case 2: return in.readShort();
            case 3: return in.readInt();
            case 4: return in.readLong();
            case 5: return in.readFloat();
            case 6: return in.readDouble();
            case 7: {
                byte[] b = new byte[length(in)];
                in.readFully(b);
                return b;
            }
            case 8: return in.readUTF();
            case 9: {
                int elementType = in.readUnsignedByte();
                int n = length(in);
                List<Object> list = new ArrayList<>(Math.min(n, 1024));
                for (int i = 0; i < n; i++) list.add(read(in, elementType, depth + 1));
                return list;
            }
            case 10: {
                Map<String, Object> map = new LinkedHashMap<>();
                while (true) {
                    int t = in.readUnsignedByte();
                    if (t == 0) return map;
                    String name = in.readUTF();
                    map.put(name, read(in, t, depth + 1));
                }
            }
            case 11: {
                int[] a = new int[length(in)];
                for (int i = 0; i < a.length; i++) a[i] = in.readInt();
                return a;
            }
            case 12: {
                long[] a = new long[length(in)];
                for (int i = 0; i < a.length; i++) a[i] = in.readLong();
                return a;
            }
            case 0: return null; // an empty list's element type
            default: throw new IOException("Unknown NBT tag type " + type);
        }
    }

    private static int length(DataInput in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > MAX_ARRAY) throw new IOException("NBT array or list length out of range: " + n);
        return n;
    }

    // ------------------------------------------------------------------ typed lookups

    @SuppressWarnings("unchecked")
    public static Map<String, Object> compound(Map<String, Object> tag, String key) {
        Object o = tag.get(key);
        return o instanceof Map ? (Map<String, Object>) o : new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    public static List<Object> list(Map<String, Object> tag, String key) {
        Object o = tag.get(key);
        return o instanceof List ? (List<Object>) o : new ArrayList<>();
    }

    public static int getInt(Map<String, Object> tag, String key) {
        Object o = tag.get(key);
        return o instanceof Number ? ((Number) o).intValue() : 0;
    }

    public static byte[] getBytes(Map<String, Object> tag, String key) {
        Object o = tag.get(key);
        return o instanceof byte[] ? (byte[]) o : new byte[0];
    }

    public static int[] getInts(Map<String, Object> tag, String key) {
        Object o = tag.get(key);
        return o instanceof int[] ? (int[]) o : new int[0];
    }
}

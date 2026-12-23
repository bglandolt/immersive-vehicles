package com.bglandolt.immersivevehicles.core;

import java.util.zip.Deflater;

/**
 * How big a moving structure's save may be. A moving structure is saved inside the chunk it is in,
 * and Minecraft 1.12's region file holds at most about 1 MB (255 sectors of 4 KiB) of compressed
 * data per chunk: past that it skips the chunk's save without an error, so everything in that
 * chunk (the structure, its chests) silently reverts to the last save that fit. A structure may
 * use {@link #MAX_STRUCTURE_BYTES} compressed, which leaves room for the chunk's own blocks and for
 * a second structure of the same size beside it.
 */
public final class SaveBudget {
    private SaveBudget() {}

    public static final int MAX_STRUCTURE_BYTES = 400 * 1024;

    /** Size of {@code raw} as the region file stores it (zlib, default level). */
    public static int deflatedSize(byte[] raw) {
        Deflater d = new Deflater();
        try {
            d.setInput(raw);
            d.finish();
            byte[] buf = new byte[64 * 1024];
            int total = 0;
            while (!d.finished()) total += d.deflate(buf);
            return total;
        } finally {
            d.end();
        }
    }

    /**
     * How big a structure's blocks may be as sent to a player who comes in sight of it, as the client's NBT size tally
     * counts them (BlockStructure.spawnBytes). The client refuses a spawn packet's data past 2 MB of that tally and drops
     * the connection: this leaves room for the rest of it.
     */
    public static final int MAX_SPAWN_BYTES = 1536 * 1024;

    public static boolean spawnFits(int bytes) {
        return bytes <= MAX_SPAWN_BYTES;
    }

    public static boolean fits(int deflatedBytes) {
        return deflatedBytes <= MAX_STRUCTURE_BYTES;
    }
}

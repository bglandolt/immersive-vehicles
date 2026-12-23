package com.bglandolt.immersivevehicles.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.util.Random;
import java.util.zip.DeflaterOutputStream;
import org.junit.Test;

/** PR #4's open problem 4: a structure whose save wouldn't fit in a chunk is refused up front. */
public class SaveBudgetTest {
    /** The same compression Minecraft's region file uses (DeflaterOutputStream). */
    private static int regionSize(byte[] raw) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DeflaterOutputStream d = new DeflaterOutputStream(out)) {
            d.write(raw);
        }
        return out.size();
    }

    @Test
    public void measuresLikeTheRegionFile() throws Exception {
        Random r = new Random(7);
        for (int n : new int[] { 0, 100, 70_000, 900_000 }) {
            byte[] raw = new byte[n];
            r.nextBytes(raw);
            for (int i = 0; i < n / 2; i++) raw[i] = 0; // half compressible
            int ours = SaveBudget.deflatedSize(raw), region = regionSize(raw);
            assertTrue(n + ": " + ours + " vs " + region, Math.abs(ours - region) <= 16);
        }
    }

    @Test
    public void ordinaryStructuresFitHugeOnesDont() {
        assertTrue(SaveBudget.fits(SaveBudget.deflatedSize(new byte[2_000_000]))); // big but plain: compresses to almost nothing
        byte[] noisy = new byte[SaveBudget.MAX_STRUCTURE_BYTES + 10_000];
        new Random(3).nextBytes(noisy);
        assertFalse(SaveBudget.fits(SaveBudget.deflatedSize(noisy)));
    }

    @Test
    public void twoAtTheLimitStillFitOneChunk() {
        int regionMax = 255 * 4096 - 5; // sectors per chunk, less the length and type header
        assertTrue(2 * SaveBudget.MAX_STRUCTURE_BYTES < regionMax - 64 * 1024); // room left for the chunk's own data
    }

    @Test
    public void spawnLimitKeepsBigPlainShipsUnderTheClientsTwoMegabytes() {
        int clientLimit = 2 * 1024 * 1024; // NBTSizeTracker in ByteBufUtils.readTag
        assertTrue(SaveBudget.MAX_SPAWN_BYTES < clientLimit - 256 * 1024); // room for the palette and the rest
        assertTrue(SaveBudget.spawnFits(32 * 32 * 32)); // the default biggest ship, one byte a cell
        assertFalse(SaveBudget.spawnFits(128 * 128 * 128)); // maxStructureSize at its top: once refused only by the client
        // Compresses to almost nothing, so the save budget alone let it through.
        assertTrue(SaveBudget.fits(SaveBudget.deflatedSize(new byte[128 * 128 * 128])));
    }
}

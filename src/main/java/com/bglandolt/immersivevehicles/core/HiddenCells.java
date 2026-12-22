package com.bglandolt.immersivevehicles.core;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Cells of a saved structure whose block this game doesn't know (its mod was removed). They read as
 * air, so nothing tries to place, render or collide with them, but their palette number is kept
 * here and written back on the next save, so the blocks come back if the mod does.
 */
public final class HiddenCells {
    private HiddenCells() {}

    /**
     * Empties, in {@code cells}, every cell whose palette number is unknown ({@code known[n - 1]}
     * false) and returns those cells' numbers by grid index. Numbers past the palette (damaged data)
     * are emptied and not kept.
     */
    public static Map<Integer, Integer> split(int[] cells, boolean[] known) {
        Map<Integer, Integer> hidden = new HashMap<>();
        for (int i = 0; i < cells.length; i++) {
            int n = cells[i];
            if (n == 0) continue;
            if (n > known.length) {
                cells[i] = 0;
            } else if (!known[n - 1]) {
                hidden.put(i, n);
                cells[i] = 0;
            }
        }
        return hidden.isEmpty() ? Collections.emptyMap() : hidden;
    }

    /** The cells to save: {@code cells} with each hidden cell put back where the cell is still empty. */
    public static int[] merge(int[] cells, Map<Integer, Integer> hidden) {
        if (hidden.isEmpty()) return cells;
        int[] out = cells.clone();
        for (Map.Entry<Integer, Integer> e : hidden.entrySet()) {
            int i = e.getKey();
            if (i >= 0 && i < out.length && out[i] == 0) out[i] = e.getValue();
        }
        return out;
    }
}

package com.bglandolt.immersivevehicles.structure;

import com.bglandolt.immersivevehicles.core.BlockGrid;
import com.bglandolt.immersivevehicles.core.RcstReader;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraftforge.common.util.Constants;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns a .rcst file into a {@link BlockStructure} (stage 3). The file reading itself is
 * {@link RcstReader} (no Minecraft, tested headless); this class maps block names to this game's
 * blocks and brings chest contents and other tile entity data along.
 */
public final class RcstLoader {
    private RcstLoader() {}

    /** What came out, and what was left out. */
    public static final class Loaded {
        public final BlockStructure structure;
        public final int markerBlocks;
        /** Blocks whose mod isn't installed; they became air. */
        public final int unknownBlocks;
        public final List<String> unknownNames;

        Loaded(BlockStructure structure, int markerBlocks, int unknownBlocks, List<String> unknownNames) {
            this.structure = structure;
            this.markerBlocks = markerBlocks;
            this.unknownBlocks = unknownBlocks;
            this.unknownNames = unknownNames;
        }
    }

    public static Loaded load(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            return fromResult(RcstReader.read(in));
        }
    }

    static Loaded fromResult(RcstReader.Result r) throws IOException {
        // Map each palette entry to a block state; unknown blocks become empty cells.
        List<IBlockState> states = new ArrayList<>();
        int[] remap = new int[r.palette.size() + 1];
        List<String> unknownNames = new ArrayList<>();
        for (int i = 0; i < r.palette.size(); i++) {
            RcstReader.Entry e = r.palette.get(i);
            Block block = Block.getBlockFromName(e.name);
            if (block == null || block == Blocks.AIR) {
                if (!unknownNames.contains(e.name)) unknownNames.add(e.name);
                continue;
            }
            IBlockState state;
            try {
                state = block.getStateFromMeta(e.meta);
            } catch (RuntimeException ex) {
                state = block.getDefaultState();
            }
            states.add(state);
            remap[i + 1] = states.size();
        }
        BlockGrid src = r.grid;
        BlockGrid g = new BlockGrid(src.sizeX, src.sizeY, src.sizeZ);
        int unknown = 0;
        for (int y = 0; y < src.sizeY; y++)
            for (int z = 0; z < src.sizeZ; z++)
                for (int x = 0; x < src.sizeX; x++) {
                    int c = src.get(x, y, z);
                    if (c == 0) continue;
                    if (remap[c] == 0) unknown++;
                    else g.set(x, y, z, remap[c]);
                }
        int[] off = new int[3];
        BlockGrid t = g.trimmed(off);
        if (t == null) throw new IOException("The structure has no blocks this game knows (only markers or missing mods)");

        // Tile entities: positions are relative to the structure's corner, before trimming.
        Map<Integer, NBTTagCompound> tiles = new HashMap<>();
        NBTTagCompound root = CompressedStreamTools.read(new DataInputStream(new ByteArrayInputStream(r.worldDataNbt)));
        NBTTagList list = root.getTagList("tileEntities", Constants.NBT.TAG_COMPOUND);
        for (int i = 0; i < list.tagCount(); i++) {
            NBTTagCompound te = list.getCompoundTagAt(i);
            int x = te.getInteger("x") - off[0], y = te.getInteger("y") - off[1], z = te.getInteger("z") - off[2];
            if (t.get(x, y, z) != 0) tiles.put(t.index(x, y, z), te);
        }
        return new Loaded(new BlockStructure(t, states, tiles), r.markerBlocks, unknown, unknownNames);
    }
}

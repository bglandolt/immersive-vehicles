package com.bglandolt.immersivevehicles.deck;

import com.bglandolt.immersivevehicles.core.Box;
import com.bglandolt.immersivevehicles.core.TerrainCollision;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import java.util.ArrayList;
import java.util.List;

/**
 * The world's blocks for {@link TerrainCollision}, read only from chunks that are already loaded:
 * {@code getLoadedChunk} never loads or generates one, on either side. Make one per check (it
 * keeps the last chunk it looked at).
 */
public final class McTerrain implements TerrainCollision.Terrain {
    private final World world;
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private final List<AxisAlignedBB> tmp = new ArrayList<>();
    private long lastKey = Long.MIN_VALUE;
    private Chunk lastChunk;

    public McTerrain(World world) { this.world = world; }

    private Chunk chunk(int x, int z) {
        int cx = x >> 4, cz = z >> 4;
        long k = ChunkPos.asLong(cx, cz);
        if (k != lastKey) {
            lastKey = k;
            lastChunk = world.getChunkProvider().getLoadedChunk(cx, cz);
        }
        return lastChunk;
    }

    @Override
    public boolean isLoaded(int x, int z) {
        Chunk c = chunk(x, z);
        return c != null && !c.isEmpty();
    }

    @Override
    public void addBoxes(int x, int y, int z, Box query, List<Box> out) {
        if (y < 0 || y >= world.getHeight()) return;
        Chunk c = chunk(x, z);
        if (c == null) return;
        pos.setPos(x, y, z);
        IBlockState state = c.getBlockState(pos);
        if (state.getMaterial() == Material.AIR) return;
        tmp.clear();
        state.addCollisionBoxToList(world, pos, McBox.toMc(query), tmp, null, false);
        for (AxisAlignedBB bb : tmp) out.add(McBox.of(bb));
    }
}

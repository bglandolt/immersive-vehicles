package com.bglandolt.immersivevehicles.structure;

import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Biomes;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.WorldType;
import net.minecraft.world.biome.Biome;

import javax.annotation.Nullable;

/**
 * Read-only view of a {@link BlockStructure} as if it were a tiny world, in structure-local block
 * coordinates. Lets vanilla work out fence connections, stair shapes and which faces to draw
 * between the structure's own blocks, without touching the real world. Outside the structure is
 * air. Light is full daylight, so the vanilla lightmap still makes it darker at night.
 */
public final class StructureBlockAccess implements IBlockAccess {
    private final BlockStructure structure;

    public StructureBlockAccess(BlockStructure structure) {
        this.structure = structure;
    }

    @Override
    public IBlockState getBlockState(BlockPos pos) {
        return structure.getState(pos.getX(), pos.getY(), pos.getZ());
    }

    @Nullable
    @Override
    public TileEntity getTileEntity(BlockPos pos) {
        return null; // stage 2: no tile entities on a moving structure (chests etc. draw nothing yet)
    }

    @Override
    public int getCombinedLight(BlockPos pos, int lightValue) {
        return 15 << 20 | Math.max(0, lightValue) << 4;
    }

    @Override
    public boolean isAirBlock(BlockPos pos) {
        IBlockState s = getBlockState(pos);
        return s.getBlock().isAir(s, this, pos);
    }

    @Override
    public Biome getBiome(BlockPos pos) {
        return Biomes.PLAINS;
    }

    @Override
    public int getStrongPower(BlockPos pos, EnumFacing direction) {
        return 0;
    }

    @Override
    public WorldType getWorldType() {
        return WorldType.DEFAULT;
    }

    @Override
    public boolean isSideSolid(BlockPos pos, EnumFacing side, boolean _default) {
        IBlockState s = getBlockState(pos);
        if (s.getBlock() == Blocks.AIR) return _default;
        return s.isSideSolid(this, pos, side);
    }
}

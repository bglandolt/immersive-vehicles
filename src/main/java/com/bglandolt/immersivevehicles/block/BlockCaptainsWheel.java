package com.bglandolt.immersivevehicles.block;

import net.minecraft.block.BlockHorizontal;
import net.minecraft.block.SoundType;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.BlockFaceShape;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.creativetab.CreativeTabs;
import com.bglandolt.immersivevehicles.IVConfig;
import com.bglandolt.immersivevehicles.structure.ShipYard;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.EnumHand;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.Mirror;
import net.minecraft.util.Rotation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;

/**
 * The captain's wheel (stage 5). In the world it is only a block: it matters once it is part of a
 * moving structure (assembled with it, or in a .rcst file). A structure with at least one is
 * steered from it instead of following a path. Its facing is the way the placer looked, and that is
 * the structure's bow: forward at the helm is the way the wheel faces, turned with the deck, so a
 * ship built facing any way steers the right way round.
 *
 * Drawn from vanilla's spruce textures (models/block/captains_wheel.json): no new art.
 */
public class BlockCaptainsWheel extends BlockHorizontal {

    public BlockCaptainsWheel() {
        super(Material.WOOD);
        setHardness(1.5F);
        setResistance(5.0F);
        setSoundType(SoundType.WOOD);
        setCreativeTab(CreativeTabs.TRANSPORTATION);
        setDefaultState(blockState.getBaseState().withProperty(FACING, EnumFacing.NORTH));
    }

    @Override
    public IBlockState getStateForPlacement(World world, BlockPos pos, EnumFacing facing, float hitX, float hitY, float hitZ,
                                            int meta, EntityLivingBase placer) {
        return getDefaultState().withProperty(FACING, placer.getHorizontalFacing());
    }

    @Override
    public IBlockState getStateFromMeta(int meta) {
        return getDefaultState().withProperty(FACING, EnumFacing.getHorizontal(meta & 3));
    }

    @Override
    public int getMetaFromState(IBlockState state) {
        return state.getValue(FACING).getHorizontalIndex();
    }

    @Override
    public IBlockState withRotation(IBlockState state, Rotation rot) {
        return state.withProperty(FACING, rot.rotate(state.getValue(FACING)));
    }

    @Override
    public IBlockState withMirror(IBlockState state, Mirror mirror) {
        return state.withRotation(mirror.toRotation(state.getValue(FACING)));
    }

    @Override
    protected BlockStateContainer createBlockState() {
        return new BlockStateContainer(this, FACING);
    }

    /**
     * Sneak and right-click with an empty hand (vanilla only calls this then, when sneaking): the
     * ship joined to this wheel becomes a moving structure (ShipYard.assembleFromWheel). The answer
     * shows above the hotbar, never in chat. Off with {@code wheelAssembly}.
     */
    @Override
    public boolean onBlockActivated(World world, BlockPos pos, IBlockState state, EntityPlayer player, EnumHand hand,
                                    EnumFacing facing, float hitX, float hitY, float hitZ) {
        if (!IVConfig.wheelAssembly || !player.isSneaking() || hand != EnumHand.MAIN_HAND) return false;
        if (world.isRemote) return true;
        if (!(player instanceof EntityPlayerMP) || immersivelibrary.api.CrowdControl.isHeld(player)) return true;
        String said;
        try {
            said = ShipYard.assembleFromWheel(world, pos, (EntityPlayerMP) player);
        } catch (ShipYard.Refused e) {
            said = e.getMessage();
        }
        player.sendStatusMessage(new TextComponentString(said), true);
        return true;
    }

    @Override
    public boolean isOpaqueCube(IBlockState state) {
        return false;
    }

    @Override
    public boolean isFullCube(IBlockState state) {
        return false;
    }

    @Override
    public BlockFaceShape getBlockFaceShape(IBlockAccess world, IBlockState state, BlockPos pos, EnumFacing face) {
        return BlockFaceShape.UNDEFINED;
    }
}

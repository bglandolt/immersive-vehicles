package com.bglandolt.immersivevehicles.block;

import com.bglandolt.immersivevehicles.IVConfig;
import com.bglandolt.immersivevehicles.structure.VehicleBuilder;
import net.minecraft.block.BlockHorizontal;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.EnumHand;
import net.minecraft.block.SoundType;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.BlockFaceShape;
import net.minecraft.block.properties.PropertyEnum;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.IStringSerializable;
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
 *
 * {@link #PART} is for drawing only and is never saved (not in the metadata): in the world the
 * block is always {@link Part#ALL}. On a moving structure the stand is drawn with the structure
 * ({@link Part#STAND}) and the wheel itself ({@link Part#WHEEL}) apart from it, so it can spin as
 * the structure turns (stage 5).
 */
public class BlockCaptainsWheel extends BlockHorizontal {

    public enum Part implements IStringSerializable {
        ALL, STAND, WHEEL;

        @Override
        public String getName() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    public static final PropertyEnum<Part> PART = PropertyEnum.create("part", Part.class);

    public BlockCaptainsWheel() {
        super(Material.WOOD);
        setHardness(1.5F);
        setResistance(5.0F);
        setSoundType(SoundType.WOOD);
        setCreativeTab(CreativeTabs.TRANSPORTATION);
        setDefaultState(blockState.getBaseState().withProperty(FACING, EnumFacing.NORTH).withProperty(PART, Part.ALL));
    }

    @Override
    public IBlockState getStateForPlacement(World world, BlockPos pos, EnumFacing facing, float hitX, float hitY, float hitZ,
                                            int meta, EntityLivingBase placer) {
        return getDefaultState().withProperty(FACING, placer.getHorizontalFacing());
    }

    /**
     * Sneak and right-click with an empty hand: the ship built around this wheel becomes a moving
     * structure (VehicleBuilder.assembleFromWheel). The client usually claims the click first and
     * asks through MessageHelm, so other mods' click handling can't swallow it; this is the same
     * path for a use key that isn't a mouse button.
     */
    @Override
    public boolean onBlockActivated(World world, BlockPos pos, IBlockState state, EntityPlayer player, EnumHand hand,
                                    EnumFacing facing, float hitX, float hitY, float hitZ) {
        if (!IVConfig.assembleFromWheel || !player.isSneaking() || hand != EnumHand.MAIN_HAND) return false;
        if (!world.isRemote && player instanceof EntityPlayerMP) assemble((EntityPlayerMP) player, pos);
        return true;
    }

    /** Server: checks the request, then builds the ship and tells the player how it went. */
    public static void assemble(EntityPlayerMP player, BlockPos pos) {
        if (!IVConfig.assembleFromWheel || player.isSpectator() || !player.isSneaking()) return;
        if (!player.getHeldItemMainhand().isEmpty()) return;
        if (player.getDistanceSq(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) > 6.0 * 6.0) return;
        if (!player.world.isBlockLoaded(pos) || player.world.getBlockState(pos).getBlock() != ModBlocks.CAPTAINS_WHEEL) return;
        if (immersivelibrary.api.CrowdControl.isHeld(player)) return;
        try {
            int n = VehicleBuilder.assembleFromWheel(player, pos);
            VehicleBuilder.tell(player, "The ship (" + n + " blocks) is ready: right-click the wheel to steer it.");
        } catch (VehicleBuilder.Refused r) {
            VehicleBuilder.tell(player, r.getMessage());
        }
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
        return new BlockStateContainer(this, FACING, PART);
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

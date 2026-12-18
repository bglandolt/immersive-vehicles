package com.bglandolt.immersivevehicles.structure;

import com.bglandolt.immersivevehicles.ImmersiveVehicles;
import com.bglandolt.immersivevehicles.core.BlockGrid;
import com.bglandolt.immersivevehicles.core.Box;
import com.bglandolt.immersivevehicles.core.DeckGeometry;
import net.minecraft.block.Block;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.common.util.Constants;
import net.minecraftforge.fluids.IFluidBlock;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The blocks of a moving structure (stage 2): a {@link BlockGrid} of palette numbers, the palette
 * of block states, and tile entity data (chest contents and the like) kept on the server so the
 * blocks can be put back exactly. Block (0,0,0) sits at the vehicle's origin.
 *
 * Saved by block registry name + meta, never numeric ids, so saves survive mod changes. Blocks
 * from a mod that is no longer installed load as air.
 */
public final class BlockStructure {
    /** setBlockState flags: send to clients (2) and don't trigger observers (16); no neighbour updates. */
    public static final int QUIET = 2 | 16;

    private final BlockGrid grid;
    private final List<IBlockState> palette; // palette number n is palette.get(n - 1)
    private final Map<Integer, NBTTagCompound> tiles; // grid index -> tile entity NBT (server only)

    public BlockStructure(BlockGrid grid, List<IBlockState> palette, Map<Integer, NBTTagCompound> tiles) {
        this.grid = grid;
        this.palette = palette;
        this.tiles = tiles;
    }

    /** Stage 1's flat floor, as a structure. */
    public static BlockStructure flat(int sizeX, int sizeZ, IBlockState state) {
        BlockGrid g = new BlockGrid(sizeX, 1, sizeZ);
        for (int x = 0; x < sizeX; x++) for (int z = 0; z < sizeZ; z++) g.set(x, 0, z, 1);
        List<IBlockState> p = new ArrayList<>();
        p.add(state);
        return new BlockStructure(g, p, new HashMap<>());
    }

    public BlockGrid grid() { return grid; }

    public int sizeX() { return grid.sizeX; }

    public int sizeY() { return grid.sizeY; }

    public int sizeZ() { return grid.sizeZ; }

    public IBlockState getState(int x, int y, int z) {
        int n = grid.get(x, y, z);
        return n == 0 || n > palette.size() ? Blocks.AIR.getDefaultState() : palette.get(n - 1);
    }

    public int blockCount() { return grid.countFilled(); }

    // ------------------------------------------------------------------ collision

    /** Far below the world, where every block reads as air: collision shapes are built there. */
    private static final int FAR_BELOW = -10000;

    /**
     * Collision boxes of every block, in structure-local coordinates, using each block's own shape
     * (slabs, stairs, fences, panes...). Shapes that depend on neighbours are worked out against
     * the structure itself, not the world. Returns null if nothing in it is solid.
     */
    @Nullable
    public DeckGeometry buildGeometry(World world) {
        StructureBlockAccess access = new StructureBlockAccess(this);
        List<Box> boxes = new ArrayList<>();
        List<AxisAlignedBB> tmp = new ArrayList<>();
        for (int y = 0; y < grid.sizeY; y++) {
            for (int z = 0; z < grid.sizeZ; z++) {
                for (int x = 0; x < grid.sizeX; x++) {
                    if (grid.get(x, y, z) == 0) continue;
                    BlockPos local = new BlockPos(x, y, z);
                    IBlockState state = getState(x, y, z);
                    try {
                        state = state.getActualState(access, local);
                    } catch (RuntimeException ignored) {
                        // some blocks expect a tile entity or a real world here; use the plain state
                    }
                    tmp.clear();
                    BlockPos far = new BlockPos(x, y + FAR_BELOW, z);
                    try {
                        state.addCollisionBoxToList(world, far, TileEntity.INFINITE_EXTENT_AABB, tmp, null, true);
                    } catch (RuntimeException e) {
                        tmp.clear();
                        AxisAlignedBB bb = state.getCollisionBoundingBox(access, local);
                        if (bb != null) tmp.add(bb.offset(far));
                    }
                    for (AxisAlignedBB bb : tmp) {
                        boxes.add(new Box(bb.minX, bb.minY - FAR_BELOW, bb.minZ, bb.maxX, bb.maxY - FAR_BELOW, bb.maxZ));
                    }
                }
            }
        }
        return boxes.isEmpty() ? null : new DeckGeometry(boxes);
    }

    // ------------------------------------------------------------------ world <-> structure

    /** Why some blocks in an area were left out of a capture. */
    public static final class CaptureReport {
        public int liquids, unbreakable;
    }

    /**
     * Copies the blocks between two corners (inclusive) into a new structure, trimmed to what was
     * found. Leaves out air, liquids and unbreakable blocks (bedrock, barriers). Returns null if
     * nothing was found. {@code originOut} receives the world position of the trimmed (0,0,0).
     * Does not change the world.
     */
    @Nullable
    public static BlockStructure capture(World world, BlockPos a, BlockPos b, BlockPos[] originOut, CaptureReport report) {
        BlockPos min = new BlockPos(Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ()));
        BlockPos max = new BlockPos(Math.max(a.getX(), b.getX()), Math.max(a.getY(), b.getY()), Math.max(a.getZ(), b.getZ()));
        BlockGrid g = new BlockGrid(max.getX() - min.getX() + 1, max.getY() - min.getY() + 1, max.getZ() - min.getZ() + 1);
        List<IBlockState> palette = new ArrayList<>();
        Map<IBlockState, Integer> numbers = new HashMap<>();
        Map<BlockPos, NBTTagCompound> rawTiles = new HashMap<>();
        for (BlockPos.MutableBlockPos p : BlockPos.getAllInBoxMutable(min, max)) {
            IBlockState state = world.getBlockState(p);
            Block block = state.getBlock();
            if (block.isAir(state, world, p)) continue;
            if (block instanceof BlockLiquid || block instanceof IFluidBlock) {
                report.liquids++;
                continue;
            }
            if (state.getBlockHardness(world, p) < 0) {
                report.unbreakable++;
                continue;
            }
            Integer n = numbers.get(state);
            if (n == null) {
                palette.add(state);
                n = palette.size();
                numbers.put(state, n);
            }
            g.set(p.getX() - min.getX(), p.getY() - min.getY(), p.getZ() - min.getZ(), n);
            TileEntity te = world.getTileEntity(p);
            if (te != null) rawTiles.put(p.toImmutable(), te.writeToNBT(new NBTTagCompound()));
        }
        int[] off = new int[3];
        BlockGrid t = g.trimmed(off);
        if (t == null) return null;
        BlockPos origin = min.add(off[0], off[1], off[2]);
        Map<Integer, NBTTagCompound> tiles = new HashMap<>();
        for (Map.Entry<BlockPos, NBTTagCompound> e : rawTiles.entrySet()) {
            BlockPos l = e.getKey().subtract(origin);
            tiles.put(t.index(l.getX(), l.getY(), l.getZ()), e.getValue());
        }
        originOut[0] = origin;
        return new BlockStructure(t, palette, tiles);
    }

    /**
     * Removes this structure's blocks from the world at {@code origin}, quietly: tile entities go
     * first so chests don't spill, and neighbours aren't updated so nothing pops off or flows in
     * mid-way. Run right after {@link #capture}.
     */
    public void removeFromWorld(World world, BlockPos origin) {
        for (int y = grid.sizeY - 1; y >= 0; y--) { // top down
            for (int z = 0; z < grid.sizeZ; z++) {
                for (int x = 0; x < grid.sizeX; x++) {
                    if (grid.get(x, y, z) == 0) continue;
                    BlockPos p = origin.add(x, y, z);
                    if (world.getTileEntity(p) != null) world.removeTileEntity(p);
                    world.setBlockState(p, Blocks.AIR.getDefaultState(), QUIET);
                }
            }
        }
    }

    /** First world position, if any, that would block putting the structure back at {@code origin}. */
    @Nullable
    public BlockPos findObstruction(World world, BlockPos origin) {
        for (int y = 0; y < grid.sizeY; y++) {
            for (int z = 0; z < grid.sizeZ; z++) {
                for (int x = 0; x < grid.sizeX; x++) {
                    if (grid.get(x, y, z) == 0) continue;
                    BlockPos p = origin.add(x, y, z);
                    if (world.isOutsideBuildHeight(p) || !world.isBlockLoaded(p)) return p;
                    if (!world.getBlockState(p).getBlock().isReplaceable(world, p)) return p;
                }
            }
        }
        return null;
    }

    /** Puts the blocks (and their tile entity data) into the world at {@code origin}. Check first. */
    public void placeInWorld(World world, BlockPos origin) {
        List<BlockPos> placed = new ArrayList<>();
        for (int y = 0; y < grid.sizeY; y++) { // bottom up, so supports exist before what hangs on them
            for (int z = 0; z < grid.sizeZ; z++) {
                for (int x = 0; x < grid.sizeX; x++) {
                    if (grid.get(x, y, z) == 0) continue;
                    BlockPos p = origin.add(x, y, z);
                    world.setBlockState(p, getState(x, y, z), QUIET);
                    placed.add(p);
                    NBTTagCompound tag = tiles.get(grid.index(x, y, z));
                    if (tag != null) {
                        TileEntity te = world.getTileEntity(p);
                        if (te != null) {
                            NBTTagCompound copy = tag.copy();
                            copy.setInteger("x", p.getX());
                            copy.setInteger("y", p.getY());
                            copy.setInteger("z", p.getZ());
                            te.readFromNBT(copy);
                            te.markDirty();
                        }
                    }
                }
            }
        }
        // Now that everything is in place, let neighbours react once (redstone, fences, grass...).
        for (BlockPos p : placed) world.notifyNeighborsOfStateChange(p, world.getBlockState(p).getBlock(), false);
    }

    // ------------------------------------------------------------------ save / sync

    /**
     * @param withTiles false for the spawn packet: clients don't need chest contents, and leaving
     *                  them out keeps the packet small
     */
    public NBTTagCompound writeNBT(boolean withTiles) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setInteger("SizeX", grid.sizeX);
        tag.setInteger("SizeY", grid.sizeY);
        tag.setInteger("SizeZ", grid.sizeZ);
        NBTTagList pal = new NBTTagList();
        for (IBlockState s : palette) {
            NBTTagCompound e = new NBTTagCompound();
            ResourceLocation id = s.getBlock().getRegistryName();
            e.setString("Name", id == null ? "minecraft:air" : id.toString());
            e.setInteger("Meta", s.getBlock().getMetaFromState(s));
            pal.appendTag(e);
        }
        tag.setTag("Palette", pal);
        int[] cells = grid.cells();
        if (palette.size() < 256) {
            byte[] b = new byte[cells.length];
            for (int i = 0; i < cells.length; i++) b[i] = (byte) cells[i];
            tag.setByteArray("CellsB", b);
        } else {
            tag.setIntArray("CellsI", cells);
        }
        if (withTiles && !tiles.isEmpty()) {
            NBTTagList list = new NBTTagList();
            for (Map.Entry<Integer, NBTTagCompound> e : tiles.entrySet()) {
                NBTTagCompound t = new NBTTagCompound();
                t.setInteger("Index", e.getKey());
                t.setTag("Data", e.getValue());
                list.appendTag(t);
            }
            tag.setTag("Tiles", list);
        }
        return tag;
    }

    @Nullable
    public static BlockStructure readNBT(NBTTagCompound tag) {
        try {
            BlockGrid g = new BlockGrid(tag.getInteger("SizeX"), tag.getInteger("SizeY"), tag.getInteger("SizeZ"));
            int[] cells = new int[g.volume()];
            if (tag.hasKey("CellsB")) {
                byte[] b = tag.getByteArray("CellsB");
                for (int i = 0; i < Math.min(b.length, cells.length); i++) cells[i] = b[i] & 0xFF;
            } else {
                int[] c = tag.getIntArray("CellsI");
                System.arraycopy(c, 0, cells, 0, Math.min(c.length, cells.length));
            }
            NBTTagList pal = tag.getTagList("Palette", Constants.NBT.TAG_COMPOUND);
            List<IBlockState> palette = new ArrayList<>();
            for (int i = 0; i < pal.tagCount(); i++) {
                NBTTagCompound e = pal.getCompoundTagAt(i);
                Block block = Block.getBlockFromName(e.getString("Name"));
                palette.add(block == null ? Blocks.AIR.getDefaultState() : block.getStateFromMeta(e.getInteger("Meta")));
            }
            for (int i = 0; i < cells.length; i++) {
                if (cells[i] > palette.size() || (cells[i] > 0 && palette.get(cells[i] - 1).getBlock() == Blocks.AIR)) cells[i] = 0;
            }
            Map<Integer, NBTTagCompound> tiles = new HashMap<>();
            NBTTagList list = tag.getTagList("Tiles", Constants.NBT.TAG_COMPOUND);
            for (int i = 0; i < list.tagCount(); i++) {
                NBTTagCompound t = list.getCompoundTagAt(i);
                tiles.put(t.getInteger("Index"), t.getCompoundTag("Data"));
            }
            return new BlockStructure(new BlockGrid(g.sizeX, g.sizeY, g.sizeZ, cells), palette, tiles);
        } catch (RuntimeException e) {
            ImmersiveVehicles.LOG.error("Could not read a moving structure's blocks", e);
            return null;
        }
    }
}
